"""hermes-rc bridge: lets the RC phone app watch and drive Hermes sessions on this PC.

Runs on your PC next to the Hermes gateway. The phone connects over TLS WebSocket
(home Wi-Fi first, Tailscale as fallback) and authenticates with the pairing token.
For each phone connection the bridge opens its own gateway client, exactly like the
Desktop app or a second terminal would, so the terminal and the phone see the same
live session.

Phone protocol (one JSON object per WebSocket text frame):
  phone -> bridge   {"op": ..., ...}
    hello  {token, device}            first frame, required
    list   {}                         sessions open on the PC right now
    recent {}                         older saved sessions (not open anywhere)
    open   {session_id}               attach to a session, get its history
    new    {cwd?}                     create a fresh session and open it
    send   {text}                     submit a prompt to the open session
    stop   {}                         interrupt the running turn
    approve {prompt_id, choice}       answer an approval (once/session/always/deny)
    answer {prompt_id, answer}        answer a clarify question
    ping   {}
  bridge -> phone   {"ev": ..., ...}
    ready, sessions, history, user, busy, delta, thinking, tool, tool_done, complete,
    prompt, prompt_done, notice, alert, error, pong
"""
from __future__ import annotations

import asyncio
import json
import re
import logging
import os
import secrets
import ssl
import sys
import time
import uuid

import websockets
from pathlib import Path

CONF_DIR = Path(os.environ.get("HERMES_RC_HOME", Path.home() / ".config" / "hermes-rc"))
CONF = CONF_DIR / "config.json"
CERT, KEY = CONF_DIR / "cert.pem", CONF_DIR / "key.pem"
PORT = int(os.environ.get("HERMES_RC_PORT", "8787"))
ALERT_PORT = PORT + 1          # loopback only; the plugin posts alerts here
HISTORY_LIMIT = 200            # messages sent to the phone on open
UPLOADS = Path.home() / "Downloads" / "Tether"   # files sent from the phone land here
MAX_UPLOAD = 2 * 1024 ** 3
MAX_SERVE = 400 * 1024 ** 2   # biggest file the phone can pull back
HERMES_HOME = Path(os.environ.get("HERMES_HOME", Path.home() / ".hermes")).expanduser().resolve()

# /file only serves files that were shared with the phone: media paths that appeared in a message
# the bridge sent to it, plus the phone's own uploads. Nothing under the Hermes home, ever.
MEDIA_PATH = re.compile(r"(?<![\w/])((?:~|/home/[^/\s]+|/tmp)/[^\s`'\"<>|)\]]+?\.(?:png|jpe?g|gif|webp|bmp|heic|mp4|mov|webm|mkv|m4v|mp3|m4a|wav|ogg|opus|flac|aac|pdf))(?=$|[\s`'\"<>|)\],.:;!?])", re.I)
SHARED: set[Path] = set()


def _servable(raw: str) -> Path | None:
    try:
        path = Path(raw).expanduser().resolve(strict=True)
    except (OSError, RuntimeError):
        return None
    if not path.is_file() or path.is_relative_to(HERMES_HOME) or path.is_relative_to(CONF_DIR.resolve()):
        return None
    home = Path.home().resolve()
    if path.is_relative_to(home) and any(part.startswith(".") for part in path.relative_to(home).parts):
        return None
    return path


def share(text: str) -> None:
    """Record media paths mentioned in an outgoing message as shared with the phone."""
    # Cap the scan: the path regex is quadratic on huge messages, and no message that
    # actually references a media file needs more than the first few KB scanned.
    if "." not in text:
        return
    for m in MEDIA_PATH.finditer(text[:8192]):
        p = _servable(m.group(1))
        if p:
            SHARED.add(p)


def _walk_strings(obj, out: list[str]) -> None:
    if isinstance(obj, str):
        out.append(obj)
    elif isinstance(obj, dict):
        for v in obj.values():
            _walk_strings(v, out)
    elif isinstance(obj, (list, tuple)):
        for v in obj:
            _walk_strings(v, out)


def _human(n: int) -> str:
    for unit in ("B", "KB", "MB", "GB"):
        if n < 1024 or unit == "GB":
            return f"{n:.0f} {unit}" if unit == "B" else f"{n:.1f} {unit}"
        n /= 1024

log = logging.getLogger("hermes-rc")
logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s")


# ── config / pairing ────────────────────────────────────────────────────────────────

