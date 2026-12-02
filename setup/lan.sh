# Sourced by the setup scripts: the local network(s) this Pi is on, as an nftables set.
# Override with: sudo LAN=192.168.0.0/24 bash setup/...
lan_set() {
  if [ -n "${LAN:-}" ]; then echo "$LAN"; return; fi
  ip -4 route show scope link |
    awk '$1 ~ /\// && $1 !~ /^169\.254/ && $3 !~ /^(tailscale|docker|veth|br-|virbr|wg|tun)/ {print $1}' |
    sort -u | paste -sd, -
}
