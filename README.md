hermes-rc / Tether
==================

Remote control for Hermes, like Claude's /rc. Type /rc in a Hermes session on the PC,
scan the code with the Tether app, and that same session is live on the phone:
replies stream in, tool calls show as log lines, approvals and questions pop up as
cards, and the terminal and phone stay in sync (both are viewers of the same
gateway session).

In the app
  Sessions       the ones open on the PC, plus an "Earlier" list of saved ones to pick back up
  Quick buttons  one tap sends a message (Continue, What's left?, ...); + adds one, long-press removes
  Voice          dictate a message with the phone's speech recognizer
  Notifications  approvals (Allow / Deny right from the notification) and "finished" (both off by default)
  Reconnecting   if the link drops, a banner shows it and the session catches up when it's back

Pieces
  plugin/hermes-rc/   Hermes plugin: /rc command, alert hooks, and the bridge (rc_bridge.py)
  bridge/run.sh       launcher for the optional systemd user service
  android/            Tether, the Kotlin app
  test/               fake-phone scripts for testing the bridge from the PC

Install
  One command:   hermes plugins install dork40/hermes-rc --force --enable
  (--force is needed because Hermes's scanner asks you to confirm community plugins that run
  shell commands; see plugin/hermes-rc/README.md for exactly what it runs.)
  From the Hermes plugin catalog (once listed):  hermes plugins install hermes-rc
  Or from this repo:
    ./install.sh               links + enables the plugin, installs the service, opens the firewall
    ./install.sh --always-on   same, and keeps the bridge running from login
  Phone: install Tether.apk from the GitHub release, or build it (below).

Use
  /rc            turn on, show the pairing QR, open this session on the phone
  /rc status     is it on, how many phones are connected
  /rc off        stop the bridge
  /rc repair     new pairing token (unpairs every phone)

How it connects
  The phone tries the PC's home Wi-Fi address first, then its Tailscale address.
  TLS uses a self-signed cert made on first run; the phone pins its SHA-256 from the QR,
  and every connection must present the pairing token. Pairing data lives in
  ~/.config/hermes-rc/ (mode 700).

Build the app
  cd android && ./gradlew :app:assembleDebug   (JDK 17 + Android SDK)

Privacy
  Everything stays between your phone and your PC. No accounts, no cloud relay,
  no telemetry. See plugin/hermes-rc/README.md for exactly what runs on the PC.

License
  MIT
