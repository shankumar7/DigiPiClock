# DigiPiClock

A touchscreen desk clock for the Raspberry Pi that is also a small two-drive home NAS.
Built for a Raspberry Pi 4 and the official 800x480 touchscreen.

## Screenshots

| Clock | Tasks |
|---|---|
| ![Clock view: date and very large 12-hour time over a photo](docs/screenshots/clock.png) | ![Tasks view: the next 7 days of events beside a task list](docs/screenshots/tasks.png) |
| **Home: fan** | **Home: TV** |
| ![Fan controls with six rising speed columns](docs/screenshots/home.png) | ![TV remote with a round direction pad and app buttons](docs/screenshots/tv.png) |
| **Timer** | **Storage** |
| ![Timer view in Pomodoro mode with a progress bar](docs/screenshots/timer.png) | ![Storage view: two drives shown as vessels filled to their usage](docs/screenshots/storage.png) |
| **System** | |
| ![System view: CPU temperature, network, memory, uptime and services](docs/screenshots/system.png) | |

Captured at 800x480 on the Raspberry Pi. Tasks, events, drives, addresses and readings are sample data.
Wallpaper photo by [Andrew Ridley on Unsplash](https://unsplash.com/photos/Kt5hRENuotI), via picsum.photos.

## Features

| View | What it does |
|---|---|
| **Clock** | Large 12-hour time and date over a photo wallpaper that changes every minute |
| **Tasks** | Open Google Tasks (tick off, with undo) and the next 7 days of your primary Google Calendar |
| **Home** | Atomberg fan and Google TV remote over your own network, with Study and Sleep buttons |
| **Timer** | Countdown, stopwatch and Pomodoro, with a flashing alert and a beep if a speaker is connected |
| **Storage** | Free and used space, filesystem and mount state of both USB drives |
| **System** | CPU temperature and usage, power and throttling state, memory, network, uptime, services |
| **Screen** | Day brightness and a scheduled night mode |
| **Power** (in System) | Shut down or restart, with a confirmation step |

On the NAS side: two independent password-protected SMB shares (`USB1`, `USB2`), discovery on the
local network, remote access through Tailscale and a firewall. The file shares run separately from
the screen, so either one keeps working if the other stops.

## Using the touchscreen

- **Open the dock:** tap the clock. It hides again after a few seconds; other views keep it visible.
- **Change view:** tap a dock item, or swipe left or right. The clock returns after 60 seconds,
  unless the timer is in use. A running countdown also shows at the top of the clock.
- **New wallpaper:** double-tap the clock.
- **Tasks:** tap the circle to mark a task done; tap it again within a few seconds to undo.
  Up to 5 events and 5 tasks are shown, then "and N more".
- **Timer:** adjust minutes, then Start. A running countdown shows in the tab name.
  Pomodoro is 25 minutes focus and 5 break, with a 15-minute break after four rounds.
- **Brightness:** day goes down to 1% and night to 0% (very dim, never off). Below 10% the picture is
  darkened as well as the backlight. If it is too dark to use, delete `~/.config/digipi/display.json`
  and restart the dashboard service.
- **Night mode:** open **Screen**, switch it on and set the times. A touch during the night
  shows day brightness for 30 seconds.
- **Power:** System, then Power. Finish file copies first, and wait for the green light to stop
  blinking before unplugging.

## How it works

```
USB drives -> /srv/nas/usb1, /srv/nas/usb2 -> Samba -> your computer or phone

index.html (Chromium kiosk) <-> monitor.py on 127.0.0.1:8080 <-> Pi status, backlight, Google
```

| File | Purpose |
|---|---|
| `index.html` | The whole interface: one file, no build step |
| `monitor.py` | Serves the page, status and actions (Python standard library only) |
| `google_agenda.py` | Google sign-in, Tasks and Calendar |
| `display.py` | Backlight brightness and night schedule |
| `presence.py` | Notices when your phone leaves the network |
| `home.py` | Local control of an Atomberg fan |
| `tv.py` | Google TV remote and pairing |
| `kiosk.sh` | Opens Chromium full screen; `lwrespawn` restarts it if it exits |
| `setup/` | Install and repair scripts |
| `docs/AUDIT_AND_PLAN.md` | Hardware audit, plan, changes and test results from the original build |
| `server.py` | Old media-command server for a second machine; the page no longer calls it |

## Requirements

- Raspberry Pi 4 with Raspberry Pi OS Desktop (tested on Debian 13 "trixie", labwc)
- Official 800x480 touchscreen
- Two USB drives (the second one gets **erased** by stage 1)
- Internet for setup, wallpapers, Google and Tailscale. The clock itself works offline.

## Install

> **Read this first.** The `setup/` scripts were written for one specific Pi. Edit the values at the
> top of each (drive ID, UUIDs, user name, network range) to match yours. **Stage 1 permanently
> erases a drive.** Back up anything you care about.

Clone on the Pi:

```bash
git clone https://github.com/shankumar7/DigiPiClock.git
cd DigiPiClock
```

Find your own drive values with `lsblk -o NAME,SIZE,FSTYPE,UUID,MODEL,SERIAL` and
`ls -l /dev/disk/by-id/`. The scripts also check the drive model names, so adjust those lines too.

**1. Format the second drive** as ext4 and mount it at `/srv/nas/usb2`. Unplug every other USB
drive. It asks you to type `ERASE`.

```bash
sudo bash setup/stage1-format-usb2.sh
```

**2. Set up the NAS.** Plug the first drive back in; it is mounted unchanged at `/srv/nas/usb1`.
The script asks for a share password, asks you to confirm SSH still works after the firewall is
applied, and prints a Tailscale sign-in link.

```bash
sudo bash setup/stage2-nas.sh
```

**3. Install the dashboard** (no sudo), then reboot:

```bash
sh setup/install-dashboard.sh
```

## Connecting to the drives

Replace `raspberrypi` with your Pi's host name, and use your Pi user name and share password.

| Device | How |
|---|---|
| Mac | Finder, **⌘K**, then `smb://raspberrypi.local/USB1` (or `/USB2`) |
| iPhone | Files, **Browse**, **⋯**, **Connect to Server**, `smb://raspberrypi.local` |
| Android | A file manager with SMB support: host, port 445, then choose the share |
| Away from home | Turn on Tailscale on both ends and use the Pi's Tailscale IP or MagicDNS name |

In the Tailscale admin console, disable key expiry for the Pi so remote access does not lapse.

## Google Tasks and Calendar (optional)

1. In [Google Cloud Console](https://console.cloud.google.com/) create a project and enable the
   **Google Tasks API** and **Google Calendar API**.
2. Configure the consent screen as **External**. Google asks for a home page and privacy policy link
   before you can publish; use pages of your own.
3. Publish the app (**In production**). In "Testing" mode the sign-in expires after 7 days.
4. Create an OAuth client of type **Desktop app** and download its JSON file.
5. On a computer with a browser, sign in, then copy the saved sign-in to the Pi:

```bash
python3 google_agenda.py auth ~/Downloads/client_secret_XXXX.json
```

```bash
ssh pi@raspberrypi.local 'mkdir -p -m 700 ~/.config/digipi'
```

```bash
scp -p ~/.config/digipi/google.json pi@raspberrypi.local:.config/digipi/
```

Google will warn that the app is unverified; this is expected for your own app. Data refreshes every
5 minutes.

## Atomberg fan (optional)

Control stays on your network; no Atomberg developer key is needed. Create
`~/.config/digipi/devices.json` on the Pi with your fan's address and ID. The ID is the first part
of what the fan broadcasts on UDP port 5625.

```json
{"fan": {"ip": "192.168.1.50", "id": "aabbccddeeff"}}
```

To show the fan's current state, allow its broadcasts through the firewall (edit the network range
in the script first):

```bash
sudo bash setup/allow-fan-status.sh
```

Commands use UDP, so the fan does not confirm receipt. Giving the fan a fixed address in your router
helps.

## Google TV (optional)

```bash
sudo bash setup/install-tv-support.sh
```

Add your TV's address to `~/.config/digipi/devices.json` on the Pi, next to the fan:
`"tv": {"host": "192.168.1.60"}`. Reserve that address in your router; some TVs stop answering to
their `.local` name. With the TV on, pair once and type the code it shows:

```bash
python3 tv.py pair
```

The pairing key is stored in `~/.config/digipi/` and lets its holder control the TV, so keep it
private. **Study** turns the TV off, sets the fan to 2 and starts a focus timer. **Sleep** turns the
TV off and puts the fan at 1 in sleep mode.

## Phone presence (optional)

Turn the screen's backlight off when your phone leaves home; the Pi, shares and services keep running.

1. On the phone, open the Wi-Fi details for your network. On iPhone set **Private Wi-Fi Address** to
   **Fixed** (or off). Note the IP address.
2. On the Pi:

```bash
python3 presence.py setup 192.168.1.23
```

3. On the clock, open **Screen** and switch on **Off when phone leaves**.

If your home has more than one Wi-Fi name on the same network (for example the provider's router
plus your own in access-point mode), connect the phone to each and run `setup` again each time.
Every saved identity counts as home. `python3 presence.py forget` starts over. This cannot work if one
of the routers puts the phone on a separate network.

The screen goes dark after the phone has been missing for 5 minutes and returns within about a minute
of it coming back. A touch lights it for 30 seconds. Turning off the phone's Wi-Fi counts as leaving.

## Privacy and security

- The dashboard listens only on `127.0.0.1`. Actions are accepted only from its own page.
- Shares require a password, and the firewall allows SSH and SMB only from your local network and
  Tailscale. **Never forward port 445 on your router.**
- The Google sign-in lives in `~/.config/digipi/google.json`, readable only by you. The app reads
  tasks and calendar events and changes only whether a task is completed, although Google's Tasks
  permission would technically allow more. Revoke it at
  <https://myaccount.google.com/permissions>. Never commit these JSON files.
- Wallpapers come from `picsum.photos`.

## Data safety

- Stage 2 never formats or repairs the first drive.
- A share refuses connections while its drive is missing, so files cannot silently land on the SD card.
- A NAS with two USB drives is **not a backup**. Keep another copy of important files.
- Shut down before unplugging a drive, or make sure nothing is writing to it.
- FAT32 drives cannot hold files over 4 GB and are easier to corrupt on power loss.

## Maintenance

| Task | Command (on the Pi) |
|---|---|
| Update the dashboard | `git pull && sh setup/install-dashboard.sh && pkill -f digipi-kiosk` |
| Restart the dashboard service | `systemctl --user restart digipi-monitor` |
| Dashboard logs | `journalctl --user -u digipi-monitor` |
| Share logs | `journalctl -u smbd` |
| Check power and heat | `vcgencmd get_throttled; vcgencmd measure_temp` |
| Self-tests | `python3 monitor.py --selftest`, `python3 display.py --selftest`, `python3 google_agenda.py --selftest` |

## Troubleshooting

| Problem | What to try |
|---|---|
| Finder says you lack permission to open a folder | `sudo bash setup/fix-finder-permissions.sh`, then reconnect |
| Touchscreen stops responding | Shut down, remove power, check the display cable, power on |
| "Monitoring unavailable" | Restart the dashboard service and check its logs |
| Tasks view asks you to sign in | Repeat the sign-in and copy steps above |
| Drive shows "Unplugged" or "Not mounted" | Reconnect it; check `lsblk` and `journalctl -k` before any repair |
| On-screen keyboard or "Unlock keyring" pops up | Run `sh setup/install-dashboard.sh`, then restart. To get the keyboard back, delete `~/.config/autostart/squeekboard.desktop` |
| No alert sound | Connect a speaker and select it as the audio output |
| Under-voltage warning | Use the official power supply, or a powered USB hub for the drives |

## Known limits

- Timers are cleared if the page or the Pi restarts.
- Google provides only a due date for tasks, not a reminder time. New tasks cannot be created here.
- Shutting down is in the power menu; ejecting a single drive is not.
- Not yet tested on the original build: unplugging each drive, a reboot after full setup, and remote
  access from another network.

## License

[MIT](LICENSE). The wallpaper in the screenshots is a third-party photo under the
[Unsplash License](https://unsplash.com/license) and is not covered by it.
