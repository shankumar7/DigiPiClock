#!/bin/sh
# Run on the Pi as the desktop user (no sudo).
set -eu
dir=$(cd "$(dirname "$0")/.." && pwd)
python3 "$dir/monitor.py" --selftest
python3 "$dir/google_agenda.py" --selftest
python3 "$dir/display.py" --selftest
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
echo "dashboard installed"
