#!/bin/bash
# Share the drives listed in /etc/digipi/nas.conf over SMB. Never formats or repairs anything.
#   sudo bash setup/install-nas.sh [--tailscale]
#   bash setup/install-nas.sh --dry-run     (no sudo: print what would be written, change nothing)
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
. "$here/lan.sh"
CONF=${NAS_CONF:-/etc/digipi/nas.conf}
DRY=0; TAILSCALE=0
for a in "$@"; do
  case $a in
    --dry-run) DRY=1 ;;
    --tailscale) TAILSCALE=1 ;;
    *) echo "unknown option: $a" >&2; exit 2 ;;
  esac
done
die() { echo "ABORT: $*" >&2; exit 1; }
[ $DRY = 1 ] || [ "$EUID" = 0 ] || die "run with sudo (or use --dry-run)"
OWNER=${SUDO_USER:-$(id -un)}
[ "$OWNER" != root ] || die "run with sudo from your normal user account, not as root"
[ -r "$CONF" ] || die "no $CONF. Copy setup/nas.conf.example there and list your drives."

names=(); uuids=(); seen=" "
while read -r name uuid extra || [ -n "${name:-}" ]; do
  case ${name:-} in ''|\#*) continue ;; esac
  [[ $name =~ ^[A-Za-z0-9_-]{1,32}$ ]] || die "bad share name: $name"
  [[ ${uuid:-} =~ ^[A-Fa-f0-9-]{4,36}$ && -z ${extra:-} ]] || die "line for $name must be: NAME UUID"
  low=${name,,}
  [[ $seen != *" $low "* && $seen != *" $uuid "* ]] || die "$name or its UUID is listed twice"
  seen+="$low $uuid "; names+=("$name"); uuids+=("$uuid")
done < "$CONF"
[ ${#names[@]} -gt 0 ] || die "$CONF lists no drives"

options() {  # filesystem -> "type options" for fstab; empty for anything unsupported
  local common="noatime,nofail" wait="x-systemd.device-timeout=10s"
  local own="uid=$(id -u "$OWNER"),gid=$(id -g "$OWNER"),umask=0027"
  case $1 in
    ext4)  echo "ext4 defaults,$common,errors=remount-ro,$wait" ;;
    vfat)  echo "vfat $common,$own,utf8,flush,errors=remount-ro,$wait" ;;
    exfat) echo "exfat $common,$own,errors=remount-ro,$wait" ;;
    ntfs)  echo "ntfs3 $common,$own,$wait" ;;
  esac
}

# Check every drive before changing anything.
types=()
for i in "${!names[@]}"; do
  dev=/dev/disk/by-uuid/${uuids[$i]}
  mnt=/srv/nas/${names[$i],,}
  old=$(awk -v m="$mnt" '$1 !~ /^#/ && $2 == m {print $1}' /etc/fstab)
  [ -z "$old" ] || [ "$old" = "UUID=${uuids[$i]}" ] || die "/etc/fstab already uses $mnt for another drive"
  [ -b "$dev" ] || die "${names[$i]}: drive ${uuids[$i]} is not plugged in"
  for system in / /boot /boot/firmware; do
    [ "$(readlink -f "$dev")" != "$(findmnt -no SOURCE "$system" 2>/dev/null || echo -)" ] || die "${names[$i]} is a system partition"
  done
  fs=$(lsblk -dno FSTYPE "$(readlink -f "$dev")")
  [ -n "$(options "$fs")" ] || die "${names[$i]}: unsupported filesystem '${fs:-unknown}'"
  types+=("$fs")
done

fstab_line() { local o; o=$(options "${types[$1]}"); echo "UUID=${uuids[$1]} /srv/nas/${names[$1],,} ${o% *} ${o#* } 0 0"; }
udev_rule() {
  local unit; unit=$(systemd-escape -p --suffix=mount "/srv/nas/${names[$1],,}")
  # Mount again on replug, and stop the desktop from grabbing the drive.
  echo "ACTION==\"add\", SUBSYSTEM==\"block\", ENV{ID_FS_UUID}==\"${uuids[$1]}\", TAG+=\"systemd\", ENV{SYSTEMD_WANTS}+=\"${unit//\\/\\\\}\", ENV{UDISKS_IGNORE}=\"1\""
}
smb_conf() {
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
  # No vfs_fruit: FAT32 cannot support it, and loading it on only some shares makes macOS report "no permission".
  local n
  for n in "${names[@]}"; do
    cat <<S

[$n]
   path = /srv/nas/${n,,}
   valid users = $OWNER
   force user = $OWNER
   read only = no
   root preexec = /usr/bin/mountpoint -q /srv/nas/${n,,}
   root preexec close = yes
S
  done
}
nets=$(lan_set)
[ -n "$nets" ] || die "could not detect your local network; set LAN=a.b.c.0/24"
firewall() {
  local fan=""
  grep -qs 'udp dport 5625' /etc/nftables.nas && fan="    ip saddr { $nets } udp dport 5625 accept"
  local app=""
  grep -qs 'tcp dport 8787' /etc/nftables.nas && app='    iifname "tailscale0" tcp dport 8787 accept'
  local keep  # rules added later by install-printing.sh and allow-adblock.sh
  keep=$(grep -sE 'dport 631 |comment "adblock"' /etc/nftables.nas || true)
  cat <<N
#!/usr/sbin/nft -f
table inet nas
delete table inet nas
table inet nas {
  chain input {
    type filter hook input priority 0; policy drop;
    iif lo accept
    ct state established,related accept
    meta l4proto { icmp, ipv6-icmp } accept
    ip saddr { $nets } tcp dport { 22, 445 } accept
    ip6 saddr fe80::/10 tcp dport { 22, 445 } accept
    iifname "tailscale0" tcp dport { 22, 445 } accept
    udp dport { 5353, 41641 } accept
    udp sport 67 udp dport 68 accept
$fan
$app
$keep
    udp dport 546 accept
  }
}
N
}

