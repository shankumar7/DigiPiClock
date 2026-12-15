<div align="center">

<h1><img src="docs/logo.png" width="520" alt="DigiPiClock"></h1>

**A Raspberry Pi desk clock that runs your desk.**

A touchscreen clock that can also be a small home NAS and a control panel for your fan, TV and monitor.

[![checks](https://github.com/shankumar7/DigiPiClock/actions/workflows/checks.yml/badge.svg)](https://github.com/shankumar7/DigiPiClock/actions/workflows/checks.yml)
[![License: MIT](https://img.shields.io/badge/license-MIT-8fd6ff.svg)](LICENSE)
![Platform: Raspberry Pi OS](https://img.shields.io/badge/platform-Raspberry%20Pi%20OS-8fd6ff.svg)
![Screen: 800x480](https://img.shields.io/badge/screen-800%C3%97480-8fd6ff.svg)

[Website](https://shankumar7.github.io/DigiPiClock/) · [Quick start](#quick-start-the-clock) · [NAS](#nas-share-your-usb-drives-optional) · [Devices](#devices-on-your-network-optional) · [Troubleshooting](#troubleshooting)

<img src="docs/screenshots/clock.png" width="640" alt="The clock view: date and very large time over a landscape photo">

</div>

One HTML page and a few Python files: no framework, no build step, no server of its own in the cloud.
Everything beyond the clock is **optional**. Start with the clock and add what you have.

## Architecture diagram

[![Architecture diagram for shankumar7/DigiPiClock](https://gitdiagram.com/shankumar7/digipiclock/diagram.png)](https://gitdiagram.com/shankumar7/digipiclock)

## Contents

[Screenshots](#screenshots) · [Features](#features) · [Requirements](#requirements) · [How it works](#how-it-works) ·
[Quick start](#quick-start-the-clock) · [Touch controls](#using-the-touchscreen) · [NAS](#nas-share-your-usb-drives-optional) ·
[Printing](#remote-printing-optional) · [Android app](#android-app-optional) · [Google](#google-tasks-and-calendar-optional) · [Devices](#devices-on-your-network-optional) ·
[Files](#files) · [Security](#security) · [Maintenance](#maintenance) · [Troubleshooting](#troubleshooting) · [Contributing](#contributing)

## Screenshots

| Tasks and calendar | Focus timer |
|---|---|
| ![Calendar events beside a task list](docs/screenshots/tasks.png) | ![Pomodoro timer with a progress bar](docs/screenshots/timer.png) |
| **Fan** | **TV** |
| ![Fan speed as six rising columns](docs/screenshots/home.png) | ![TV remote with a direction pad and app buttons](docs/screenshots/tv.png) |
| **Desk monitor** | **Storage** |
| ![Monitor input buttons with brightness and volume bars](docs/screenshots/monitor.png) | ![Two drives with their free space and usage bars](docs/screenshots/storage.png) |
| **System** | |
| ![Temperature, network, memory, uptime and services](docs/screenshots/system.png) | |

Captured at 800x480. All tasks, events, drives, addresses and readings shown are sample data.
Wallpaper photo by [Andrew Ridley on Unsplash](https://unsplash.com/photos/Kt5hRENuotI), via picsum.photos.

### Android app

<table>
<tr><th>Home</th><th>Files</th><th>Selecting</th></tr>
<tr><td><img src="docs/screenshots/app-home.png" width="240" alt="App home with the time, drive usage bars and device controls"></td><td><img src="docs/screenshots/app-files.png" width="240" alt="A folder on a NAS drive in grid view, with sort, search, view and upload in the header"></td><td><img src="docs/screenshots/app-select.png" width="240" alt="Two photos selected, with move, copy, delete and more along the bottom"></td></tr>
<tr><th>Fan</th><th>TV</th><th>Monitor</th></tr>
<tr><td><img src="docs/screenshots/app-fan.png" width="240" alt="Fan speed as six rising columns"></td><td><img src="docs/screenshots/app-tv.png" width="240" alt="Round direction pad with volume and app buttons"></td><td><img src="docs/screenshots/app-monitor.png" width="240" alt="Input switch with brightness and volume sliders"></td></tr>
<tr><th>Viewer</th><th>Print</th><th></th></tr>
<tr><td><img src="docs/screenshots/app-viewer.png" width="240" alt="A PDF from a NAS drive open inside the app"></td><td><img src="docs/screenshots/app-print.png" width="240" alt="Printer status, ink levels, queue and a document preview"></td><td></td></tr>
</table>

Captured in an Android emulator with sample data. [Download the app](https://github.com/shankumar7/DigiPiClock/releases/latest) ·
[Set it up](#android-app-optional)

## Features

| Feature | What you get | You need |
|---|---|---|
| **Clock** | Large 12-hour time and date over a photo that changes every minute | Just the screen |
| **Timer** | Countdown, stopwatch, Pomodoro, flashing alert and beep | A speaker for sound |
| **Screen** | Brightness and a scheduled night mode | A backlight the Pi can control |
| **System** | Temperature, power, CPU, memory, network, services, shut down and restart | Nothing extra |
| **NAS** (optional) | Password-protected file shares from USB drives, with a Storage view | One or more USB drives |
| **Android app** (optional) | File manager, sharing, suggested file names, remote control and printing from your phone, anywhere | An Android 11+ phone and Tailscale |
| **Cast** (optional) | Play a video from the NAS or your phone on the Pi's screen, or mirror your phone's screen | VLC and ffmpeg on the Pi, and Tailscale on the phone |
| **LeetCode reminder** (optional) | A full-screen reminder on the clock and a notification on your phone every 2 hours from 9:00 to 22:00, until a new solution is pushed to your GitHub repo | A read-only GitHub token |
| **Remote access** (optional) | Reach your files away from home | A Tailscale account |
| **Ad blocking** (optional) | Fewer ads and trackers for every device on your Wi-Fi | Pi-hole, and a router that lets you set DNS |
| **Tasks** (optional) | Google Tasks you can tick off, and the next 7 days of Calendar | A Google Cloud OAuth client |
| **Fan** (optional) | Power, speed 1 to 6, sleep mode, on your own network | An Atomberg smart fan |
| **TV** (optional) | Remote, volume, apps | A Google TV or Android TV |
| **Monitor** (optional) | Switch input, brightness and volume of a desk monitor | A DDC/CI monitor wired to a Linux computer |
| **Phone presence** (optional) | Screen off when your phone leaves home | A phone on the same network |

**Study** and **Sleep** buttons combine the TV, fan and timer.

## Requirements

- **Raspberry Pi with Raspberry Pi OS with desktop**, using the labwc (Wayland) session
- **An 800x480 touchscreen.** The layout is built for exactly this size.
- Internet for installation, wallpapers and the optional online features. The clock works offline.

Tested on a Raspberry Pi 4, Raspberry Pi OS based on Debian 13 "trixie", and the official 7-inch
800x480 display. Other hardware, sizes and desktops are untested.

## How it works

```mermaid
flowchart LR
  screen["Touchscreen<br>index.html in Chromium"] <--> service["monitor.py<br>127.0.0.1 only"]
  service --> pi["Pi status<br>and backlight"]
  service -.-> google["Google Tasks<br>and Calendar"]
  service -.-> devices["Fan, TV,<br>phone, monitor"]
  drives["USB drives"] --> samba["Samba shares"] --> you["Your computers<br>and phone"]
```

Dotted lines are optional parts. The file shares run on their own: they keep working if the screen
stops, and the screen keeps working if they stop.

## Quick start: the clock

On the Pi, as your normal desktop user:

```bash
sudo apt update && sudo apt install -y git curl chromium fonts-inter fonts-urw-base35
```

```bash
git clone https://github.com/shankumar7/DigiPiClock.git ~/DigiPiClock
```

```bash
sh ~/DigiPiClock/setup/install-dashboard.sh --disable-keyboard
```

```bash
sudo reboot
```

The clock opens full screen once the desktop is logged in (turn on desktop auto-login in
`raspi-config` to use it as an appliance). Keep the folder where you cloned it; the services run
from there.

`--disable-keyboard` stops the on-screen keyboard for the **whole desktop**. Leave it out if you want
the keyboard. Undo later with `rm ~/.config/autostart/squeekboard.desktop`.

## Using the touchscreen

| Do this | Result |
|---|---|
| Tap the clock | Shows or hides the menu bar along the bottom |
| Swipe left or right, or tap a menu item | Changes view |
| Double-tap the clock | New wallpaper |
| System, then **Power** | Shut down or restart, with a confirmation |
| Screen | Brightness, night mode, screen off when your phone leaves |

Other views return to the clock after 60 seconds, unless a timer is in use. Day brightness goes down
to 1% and night brightness to 0% (very dim, never off).

## NAS: share your USB drives (optional)

This **never formats or repairs a drive**. It mounts the drives you list and shares them with a
password. One drive or several, formatted as ext4, FAT32, exFAT or NTFS.

> It changes system files: `/etc/fstab`, udev rules, **replaces `/etc/samba/smb.conf`** and adds a
> firewall. Existing files are backed up beside the originals. If this Pi already shares files, read
> the script first.

**1. Find your drives.** Plug them in and note the UUID of each partition you want to share:

```bash
lsblk -o NAME,SIZE,FSTYPE,LABEL,UUID,MODEL,TRAN
```

**2. List them.** One line per drive: a share name you choose, then the UUID.

```bash
sudo mkdir -p /etc/digipi && sudo cp ~/DigiPiClock/setup/nas.conf.example /etc/digipi/nas.conf
```

```bash
sudo nano /etc/digipi/nas.conf
```

**3. Preview** what would be written, without changing anything:

```bash
bash ~/DigiPiClock/setup/install-nas.sh --dry-run
```

**4. Install.** Add `--tailscale` for remote access.

```bash
sudo bash ~/DigiPiClock/setup/install-nas.sh
```

It asks you for a share password, then asks you to confirm that SSH still works with the firewall on.
If you do not confirm within two minutes, the firewall is removed again.

To add a drive later, add a line to `nas.conf` and run the script again. To remove one, delete its
line in `nas.conf` and in `/etc/fstab`, delete `/etc/udev/rules.d/99-nas-<name>.rules`, and run the
script again.

### Connect from your devices

Use your Pi user name and the share password.

| Device | How |
|---|---|
| macOS | Finder, **⌘K**, `smb://<hostname>.local/<SHARE>` |
| Windows | File Explorer address bar: `\\<hostname>\<SHARE>` (or use the Pi's IP address) |
| iPhone, iPad | Files, **Browse**, **⋯**, **Connect to Server**, `smb://<hostname>.local` |
| Android | A file manager with SMB support: host, port 445, share name |
| Linux | `smb://<hostname>.local/<SHARE>` in your file manager |

Away from home, run Tailscale on both ends (`--tailscale` installs it on the Pi) and use the Pi's
Tailscale name or IP address. In the Tailscale admin console, disable key expiry for the Pi.
**Never forward port 445 on your router.**

### Erasing a drive (optional, destructive)

Only if you want to turn a drive into a fresh ext4 drive. **Everything on it is lost.**

```bash
ls -l /dev/disk/by-id/ | grep usb
```

```bash
bash ~/DigiPiClock/setup/format-drive.sh --check /dev/disk/by-id/usb-YOUR_DRIVE
```

```bash
sudo bash ~/DigiPiClock/setup/format-drive.sh /dev/disk/by-id/usb-YOUR_DRIVE
```

It only accepts USB drives, refuses the system drive and drives already in `/etc/fstab`, and asks you
to type the drive's model name. It prints the new UUID for `nas.conf`.

## Remote printing (optional)

Share a network printer through the Pi so you can print to it from your network or, with Tailscale,
from anywhere. It needs a printer that supports driverless (IPP Everywhere) printing.

```bash
sudo bash ~/DigiPiClock/setup/install-printing.sh
```

Then add `ipp://<pi-address>:631/printers/DigiPi` on the device.
Pages print **last page first**, so a stack that comes out face up ends in reading order. Run it again if you reinstall the
NAS, because the NAS installer rewrites the firewall. **Never forward port 631 on your router.**
Anyone on your local network or tailnet can print.

## Ad blocking for your home network (optional)

[Pi-hole](https://pi-hole.net) on the same Pi blocks many ads and trackers for every device on your Wi-Fi. It does
not remove YouTube ads, or ads served from the same address as a site's own content. It does nothing on mobile data.

1. **Fix the Pi's address.** In your router, reserve it for the Pi (often under DHCP, "static lease" or "MAC-based
   assignment"). `cat /sys/class/net/eth0/address` on the Pi shows its hardware address (`wlan0` on Wi-Fi).
2. **Install Pi-hole** with its own installer. Choose the interface the Pi uses and the default block list:

```bash
wget -O ~/pihole-install.sh https://install.pi-hole.net
```

```bash
sudo bash ~/pihole-install.sh
```

3. **Open it to your own network only.** The NAS firewall blocks it until you do. This allows DNS and the admin
   page from your local network and Tailscale, and nothing from outside:

```bash
sudo bash ~/DigiPiClock/setup/allow-adblock.sh
```

4. **Set an admin password** if you did not note the one the installer showed:

```bash
sudo pihole setpassword
```

5. **Test before you change the router**, from another computer on your network. The first command should print an
   address and the second `0.0.0.0`:

```bash
dig @<pi-address> example.com +short
```

```bash
dig @<pi-address> doubleclick.net +short
```

6. **Point your devices at it.** In the router's DHCP settings, set the DNS servers by hand (choose below), save, and
   reconnect each device to Wi-Fi.

### If the Pi is off

| DNS 1 | DNS 2 and 3 | Pi off | Blocking while the Pi is on |
|---|---|---|---|
| `<pi-address>` | `94.140.14.14` and `94.140.15.15` ([AdGuard DNS](https://adguard-dns.io/en/public-dns.html)) | Sites still open, and common ads stay blocked | Devices may use a backup at any time, skipping your own lists and reports |
| `<pi-address>` | `<pi-address>` | Nothing opens until the Pi is back | Everything goes through the Pi |

The first row is the safer fallback; the lookups that use the backup are seen by AdGuard. Do not use an ordinary
public DNS as a backup: it does not block anything. Some routers refuse an empty second server (`0.0.0.0`).

To undo, set the router's DNS back to automatic (or "DNS relay").

The admin page is `https://<pi-address>/admin`. The browser warns about the certificate because the Pi made its own.
Devices set to their own DNS (Android "Private DNS", a browser's "Secure DNS") skip Pi-hole.

## Android app (optional)

A small native app for your phone, from anywhere:

- **Home:** time, drive space, Pi health and one-tap shortcuts.
- **Files:** browse the NAS drives and open files inside the app, without saving them to the phone first: photos
  (pinch to zoom, swipe to the next), PDFs, text, video and sound. Word, PowerPoint and OpenDocument files show
  their text only. Files over 100 MB other than video and sound, and other types, need **Save**. Thumbnails need
  `python3-pil` on the Pi.
- **File manager:** a header stays at the top with sort (name, date, size or type, either way round), search,
  list or grid view, upload and new folder. Pull down to refresh.
- **Selecting:** tap opens; hold an item to select, and keep your finger down and drag to select a run of them.
  Then move, copy (also between drives), delete, rename one, share, save to the phone, see details or get name
  suggestions.
- **Favourites and recent:** star a folder or file; it and what you opened last are listed on the first Files page.
  The lists are kept on the phone.
- **Zip:** compress a selection into a `.zip`, or **Extract here** into a new folder. The Pi does the work. It
  refuses unsafe, password-protected or too-large archives and never overwrites. Other formats are not supported.
- **Find duplicates:** lists files with identical contents in the folder or drive you start from, largest waste
  first. You choose which copies go to the Recycle bin, and one of each always stays. It only compares within
  what you chose, so a backup on your other drive is not counted. Similar but not identical photos are not found.
- **Cast to the Pi's screen:** **Play on Pi** in a video or sound file's menu plays it full screen on the Pi.
  **Send a video from this phone** (Remote > Cast, or share a video to **Play on DigiPi**) copies it into a hidden
  `.digipi-cast` folder on the emptier drive and plays it, so it keeps going with the phone locked or the app
  closed; the next phone video replaces it. Pause, skip 10 s, volume and stop are in the Cast tab. **Mirror my
  screen** shows whatever is on the phone, whichever app you switch to, until you stop it (Android asks every
  time and shows its own indicator). Needs `sudo apt install vlc ffmpeg` on the Pi. A tap on the Pi's screen
  ends either one. Mirroring has no sound, shows nothing while the phone's screen is off and is black in apps
  that block screen capture. YouTube's own cast button does not work: this is not a Chromecast.
- **LeetCode reminder:** see **LeetCode reminder** below. The phone asks the Pi whether today's solution is in and
  keeps a notification up until it is; Home shows the state. Switch it off in Settings.
- **Find my phone:** switch on **Let the clock ring this phone** in Settings, then tap **Find phone** in the clock's
  Home view. The phone rings and vibrates at full alarm volume, even on silent, until you tap **Stop** (or for a
  minute). It works while the phone is on Wi-Fi with Tailscale connected; if you set up
  [phone presence](#phone-presence), only while it is at home. It keeps a quiet notification while it waits
  and uses a little battery. If your phone closes background apps, set DigiPi's battery use to **Unrestricted**.
  A "total silence" Do Not Disturb setting still mutes it.
- **Share from the Pi:** send files to WhatsApp, mail or any app. They are fetched to the app's private cache
  first, only the app you choose can read them, and copies older than a day are removed when DigiPi next starts.
- **Suggested names (optional):** after an upload, or from a file's menu, the Pi suggests a better name; you
  edit it, accept it or skip. Nothing is renamed by itself. Photos and videos are named from the date inside
  the file (or in its old name), read on the Pi. For documents (PDF, text, Office) the start of the text, and
  for **Name by what is in it** a smaller copy of the picture, goes to a free model on
  [OpenRouter](https://openrouter.ai), which may log or learn from it. Save your own key once on the Pi
  with `python3 ~/DigiPiClock/namer.py key`. To pick other models, put `{"models": ["..."]}` in
  `~/.config/digipi/namer.json`. Documents need `poppler-utils` for PDFs; scanned pages have no text to read.
- **Progress in notifications:** transfers show their percentage and speed, and say when they have finished.
  Uploads and downloads can be cancelled there.
- **Recycle bin:** deleting moves a file to `.digipi-trash` on the same drive, where it still uses space
  until you restore it or empty the bin. Moving works within one drive; between drives, copy and then delete.
- **Share to the Pi:** choose **Upload to DigiPi** in the share menu of your gallery or any app, open a folder
  and upload. A name already on the drive is skipped, never replaced.
- **Settings:** the start screen, folder layout, sorting, previews and cache; the clock screen's brightness
  and night times.
- **Speed and reliability:** a folder you have visited appears at once and refreshes behind; large photos
  open as screen-sized copies (**Save** keeps the original) and the next one is fetched ahead. Uploads and
  downloads show speed and time left, can be cancelled, carry on where they stopped after a dropped
  connection, and keep going with the screen off. A stopped upload resumes when you send the same file again.
- **Video that survives dropouts:** the player reads through a small buffer in the app, which reconnects and carries
  on from the same place if the connection drops, and holds off Wi-Fi power saving while playing. It streams your
  original file: nothing is converted or kept. A connection slower than the video will still pause.
- **Remote:** fan, TV direction pad, monitor input, brightness and volume.
- **Print:** document preview, printer status, ink and queue, copies, colour, two-sided, paper size and
  type, quality, page ranges, pages per sheet, orientation and scaling. Only options your printer reports are shown.
  **Find another printer** asks the Pi to search the network (AirPrint / IPP Everywhere printers only, on your local
  network), lists what it finds and adds the one you pick under a name you give it. Added printers appear in a list
  at the top of Print; they are not shared onward. The Pi's user must be in the `lpadmin` group.
- **Themes:** 30 themes in Settings (flat, clay, glass, skeuomorphic, soft and outline styles, light and dark);
  Bottle green is the default. **Match the clock to this theme** sends the colours to the Pi, which wears them
  until you turn the option off. The clock photo and time always stay light over the picture.
- **Updates:** checks this repository's GitHub releases once a day, then downloads and installs on request. A dropped
  download resumes, and the file's checksum and signing key are checked before installing.
- **Update the Pi:** in Settings, install the latest `main` of this repository on the Pi. It runs the new
  version's self-tests first and changes nothing if one fails.

It reaches the Pi **only over Tailscale**; install Tailscale on both.
Android 11 or later.

**1. On the Pi**, if you installed the NAS firewall, let the app in through Tailscale:

```bash
sudo bash ~/DigiPiClock/setup/allow-app.sh
```

**2. Install** `DigiPi.apk` from the [latest release](https://github.com/shankumar7/DigiPiClock/releases/latest).
Android asks you to allow installing from your browser the first time.

**3. Or build it yourself** on a computer with JDK 17 and the Android SDK (`platforms;android-35`,
build-tools 35). No Gradle or libraries are needed; the result is `android/build/DigiPi.apk`:

```bash
sh android/build.sh
```

Your own build is signed with your own key, so it cannot update over a release build (or the other way
round). If you fork, change the release address in `Updater.java`.

**4. Pair.** On the Pi, then type the address and code into the app:

```bash
python3 ~/DigiPiClock/remote.py pair
```

The code works once, for 3 minutes. `python3 remote.py forget` signs every phone out. Uploads, renames,
moves and copies never overwrite a file, and the Pi can be restarted but not shut down.
Printing needs the printing setup above. After updating the code on the Pi by hand, restart the service with
`systemctl --user restart digipi-monitor`.

**Updating the Pi from the app** needs this version on the Pi once, installed by hand. After that,
**Settings → Update the Pi** updates the program files and restarts the service. It does not run the
`setup/` scripts, so a change that needs them is still done on the Pi. A `git clone` is only
fast-forwarded; for a plain copy, the replaced files are kept in `~/.cache/digipi/previous`. If you fork,
change `REPO` in `updater.py`.

## LeetCode reminder (optional)

Every 2 hours from 9:00 to 22:00 the clock shows a full-screen LeetCode card for 30 seconds (a tap dismisses it),
the Tasks view lists a LeetCode row, and the phone keeps a notification up, until a commit **today** adds a new
file inside a problem folder of your solutions repo (what LeetHub pushes; README and stats changes do not count).
The Pi reads only the commit list, every 10 minutes at most.

1. On GitHub: Settings > Developer settings > Fine-grained tokens > new, only your solutions repo,
   permission **Contents: read-only**.
2. On the Pi: `python3 ~/DigiPiClock/leetcode.py setup` asks for `owner/name` and the token (not shown), checks
   them and saves them in `~/.config/digipi/` (readable only by you).

If the Pi cannot reach GitHub it does not nag; the phone still reminds you.

## Google Tasks and Calendar (optional)

You use **your own** Google Cloud project; no keys are included in this repository.

1. In [Google Cloud Console](https://console.cloud.google.com/), create a project and enable the
   **Google Tasks API** and **Google Calendar API**.
2. Configure the consent screen as **External**. Google asks for a home page and privacy policy link
   before you can publish it; use pages of your own.
3. Publish the app (**In production**). In "Testing" mode the sign-in expires after 7 days.
4. Create an OAuth client of type **Desktop app** and download its JSON file.
5. On a computer with a browser and a copy of this repository, sign in:

```bash
python3 google_agenda.py auth ~/Downloads/client_secret_XXXX.json
```

6. Copy the saved sign-in to the Pi:

```bash
ssh <user>@<hostname>.local 'mkdir -p -m 700 ~/.config/digipi'
```

```bash
scp -p ~/.config/digipi/google.json <user>@<hostname>.local:.config/digipi/
```

Google warns that the app is unverified, which is expected for your own app. Only your primary
calendar is shown. Tasks have a due date but no time, because Google's API does not provide one.

## Devices on your network (optional)

Fan, TV and phone settings live in one file on the Pi, `~/.config/digipi/devices.json`.
[devices.example.json](devices.example.json) shows the format. **Include only what you have.**
Reserve fixed addresses for these devices in your router where you can.

```bash
mkdir -p -m 700 ~/.config/digipi && nano ~/.config/digipi/devices.json
```

After editing, restart the dashboard service: `systemctl --user restart digipi-monitor`.

### Atomberg fan

No developer key or cloud account is needed. This finds your fan and prints its entry for
`devices.json`:

```bash
python3 ~/DigiPiClock/home.py discover
```

If you installed the NAS firewall, allow the fan's status messages first:

```bash
sudo bash ~/DigiPiClock/setup/allow-fan-status.sh
```

Commands use UDP, so the fan does not confirm receipt. Tested with one R1-series fan; others may
differ.

### Google TV or Android TV

```bash
sudo bash ~/DigiPiClock/setup/install-tv-support.sh
```

Add `"tv": {"host": "<the TV's IP address>"}` to `devices.json`. With the TV on, pair once and type
the code the TV shows:

```bash
python3 ~/DigiPiClock/tv.py pair
```

**Study** turns the TV off, sets the fan to 2 and starts a focus timer. **Sleep** turns the TV off
and puts the fan at 1 in sleep mode. A scene reports an error for a device you have not set up.

### Desk monitor

The clock controls the monitor **through the Linux computer plugged into it** (over HDMI or
DisplayPort), using DDC/CI. That computer must be switched on.

On that computer:

```bash
sudo apt install ddcutil && sudo usermod -aG i2c "$USER"
```

```bash
ddcutil capabilities
```

Note the values listed under **Input Source** (`0x11` is usually HDMI-1; USB-C values vary, so check
what `ddcutil getvcp 60` reports while the monitor shows that input).

On the clock Pi, create its key and copy the line it prints:

```bash
python3 ~/DigiPiClock/desk_monitor.py setup
```

Back on the monitor's computer, with the `setup/monitor-ctl.sh` and `setup/monitor-host.sh` files:

```bash
sh monitor-host.sh "ssh-ed25519 AAAA... digipi-clock" 192.168.0.0/24
```

This key can only read the monitor, switch its input and set its brightness and volume. Then connect once from
the clock Pi to check and save the computer's host key
(`ssh -i ~/.config/digipi/monitor_key <user>@<address> status`), and add the `monitor` entry from
[devices.example.json](devices.example.json). `night_brightness` is optional and dims the monitor
during the clock's night mode.
Tested with a Lenovo L27h-4A wired to a Raspberry Pi running Ubuntu.

### Phone presence

The screen's backlight turns off when your phone leaves; the Pi and all services keep running.

1. In your phone's Wi-Fi details, use a stable address for your home network (iPhone: **Private
   Wi-Fi Address** set to **Fixed** or off). Note the phone's IP address.
2. On the Pi, with the phone connected:

```bash
python3 ~/DigiPiClock/presence.py setup <phone-IP-address>
```

3. On the clock, open **Screen** and switch on **Off when phone leaves**.

If your home has several Wi-Fi names on the **same** network, run `setup` once while connected to
each; `presence.py forget` starts over. The screen goes dark after the phone has been missing for 5
minutes and returns shortly after it reconnects. A touch lights it for 30 seconds. This cannot work
if the phone is on a guest or isolated network.

## Files

| File | Purpose |
|---|---|
| `index.html` | The whole interface |
| `monitor.py` | Serves the page, status and actions on `127.0.0.1:8080` |
| `display.py` | Brightness, night mode, screen off |
| `google_agenda.py` | Google sign-in, Tasks and Calendar |
| `home.py`, `tv.py`, `presence.py` | Fan, TV and phone |
| `desk_monitor.py` | Desk monitor input and brightness |
| `kiosk.sh` | Opens Chromium full screen |
| `remote.py`, `printing.py`, `android/` | The phone app and the service it talks to |
| `theme.py` | Keeps the phone's theme for the clock to wear |
| `namer.py` | Suggests file names for the app |
| `leetcode.py` | Checks GitHub for today's LeetCode solution |
| `cast.py` | Plays videos and the phone's mirrored screen on the Pi |
| `nastools.py` | Zip files and the search for duplicates |
| `updater.py` | Updates the Pi from this repository when the app asks |
| `setup/` | Install scripts and `nas.conf.example` |

Your own settings stay on your Pi and **do not belong in a Git repository**:

| File | Contains |
|---|---|
| `/etc/digipi/nas.conf` | Share names and drive UUIDs |
| `~/.config/digipi/devices.json` | Fan, TV, phone |
| `~/.config/digipi/google.json` | Google sign-in |
| `~/.config/digipi/tv-cert.pem`, `tv-key.pem` | TV pairing; the key lets its holder control the TV |
| `~/.config/digipi/display.json` | Brightness settings |
| `~/.config/digipi/openrouter.key` | Your OpenRouter key, readable only by you |
| `~/.config/digipi/github.key`, `leetcode.json` | Your read-only GitHub token and the repo name |

## Security

- The dashboard listens only on `127.0.0.1` and accepts actions only from its own page.
- The app service listens only on the Pi's Tailscale address, needs the token a phone got by pairing,
  and can read, add, rename, move and delete files, only inside the NAS drives. Anyone holding a paired, unlocked phone has
  that access. The app keeps small thumbnails of pictures you have browsed in its private cache; **Forget
  this Pi** removes them. The Pi keeps its resized copies in `~/.cache/digipi/thumbs`.
- Shares need a password. The NAS firewall allows SSH and SMB from your local network and Tailscale.
- Printers added from the phone must be on your local network, come from the Pi's own search, and are not shared
  onward. Theme colours sent by the phone are checked before the clock uses them.
- Pi-hole, if installed, keeps a history of the sites each device looks up (you can turn this off in its settings).
  Anyone with its admin password can read it. Never open ports 53, 80 or 443 on your router to the Pi.
- The fan protocol is not authenticated: anyone on your Wi-Fi can control the fan.
- The Google Tasks permission technically allows editing tasks; the app only changes whether one is
  completed. Calendar access is read-only. Revoke at <https://myaccount.google.com/permissions>.
- The app contacts GitHub to look for updates. Android installs one only if it is signed with the same key.
- **Update the Pi** runs whatever is on this repository's `main` branch on your Pi. A paired phone can only
  start it, not choose the source, but anyone who can push to that repository controls an updated Pi: protect
  the GitHub account with two-factor sign-in.
- Suggested names are the only time anything from a drive leaves your devices, and only after you allow it in
  the app. A model's answer is treated as text: it is cleaned into a plain file name and shown to you first.
- The kiosk browser runs without D-Bus, so it cannot pop up "Unlock keyring".
- Wallpapers are loaded from `picsum.photos`.

## Maintenance

| Task | Command on the Pi |
|---|---|
| Update | `cd ~/DigiPiClock && git pull && sh setup/install-dashboard.sh && pkill -f digipi-kiosk` |
| Restart the dashboard service | `systemctl --user restart digipi-monitor` |
| Dashboard logs | `journalctl --user -u digipi-monitor` |
| Share logs | `journalctl -u smbd` |
| Power and heat | `vcgencmd get_throttled; vcgencmd measure_temp` |

Self-tests: run any of the Python files with `--selftest`.

### Uninstall

Clock: run `systemctl --user disable --now digipi-monitor`, remove the `kiosk.sh` line from
`~/.config/labwc/autostart`, and delete `~/.config/systemd/user/digipi-monitor.service`.

NAS: remove the `/srv/nas/` lines from `/etc/fstab`, the `/etc/udev/rules.d/99-nas-*.rules` files and
the `include "/etc/nftables.nas"` line in `/etc/nftables.conf`; restore `smb.conf` from its backup.

## Troubleshooting

| Problem | What to try |
|---|---|
| Clock does not open at boot | Check desktop auto-login and `~/.config/labwc/autostart` |
| "Monitoring unavailable" | Restart the dashboard service and check its logs |
| A file will not open or copy, other files are fine | Run `journalctl -k \| grep "medium error"`. If it names the drive, copy your files elsewhere and replace it; do not run a repair first |
| A drive shows "Unplugged" or "Not mounted" | Reconnect it; check `lsblk` and `journalctl -k` before any repair |
| Finder says you lack permission on a folder | Eject all shares from this Pi and reconnect; make sure no `vfs objects` line was added to `smb.conf` |
| Touchscreen stops responding | Shut down, remove power, check the display cable |
| Screen too dark to use | Delete `~/.config/digipi/display.json` and restart the dashboard service |
| Fan state unknown | Run `setup/allow-fan-status.sh` if you use the firewall |
| TV "Needs pairing" or "Not responding" | Run `tv.py pair`; check the TV's address |
| No alert sound | Connect a speaker and select it as the audio output |
| Under-voltage warning | Use the official power supply; power drives through a powered USB hub |

## Good to know

- A NAS is **not a backup**. Keep another copy of important files.
- Shut down before unplugging a drive, or make sure nothing is writing to it.
- FAT32 cannot hold files over 4 GB and is easier to corrupt on power loss.
- Timers are cleared if the page or the Pi restarts.
- The Storage view is designed for up to four drives.
- The NAS installer and format script are new: their output was compared with a working setup, but
  they have not been run on a fresh Pi. Use `--dry-run` and `--check` first.

## Contributing

Issues and pull requests are welcome: see [CONTRIBUTING.md](CONTRIBUTING.md). To report a security
problem, see [SECURITY.md](SECURITY.md).

## License

[MIT](LICENSE). The wallpaper in the screenshots is a third-party photo under the
[Unsplash License](https://unsplash.com/license) and is not covered by it.