def load_conf() -> dict:
    CONF_DIR.mkdir(parents=True, exist_ok=True)
    os.chmod(CONF_DIR, 0o700)
    conf = json.loads(CONF.read_text()) if CONF.exists() else {}
    if not conf.get("token"):
        conf["token"] = secrets.token_urlsafe(32)
        CONF.write_text(json.dumps(conf, indent=2))
        os.chmod(CONF, 0o600)
    return conf


def ensure_cert() -> None:
    if CERT.exists() and KEY.exists():
        return
    import subprocess
    subprocess.run(["openssl", "req", "-x509", "-newkey", "ec", "-pkeyopt", "ec_paramgen_curve:prime256v1",
                    "-nodes", "-days", "3650", "-subj", "/CN=hermes-rc", "-keyout", str(KEY), "-out", str(CERT)],
                   check=True, capture_output=True)
    os.chmod(KEY, 0o600)


def cert_fingerprint() -> str:
    import hashlib
    der = ssl.PEM_cert_to_DER_cert(CERT.read_text())
    return hashlib.sha256(der).hexdigest()


# ── helpers ─────────────────────────────────────────────────────────────────────────

def _text(content) -> str:
    if isinstance(content, str):
        return content
    if isinstance(content, list):
        return "".join(p.get("text", "") for p in content if isinstance(p, dict))
    return ""


def _short(s: str, n: int) -> str:
    s = s or ""
    return s if len(s) <= n else s[: n - 1] + "…"


def _tool_context(name: str, args) -> str:
    if isinstance(args, str):
        try:
            args = json.loads(args)
        except ValueError:
            return _short(args, 160)
    if not isinstance(args, dict):
        return ""
    qs = args.get("questions")
    if isinstance(qs, list) and qs and isinstance(qs[0], dict):
        return _short(" / ".join(str(q.get("question", "")) for q in qs), 160)
    for key in ("command", "path", "file_path", "image_url", "query", "url", "code", "goal", "pattern",
                "question", "prompt", "name", "text"):
        v = args.get(key)
        if isinstance(v, str) and v:
            return _short(v.strip().splitlines()[0] if key == "code" else v, 160)
    return _short(json.dumps(args), 160)


def tool_summary(raw) -> tuple[str, bool]:
    """Tool result -> (one readable line, failed?). Terminal JSON becomes its output text."""
    text = raw if isinstance(raw, str) else json.dumps(raw) if raw is not None else ""
    try:
        data = json.loads(text)
    except ValueError:
        return _short(text.strip(), 300), "Traceback" in text[:2000]
    if isinstance(data, dict):
        if data.get("_multimodal"):
            return "image loaded", False
        err = data.get("error")
        code = data.get("exit_code")
        out = data.get("output") if isinstance(data.get("output"), str) else None
        if out is None:
            out = data.get("result") if isinstance(data.get("result"), str) else None
        failed = bool(err) or (isinstance(code, int) and code != 0)
        line = (str(err) if err else out if out is not None else json.dumps(data))
        line = line.strip() or ("done" if not failed else "")
        if isinstance(code, int) and code != 0:
            line = f"exit {code}  {line}".strip()
        return _short(line, 300), failed
    return _short(text.strip(), 300), False


def compact_history(messages: list) -> list:
    """Stored transcript -> small display items for the phone."""
    items, tool_names = [], {}
    for m in messages[-HISTORY_LIMIT:]:
        role = m.get("role")
        if role == "user":
            t = _text(m.get("content"))
            if t.strip():
                items.append({"k": "user", "text": _short(t, 8000)})
        elif role == "assistant":
            t = _text(m.get("content"))
            if t.strip():
                items.append({"k": "assistant", "text": _short(t, 20000)})
            for call in m.get("tool_calls") or []:
                fn = call.get("function") or {}
                name = fn.get("name") or "tool"
                tool_names[call.get("id")] = name
                items.append({"k": "tool", "id": call.get("id"), "name": name,
                              "context": _tool_context(name, fn.get("arguments"))})
        elif role == "tool":
            summary, err = tool_summary(_text(m.get("content")))
            items.append({"k": "tool_done", "id": m.get("tool_call_id"), "error": err, "summary": summary})
    return items


