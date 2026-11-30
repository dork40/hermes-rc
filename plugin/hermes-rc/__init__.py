"""hermes-rc: /rc remote control for the RC phone app.

/rc            start the bridge (if needed), show the pairing QR, open this session on the phone
/rc status     bridge + phone status
/rc off        stop the bridge
/rc repair     new pairing token (unpairs every phone)
/rc lan on|off also listen on the home network (off by default: loopback + Tailscale only)

The pairing code is only shown on the PC itself (CLI, TUI, Desktop), never in a chat.

Hooks push phone notifications when a session needs approval / an answer, and when a turn finishes.
"""
from __future__ import annotations

import json
import os
import shutil
import socket
import subprocess
import threading
from pathlib import Path
from urllib.parse import quote

CONF_DIR = Path(os.environ.get("HERMES_RC_HOME", Path.home() / ".config" / "hermes-rc"))
PORT = int(os.environ.get("HERMES_RC_PORT", "8787"))
SERVICE = "hermes-rc.service"
APP_URL = "https://github.com/dork40/hermes-rc/releases/latest/download/Tether.apk"
LOCAL_SURFACES = {"cli", "tui", "desktop", "local"}


def _conf() -> dict:
    try:
        return json.loads((CONF_DIR / "config.json").read_text())
    except (OSError, ValueError):
        return {}


def _save_conf(conf: dict) -> None:
    CONF_DIR.mkdir(parents=True, exist_ok=True)
    os.chmod(CONF_DIR, 0o700)
    path = CONF_DIR / "config.json"
    path.write_text(json.dumps(conf, indent=2))
    os.chmod(path, 0o600)


# ── bridge plumbing ────────────────────────────────────────────────────────────────

def _alert(**payload) -> dict | None:
    """Send one alert line to the bridge (loopback). None when the bridge isn't running."""
    try:
        with socket.create_connection(("127.0.0.1", PORT + 1), timeout=2) as s:
            s.sendall(json.dumps(payload).encode() + b"\n")
            return json.loads(s.makefile().readline() or "{}")
    except (OSError, ValueError):
        return None


def _alert_bg(**payload) -> None:
    threading.Thread(target=_alert, kwargs=payload, daemon=True).start()


def _systemctl(*args) -> subprocess.CompletedProcess:
    return subprocess.run(["systemctl", "--user", *args], capture_output=True, text=True, timeout=15)


def _bridge_up() -> bool:
    return _alert(kind="ping") is not None


def _start_bridge() -> str | None:
    """Start the bridge: the systemd user service if one is installed, else a detached child
    of this Hermes (same Python, so it can reach the gateway). It stops with /rc off."""
    if _bridge_up():
        return None
    import sys
    import time
    if _systemctl("cat", SERVICE).returncode == 0:
        r = _systemctl("start", SERVICE)
        if r.returncode != 0:
            return f"Couldn't start {SERVICE}: {(r.stderr or r.stdout).strip()}"
    else:
        here = Path(__file__).resolve().parent
        CONF_DIR.mkdir(parents=True, exist_ok=True)
        log = open(CONF_DIR / "bridge.log", "ab")
        env = dict(os.environ, PYTHONPATH=os.pathsep.join(p for p in sys.path if p))
        proc = subprocess.Popen([sys.executable, str(here / "rc_bridge.py")], stdout=log, stderr=log,
                                stdin=subprocess.DEVNULL, start_new_session=True, env=env)
        (CONF_DIR / "bridge.pid").write_text(str(proc.pid))
    for _ in range(40):
        if _bridge_up():
            return None
        time.sleep(0.25)
    return f"The bridge started but isn't answering; see {CONF_DIR / 'bridge.log'}"


def _stop_bridge() -> None:
    _systemctl("stop", SERVICE)
    pid = CONF_DIR / "bridge.pid"
    if pid.exists():
        try:
            os.kill(int(pid.read_text()), 15)
        except (OSError, ValueError):
            pass
        pid.unlink(missing_ok=True)


