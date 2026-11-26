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
  - Network: the bridge listens on TCP 8787 on all interfaces (TLS WebSocket) and on
    127.0.0.1:8788 for alerts from the plugin. Every phone request needs the pairing token.
    The phone pins the bridge's self-signed certificate. Nothing talks to third-party
    services.
  - Gateway access: for each phone, the bridge opens a normal local gateway client
    (hermes_cli.gateway_client.connect_gateway), the same way Desktop or the TUI does. Your
    phone gets the same control over Hermes sessions that a local viewer has.
  - Files: uploads from the phone are written to ~/Downloads/Tether/<date>/. The phone can
    download files under your home folder (no dot-folders except .hermes/.cache) and /tmp,
    up to 400 MB, so it can show images and media mentioned in the chat.
  - Stored data: ~/.config/hermes-rc/ (mode 700) holds the pairing token, the TLS
    key/cert, and logs.
  - Shell commands: qrencode (QR code), tailscale ip (to add the Tailscale address to the
    pairing code), systemctl --user (only if the service is installed), and on Hyprland,
    hyprctl + kitty to pop the QR code up in a small window.
  - Approvals: the plugin never answers approvals itself. It only relays your choice from
    the phone, through the gateway's normal approval.respond.
  - Hooks: on_session_prompt and post_llm_call, used only to send "needs approval" and
    "finished" alerts to connected phones. Phone notifications are off by default.

Firewall
  Allow 8787/tcp from your LAN and Tailscale, e.g.
    sudo ufw allow from <your LAN, e.g. 192.168.1.0/24> to any port 8787 proto tcp
    sudo ufw allow in on tailscale0 to any port 8787 proto tcp
