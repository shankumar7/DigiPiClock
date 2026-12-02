#!/bin/sh
# Run on the Pi as the desktop user (no sudo).
set -eu
dir=$(cd "$(dirname "$0")/.." && pwd)
python3 "$dir/monitor.py" --selftest
python3 "$dir/google_agenda.py" --selftest
python3 "$dir/display.py" --selftest
python3 "$dir/presence.py" --selftest
python3 "$dir/home.py" --selftest
python3 "$dir/tv.py" --selftest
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
# A touch kiosk with no text fields: keep the on-screen keyboard from starting.
# Undo with: rm ~/.config/autostart/squeekboard.desktop
mkdir -p ~/.config/autostart
printf '[Desktop Entry]\nType=Application\nName=Squeekboard\nHidden=true\n' > ~/.config/autostart/squeekboard.desktop
command -v gsettings >/dev/null && gsettings set org.gnome.desktop.a11y.applications screen-keyboard-enabled false || true
pkill -x squeekboard || true
echo "dashboard installed"
