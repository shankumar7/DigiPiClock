#!/bin/bash
# After installing Pi-hole: let your home network and your tailnet use it (DNS 53, admin page 80 and 443).
# Nothing from outside your network is let in. Safe to run again.
set -euo pipefail
. "$(dirname "$0")/lan.sh"
rules=/etc/nftables.nas
[ "$EUID" = 0 ] || { echo "ABORT: run with sudo" >&2; exit 1; }
[ -f "$rules" ] || { echo "No NAS firewall installed, so nothing blocks Pi-hole."; exit 0; }
nets=$(lan_set)
[ -n "$nets" ] || { echo "ABORT: could not detect your local network; set LAN=a.b.c.0/24" >&2; exit 1; }
if ! grep -q 'comment "adblock"' "$rules"; then
  backup="$rules.bak-$(date +%F-%H%M%S)"
  cp -a "$rules" "$backup"
  sed -i "/udp sport 67 udp dport 68 accept/a\\    ip saddr { $nets } udp dport 53 accept comment \"adblock\"\\n    ip saddr { $nets } tcp dport { 53, 80, 443 } accept comment \"adblock\"\\n    ip6 saddr fe80::/10 udp dport 53 accept comment \"adblock\"\\n    ip6 saddr fe80::/10 tcp dport 53 accept comment \"adblock\"\\n    iifname \"tailscale0\" udp dport 53 accept comment \"adblock\"\\n    iifname \"tailscale0\" tcp dport { 53, 80, 443 } accept comment \"adblock\"" "$rules"
  grep -q 'comment "adblock"' "$rules" && nft -c -f "$rules" || { cp -a "$backup" "$rules"; echo "ABORT: could not add the rules; restored" >&2; exit 1; }
fi
nft -f "$rules"
nft list chain inet nas input | grep adblock
echo "AD BLOCKING ALLOWED (home network and Tailscale only)"
