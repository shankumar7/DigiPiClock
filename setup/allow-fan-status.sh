#!/bin/bash
# Let the Pi hear the fan's status broadcasts (UDP 5625) from the home network only.
set -euo pipefail
LAN=192.168.1.0/24
rules=/etc/nftables.nas
[ "$EUID" = 0 ] || { echo "ABORT: run with sudo" >&2; exit 1; }
[ -f "$rules" ] || { echo "ABORT: run stage 2 first" >&2; exit 1; }
if ! grep -q 'udp dport 5625' "$rules"; then
  backup="$rules.bak-$(date +%F-%H%M%S)"
  cp -a "$rules" "$backup"
  sed -i "/udp sport 67 udp dport 68 accept/a\\    ip saddr $LAN udp dport 5625 accept" "$rules"
  grep -q 'udp dport 5625' "$rules" && nft -c -f "$rules" || { cp -a "$backup" "$rules"; echo "ABORT: could not add the rule; restored" >&2; exit 1; }
fi
nft -f "$rules"
nft list chain inet nas input | grep 5625
echo "FAN STATUS ALLOWED"
