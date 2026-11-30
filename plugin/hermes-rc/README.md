hermes-rc
=========

Remote control for Hermes, like Claude's /rc. Type /rc in a Hermes session and scan the
code with the Tether Android app. The session is then live on your phone: replies stream
in, tool calls show up, and you can answer approvals and questions, send files, and stop
turns. The terminal (TUI), Desktop and the phone are all viewers of the same session.

Commands
  /rc            start the bridge, show the pairing QR, open this session on the phone
  /rc status     whether it's on and how many phones are connected
  /rc off        stop the bridge
  /rc repair     new pairing token (unpairs every phone)

Phone app
  Tether (Kotlin, Android 10+): https://github.com/dork40/hermes-rc (android/)

Use the TUI (hermes config set display.interface tui) if you want messages typed on the
phone to show up in your terminal. The classic CLI only draws what you type into it.

What this plugin does on your machine (disclosure)
  - Background process: /rc starts rc_bridge.py, a small server, as a detached child of
    Hermes, or as the systemd user service hermes-rc if you installed one. It keeps
    running until /rc off.
  - Network: the bridge listens on TCP 8787 (TLS WebSocket) on loopback and your Tailscale
    address only. The home network (all interfaces) is opt-in with /rc lan on. Alerts from
    the plugin use 127.0.0.1:8788. Every phone request needs the pairing token.
    The phone pins the bridge's self-signed certificate. Nothing talks to third-party
    services.
  - Gateway access: for each phone, the bridge opens a normal local gateway client
    (hermes_cli.gateway_client.connect_gateway), the same way Desktop or the TUI does. Your
    phone gets the same control over Hermes sessions that a local viewer has.
  - Files: uploads from the phone are written to ~/Downloads/Tether/<date>/. The phone can
    only download files that were shared with it: its own uploads, and media files (images,
    video, audio, PDF) whose path appeared in a message the bridge sent to that phone.
    Never anything under the Hermes home (~/.hermes), ~/.config/hermes-rc, or any
    dot-folder. Up to 400 MB.
  - Pairing code: /rc only shows the QR/token on the local CLI, TUI or Desktop. From a
    messaging platform it replies "run /rc on the PC to pair"; /rc status and /rc off work
    everywhere.
  - Stored data: ~/.config/hermes-rc/ (mode 700) holds the pairing token, the TLS
    key/cert, and logs.
  - Setup on first use: if qrencode isn't installed, /rc installs the small pure-Python
    qrcode package into Hermes's environment (uv pip / pip) to draw the QR. The first /rc
    also shows a QR + link to download the Tether app from this repo's GitHub releases.
  - Shell commands: qrencode (QR code, if present), ufw status via sudo -n (only to tell
    you the exact rule if the firewall blocks the port; it never changes the firewall), tailscale ip (to add the Tailscale address to the
    pairing code), systemctl --user (only if the service is installed), and on Hyprland,
    hyprctl + kitty to pop the QR code up in a small window.
  - Approvals: the plugin never answers approvals itself. It only relays your choice from
    the phone, through the gateway's normal approval.respond.
  - Hooks: on_session_prompt and post_llm_call, used only to send "needs approval" and
    "finished" alerts to connected phones. Phone notifications are off by default.

Firewall
  /rc tells you if ufw is blocking the phone and prints the one rule to run, e.g.
    sudo ufw allow in on tailscale0 to any port 8787 proto tcp
  (with /rc lan on: sudo ufw allow from <your LAN, e.g. 192.168.1.0/24> to any port 8787 proto tcp)
