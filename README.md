# DigiPiClock

A digital clock and NAS status screen for a Raspberry Pi 4 with the official 800x480 touchscreen.

## What it does
- **Clock:** large 12-hour time and date over a rotating photo wallpaper.
- **Tasks:** open Google Tasks, which you can tick off (with undo), and the next 7 days of your
  primary Google Calendar (read-only).
- **Timer:** countdown, stopwatch and Pomodoro (25/5, long break after 4), with a flashing alert and
  a beep if a speaker is connected.
- **Screen (sun button):** day brightness and a night schedule; a touch brightens it for 30 seconds.
- **Power (in System):** shut down or restart from the screen, with a confirmation step.
- **Storage:** free and used space and mount state of two USB drives (Samba shares `USB1`, `USB2`).
- **System:** CPU temperature, power state, CPU, memory, network, uptime and NAS services.
- Swipe or tap to change view; detail views return to the clock after 60 seconds.

## Files
| File | Purpose |
|---|---|
| `index.html` | The whole interface (no build step) |
| `monitor.py` | Serves the page and live status on `127.0.0.1:8080` (Python standard library) |
| `google_agenda.py` | Google sign-in, Tasks (view and tick off) and read-only Calendar |
| `display.py` | Backlight brightness and night schedule |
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

## Google Tasks and Calendar
1. In [Google Cloud Console](https://console.cloud.google.com/) create a project and enable the
   **Google Tasks API** and **Google Calendar API**.
2. Set up the OAuth consent screen as **External** and publish it (**In production**). In "Testing"
   mode Google expires the sign-in after 7 days.
3. Create an OAuth client of type **Desktop app** and download its JSON file.
4. On your computer, then copy the saved sign-in to the Pi:

```bash
python3 google_agenda.py auth ~/Downloads/client_secret_XXXX.json
ssh pi@raspberrypi.local 'mkdir -p -m 700 ~/.config/digipi'
scp -p ~/.config/digipi/google.json pi@raspberrypi.local:.config/digipi/
```

Keep both JSON files private. Revoke access any time at <https://myaccount.google.com/permissions>.
Ticking off needs the Tasks scope with write access; after upgrading from the read-only version,
run the sign-in and copy steps again. Reminder times are not shown: Google's Tasks API only provides a due date.

## License
MIT License