def _addresses() -> tuple[str, str]:
    lan = ts = ""
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
            s.connect(("192.0.2.1", 9))  # no packet is sent; picks the LAN route
            lan = s.getsockname()[0]
    except OSError:
        pass
    if shutil.which("tailscale"):
        try:
            out = subprocess.run(["tailscale", "ip", "-4"], capture_output=True, text=True, timeout=5).stdout
            ts = out.split()[0] if out.split() else ""
        except (OSError, subprocess.SubprocessError):
            pass
    return lan, ts


def _pair_uri(session_id: str) -> str:
    conf = json.loads((CONF_DIR / "config.json").read_text())
    fp = (CONF_DIR / "fingerprint").read_text().strip()
    lan, ts = _addresses()
    if not conf.get("lan"):
        lan = ""  # the bridge isn't listening there
    parts = [f"tok={quote(conf['token'])}", f"fp={fp}", f"port={PORT}", f"host={quote(socket.gethostname())}"]
    if lan:
        parts.append(f"lan={lan}")
    if ts:
        parts.append(f"ts={ts}")
    if session_id:
        parts.append(f"sid={quote(session_id)}")
    return "hermesrc://pair?" + "&".join(parts)


def close_qr_popup():
    """Close the /rc QR window (kitty, class hermes-rc-qr) by killing its process."""
    import subprocess, json as _j
    try:
        out = subprocess.run(["hyprctl", "clients", "-j"], capture_output=True, text=True, timeout=5).stdout
        for c in _j.loads(out or "[]"):
            if c.get("class") == "hermes-rc-qr" and c.get("pid"):
                os.kill(int(c["pid"]), 15)
    except Exception:
        pass


def _popup(uri: str) -> None:
    """Pop the pairing code up in a small floating window on the left of the screen (Hyprland).
    It closes itself as soon as a phone connects (the bridge closes class hermes-rc-qr)."""
    if not (shutil.which("hyprctl") and shutil.which("qrencode") and shutil.which("kitty")):
        return
    script = CONF_DIR / "popup.sh"
    script.write_text("#!/bin/sh\nprintf '\\n  Scan with Tether\\n\\n'\n"
                      f"qrencode -t UTF8 -m 2 '{uri}' | sed 's/^/  /'\n"
                      "printf '\\n  closes when your phone connects\\n'\nsleep 600\n")
    script.chmod(0o700)
    close_qr_popup()
    # The window rule (float, left side, pinned) lives in ~/.config/hypr/hyprland.lua.
    subprocess.Popen(["kitty", "--class", "hermes-rc-qr", "-o", "font_size=8",
                      "-o", "confirm_os_window_close=0", str(script)],
                     stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, start_new_session=True)


def _qrcode_module():
    try:
        import qrcode  # type: ignore
        return qrcode
    except ImportError:
        pass
    import sys
    try:  # first run: fetch the small pure-Python QR library into Hermes's own environment
        for cmd in ([shutil.which("uv"), "pip", "install", "--quiet", "--python", sys.executable, "qrcode"],
                    [sys.executable, "-m", "pip", "install", "--quiet", "qrcode"]):
            if cmd[0] and subprocess.run(cmd, capture_output=True, timeout=120).returncode == 0:
                break
        import importlib
        importlib.invalidate_caches()
        import qrcode  # type: ignore
        return qrcode
    except Exception:
        return None


def _qr(text: str) -> str:
    if shutil.which("qrencode"):
        r = subprocess.run(["qrencode", "-t", "UTF8", "-m", "1", text], capture_output=True, text=True)
        if r.returncode == 0:
            return r.stdout.rstrip()
    qrcode = _qrcode_module()
    if qrcode is None:
        return "(couldn't draw a QR code here; install qrencode)"
    q = qrcode.QRCode(border=1)
    q.add_data(text)
    q.make(fit=True)
    m = q.get_matrix()
    if len(m) % 2:
        m.append([False] * len(m[0]))
    rows = []
    for y in range(0, len(m), 2):  # two modules per character, dark on light like qrencode
        rows.append("".join(" " if a and b else "▄" if a else "▀" if b else "█" for a, b in zip(m[y], m[y + 1])))
    return "\n".join(rows)


