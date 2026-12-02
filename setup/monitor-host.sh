#!/bin/sh
# Run on the computer wired to the monitor, as your normal user.
#   sh monitor-host.sh "ssh-ed25519 AAAA... digipi-clock" [allowed-from, e.g. 192.168.0.0/24]
# Installs the helper and lets that key run it and nothing else. Needs ddcutil and the i2c group:
#   sudo apt install ddcutil && sudo usermod -aG i2c $USER
set -eu
key=${1:?give the public key printed by: python3 desk_monitor.py setup}
from=${2:-}
case $key in "ssh-ed25519 "*) ;; *) echo "not an ed25519 public key" >&2; exit 1 ;; esac
command -v ddcutil >/dev/null || { echo "install ddcutil first" >&2; exit 1; }
mkdir -p "$HOME/.local/bin" "$HOME/.ssh"
chmod 700 "$HOME/.ssh"
install -m 755 "$(dirname "$0")/monitor-ctl.sh" "$HOME/.local/bin/digipi-monitor-ctl"
options="restrict,command=\"$HOME/.local/bin/digipi-monitor-ctl\""
[ -z "$from" ] || options="from=\"$from\",$options"
file="$HOME/.ssh/authorized_keys"
touch "$file"
chmod 600 "$file"
blob=$(echo "$key" | awk '{print $2}')
if grep -qF "$blob" "$file"; then
  echo "this key is already listed; not changed"
else
  [ -z "$(tail -c1 "$file")" ] || echo >> "$file"
  echo "$options $key" >> "$file"
fi
echo "MONITOR HOST READY. To undo, delete the digipi-clock line from $file"
