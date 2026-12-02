#!/bin/bash
# Let paired phones reach the app service, over Tailscale only (TCP 8787).
set -euo pipefail
rules=/etc/nftables.nas
[ "$EUID" = 0 ] || { echo "ABORT: run with sudo" >&2; exit 1; }
[ -f "$rules" ] || { echo "No NAS firewall installed, so nothing blocks the app."; exit 0; }
if ! grep -q 'tcp dport 8787' "$rules"; then
  backup="$rules.bak-$(date +%F-%H%M%S)"
  cp -a "$rules" "$backup"
  sed -i '/udp sport 67 udp dport 68 accept/a\    iifname "tailscale0" tcp dport 8787 accept' "$rules"
  grep -q 'tcp dport 8787' "$rules" && nft -c -f "$rules" || { cp -a "$backup" "$rules"; echo "ABORT: could not add the rule; restored" >&2; exit 1; }
fi
nft -f "$rules"
nft list chain inet nas input | grep 8787
echo "APP ACCESS ALLOWED (Tailscale only)"
