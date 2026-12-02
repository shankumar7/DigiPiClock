# DigiPiClock NAS: audit and plan (2026-12-01)

Status: audit done, read-only. Nothing on the Pi has been installed, edited or formatted
(only the SSH key was added, and desktop auto-mounted both drives).

## Repository
Single `index.html` (clock, Picsum wallpaper, media buttons calling
`http://sunny-ubuntu.local:5000`), `server.py` (runs on that other machine), README.
Gaps: Google Fonts/icons need internet; two full-screen blurs cost GPU; no autostart.

## Pi
| Item | Found |
|---|---|
| Model / OS | Pi 4B rev 1.5, Debian 13 trixie, kernel 6.18 arm64 |
| Desktop | labwc (Wayland), lightdm autologin session for `shankumar` |
| Screen | DSI 800x480 (matches clock design) |
| Hostname | `sunny` |
| Network | eth0 192.168.1.11, wlan0 192.168.1.13, timezone Asia/Kolkata, NTP synced |
| RAM / temp / power | 3.7 GiB, 45.7 C idle, `throttled=0x0` |
| Installed | avahi, nftables, python3, chromium |
| Missing | samba, tailscale |
| Open ports | 22, 111 (rpcbind) |
| sudo | needs a password |

## Drives (both on USB 3, 5000M)
| | USB1 (keep) | USB2 (erase) |
|---|---|---|
| Reports as | SanDisk 3.2Gen1 | Kingston DataTraveler 3.0 |
| Serial | 0401e0da...2357 | E0D55E6A0DEAE55029B001C7 |
| Node today | /dev/sda1 | /dev/sdb1 |
| Table / FS | MBR, FAT32, no label | GPT, ext4, label `storage` |
| UUID | 1712-281D | fa3a2fe7-fcbf-46b1-94ec-eee1cee7cc41 |
| Used / total bytes | 71134117888 / 122986119168 | ~13 MB / 121567535104 |

USB1 was described as "Xiaomi PD / SHARMI PD"; sizes match, name does not.
USB1 was not cleanly unmounted (kernel warning). No repair will be run.
USB2 holds `Downloads/` with a few Unsplash JPGs (~11 MB).

## Plan
1. **Format USB2**: script resolves the Kingston by-id path, checks model, serial, size, not the
   boot disk, no other USB disk present; no backup (your choice); `mkfs.ext4 -L USB2` on
   partition 1 only (GPT kept).
2. **Mounts**: fstab by UUID, `nofail`, fsck pass 0 for USB1, FAT options `uid/gid/umask,utf8,flush`.
   `chattr +i` on empty mountpoints so nothing lands on the SD card. Original fstab backed up.
3. **Samba**: user `shankumar`, no guest, SMB2+, shares USB1/USB2, each refusing connection
   when its drive is not mounted (`root preexec = mountpoint -q`). no macOS `fruit` modules (see Finder fix below).
4. **Discovery/remote**: hostname stays `sunny` (`smb://sunny.local/USB1`, `.../USB2`), Avahi SMB advert, Tailscale (external apt repo;
   you log in). No port forwarding.
5. **Firewall**: nftables; allow 22/445 from 192.168.1.0/24 and tailscale0, mDNS, Tailscale UDP;
   drop other inbound. Applied with timed auto-rollback.
6. **Dashboard**: stdlib Python service on 127.0.0.1 serving `index.html` and `/api/status`
   (checks mount state before reporting sizes); clock/NAS/system views; local fonts.
7. **Kiosk**: labwc autostart with `lwrespawn chromium --kiosk`; blanking off via OS setting.
8. **Tests**: reboot, Finder upload/download/delete, unplug each drive, dashboard kill,
   sustained transfer with temperature and throttle log, Tailscale from hotspot.

Dependencies: samba, tailscale (everything else present).

## Risks
- FAT32 on USB1: no files over 4 GB; weaker against power loss; fixing needs a reformat (not planned).
- Formatting USB2 is irreversible.
- Firewall mistake could cut SSH (mitigated by rollback).
- Two bus-powered drives: re-check `vcgencmd get_throttled` under load; add a powered hub if it flags.

## Changes after the plan
- Touch: swipe left/right changes view.
- Media buttons removed from the clock on request; `server.py` (their companion) is now unused by this page.
- The Pi rebooted around 21:48 on 2026-12-01; cause unknown (no persistent journal yet; Stage 2 adds one).

## Current state
Done: dashboard service, views, swipe, kiosk (started by hand; autostart not yet tested by reboot).
Crash restart of kiosk and monitor tested.
To run, in order (each asks for your sudo password):
1. Eject/unplug USB1, close file windows, then
   `ssh -t shankumar@192.168.1.11 'sudo bash DigiPiClock/setup/stage1-format-usb2.sh'`
2. Replug USB1, then
   `ssh -t shankumar@192.168.1.11 'sudo bash DigiPiClock/setup/stage2-nas.sh'`
- Interface redesigned: sharp wallpaper (no blur), large time; clock view shows only time and date.
- Stage 1 done 2026-12-01: USB2 UUID 69130567-7df0-4463-91aa-8f04e099ecc2 at /srv/nas/usb2 (27.5 MB/s write, 106 MB/s read).
- Google Tasks (view, tick off, undo) and read-only Calendar added.

## NAS tests, 2026-12-01 (from the Mac over SMB, new test files only)
| Test | Result |
|---|---|
| Create folder, upload, rename, download (SHA-256) on USB1 and USB2 | passed |
| Copy USB1 to USB2 and USB2 to USB1 (SHA-256) | passed |
| Delete test folders | passed, none left |
| 1 GB write to USB2 | 200 s (about 5 MB/s over the network) |
| CPU during it (8 samples) | 53.5 to 56.4 C, `throttled=0x0` |
| USB1 | one medium read error logged at 22:18, sector 264 (before the partition at 2048). Back up. |

Not yet tested: unplugging each drive, reboot with everything configured, Tailscale from another network.
Finder reported no permission on re-entering USB1 folders. Fixed by removing vfs_fruit from both shares
(`setup/fix-finder-permissions.sh`); confirmed working by the owner. Empty `lost+found` removed from USB2.
- Timer, stopwatch, Pomodoro, brightness and night mode added.
- Power menu added (shut down and restart via logind; single-drive eject not included).
- Home tab added for the Atomberg fan (local UDP). Power on and speed 2 verified from the Pi.
- Fan status firewall rule applied 2026-12-02; owner confirmed the fan controls work from the touchscreen.
- Google TV remote (python3-androidtvremote2) and Study/Sleep scenes added.
- TV paired 2026-12-02; the dashboard connects and reads power state and volume. Commands not yet confirmed by the owner.
- Interface redesigned 2026-12-02: bottom dock, hidden on the clock until tapped; spacing checked with the Pi's fonts (7 inch, 800x480).
- Kiosk runs without D-Bus (no keyring prompt) and the on-screen keyboard is disabled for the desktop user.
- Screen-off when the phone leaves the network added (ARP presence, backlight brightness 0, no root).
- Phone-leaves screen off confirmed 2026-12-02: off about 5 minutes after the phone disconnected; back on reconnect (owner).
