#!/usr/bin/env python3
"""Is the owner's phone on the home network? No app on the phone and no root needed.

Set up once, with the phone connected to Wi-Fi (its address is in the phone's Wi-Fi settings):
    python3 presence.py setup 192.168.x.y
On iPhone set Private Wi-Fi Address to "Fixed" (or off) for the home network, so it keeps one hardware address.
"""
import json, os, re, socket, subprocess, sys, time

CONFIG_FILE = os.path.expanduser('~/.config/digipi/devices.json')
AWAY_AFTER = 5 * 60  # sleeping phones go quiet for a while; do not react to that
CHECK_EVERY, SETTLE = 30, 10

_last_seen = None  # monotonic time; None until watching has started


def phone():
    try:
        with open(CONFIG_FILE) as f:
            p = json.load(f)['phone']
        socket.inet_aton(p['ip'])
        mac = p['mac'].lower()
        return {'ip': p['ip'], 'mac': mac} if re.fullmatch(r'(?:[0-9a-f]{2}:){5}[0-9a-f]{2}', mac) else None
    except (OSError, ValueError, KeyError, TypeError, AttributeError):
        return None


def neighbours():
    return subprocess.run(['ip', '-4', 'neigh', 'show'], capture_output=True, text=True, timeout=5).stdout


def find(table, mac):
    """(address, answered recently) for the hardware address, or (None, False)."""
    address = None
    for line in table.splitlines():
        parts = line.lower().split()
        if mac in parts:
            address = parts[0]
            if parts[-1] == 'reachable':
                return parts[0], True
    return address, False


def poke(address):
    # Sending anything makes the kernel confirm the neighbour with ARP, which phones answer even when asleep.
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
        s.sendto(b'', (address, 9))


def check(now=None, table=neighbours, send=poke, pause=time.sleep):
    """One round. Updates when the phone was last seen."""
    global _last_seen
    p = phone()
    now = time.monotonic() if now is None else now
    if not p:
        _last_seen = None
        return
    if _last_seen is None:
        _last_seen = now  # assume home until it has been missing for a while
    try:
        known = find(table(), p['mac'])[0]
        for address in {p['ip'], known} - {None}:  # follow a new address from the router
            send(address)
        pause(SETTLE)
        if find(table(), p['mac'])[1]:
            _last_seen = now
    except (OSError, subprocess.SubprocessError):
        _last_seen = now  # our own network is down: that says nothing about the phone


def state(now=None):
    """'unset', 'home' or 'away'."""
    if not phone():
        return 'unset'
    now = time.monotonic() if now is None else now
    return 'away' if _last_seen is not None and now - _last_seen > AWAY_AFTER else 'home'


def run():
    while True:
        check()
        time.sleep(CHECK_EVERY - SETTLE)


def setup(ip):
    socket.inet_aton(ip)
    poke(ip)
    time.sleep(3)
    for line in neighbours().splitlines():
        parts = line.split()
        if parts[0] == ip and 'lladdr' in parts:
            mac = parts[parts.index('lladdr') + 1]
            break
    else:
        sys.exit(f'No answer from {ip}. Unlock the phone, check it is on this Wi-Fi and try again.')
    try:
        with open(CONFIG_FILE) as f:
            data = json.load(f)
    except FileNotFoundError:
        data = {}
    data['phone'] = {'ip': ip, 'mac': mac}
    os.makedirs(os.path.dirname(CONFIG_FILE), mode=0o700, exist_ok=True)
    with os.fdopen(os.open(CONFIG_FILE, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600), 'w') as f:
        json.dump(data, f)
    print(f'PHONE SAVED ({mac})')


def selftest():
    global phone, _last_seen
    mac = 'aa:bb:cc:dd:ee:ff'
    here = f'192.168.1.9 dev eth0 lladdr {mac} REACHABLE\n'
    gone = f'192.168.1.9 dev eth0 lladdr {mac} STALE\n192.168.1.9 dev wlan0 FAILED\n'
    assert find(here, mac) == ('192.168.1.9', True) and find(gone, mac) == ('192.168.1.9', False)
    assert find(here, 'aa:bb:cc:dd:ee:00') == (None, False)
    real, phone = phone, lambda: {'ip': '192.168.1.9', 'mac': mac}
    quiet = dict(send=lambda a: None, pause=lambda s: None)
    try:
        _last_seen = None
        check(1000, lambda: gone, **quiet)
        assert state(1000) == 'home', 'not away the moment watching starts'
        check(1000 + AWAY_AFTER + 1, lambda: gone, **quiet)
        assert state(1000 + AWAY_AFTER + 1) == 'away'
        check(2000, lambda: here, **quiet)
        assert state(2000) == 'home'

        def broken():
            raise OSError('network down')
        check(9000, broken, **quiet)
        assert state(9000) == 'home'
        phone = lambda: None
        assert state(99999) == 'unset'
    finally:
        phone, _last_seen = real, None
    print('presence selftest ok')


if __name__ == '__main__':
    if len(sys.argv) == 3 and sys.argv[1] == 'setup':
        setup(sys.argv[2])
    elif sys.argv[1:] == ['--selftest']:
        selftest()
    else:
        sys.exit(__doc__)
