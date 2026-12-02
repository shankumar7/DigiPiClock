#!/bin/bash
# OPTIONAL and DESTRUCTIVE: erase one USB drive and make it a single ext4 partition.
#   ls -l /dev/disk/by-id/ | grep usb          find your drive
#   bash setup/format-drive.sh --check /dev/disk/by-id/usb-XXXX     run the safety checks only
#   sudo bash setup/format-drive.sh /dev/disk/by-id/usb-XXXX        erase it
set -euo pipefail
die() { echo "ABORT: $*" >&2; exit 1; }
CHECK=0
[ "${1:-}" = --check ] && { CHECK=1; shift; }
ID=${1:-}
[ $# = 1 ] || die "usage: format-drive.sh [--check] /dev/disk/by-id/usb-..."
[[ $ID == /dev/disk/by-id/* && $ID != *-part* ]] || die "give the whole drive as a /dev/disk/by-id/ path, not a partition or /dev/sdX"
[ $CHECK = 1 ] || [ "$EUID" = 0 ] || die "run with sudo"

verify() {
  [ -b "$ID" ] || die "$ID not found"
  disk=$(readlink -f "$ID")
  [ "$(lsblk -dno TYPE "$disk")" = disk ] || die "not a whole drive"
  [ "$(lsblk -dno TRAN "$disk")" = usb ] || die "only USB drives can be formatted"
  while read -r mount; do
    case $mount in /|/boot|/boot/*|"[SWAP]") die "this drive holds the running system" ;; /srv/nas/*) die "this drive is shared at $mount; remove it from the NAS first" ;; esac
  done < <(lsblk -lno MOUNTPOINT "$disk" | grep -v '^$' || true)
  while read -r uuid; do
    if [ -n "$uuid" ] && grep -qE "^[^#]*UUID=$uuid[[:space:]]" /etc/fstab; then die "a partition on this drive is listed in /etc/fstab"; fi
  done < <(lsblk -lno UUID "$disk")
}

verify
model=$(lsblk -dno MODEL "$disk" | sed 's/[[:space:]]*$//')
lsblk -o NAME,SIZE,FSTYPE,LABEL,MOUNTPOINT,MODEL "$disk"
[ $CHECK = 0 ] || { echo "CHECKS PASSED (nothing was changed)"; exit 0; }

echo "EVERYTHING on this drive will be permanently erased."
read -rp "Type the model name exactly ($model) to continue: " answer
[ -n "$model" ] && [ "$answer" = "$model" ] || die "not confirmed"
for part in $(lsblk -lno PATH "$disk"); do
  for m in $(findmnt -rno TARGET -S "$part" || true); do umount "$m"; done
done
verify   # again, immediately before writing
printf 'label: gpt\ntype=linux\n' | sfdisk --wipe always --wipe-partitions always "$disk"
udevadm settle
part=$(lsblk -lno PATH,TYPE "$disk" | awk '$2=="part"{print $1; exit}')
mkfs.ext4 -F -m 0 -L NAS "$part"
udevadm settle
echo "DONE. Put this UUID in /etc/digipi/nas.conf:  $(blkid -s UUID -o value "$part")"
