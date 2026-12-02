#!/bin/bash
# Library for the Android/Google TV remote protocol, from the Debian repository.
set -euo pipefail
[ "$EUID" = 0 ] || { echo "ABORT: run with sudo" >&2; exit 1; }
apt-get update
apt-get install -y python3-androidtvremote2
python3 -c "import androidtvremote2; print('TV SUPPORT INSTALLED')"
