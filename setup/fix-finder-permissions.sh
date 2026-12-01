#!/bin/bash
# Remove the Apple VFS modules from the shares so both behave the same for macOS.
set -euo pipefail
conf=/etc/samba/smb.conf
[ "$EUID" = 0 ] || { echo "ABORT: run with sudo" >&2; exit 1; }
backup="$conf.bak-nas-$(date +%F-%H%M%S)"
cp -a "$conf" "$backup"
sed -i -E '/^[[:space:]]*(vfs objects = catia fruit streams_xattr|fruit:(metadata|nfs_aces) *=.*)$/d' "$conf"
testparm -s >/dev/null || { cp -a "$backup" "$conf"; echo "ABORT: invalid config, restored" >&2; exit 1; }
systemctl restart smbd
systemctl is-active smbd
testparm -s 2>/dev/null | sed -n '/^\[USB1\]/,$p'
echo "FIX DONE (backup: $backup)"
