#!/usr/bin/env python3
"""Screen brightness with a night schedule, applied by monitor.py even if the page is closed."""
import glob, json, os, sys, threading, time

import presence

SETTINGS_FILE = os.path.expanduser('~/.config/digipi/display.json')
DEFAULTS = {'day': 100, 'night': 10, 'schedule': False, 'start': 23 * 60, 'end': 7 * 60, 'away_off': False}
# 0 is the dimmest backlight step, never off; below 10 % the page also darkens its own picture.
LIMITS = {'day': (1, 100), 'night': (0, 100), 'start': (0, 1439), 'end': (0, 1439)}
WAKE_SECONDS = 30

_lock = threading.Lock()
_wake_until = 0
_held = False  # something is being shown over the clock
_settings = None


def device():
    found = glob.glob('/sys/class/backlight/*')
    return found[0] if found else None


def clean(changes, base):
    """base updated with the valid entries of changes; raises ValueError on anything else."""
    result = dict(base)
    for key, value in changes.items():
        if key in ('schedule', 'away_off') and type(value) is bool:
            result[key] = value
        elif key in LIMITS and type(value) is int:
            low, high = LIMITS[key]
            result[key] = min(high, max(low, value))
        else:
            raise ValueError(key)
    return result


def is_night(s, minute):
    start, end = s['start'], s['end']
    if not s['schedule'] or start == end:
        return False
    return start <= minute < end if start < end else minute >= start or minute < end


def level(s, minute, awake):
    return s['night'] if is_night(s, minute) and not awake else s['day']


def is_off(s, phone, awake):
    """Backlight fully off: the phone has left, unless someone just touched the screen."""
    return s['away_off'] and phone == 'away' and not awake


def settings():
    global _settings
    if _settings is None:
        try:
            with open(SETTINGS_FILE) as f:
                _settings = clean(json.load(f), DEFAULTS)
        except (OSError, ValueError, AttributeError):
            _settings = dict(DEFAULTS)
    return _settings


def apply():
    """Write the wanted brightness to the backlight and return the state for the page."""
    with _lock:
        s, now = settings(), time.localtime()
        minute = now.tm_hour * 60 + now.tm_min
        awake, phone = _held or time.monotonic() < _wake_until, presence.state()
        percent, off = level(s, minute, awake), is_off(s, phone, awake)
        path, ok = device(), False
        if path:
            try:
                with open(f'{path}/max_brightness') as f:
                    raw = 0 if off else max(1, round(int(f.read()) * percent / 100))
                    if off:
                        f.seek(0)
                with open(f'{path}/brightness') as f:
                    current = int(f.read())
                if current != raw:
                    with open(f'{path}/brightness', 'w') as f:
                        f.write(str(raw))
                ok = True
            except (OSError, ValueError):
                pass
        return dict(s, available=ok, now=percent, isNight=is_night(s, minute), phone=phone, off=off and ok)


def change(changes):
    global _settings
    with _lock:
        _settings = clean(changes, settings())
        os.makedirs(os.path.dirname(SETTINGS_FILE), mode=0o700, exist_ok=True)
        with open(SETTINGS_FILE + '.new', 'w') as f:
            json.dump(_settings, f)
        os.replace(SETTINGS_FILE + '.new', SETTINGS_FILE)
    return apply()


def wake():
    """A touch during the night shows day brightness for a short while."""
    global _wake_until
    _wake_until = time.monotonic() + WAKE_SECONDS
    return apply()


def hold(on):
    """Full day brightness for as long as a video or a mirrored screen is up."""
    global _held
    _held = on
    apply()


def run():
    while True:
        apply()
        time.sleep(5)


def selftest():
    s = dict(DEFAULTS, schedule=True)
    assert is_night(s, 23 * 60) and is_night(s, 0) and is_night(s, 419)
    assert not is_night(s, 420) and not is_night(s, 12 * 60)
    assert is_night(dict(s, start=60, end=120), 90) and not is_night(dict(s, start=60, end=120), 130)
    assert not is_night(dict(s, schedule=False), 0)
    assert level(s, 0, False) == 10 and level(s, 0, True) == 100
    low = clean({'day': 0, 'night': -5}, DEFAULTS)
    assert low['day'] == 1 and low['night'] == 0 and clean({'night': 500}, DEFAULTS)['night'] == 100
    for bad in ({'day': '50'}, {'path': 1}, {'schedule': 1}):
        try:
            clean(bad, DEFAULTS)
            raise AssertionError(bad)
        except ValueError:
            pass
    away = dict(s, away_off=True)
    assert is_off(away, 'away', False) and not is_off(away, 'away', True)
    assert not is_off(away, 'home', False) and not is_off(away, 'unset', False) and not is_off(s, 'away', False)
    print('display selftest ok')


if __name__ == '__main__' and '--selftest' in sys.argv:
    selftest()
