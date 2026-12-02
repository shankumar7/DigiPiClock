#!/usr/bin/env python3
"""Google TV / Android TV over the home network (Android TV Remote protocol v2).

Config, never committed: ~/.config/digipi/devices.json
    {"tv": {"host": "192.168.x.y"}}
Use the address: some TVs stop answering to their .local name.
Pair once (the TV shows a code):
    python3 tv.py pair
Needs python3-androidtvremote2 (setup/install-tv-support.sh).
"""
import asyncio, json, os, sys, threading, time

try:
    from androidtvremote2 import AndroidTVRemote, CannotConnect, ConnectionClosed, InvalidAuth
except ImportError:  # the rest of the dashboard must keep working without it
    AndroidTVRemote = None

DIR = os.path.expanduser('~/.config/digipi')
CONFIG_FILE = os.path.join(DIR, 'devices.json')
CERT, KEY = os.path.join(DIR, 'tv-cert.pem'), os.path.join(DIR, 'tv-key.pem')
PAIRED = os.path.join(DIR, 'tv-paired')  # written only after a successful pairing
KEYS = ('POWER', 'HOME', 'BACK', 'DPAD_UP', 'DPAD_DOWN', 'DPAD_LEFT', 'DPAD_RIGHT', 'DPAD_CENTER',
        'VOLUME_UP', 'VOLUME_DOWN', 'VOLUME_MUTE', 'MEDIA_PLAY_PAUSE')
APPS = {'youtube': 'https://www.youtube.com', 'netflix': 'https://www.netflix.com/title',
        'prime': 'https://app.primevideo.com'}

_loop = None
_remote = None
_state = 'offline'  # 'ok', 'offline' or 'pair'


def host():
    try:
        with open(CONFIG_FILE) as f:
            value = json.load(f)['tv']['host']
        return value if isinstance(value, str) and value else None
    except (OSError, ValueError, KeyError, TypeError):
        return None


def client(address):
    return AndroidTVRemote('DigiPiClock', CERT, KEY, address)


def _available(up):
    global _state
    _state = 'ok' if up else 'offline'


def _unpaired():
    global _state
    _state = 'pair'


async def keep_connected():
    global _remote, _state
    while True:
        address = host()
        if address and os.path.exists(PAIRED) and (_remote is None or _state == 'pair' or _remote.host != address):
            if _remote:
                _remote.disconnect()
                _remote = None
            remote = client(address)
            try:
                await asyncio.wait_for(remote.async_connect(), 10)
                remote.add_is_available_updated_callback(_available)
                remote.keep_reconnecting(_unpaired)  # reconnects by itself from here on
                _remote, _state = remote, 'ok'
            except InvalidAuth:
                _state = 'pair'
            except (CannotConnect, ConnectionClosed, OSError, asyncio.TimeoutError):
                remote.disconnect()
                _state = 'offline'
        elif address and not os.path.exists(PAIRED):
            _state = 'pair'
        await asyncio.sleep(20)


def run():
    """Thread for monitor.py."""
    global _loop
    if AndroidTVRemote is None:
        return

    async def main():
        global _loop
        _loop = asyncio.get_running_loop()
        await keep_connected()

    while True:
        try:
            asyncio.run(main())
        except Exception as e:  # keep trying; the clock must not depend on the TV
            print(f'tv: {e!r}', file=sys.stderr)
            time.sleep(30)


def status():
    if AndroidTVRemote is None or not host():
        return {'configured': False}
    result = {'configured': True, 'state': _state, 'on': None, 'volume': None, 'muted': None}
    if _remote and _state == 'ok':
        volume = _remote.volume_info or {}
        result.update(on=_remote.is_on, volume=volume.get('level'), muted=volume.get('muted'))
    return result


def action(change):
    """(kind, value) for one allowed command; ValueError for anything else."""
    if len(change) == 1:
        (kind, value), = change.items()
        if kind == 'key' and value in KEYS:
            return 'key', value
        if kind == 'app' and isinstance(value, str) and value in APPS:
            return 'app', APPS[value]
        if kind == 'off' and value is True:
            return 'off', True
    raise ValueError(change)


def perform(remote, kind, value):
    if kind == 'key':
        remote.send_key_command(value)
    elif kind == 'app':
        remote.send_launch_app_command(value)
    elif remote.is_on:  # POWER toggles, so only press it when the TV is on
        remote.send_key_command('POWER')


def send(change):
    """None on success, else a message for the screen."""
    kind, value = action(change)
    if AndroidTVRemote is None or not host():
        return 'The TV is not set up yet.'
    if _state == 'pair':
        return 'Pair the TV first. See README, Google TV.'
    if not (_loop and _remote and _state == 'ok'):
        return 'The TV cannot be reached.'

    async def go():
        perform(_remote, kind, value)

    try:
        asyncio.run_coroutine_threadsafe(go(), _loop).result(5)
    except Exception:  # connection dropped or timed out
        return 'The TV did not accept that.'
    return None


async def pair():
    address = host()
    if AndroidTVRemote is None or not address:
        sys.exit('Install the library and set "tv": {"host": ...} in ' + CONFIG_FILE)
    old = os.umask(0o077)  # the key lets its holder control the TV
    remote = client(address)
    await remote.async_generate_cert_if_missing()
    os.umask(old)
    try:
        await remote.async_start_pairing()
    except (CannotConnect, ConnectionClosed):
        sys.exit(f'Cannot reach the TV at {address}. Turn it on and check the address in {CONFIG_FILE}.')
    code = input('Type the 6-character code shown on the TV (digits and letters A to F): ').strip()
    try:
        await remote.async_finish_pairing(code)
    except InvalidAuth:
        sys.exit('PAIRING FAILED: that code does not match. Run it again for a new code.')
    except (ConnectionClosed, ValueError) as e:
        sys.exit(f'PAIRING FAILED: the TV closed the pairing screen ({e}). Run it again.')
    open(PAIRED, 'w').close()
    print('PAIRED')


def selftest():
    class Fake:
        def __init__(self, on):
            self.is_on, self.sent = on, []

        def send_key_command(self, key):
            self.sent.append(key)

        def send_launch_app_command(self, link):
            self.sent.append(link)

    for change, expected in (({'key': 'HOME'}, ['HOME']), ({'app': 'youtube'}, [APPS['youtube']]), ({'off': True}, ['POWER'])):
        remote = Fake(True)
        perform(remote, *action(change))
        assert remote.sent == expected
    asleep = Fake(False)
    perform(asleep, *action({'off': True}))
    assert not asleep.sent, 'turning off a TV that is off must not wake it'
    for bad in ({'key': 'KEYCODE_REBOOT'}, {'app': 'http://x'}, {'app': ['x']}, {'off': 1}, {}, {'key': 'HOME', 'app': 'youtube'}):
        try:
            action(bad)
            raise AssertionError(bad)
        except ValueError:
            pass
    print('tv selftest ok')


if __name__ == '__main__':
    if sys.argv[1:] == ['pair']:
        asyncio.run(pair())
    elif sys.argv[1:] == ['--selftest']:
        selftest()
    else:
        sys.exit(__doc__)
