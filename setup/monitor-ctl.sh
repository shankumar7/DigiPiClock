#!/bin/sh
# The only thing the clock's SSH key may run on the computer wired to the monitor (a forced command).
# Accepts:  status | input 0xNN | brightness 0-100 | volume 0-100
# Some monitors answer to volume (code 62) without listing it in their capabilities.
set -eu
request=${SSH_ORIGINAL_COMMAND:-}
ddc() { timeout 20 "${DDCUTIL:-ddcutil}" "$@" 2>/dev/null; }
status() {
  i=$(ddc getvcp 60 | sed -n 's/.*sl=0x\([0-9a-fA-F][0-9a-fA-F]\).*/0x\1/p' | head -1)
  b=$(ddc getvcp 10 | sed -n 's/.*current value = *\([0-9][0-9]*\).*/\1/p' | head -1)
  v=$(ddc getvcp 62 | sed -n 's/.*(00x\([0-9a-fA-F][0-9a-fA-F]\)).*/\1/p;s/.*current value = *\([0-9][0-9]*\).*/d\1/p' | head -1)
  case $v in "") v=unknown ;; d*) v=${v#d} ;; *) v=$(printf '%d' "0x$v") ;; esac
  echo "input=${i:-unknown} brightness=${b:-unknown} volume=$v"
}
case $request in
  status) status ;;
  "input 0x0f"|"input 0x10"|"input 0x11"|"input 0x12"|"input 0x1b"|"input 0x31") ddc setvcp 60 "${request#input }" >/dev/null; echo ok ;;
  "brightness "[0-9]|"brightness "[0-9][0-9]|"brightness 100") ddc --noverify setvcp 10 "${request#brightness }" >/dev/null; echo ok ;;
  "volume "[0-9]|"volume "[0-9][0-9]|"volume 100") ddc --noverify setvcp 62 "${request#volume }" >/dev/null; echo ok ;;
  *) echo "refused" >&2; exit 1 ;;
esac
