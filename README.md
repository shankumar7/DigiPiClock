# DigiPiClock

A digital clock and NAS status screen for a Raspberry Pi 4 with the official 800x480 touchscreen.

## What it does
- **Clock:** large 12-hour time and date over a rotating photo wallpaper.
- **Storage:** free and used space and mount state of two USB drives (Samba shares `USB1`, `USB2`).
- **System:** CPU temperature, power state, CPU, memory, network, uptime and NAS services.
- Swipe or tap to change view; detail views return to the clock after 60 seconds.

## Files
| File | Purpose |
|---|---|
| `index.html` | The whole interface (no build step) |
| `monitor.py` | Serves the page and live status on `127.0.0.1:8080` (Python standard library) |
| `kiosk.sh` | Opens Chromium fullscreen; restarted by `lwrespawn` |
| `setup/` | NAS and dashboard install scripts |
| `server.py` | Old media-command server for a second machine; the page no longer calls it |

## Install
The scripts in `setup/` are written for one specific Pi: drive serials, UUIDs, user name and LAN
range are fixed at the top of each file. **Edit them before running. Stage 1 erases a drive.**

```bash
sudo bash setup/stage1-format-usb2.sh   # format and mount the second drive
sudo bash setup/stage2-nas.sh           # mounts, Samba, Tailscale, firewall
sh setup/install-dashboard.sh           # monitor service and kiosk autostart (no sudo)
```

Self-check: `python3 monitor.py --selftest`. Wallpapers need internet; the clock does not.

## License
MIT License