def prompt_item(p: dict) -> dict:
    return {"prompt_id": p.get("prompt_id"), "kind": p.get("kind"),
            "generation": p.get("execution_generation"),
            "description": p.get("description") or p.get("question") or "",
            "command": p.get("command") or "", "choices": p.get("choices") or [],
            "options": p.get("options") or []}


# ── one phone connection ────────────────────────────────────────────────────────────

PHONES: set["Phone"] = set()


class Phone:
    def __init__(self, ws):
        self.ws = ws
        self.client = None
        self.sid = None
        self.generation = 0
        self.prompts: dict[str, dict] = {}
        self.pump = None
        self.device = "phone"
        self.seen: set[str] = set()   # admission ids already shown as user messages
        self.uploads: dict[str, dict] = {}

    async def send(self, **frame):
        texts: list[str] = []
        _walk_strings(frame, texts)
        for t in texts:
            if "/" in t:
                share(t)
        try:
            await self.ws.send(json.dumps(frame))
        except Exception:  # closed; the main loop notices
            pass

    async def run(self, token: str):
        from hermes_cli.gateway_client import connect_gateway
        try:
            first = json.loads(await asyncio.wait_for(self.ws.recv(), 15))
        except Exception:
            return
        if first.get("op") != "hello" or not secrets.compare_digest(str(first.get("token", "")), token):
            await self.send(ev="error", text="Not paired. Run /rc on the PC and scan the code again.", fatal=True)
            return
        self.device = _short(str(first.get("device") or "phone"), 40)
        log.info("phone connected: %s %s", self.device, self.ws.remote_address)
        try:
            async with connect_gateway() as client:
                self.client = client
                self.pump = asyncio.create_task(self._events())
                await self.send(ev="ready", host=os.uname().nodename)
                PHONES.add(self)
                close_qr_popup()
                try:
                    async for raw in self.ws:
                        try:
                            await self._handle(json.loads(raw))
                        except Exception as exc:  # report, keep the connection
                            log.warning("op failed: %s", exc)
                            await self.send(ev="error", text=str(exc) or exc.__class__.__name__)
                except websockets.exceptions.ConnectionClosed as exc:
                    # the phone went away (screen off, lost signal); it reconnects and catches up by itself
                    log.info("phone link dropped: %s", exc)
        except Exception as exc:
            log.warning("gateway connection failed: %s", exc)
            await self.send(ev="error", text=f"Hermes gateway unavailable: {exc}", fatal=True)
        finally:
            PHONES.discard(self)
            for u in self.uploads.values():
                if "fh" in u:
                    u["fh"].close()
            if self.pump:
                self.pump.cancel()
            log.info("phone disconnected: %s", self.device)

    # phone -> gateway
    async def _handle(self, msg: dict):
        op, c = msg.get("op"), self.client
        if op == "ping":
            await self.send(ev="pong", t=msg.get("t"))
        elif op == "list":
            # Only sessions open on this PC right now (terminal, TUI, Desktop), newest activity first.
            active = await c.rpc("session.active_list")
            rows = []
            for s in active.get("sessions", []):
                if s.get("source") in ("cron", "subagent", "kanban"):
                    continue
                rows.append({"id": s["id"], "title": s.get("title") or s.get("preview") or "Untitled",
                             "preview": _short(s.get("preview") or "", 120), "source": s.get("source"),
                             "started_at": s.get("started_at"), "last_active": s.get("last_active") or s.get("started_at"),
                             "messages": s.get("message_count", 0), "model": str(s.get("model") or "").split("/")[-1],
                             "status": s.get("status") or "idle"})
            rows.sort(key=lambda r: r.get("last_active") or 0, reverse=True)
            await self.send(ev="sessions", sessions=rows)
        elif op == "recent":
            # Saved sessions you can pick up again, newest first; the open ones are already in "list".
            live = {s["id"] for s in (await c.rpc("session.active_list")).get("sessions", [])}
            stored = await c.rpc("session.list", scope="stored", limit=40)
            rows = []
            for s in stored.get("sessions", []):
                if s["id"] in live or s.get("source") in ("cron", "subagent", "kanban") or not s.get("message_count"):
                    continue
                rows.append({"id": s["id"], "title": s.get("title") or s.get("preview") or "Untitled",
                             "started_at": s.get("started_at"), "messages": s.get("message_count", 0),
                             "model": str(s.get("model") or "").split("/")[-1]})
            rows.sort(key=lambda r: r.get("started_at") or 0, reverse=True)
            await self.send(ev="recent", sessions=rows[:25])
        elif op == "open":
            await self._open(await c.rpc("session.resume", session_id=msg["session_id"]))
        elif op == "new":
            snap = await c.rpc("session.create", source="gui", request_id=uuid.uuid4().hex,
                               cwd=msg.get("cwd") or str(Path.home()))
            await self._open(snap)
        elif op == "send":
            self._need_session()
            text = str(msg.get("text") or "").strip()
            files = [self.uploads[i] for i in msg.get("files") or [] if i in self.uploads]
            if text.startswith("/") and not files:
                await self._slash(text)
                return
            if files:
                lines = [f"[Attached {f['kind']}: {f['path']} ({f['mime']}, {f['size_h']})]" for f in files]
                text = (text + "\n\n" if text else "") + "\n".join(lines)
            if text:
                images = [{"path": f["path"], "mime": f["mime"]} for f in files if f["kind"] == "image"]
                try:
                    await c.rpc("prompt.submit", session_id=self.sid, input_id=uuid.uuid4().hex, text=text,
                                **({"attachments": images} if images else {}))
                except Exception as exc:
                    if not images:
                        raise
                    log.info("attachments refused (%s); sending paths only", exc)
                    await c.rpc("prompt.submit", session_id=self.sid, input_id=uuid.uuid4().hex, text=text)
        elif op == "upload_begin":
            name = re.sub(r"[^\w.\-]+", "_", Path(str(msg.get("name") or "file")).name)[:120].strip("_") or "file"
            day = time.strftime("%Y-%m-%d")
            folder = UPLOADS / day
            folder.mkdir(parents=True, exist_ok=True)
            path = folder / name
            n = 1
            while path.exists():
                path = folder / f"{Path(name).stem}-{n}{Path(name).suffix}"; n += 1
            self.uploads[msg["id"]] = {"path": str(path), "mime": str(msg.get("mime") or "application/octet-stream"),
                                       "size": 0, "fh": open(path, "wb")}
        elif op == "upload_chunk":
            import base64
            u = self.uploads[msg["id"]]
            data = base64.b64decode(msg["data"])
            u["fh"].write(data); u["size"] += len(data)
            if u["size"] > MAX_UPLOAD:
                u["fh"].close(); Path(u["path"]).unlink(missing_ok=True); del self.uploads[msg["id"]]
                raise ValueError("File is too big (limit 2 GB).")
            await self.send(ev="upload_progress", id=msg["id"], bytes=u["size"])
        elif op == "upload_end":
            u = self.uploads[msg["id"]]
            u["fh"].close(); u.pop("fh")
            m = u["mime"]
            u["kind"] = ("image" if m.startswith("image/") else "video" if m.startswith("video/")
                         else "audio" if m.startswith("audio/") else "file")
            u["size_h"] = _human(u["size"])
            SHARED.add(Path(u["path"]).resolve())
            await self.send(ev="uploaded", id=msg["id"], path=u["path"], kind=u["kind"], size=u["size"])
        elif op == "approve_remote":
            # Answer from a notification without opening the session in the app.
            sid = msg["session_id"]
            snap = await c.rpc("session.resume", session_id=sid)
            for p in snap.get("prompts", []):
                if p["prompt_id"] == msg.get("prompt_id") or not msg.get("prompt_id"):
                    await c.rpc("approval.respond", session_id=sid, prompt_id=p["prompt_id"],
                                execution_generation=p["execution_generation"], choice=msg.get("choice", "deny"))
                    await self.send(ev="notice", text="Answered from notification.")
                    break
            if self.sid and self.sid != sid:
                await self._open(await c.rpc("session.resume", session_id=self.sid))
        elif op == "stop":
            self._need_session()
            await c.rpc("session.interrupt", session_id=self.sid, execution_generation=self.generation)
        elif op in ("approve", "answer"):
            self._need_session()
            p = self.prompts.get(msg.get("prompt_id"))
            if not p:
                raise ValueError("That prompt is no longer waiting.")
            if op == "approve":
                await c.rpc("approval.respond", session_id=self.sid, prompt_id=p["prompt_id"],
                            execution_generation=p["execution_generation"], choice=msg.get("choice", "deny"))
            else:
                await c.rpc("clarify.respond", session_id=self.sid, prompt_id=p["prompt_id"],
                            execution_generation=p["execution_generation"], answer=str(msg.get("answer", "")))
        else:
            raise ValueError(f"unknown op {op!r}")

    async def _slash(self, text: str):
        """Slash commands typed on the phone run on the PC like the terminal's own."""
        try:
            r = await self.client.rpc("slash.exec", session_id=self.sid, command=text.lstrip("/"))
            out = (r or {}).get("output") or (r or {}).get("message") or (r or {}).get("warning") or "Done."
        except Exception as exc:
            out = f"{text.split()[0]} failed: {exc}"
        if text.split()[0] == "/rc":  # the phone doesn't need the QR code it would be scanning
            out = "\n".join(l for l in str(out).splitlines() if not any(c in l for c in "█▀▄")).strip()
            out = out.replace("Scan with the RC app to pair or open this session:", "").strip()
        await self.send(ev="command_output", command=text, text=_short(str(out), 6000))

    def _need_session(self):
        if not self.sid:
            raise ValueError("Open a session first.")

    async def _open(self, snap: dict, resync: bool = False):
        self.sid = snap["stored_session_id"]
        self.generation = snap.get("execution_generation", 0)
        self.prompts = {p["prompt_id"]: p for p in snap.get("prompts", [])}
        self.seen = {r.get("admission_id") for r in snap.get("pending", [])}
        info = snap.get("info") or {}
        running = any(r.get("status") in ("started", "queued") for r in snap.get("pending", []))
        await self.send(ev="history", resync=resync, session_id=self.sid, title=info.get("title") or "",
                        model=str(info.get("model") or "").split("/")[-1], cwd=info.get("cwd") or "",
                        items=compact_history(snap.get("messages", [])), busy=bool(snap.get("running") and running),
                        prompts=[prompt_item(p) for p in self.prompts.values()])

    # gateway -> phone
    async def _events(self):
        while True:
            event = await self.client.events.get()
            if isinstance(event, Exception):
                await self.send(ev="error", text="Lost the Hermes gateway connection.", fatal=True)
                await self.ws.close()
                return
            params = event.get("params", {})
            kind, payload = params.get("type"), params.get("payload") or {}
            if kind == "sessions.changed":
                now = time.monotonic()
                if now - getattr(self, "_last_list", 0) > 2:
                    self._last_list = now
                    await self.send(ev="sessions_changed")
                continue
            if params.get("session_id") != self.sid or not self.sid:
                continue
            self.generation = params.get("execution_generation") or self.generation
            try:
                await self._event(kind, payload)
            except Exception as exc:
                log.warning("event %s failed: %s", kind, exc)

    async def _event(self, kind, p):
        if kind == "session.info" and isinstance(p.get("pending"), list):
            # A prompt from ANY viewer (the terminal, Desktop, this phone) shows up here first.
            for row in p["pending"]:
                aid = row.get("admission_id")
                if aid and aid not in self.seen and isinstance(row.get("text"), str):
                    self.seen.add(aid)
                    await self.send(ev="user", text=_short(row["text"], 8000), queued=row.get("status") == "queued")
            busy = any(r.get("status") in ("started", "queued") for r in p["pending"])
            await self.send(ev="busy", on=busy)
        elif kind == "message.start":
            await self.send(ev="busy", on=True)
        elif kind == "message.delta":
            if isinstance(p.get("text"), str) and p["text"]:
                await self.send(ev="delta", text=p["text"])
        elif kind == "thinking.delta":
            await self.send(ev="thinking")
        elif kind == "tool.generating":
            await self.send(ev="thinking", tool=p.get("name"))
        elif kind == "tool.start":
            name = p.get("tool_name") or p.get("name") or "tool"
            await self.send(ev="tool", id=p.get("tool_call_id"), name=name,
                            context=_short(p.get("context") or _tool_context(name, p.get("args")), 200))
        elif kind == "tool.complete":
            summary, err = tool_summary(p.get("result"))
            await self.send(ev="tool_done", id=p.get("tool_call_id"), error=bool(p.get("is_error")) or err,
                            summary=_short(p.get("summary") or summary, 300))
        elif kind == "message.complete":
            await self.send(ev="complete", text=_text(p.get("text") or p.get("content")),
                            outcome=p.get("outcome") or p.get("status"))
            await asyncio.sleep(0.5)
            await self._open(await self.client.rpc("session.resume", session_id=self.sid), resync=True)
        elif kind in ("approval.request", "clarify.request"):
            self.prompts[p["prompt_id"]] = p
            await self.send(ev="prompt", **prompt_item(p))
        elif kind in ("approval.settled", "clarify.settled"):
            self.prompts.pop(p.get("prompt_id"), None)
            await self.send(ev="prompt_done", prompt_id=p.get("prompt_id"))
        elif kind in ("status.update", "notification.show"):
            if str(p.get("text") or "").strip():
                await self.send(ev="notice", text=_short(str(p["text"]).strip(), 400))
        elif kind == "turn.error":
            await self.send(ev="notice", text=_short(str(p.get("message") or p.get("text") or "Turn failed"), 400))
        elif kind == "session.replay_gap":
            await self._open(await self.client.rpc("session.resume", session_id=self.sid))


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


