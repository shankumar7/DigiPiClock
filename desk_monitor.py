#!/usr/bin/env python3
"""Switch a monitor's input and brightness through the computer wired to it (DDC/CI over SSH).

~/.config/digipi/devices.json:
    "monitor": {"host": "192.168.x.y", "user": "name",
                "inputs": {"Mac": "0x31", "Linux": "0x11"}, "night_brightness": 20}
The key made by `python3 desk_monitor.py setup` may only run setup/monitor-ctl.sh on that computer.
"""
import json, os, re, subprocess, sys, threading, time

import display

LEVELS = ('brightness', 'volume')

DIR = os.path.expanduser('~/.config/digipi')
CONFIG_FILE = os.path.join(DIR, 'devices.json')
KEY = os.path.join(DIR, 'monitor_key')
SOCKET = os.path.join(DIR, 'ssh-%C')  # one connection is kept open, so each change takes a fraction of a second

_lock = threading.Lock()
_cache = {'at': None, 'value': None}


def config():
    try:
        with open(CONFIG_FILE) as f:
            m = json.load(f)['monitor']
        # Host and user go on an ssh command line: nothing that could be read as an option.
        if not (re.fullmatch(r'[A-Za-z0-9_][A-Za-z0-9_.-]*', m['host']) and re.fullmatch(r'[a-z_][a-z0-9_-]*', m['user'])):
            return None
        inputs = {str(k): v for k, v in m['inputs'].items() if re.fullmatch(r'0x[0-9a-f]{2}', v)}
        night = m.get('night_brightness')
        if not inputs:
            return None
        return {'host': m['host'], 'user': m['user'], 'inputs': inputs,
                'night': night if type(night) is int and 0 <= night <= 100 else None}
    except (OSError, ValueError, KeyError, TypeError, AttributeError):
        return None


def remote(c, request, run=subprocess.run):
    """The helper's reply, or None if the computer cannot be reached."""
    command = ['ssh', '-i', KEY, '-o', 'IdentitiesOnly=yes', '-o', 'BatchMode=yes', '-o', 'ConnectTimeout=4',
               '-o', 'StrictHostKeyChecking=yes', '-o', 'ControlMaster=auto', '-o', f'ControlPath={SOCKET}',
               '-o', 'ControlPersist=600', '-o', 'ServerAliveInterval=15', f"{c['user']}@{c['host']}", request]
    try:
        # stderr is dropped: the background connection would otherwise hold the pipe open
        done = run(command, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, text=True, timeout=25)
    except (OSError, subprocess.SubprocessError):
        return None
    return done.stdout.strip() if done.returncode == 0 else None


def parse(reply):
    found = re.fullmatch(r'input=(\S+) brightness=(\S+)(?: volume=(\S+))?', reply or '')
    if not found:
        return None
    number = lambda text: int(text) if text and text.isdigit() else None
    return {'input': found[1], 'brightness': number(found[2]), 'volume': number(found[3])}


def status(run=subprocess.run, max_age=8):
    c = config()
    if not c:
        return {'configured': False}
    with _lock:
        if _cache['at'] is None or time.monotonic() - _cache['at'] > max_age:
            _cache.update(value=parse(remote(c, 'status', run)), at=time.monotonic())
        value = _cache['value']
    current = next((name for name, code in c['inputs'].items() if value and code == value['input']), None)
    return {'configured': True, 'online': value is not None, 'inputs': list(c['inputs']), 'current': current,
            'brightness': value and value['brightness'], 'volume': value and value['volume']}


def send(change, run=subprocess.run):
    """None on success, else a message for the screen. ValueError for anything not allowed."""
    if len(change) != 1:
        raise ValueError(change)
    (kind, value), = change.items()
    is_input = kind == 'input' and isinstance(value, str)
    is_level = kind in LEVELS and type(value) is int and 0 <= value <= 100
    if not (is_input or is_level):
        raise ValueError(change)
    c = config()
    if not c:
        return 'The monitor is not set up yet.'
    if is_input and value not in c['inputs']:
        raise ValueError(change)
    request = f"input {c['inputs'][value]}" if is_input else f'{kind} {value}'
    with _lock:
        ok = remote(c, request, run) == 'ok'
        if ok and is_level and _cache['value']:
            _cache['value'][kind] = value  # no need to ask the monitor again
        elif is_input:
            _cache['at'] = None
    return None if ok else 'The monitor computer cannot be reached.'


def run():
    """Dim the monitor while the clock's night mode is on, and restore it afterwards."""
    before = None
    while True:
        c = config()
        if c and c['night'] is not None:
            now = time.localtime()
            night = display.is_night(display.settings(), now.tm_hour * 60 + now.tm_min)
            if night and before is None:
                value = parse(remote(c, 'status'))
                if value and value['brightness'] is not None and remote(c, f"brightness {c['night']}") == 'ok':
                    before = value['brightness']
            elif not night and before is not None and remote(c, f'brightness {before}') == 'ok':
                before = None
        time.sleep(60)


def setup():
    os.makedirs(DIR, mode=0o700, exist_ok=True)
    if not os.path.exists(KEY):
        subprocess.run(['ssh-keygen', '-q', '-t', 'ed25519', '-N', '', '-C', 'digipi-clock', '-f', KEY], check=True)
    with open(KEY + '.pub') as f:
        print(f.read().strip())


def selftest():
    global config
    sent = []

    class Done:
        def __init__(self, out, code=0):
            self.stdout, self.returncode = out, code

    def fake(command, **kw):
        sent.append(command[-1])
        return Done('input=0x31 brightness=95 volume=40' if command[-1] == 'status' else 'ok')

    real, config = config, lambda: {'host': 'h', 'user': 'u', 'inputs': {'Mac': '0x31', 'Pi': '0x11'}, 'night': None}
    try:
        _cache['at'] = None
        s = status(fake)
        assert s['current'] == 'Mac' and s['brightness'] == 95 and s['volume'] == 40 and s['online']
        assert send({'input': 'Pi'}, fake) is None and sent[-1] == 'input 0x11'
        status(fake)
        assert send({'volume': 25}, fake) is None and sent[-1] == 'volume 25' and status(fake)['volume'] == 25
        assert send({'brightness': 0}, fake) is None and sent[-1] == 'brightness 0'
        for bad in ({'input': 'extra; words'}, {'brightness': 101}, {'volume': -1}, {'volume': True}, {'step': 1}, {}):
            try:
                send(bad, fake)
                raise AssertionError(bad)
            except ValueError:
                pass
        _cache['at'] = None
        assert status(lambda *a, **k: Done('', 255))['online'] is False
        assert parse('input=unknown brightness=unknown') == {'input': 'unknown', 'brightness': None, 'volume': None}
    finally:
        config = real
        _cache['at'] = None
    print('desk monitor selftest ok')


if __name__ == '__main__':
    if sys.argv[1:] == ['setup']:
        setup()
    elif sys.argv[1:] == ['--selftest']:
        selftest()
    else:
        sys.exit(__doc__)
