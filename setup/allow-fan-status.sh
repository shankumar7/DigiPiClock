#!/bin/bash
# Only needed with the NAS firewall: let the Pi hear an Atomberg fan's status (UDP 5625) from your network.
set -euo pipefail
. "$(dirname "$0")/lan.sh"
rules=/etc/nftables.nas
[ "$EUID" = 0 ] || { echo "ABORT: run with sudo" >&2; exit 1; }
[ -f "$rules" ] || { echo "No NAS firewall installed, so nothing blocks the fan."; exit 0; }
nets=$(lan_set)
[ -n "$nets" ] || { echo "ABORT: could not detect your network; set LAN=a.b.c.0/24" >&2; exit 1; }
if ! grep -q 'udp dport 5625' "$rules"; then
  backup="$rules.bak-$(date +%F-%H%M%S)"
  cp -a "$rules" "$backup"
  sed -i "/udp sport 67 udp dport 68 accept/a\\    ip saddr { $nets } udp dport 5625 accept" "$rules"
  grep -q 'udp dport 5625' "$rules" && nft -c -f "$rules" || { cp -a "$backup" "$rules"; echo "ABORT: could not add the rule; restored" >&2; exit 1; }
fi
nft -f "$rules"
nft list chain inet nas input | grep 5625
echo "FAN STATUS ALLOWED"
