#!/bin/bash
# Share a network printer through the Pi, so devices on your network and your tailnet can print to it.
#   sudo bash setup/install-printing.sh [printer-ipp-uri]
# Without a URI the first printer found on the network is used. Nothing is printed.
set -euo pipefail
. "$(dirname "$0")/lan.sh"
QUEUE=DigiPi
die() { echo "ABORT: $*" >&2; exit 1; }
[ "$EUID" = 0 ] || die "run with sudo"
apt-get update
DEBIAN_FRONTEND=noninteractive apt-get install -y cups cups-client cups-filters cups-ipp-utils
systemctl enable --now cups

uri=${1:-$(ippfind -T 8 _ipp._tcp 2>/dev/null | grep -vi "/printers/" | head -1 || true)}
[ -n "$uri" ] || die "no printer found; switch it on, or give its address: ipp://<printer-ip>/ipp/print"
echo "printer: $uri"
lpadmin -p "$QUEUE" -v "$uri" -m everywhere -E -o printer-is-shared=true -o media=iso_a4_210x297mm -o outputorder-default=reverse
lpadmin -d "$QUEUE"

nets=$(lan_set)
[ -n "$nets" ] || die "could not detect your network; set LAN=a.b.c.0/24"
conf=/etc/cups/cupsd.conf
cp -a "$conf" "$conf.bak-digipi-$(date +%F-%H%M%S)"
cupsctl --share-printers --no-remote-admin --no-remote-any
# Allow the local network and Tailscale's address range to print; administration stays local.
python3 - "$conf" "$nets" <<'PY'
import re, sys
path, nets = sys.argv[1], sys.argv[2].split(',')
text = open(path).read()
text = re.sub(r'(?m)^(Listen localhost:631|Listen \*:631|Port 631|ServerAlias .*)\n', '', text)
allow = ''.join(f'  Allow from {n}\n' for n in nets + ['100.64.0.0/10'])
text = re.sub(r'(?s)<Location />\n.*?</Location>', f'<Location />\n  Order allow,deny\n  Allow localhost\n{allow}</Location>', text, count=1)
open(path, 'w').write('Port 631\nServerAlias *\n' + text)
PY
cupsd -t || die "invalid CUPS configuration; restore the .bak-digipi file"
systemctl restart cups

if [ -f /etc/nftables.nas ] && ! grep -q 'dport 631' /etc/nftables.nas; then
  cp -a /etc/nftables.nas "/etc/nftables.nas.bak-$(date +%F-%H%M%S)"
  sed -i "/udp sport 67 udp dport 68 accept/a\\    ip saddr { $nets } tcp dport 631 accept\\n    iifname \"tailscale0\" tcp dport 631 accept" /etc/nftables.nas
  nft -c -f /etc/nftables.nas || die "firewall rule did not validate; restore the backup"
  nft -f /etc/nftables.nas
fi
lpstat -p "$QUEUE" -v "$QUEUE"
echo "PRINTING READY: ipp://$(hostname -I | awk '{print $1}'):631/printers/$QUEUE"
