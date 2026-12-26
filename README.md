# OsTerminal

Android Terminal Emulator powered by Termux VT100/xterm-256color PTY + rootless **Ubuntu 24.04.5 LTS** & **Alpine Linux 3.25.1** via PRoot (no root required).

## Features (Phase 1 — v1.0.0)
- Full VT100 / xterm-256color terminal (`termux-terminal-view` + `termux-terminal-emulator`)
- OSMIUM OLED dark UI (`#090A0C`) with multi-session drawer & font zoom
- Extra Keys bar (`ESC`, `TAB`, `CTRL`, `ALT`, `-`, `/`, `|`, `~`, arrows, `PASTE`)
- 1-Tap Distro Manager (downloads official `arm64` rootfs + static Android PRoot, auto-configures DNS & `/sdcard` bind mount)
- Automated GitHub Actions APK build + SHA-256 checksum on Releases