# ── alerts from the plugin (loopback) ───────────────────────────────────────────────

async def alert_server():
    async def handle(reader, writer):
        try:
            line = await asyncio.wait_for(reader.readline(), 5)
            alert = json.loads(line)
            for phone in (list(PHONES) if alert.get("kind") != "ping" else []):
                await phone.send(ev="alert", **{k: alert[k] for k in
                                 ("kind", "session_id", "title", "text") if k in alert})
            writer.write(json.dumps({"ok": True, "phones": len(PHONES)}).encode() + b"\n")
            await writer.drain()
        except Exception as exc:
            log.warning("bad alert: %s", exc)
        finally:
            writer.close()
    return await asyncio.start_server(handle, "127.0.0.1", ALERT_PORT)


async def main():
    from websockets.asyncio.server import serve
    conf = load_conf()
    ensure_cert()
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.load_cert_chain(CERT, KEY)
    (CONF_DIR / "fingerprint").write_text(cert_fingerprint())

    async def handler(ws):
        await Phone(ws).run(conf["token"])

    def serve_file(connection, request):
        """GET /file?path=...  (Authorization: Bearer <token>) -> the file, so the phone can show
        images, play video/audio that you sent or Hermes made. Only files shared with the phone (see SHARED)."""
        if not request.path.startswith("/file"):
            return None  # normal WebSocket upgrade
        from urllib.parse import urlsplit, parse_qs
        from websockets.datastructures import Headers
        from websockets.http11 import Response
        import mimetypes
        def reply(code, reason, body=b"", ctype="text/plain"):
            return Response(code, reason, Headers([("Content-Type", ctype), ("Content-Length", str(len(body))),
                                                   ("Cache-Control", "private, max-age=3600")]), body)
        auth = request.headers.get("Authorization", "")
        if not secrets.compare_digest(auth, "Bearer " + conf["token"]):
            return reply(401, "Unauthorized")
        raw = (parse_qs(urlsplit(request.path).query).get("path") or [""])[0]
        path = _servable(raw)
        if path is None or not (path in SHARED or path.is_relative_to(UPLOADS.resolve())):
            return reply(404, "Not Found")
        if path.stat().st_size > MAX_SERVE:
            return reply(413, "Too Large")
        ctype = mimetypes.guess_type(path.name)[0] or "application/octet-stream"
        return reply(200, "OK", path.read_bytes(), ctype)

    alerts = await alert_server()
    hosts = listen_hosts(conf)
    async with serve(handler, hosts, PORT, ssl=ctx, process_request=serve_file, max_size=8 * 1024 * 1024,
                     ping_interval=25, ping_timeout=60):
        log.info("hermes-rc bridge on %s port %d (fingerprint %s…)", ", ".join(hosts), PORT, cert_fingerprint()[:16])
        async with alerts:
            await asyncio.Future()


def tailscale_ips() -> list[str]:
    import shutil
    import subprocess
    if not shutil.which("tailscale"):
        return []
    try:
        out = subprocess.run(["tailscale", "ip"], capture_output=True, text=True, timeout=5).stdout
    except (OSError, subprocess.SubprocessError):
        return []
    return [ip for ip in out.split() if ip]


def listen_hosts(conf: dict) -> list[str]:
    """Loopback and Tailscale by default. The home network only when turned on with /rc lan on."""
    if conf.get("lan"):
        return ["0.0.0.0"]
    return ["127.0.0.1", *tailscale_ips()]


if __name__ == "__main__":
    try:
        asyncio.run(main())
    except KeyboardInterrupt:
        sys.exit(0)
