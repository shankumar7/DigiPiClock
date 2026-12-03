#!/bin/sh
# Run on the Pi as the desktop user (no sudo).
#   sh setup/install-dashboard.sh [--disable-keyboard]
set -eu
for need in python3 chromium curl lwrespawn; do
  command -v "$need" >/dev/null || { echo "Missing: $need. Needs Raspberry Pi OS with desktop; try: sudo apt install chromium curl" >&2; exit 1; }
done
command -v fc-list >/dev/null && { fc-list | grep -q "URW Gothic" && fc-list : family | grep -qx Inter; } ||
  echo "For the intended look: sudo apt install fonts-inter fonts-urw-base35"
dir=$(cd "$(dirname "$0")/.." && pwd)
python3 "$dir/monitor.py" --selftest
python3 "$dir/google_agenda.py" --selftest
python3 "$dir/display.py" --selftest
python3 "$dir/presence.py" --selftest
python3 "$dir/home.py" --selftest
python3 "$dir/tv.py" --selftest
python3 "$dir/desk_monitor.py" --selftest
python3 "$dir/printing.py" --selftest
python3 "$dir/updater.py" --selftest
python3 "$dir/remote.py" --selftest
mkdir -p ~/.config/systemd/user ~/.config/labwc
cat > ~/.config/systemd/user/digipi-monitor.service <<U
[Unit]
Description=DigiPiClock monitoring service
[Service]
ExecStart=/usr/bin/python3 $dir/monitor.py
Restart=always
RestartSec=3
[Install]
WantedBy=default.target
U
systemctl --user daemon-reload
systemctl --user enable digipi-monitor
systemctl --user restart digipi-monitor
auto=$HOME/.config/labwc/autostart
if ! grep -qs "$dir/kiosk.sh" "$auto"; then
  [ -f "$auto" ] && cp "$auto" "$auto.bak-nas"
  echo "/usr/bin/lwrespawn $dir/kiosk.sh &" >> "$auto"
fi
# Optional: the clock has no text fields, but this turns the keyboard off for the whole desktop.
# Undo with: rm ~/.config/autostart/squeekboard.desktop
if [ "${1:-}" = --disable-keyboard ]; then
mkdir -p ~/.config/autostart
printf '[Desktop Entry]\nType=Application\nName=Squeekboard\nHidden=true\n' > ~/.config/autostart/squeekboard.desktop
command -v gsettings >/dev/null && gsettings set org.gnome.desktop.a11y.applications screen-keyboard-enabled false || true
pkill -x squeekboard || true
fi
echo "dashboard installed"