if [ $DRY = 1 ]; then
  echo "### owner: $OWNER   network: $nets"
  echo "### /etc/fstab"; for i in "${!names[@]}"; do fstab_line "$i"; done
  for i in "${!names[@]}"; do echo "### /etc/udev/rules.d/99-nas-${names[$i],,}.rules"; udev_rule "$i"; done
  echo "### /etc/samba/smb.conf"; smb_conf
  echo "### /etc/nftables.nas"; firewall
  echo "### dry run: nothing was changed"
  exit 0
fi

stamp=$(date +%F-%H%M%S)
echo "== packages"
apt-get update
DEBIAN_FRONTEND=noninteractive apt-get install -y samba avahi-daemon nftables curl exfatprogs

echo "== drives"
cp -a /etc/fstab "/etc/fstab.bak-nas-$stamp"
for i in "${!names[@]}"; do
  mnt=/srv/nas/${names[$i],,}
  mkdir -p "$mnt"
  if ! mountpoint -q "$mnt"; then
    [ -z "$(ls -A "$mnt")" ] || die "$mnt has files on the SD card"
    chattr +i "$mnt"   # nothing can be written here while the drive is absent
  fi
  grep -qE "^[^#]*[[:space:]]$mnt[[:space:]]" /etc/fstab || fstab_line "$i" >> /etc/fstab
  udev_rule "$i" > "/etc/udev/rules.d/99-nas-${names[$i],,}.rules"
done
udevadm control --reload
systemctl daemon-reload
findmnt --verify
for i in "${!names[@]}"; do
  mnt=/srv/nas/${names[$i],,}
  if ! mountpoint -q "$mnt"; then
    for m in $(findmnt -rno TARGET -S "$(readlink -f /dev/disk/by-uuid/${uuids[$i]})" || true); do umount "$m"; done
    mount "$mnt"
  fi
  [ "${types[$i]}" != ext4 ] || chown "$OWNER:" "$mnt"   # the top folder only
  findmnt "$mnt"
done

echo "== samba"
[ -f /etc/samba/smb.conf ] && cp -a /etc/samba/smb.conf "/etc/samba/smb.conf.bak-nas-$stamp"
smb_conf > /etc/samba/smb.conf
testparm -s >/dev/null
pdbedit -L | grep -q "^$OWNER:" || { echo ">> Choose a password for the file shares:"; smbpasswd -a "$OWNER"; }
mkdir -p /etc/systemd/system/smbd.service.d /etc/systemd/journald.conf.d
printf '[Service]\nRestart=on-failure\nRestartSec=5\n' > /etc/systemd/system/smbd.service.d/restart.conf
printf '[Journal]\nStorage=persistent\nSystemMaxUse=100M\n' > /etc/systemd/journald.conf.d/50-nas-persistent.conf
systemctl daemon-reload
systemctl restart systemd-journald
systemctl disable --now nmbd 2>/dev/null || true
systemctl enable smbd avahi-daemon
systemctl restart smbd

if [ $TAILSCALE = 1 ]; then
  echo "== tailscale"
  if ! command -v tailscale >/dev/null; then
    . /etc/os-release
    base=https://pkgs.tailscale.com/stable/$ID/$VERSION_CODENAME
    curl -fsSL "$base.noarmor.gpg" -o /usr/share/keyrings/tailscale-archive-keyring.gpg
    curl -fsSL "$base.tailscale-keyring.list" -o /etc/apt/sources.list.d/tailscale.list
    apt-get update
    apt-get install -y tailscale
  fi
  systemctl enable --now tailscaled
fi

echo "== firewall (allows SSH and SMB from $nets and Tailscale, blocks other incoming connections)"
cp -a /etc/nftables.conf "/etc/nftables.conf.bak-nas-$stamp"
[ -f /etc/nftables.nas ] && cp -a /etc/nftables.nas "/etc/nftables.nas.bak-$stamp"
firewall > /etc/nftables.nas
nft -c -f /etc/nftables.nas
address=$(hostname -I | awk '{print $1}')
systemd-run --quiet --collect --on-active=150 --unit="nas-fw-rollback-$$" /usr/sbin/nft delete table inet nas
nft -f /etc/nftables.nas
echo ">> Firewall is on. From another computer, in a NEW terminal, run:  ssh $OWNER@$address echo works"
if read -t 120 -rp ">> Did it print 'works'? Type yes: " ok && [ "$ok" = yes ]; then
  systemctl stop "nas-fw-rollback-$$.timer"
  grep -qF 'include "/etc/nftables.nas"' /etc/nftables.conf || echo 'include "/etc/nftables.nas"' >> /etc/nftables.conf
  systemctl enable nftables
else
  nft delete table inet nas 2>/dev/null || true
  echo "Firewall NOT kept."
fi

if [ $TAILSCALE = 1 ]; then
  tailscale status >/dev/null 2>&1 || tailscale up --timeout=300s || echo "Tailscale not signed in; later: sudo tailscale up"
fi
echo "NAS READY. Shares: ${names[*]}"
