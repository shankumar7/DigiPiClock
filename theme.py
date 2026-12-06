#!/usr/bin/env python3
"""The phone's theme, for the clock to wear when the phone says so. Colours are checked, never trusted."""
import json
import os
import re
import sys
import tempfile

FILE = os.path.expanduser('~/.config/digipi/theme.json')
KEYS = ('ground', 'surface', 'raise', 'line', 'ink', 'soft', 'accent', 'on_accent')
STYLES = ('flat', 'clay', 'glass', 'skeuo', 'neu', 'outline')
HEX = re.compile(r'#[0-9A-Fa-f]{6}')


def clean(data):
    """The data as a safe dict, or ValueError."""
    colors = data['colors']
    if data['match'] is not True and data['match'] is not False:
        raise ValueError
    out = {'match': data['match'], 'name': ''.join(c for c in str(data.get('name', ''))[:30] if c.isprintable()),
           'light': data.get('light') is True, 'style': data.get('style') if data.get('style') in STYLES else 'flat',
           'colors': {}}
    for k in KEYS:
        if not isinstance(colors[k], str) or not HEX.fullmatch(colors[k]):
            raise ValueError
        out['colors'][k] = colors[k].lower()
    return out


def save(data):
    data = clean(data)
    os.makedirs(os.path.dirname(FILE), mode=0o700, exist_ok=True)
    fd, tmp = tempfile.mkstemp(dir=os.path.dirname(FILE))
    with os.fdopen(fd, 'w') as f:
        json.dump(data, f)
    os.replace(tmp, FILE)
    return {'error': None}


def state():
    """What the page should wear: {'match': False} unless the phone asked and the file is sound."""
    try:
        with open(FILE) as f:
            data = clean(json.load(f))
        return data if data['match'] else {'match': False}
    except (OSError, ValueError, KeyError, TypeError):
        return {'match': False}


def selftest():
    global FILE
    saved = FILE
    with tempfile.TemporaryDirectory() as top:
        FILE = os.path.join(top, 'theme.json')
        try:
            assert state() == {'match': False}
            good = {'match': True, 'name': 'Ivory', 'light': True, 'style': 'clay',
                    'colors': {k: '#A1b2C3' for k in KEYS}}
            save(good)
            assert state()['colors']['ink'] == '#a1b2c3' and state()['style'] == 'clay'
            for bad in ({**good, 'colors': {**good['colors'], 'ink': 'red; x'}}, {**good, 'match': 'yes'},
                        {**good, 'colors': {k: '#fff' for k in KEYS}}, {'match': True}):
                try:
                    save(bad)
                    raise AssertionError('accepted')
                except (ValueError, KeyError, TypeError):
                    pass
            save({**good, 'match': False})
            assert state() == {'match': False}
        finally:
            FILE = saved
    print('theme selftest ok')


if __name__ == '__main__':
    if sys.argv[1:] == ['--selftest']:
        selftest()
    else:
        print(state())
