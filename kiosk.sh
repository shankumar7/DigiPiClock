#!/bin/sh
# Started (and restarted after a crash) by lwrespawn from the labwc autostart.
# shortcut: a hung tab that keeps Chromium running is not detected; add a watchdog if that happens.
for i in $(seq 30); do curl -sf -o /dev/null http://127.0.0.1:8080/ && break; sleep 1; done
# No D-Bus for the kiosk: it needs none, and without it Chromium cannot raise "Unlock keyring".
exec env DBUS_SESSION_BUS_ADDRESS=disabled: chromium --ozone-platform=wayland --kiosk --noerrdialogs --disable-infobars --incognito --password-store=basic \
  --autoplay-policy=no-user-gesture-required \
  --user-data-dir="$HOME/.config/digipi-kiosk" http://127.0.0.1:8080/
