#!/bin/bash
# Stage 1: erase ONLY the Kingston and mount it permanently at /srv/nas/usb2.
set -euo pipefail
ID=/dev/disk/by-id/usb-Kingston_DataTraveler_3.0_E0D55E6A0DEAE55029B001C7-0:0
OLD_UUID=fa3a2fe7-fcbf-46b1-94ec-eee1cee7cc41
MNT=/srv/nas/usb2
OWNER=shankumar
die() { echo "ABORT: $*" >&2; exit 1; }
[ "$EUID" = 0 ] || die "run with sudo"

verify() {
  [ -b "$ID" ] && [ -b "$ID-part1" ] || die "Kingston not found"
  disk=$(readlink -f "$ID"); part=$(readlink -f "$ID-part1")
  [ "$(lsblk -dno SERIAL "$disk")" = E0D55E6A0DEAE55029B001C7 ] || die "serial mismatch"
  [[ $(lsblk -dno MODEL "$disk") == *DataTraveler* ]] || die "model mismatch"
  size=$(lsblk -bdno SIZE "$disk")
  (( size > 115000000000 && size < 130000000000 )) || die "unexpected size $size"
  [ "$(lsblk -dno PKNAME "$part")" = "$(basename "$disk")" ] || die "partition is not on the Kingston"
  [ "$(lsblk -no TYPE "$disk" | grep -c part)" = 1 ] || die "expected exactly one partition"
  [ "$(lsblk -dno PKNAME "$(findmnt -no SOURCE /)")" != "$(basename "$disk")" ] || die "target is the boot disk"
  others=$(lsblk -dno PATH,TRAN | awk -v d="$disk" '$2=="usb" && $1!=d {print $1}')
  [ -z "$others" ] || die "unplug every other USB drive first (found: $others)"
}

verify
lsblk -o PATH,SIZE,FSTYPE,LABEL,UUID,MODEL "$disk"
uuid=$(blkid -p -s UUID -o value "$part")
label=$(blkid -p -s LABEL -o value "$part" || true)

if [ "$uuid" = "$OLD_UUID" ]; then
  read -rp "Type ERASE to permanently erase $part (Kingston): " answer
  [ "$answer" = ERASE ] || die "not confirmed"
  for m in $(findmnt -rno TARGET -S "$part" || true); do umount "$m"; done
  verify   # again, immediately before writing
  mkfs.ext4 -F -q -m 0 -L USB2 "$part"
  sfdisk --part-label "$disk" 1 USB2
  udevadm settle
  uuid=$(blkid -p -s UUID -o value "$part")
elif [ "$label" = USB2 ]; then
  echo "Already formatted as USB2; not formatting again."
else
  die "filesystem UUID is neither the audited one nor a USB2 filesystem"
fi

for m in $(findmnt -rno TARGET -S "$part" || true); do umount "$m"; done
mkdir -p "$MNT"
if ! mountpoint -q "$MNT"; then
  [ -z "$(ls -A "$MNT")" ] || die "$MNT has files on the SD card"
  chattr +i "$MNT"   # nothing can be written here while the drive is absent
fi

cp -a /etc/fstab "/etc/fstab.bak-nas-$(date +%F-%H%M%S)"
if ! grep -qE "[[:space:]]$MNT[[:space:]]" /etc/fstab; then
  echo "UUID=$uuid $MNT ext4 defaults,noatime,nofail,errors=remount-ro,x-systemd.device-timeout=10s 0 0" >> /etc/fstab
fi
# Mount again on replug, and stop the desktop from grabbing the drive.
echo "ACTION==\"add\", SUBSYSTEM==\"block\", ENV{ID_FS_UUID}==\"$uuid\", TAG+=\"systemd\", ENV{SYSTEMD_WANTS}+=\"srv-nas-usb2.mount\", ENV{UDISKS_IGNORE}=\"1\"" > /etc/udev/rules.d/99-nas-usb2.rules
udevadm control --reload
systemctl daemon-reload
findmnt --verify

mountpoint -q "$MNT" || mount "$MNT"
chown "$OWNER:$OWNER" "$MNT"; chmod 750 "$MNT"
umount "$MNT"; mount "$MNT"
sudo -u "$OWNER" sh -c "echo ok > $MNT/.write-test && grep -q ok $MNT/.write-test && rm $MNT/.write-test"
findmnt "$MNT"; df -h "$MNT"; blkid "$part"
echo "STAGE 1 OK  uuid=$uuid"
