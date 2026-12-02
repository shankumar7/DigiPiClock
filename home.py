#!/usr/bin/env python3
"""Atomberg fan over the home network (UDP; no cloud).

Find your fan with:  python3 home.py discover
Config, never committed: ~/.config/digipi/devices.json
    {"fan": {"ip": "192.168.x.y", "id": "aabbccddeeff"}}
Commands go to the fan on port 5600. The fan broadcasts on port 5625, which the
firewall must allow for the screen to show its state (setup/allow-fan-status.sh).
"""
import json, os, re, socket, sys, threading, time

CONFIG_FILE = os.path.expanduser('~/.config/digipi/devices.json')
COMMAND_PORT, STATE_PORT = 5600, 5625
SPEEDS = range(1, 7)
SILENT_AFTER = 30  # the fan announces itself about once a second

_lock = threading.Lock()
_state = {'power': None, 'speed': None, 'seen': None, 'ip': None}


def config(path=None):
    try:
        with open(path or CONFIG_FILE) as f:
            fan = json.load(f)['fan']
        socket.inet_aton(fan['ip'])
        return {'ip': fan['ip'], 'id': str(fan.get('id', '')).lower()}
    except (OSError, ValueError, KeyError, TypeError, AttributeError):
        return None


def decode(packet):
    """(device id, state dict or None) from a broadcast, or None if it is not one."""
    try:
        text = packet.decode('ascii').strip()
        if re.fullmatch(r'(?:[0-9a-fA-F]{2})+', text):
            text = bytes.fromhex(text).decode('ascii')
        if not text.startswith('{'):  # beacon: "<id>_<series>"
            found = re.fullmatch(r'([0-9a-fA-F]{12})_\w{1,8}', text)
            return (found[1].lower(), None) if found else None
        data = json.loads(text)
        # First field of state_string: bit 4 is power, the low three bits are the speed.
        value = int(data['state_string'].split(',')[0])
        return str(data['device_id']).lower(), {'power': bool(value & 0x10), 'speed': value & 0x07}
    except (ValueError, KeyError, TypeError, AttributeError):
        return None


def receive(packet, sender, fan, now):
    """Record a broadcast if it comes from the configured fan."""
    found = decode(packet)
    if not found or not fan:
        return
    device, state = found
    if device != fan['id'] if fan['id'] else sender != fan['ip']:
        return
    with _lock:
        _state.update(seen=now, ip=sender)  # follows the fan if the router gives it a new address
        if state:
            _state.update(state)


def listen():
    while True:
        try:
            with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
                s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
                s.bind(('', STATE_PORT))
                while True:
                    packet, (sender, _) = s.recvfrom(4096)
                    receive(packet, sender, config(), time.monotonic())
        except OSError:
            time.sleep(10)


def status(now=None):
    fan = config()
    if not fan:
        return {'configured': False}
    now = time.monotonic() if now is None else now
    with _lock:
        age = None if _state['seen'] is None else now - _state['seen']
        # None: never heard from it (usually the firewall), so online or not is unknown.
        return {'configured': True, 'online': None if age is None else age < SILENT_AFTER,
                'power': _state['power'], 'speed': _state['speed']}


def command(change):
    """The message for one allowed command; ValueError for anything else."""
    if len(change) == 1:
        (key, value), = change.items()
        if key in ('power', 'sleep') and type(value) is bool:
            return {key: value}
        if key == 'speed' and type(value) is int and value in SPEEDS:
            return {key: value}
    raise ValueError(change)


def send(change, transmit=None):
    """None on success, else a message for the screen. UDP gives no delivery receipt."""
    message = json.dumps(command(change)).encode()
    fan = config()
    if not fan:
        return 'The fan is not set up yet.'
    with _lock:
        ip = _state['ip'] or fan['ip']
    try:
        if transmit:
            transmit(message, (ip, COMMAND_PORT))
        else:
            with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
                s.sendto(message, (ip, COMMAND_PORT))
    except OSError:
        return 'The fan cannot be reached.'
    return None


def discover(seconds=15):
    """Print the address and id of every fan heard. Run it before the NAS firewall blocks the port."""
    seen = {}
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
        s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        s.bind(('', STATE_PORT))
        s.settimeout(1)
        end = time.monotonic() + seconds
        while time.monotonic() < end:
            try:
                packet, (sender, _) = s.recvfrom(4096)
            except socket.timeout:
                continue
            found = decode(packet)
            if found and found[0] not in seen:
                seen[found[0]] = sender
                print(f'{{"fan": {{"ip": "{sender}", "id": "{found[0]}"}}}}', flush=True)
    if not seen:
        print('No fan heard. Check it is on this network and the port is allowed (setup/allow-fan-status.sh).')


def selftest():
    global config
    fan = {'ip': '10.0.0.9', 'id': 'aabbccddeeff'}
    packet = json.dumps({'device_id': 'aabbccddeeff', 'state_string': '18,1,B,0'}).encode()
    assert decode(packet) == decode(packet.hex().encode()) == ('aabbccddeeff', {'power': True, 'speed': 2})
    assert decode(b'aabbccddeeff_R1') == ('aabbccddeeff', None)
    assert decode(b'{"state_string": 1}') is None and decode(b'\xff\x00') is None and decode(b'[]') is None
    receive(packet, '10.0.0.66', dict(fan, id='ffffffffffff'), 100)
    assert _state['seen'] is None, 'another device must be ignored'
    receive(packet, '10.0.0.12', fan, 100)
    real, config = config, lambda path=None: fan
    try:
        assert status(101) == {'configured': True, 'online': True, 'power': True, 'speed': 2}
        assert status(200)['online'] is False
        sent = []
        assert send({'speed': 3}, lambda m, a: sent.append((m, a))) is None
        assert sent == [(b'{"speed": 3}', ('10.0.0.12', 5600))]
        for bad in ({'speed': 9}, {'speed': True}, {'power': 1}, {'x': 1}, {}, {'power': True, 'speed': 1}):
            try:
                send(bad, lambda m, a: sent.append(m))
                raise AssertionError(bad)
            except ValueError:
                pass
        assert len(sent) == 1
    finally:
        config = real
        _state.update(power=None, speed=None, seen=None, ip=None)
    print('home selftest ok')


if __name__ == '__main__':
    if sys.argv[1:] == ['discover']:
        discover()
    elif sys.argv[1:] == ['--selftest']:
        selftest()
    else:
        sys.exit(__doc__)