def _firewall_hint() -> str:
    """ufw blocks the port by default; say exactly what to run instead of failing silently."""
    if not shutil.which("ufw"):
        return ""
    try:
        r = subprocess.run(["sudo", "-n", "ufw", "status"], capture_output=True, text=True, timeout=5)
    except (OSError, subprocess.SubprocessError):
        return ""
    if r.returncode != 0 or "Status: active" not in r.stdout or str(PORT) in r.stdout:
        return ""
    rule = (f"sudo ufw allow from {_addresses()[0].rsplit('.', 1)[0]}.0/24 to any port {PORT} proto tcp"
            if _conf().get("lan") else f"sudo ufw allow in on tailscale0 to any port {PORT} proto tcp")
    return f"Your firewall blocks the phone. Run once:  {rule}"


# ── /rc ────────────────────────────────────────────────────────────────────────────

def _rc(raw_args: str = "", session_id: str | None = None, session_key: str | None = None,
        platform: str | None = None, **_) -> str:
    arg = (raw_args or "").strip().lower()
    sid = session_key or session_id or ""
    local = (platform or "cli") in LOCAL_SURFACES
    if arg in ("off", "stop"):
        _stop_bridge()
        return "Remote control off. Phones are disconnected."
    if arg == "status":
        st = _alert(kind="ping")
        if st is None:
            return "Remote control is off. Type /rc on the PC to turn it on."
        where = "home network + Tailscale" if _conf().get("lan") else "Tailscale only"
        return f"Remote control is on ({where}). Phones connected: {st.get('phones', 0)}"
    if not local:  # chats can be group chats: never post the pairing code there
        return "Run /rc on the PC to pair your phone. (/rc status and /rc off work here.)"
    if arg.startswith("lan"):
        on = arg.split()[-1] in ("on", "yes", "1", "lan")
        conf = _conf()
        conf["lan"] = on
        _save_conf(conf)
        _stop_bridge()
        arg = ""
        note = ("Listening on your home network too." if on else "Home network off: loopback + Tailscale only.")
    else:
        note = ""
    if arg == "repair":
        conf = _conf()
        conf.pop("token", None)
        _save_conf(conf)
        _stop_bridge()
        arg = ""
    err = _start_bridge()
    if err:
        return err
    sent = _alert(kind="open", session_id=sid, title="Session ready on " + socket.gethostname())
    phones = (sent or {}).get("phones", 0)
    uri = _pair_uri(sid)
    if not phones:
        _popup(uri)
    lan, ts = _addresses()
    conf = _conf()
    lines = ["Remote control is on." + (" " + note if note else ""), ""]
    if phones:
        lines += [f"Opened this session on your phone ({phones} connected).", ""]
    if not conf.get("paired_once"):
        lines += ["1. Get the Tether app on your Android phone (scan, or open the link on the phone):", "",
                  _qr(APP_URL), "", "   " + APP_URL, "",
                  "2. Open Tether and scan this pairing code:", ""]
        conf["paired_once"] = True
        _save_conf(conf)
    else:
        lines += ["Scan with the Tether app to pair or open this session:", ""]
    lines += [_qr(uri), ""]
    if not ts and not conf.get("lan"):
        lines.append("No Tailscale on this PC, so the phone can't reach it yet. Same Wi-Fi? Type /rc lan on")
    hint = _firewall_hint()
    if hint:
        lines.append(hint)
    lines += ["", "/rc status   /rc off   /rc repair (new pairing code)   /rc lan on|off"]
    return "\n".join(lines)


# ── notification hooks ────────────────────────────────────────────────────────────

def _on_prompt(session_id=None, kind=None, params=None, prompt_id=None, **_):
    if kind not in ("approval", "clarify"):
        return
    params = params or {}
    text = params.get("command") or params.get("question") or params.get("description") or ""
    _alert_bg(kind="approval" if kind == "approval" else "question", session_id=session_id or "",
              title="Hermes needs approval" if kind == "approval" else "Hermes has a question",
              text=str(text)[:300], prompt_id=prompt_id or "")


def _on_done(session_id=None, assistant_response=None, platform=None, **_):
    text = assistant_response if isinstance(assistant_response, str) else ""
    _alert_bg(kind="done", session_id=session_id or "", title="Hermes finished", text=text.strip()[:300])


def register(ctx):
    ctx.register_command("rc", handler=_rc,
                         description="Remote control: continue this session from the RC phone app")
    ctx.register_hook("on_session_prompt", _on_prompt)
    ctx.register_hook("post_llm_call", _on_done)
