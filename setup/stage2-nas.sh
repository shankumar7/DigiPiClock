#!/bin/bash
# Stage 2: mount USB1 (never formatted), Samba, firewall, Tailscale. Safe to rerun.
set -euo pipefail
UUID1=1712-281D
MNT=/srv/nas/usb1
OWNER=shankumar
LAN=192.168.1.0/24
STAMP=$(date +%F-%H%M%S)
die() { echo "ABORT: $*" >&2; exit 1; }
[ "$EUID" = 0 ] || die "run with sudo"
mountpoint -q /srv/nas/usb2 || die "run stage 1 first, then keep the Kingston plugged in"
dev=/dev/disk/by-uuid/$UUID1
[ -b "$dev" ] || die "USB1 (UUID $UUID1) is not plugged in"
disk=/dev/$(lsblk -no PKNAME "$(readlink -f $dev)")
[[ $(lsblk -dno MODEL "$disk") == *SanDisk* ]] || die "UUID $UUID1 is not on the audited drive"

# Keep logs across reboots so unexplained restarts and power events can be traced.
mkdir -p /etc/systemd/journald.conf.d
printf '[Journal]\nStorage=persistent\nSystemMaxUse=100M\n' > /etc/systemd/journald.conf.d/50-nas-persistent.conf
systemctl restart systemd-journald

echo "== USB1 mount"
mkdir -p $MNT
if ! mountpoint -q $MNT; then
  [ -z "$(ls -A $MNT)" ] || die "$MNT has files on the SD card"
  chattr +i $MNT
fi
cp -a /etc/fstab "/etc/fstab.bak-nas-$STAMP"
grep -qE "[[:space:]]$MNT[[:space:]]" /etc/fstab ||
  echo "UUID=$UUID1 $MNT vfat noatime,nofail,uid=$(id -u $OWNER),gid=$(id -g $OWNER),umask=0027,utf8,flush,errors=remount-ro,x-systemd.device-timeout=10s 0 0" >> /etc/fstab
echo "ACTION==\"add\", SUBSYSTEM==\"block\", ENV{ID_FS_UUID}==\"$UUID1\", TAG+=\"systemd\", ENV{SYSTEMD_WANTS}+=\"srv-nas-usb1.mount\", ENV{UDISKS_IGNORE}=\"1\"" > /etc/udev/rules.d/99-nas-usb1.rules
udevadm control --reload
systemctl daemon-reload
findmnt --verify
if ! mountpoint -q $MNT; then
  for m in $(findmnt -rno TARGET -S "$(readlink -f $dev)" || true); do umount "$m"; done
  mount $MNT
fi
findmnt $MNT

echo "== packages"
apt-get update
DEBIAN_FRONTEND=noninteractive apt-get install -y samba fonts-inter curl

echo "== samba"
[ -f /etc/samba/smb.conf ] && cp -a /etc/samba/smb.conf "/etc/samba/smb.conf.bak-nas-$STAMP"
share() { cat <<S

[$1]
   path = $2
   valid users = $OWNER
   force user = $OWNER
   read only = no
   root preexec = /usr/bin/mountpoint -q $2
   root preexec close = yes
S
}
{
cat <<G
[global]
   workgroup = WORKGROUP
   server string = DigiPi NAS
   server role = standalone server
   map to guest = never
   server min protocol = SMB2_10
   disable netbios = yes
   smb ports = 445
   load printers = no
   disable spoolss = yes
G
# No vfs_fruit: FAT32 cannot support it, and loading it on one share only makes macOS
# apply Apple extensions to both, which Finder then reports as "no permission".
share USB1 /srv/nas/usb1
share USB2 /srv/nas/usb2
} > /etc/samba/smb.conf
testparm -s
pdbedit -L | grep -q "^$OWNER:" || { echo ">> Choose a NEW password for the file shares:"; smbpasswd -a $OWNER; }
mkdir -p /etc/systemd/system/smbd.service.d
printf '[Service]\nRestart=on-failure\nRestartSec=5\n' > /etc/systemd/system/smbd.service.d/restart.conf
systemctl daemon-reload
systemctl disable --now nmbd 2>/dev/null || true
systemctl enable smbd avahi-daemon
systemctl restart smbd

echo "== tailscale"
if ! command -v tailscale >/dev/null; then
  base=https://pkgs.tailscale.com/stable/debian/trixie
  curl -fsSL $base.noarmor.gpg -o /usr/share/keyrings/tailscale-archive-keyring.gpg
  curl -fsSL $base.tailscale-keyring.list -o /etc/apt/sources.list.d/tailscale.list
  apt-get update
  apt-get install -y tailscale
fi
systemctl enable --now tailscaled

echo "== firewall"
cp -a /etc/nftables.conf "/etc/nftables.conf.bak-nas-$STAMP"
cat > /etc/nftables.nas <<N
#!/usr/sbin/nft -f
table inet nas
delete table inet nas
table inet nas {
  chain input {
    type filter hook input priority 0; policy drop;
    iif lo accept
    ct state established,related accept
    meta l4proto { icmp, ipv6-icmp } accept
    ip saddr $LAN tcp dport { 22, 445 } accept
    ip6 saddr fe80::/10 tcp dport { 22, 445 } accept
    iifname "tailscale0" tcp dport { 22, 445 } accept
    udp dport { 5353, 41641 } accept
    udp sport 67 udp dport 68 accept
    udp dport 546 accept
  }
}
N
nft -c -f /etc/nftables.nas
systemd-run --quiet --collect --on-active=150 --unit="nas-fw-rollback-$$" /usr/sbin/nft delete table inet nas
nft -f /etc/nftables.nas
echo ">> Firewall is on. In a NEW Mac terminal run:  ssh shankumar@192.168.1.11 echo works"
if read -t 120 -rp ">> Did it print 'works'? Type yes: " ok && [ "$ok" = yes ]; then
  systemctl stop "nas-fw-rollback-$$.timer"
  printf '#!/usr/sbin/nft -f\ninclude "/etc/nftables.nas"\n' > /etc/nftables.conf
  systemctl enable nftables
else
  nft delete table inet nas 2>/dev/null || true
  echo "Firewall NOT kept."
fi

echo "== tailscale login (open the link it prints)"
tailscale status >/dev/null 2>&1 || tailscale up --timeout=300s || echo "Tailscale not logged in; later: sudo tailscale up"
systemctl is-active smbd avahi-daemon tailscaled || true
echo "STAGE 2 DONE"
