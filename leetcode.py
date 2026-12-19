#!/usr/bin/env python3
"""Has a LeetCode solution been pushed to your GitHub repo today? Read only: it never writes to GitHub.

  python3 leetcode.py setup    save the repo (owner/name) and a read-only GitHub token (not shown as you type)
  python3 leetcode.py hook     make the key a GitHub Action uses to ask for a recheck
  python3 leetcode.py          print today's state

A solution counts when a commit today adds a new file inside a problem folder (what LeetHub does).
The token is a fine-grained one with only "Contents: read" on that one repo, kept in ~/.config/digipi/github.key.
"""
import datetime
import getpass
import hmac
import json
import os
import re
import secrets
import sys
import tempfile
import threading
import time
import urllib.error
import urllib.request

DIR = os.path.expanduser('~/.config/digipi')
CONFIG, KEY = os.path.join(DIR, 'leetcode.json'), os.path.join(DIR, 'github.key')
HOOK = os.path.join(DIR, 'hook.key')  # lets a GitHub Action ask for a recheck, and do nothing else
FROM, TO, EVERY, SHOWN = 9, 22, 2 * 3600, 30  # nag between 9:00 and 22:00, every 2 hours, for 30 seconds
CACHE = 600
_lock = threading.Lock()
_kept = {'at': 0, 'state': None}
_forced = [0.0]
_nag = {'at': -EVERY, 'open': False, 'day': None}  # never shown yet: due at once, also soon after a boot


def settings():
    try:
        with open(CONFIG) as f:
            repo = str(json.load(f)['repo'])
        with open(KEY) as f:
            token = f.read().strip()
    except (OSError, ValueError, KeyError):
        return None
    return (repo, token) if re.fullmatch(r'[\w.-]+/[\w.-]+', repo) and token else None


def fetch(path, token):
    request = urllib.request.Request('https://api.github.com' + path, headers={
        'Authorization': 'Bearer ' + token, 'Accept': 'application/vnd.github+json',
        'X-GitHub-Api-Version': '2022-11-28', 'User-Agent': 'digipi'})
    with urllib.request.urlopen(request, timeout=15) as r:
        return json.loads(r.read(2_000_000))


def solved(files):
    """A new file in a problem folder; READMEs, the stats file and dot folders such as .github do not count."""
    return any(f.get('status') == 'added' and '/' in f.get('filename', '') and not f['filename'].startswith('.')
               and not f['filename'].lower().endswith('readme.md') for f in files)


def latest(repo, token, get=fetch):
    """The local date of the newest commit that added a solution in the last week, or None."""
    week = (datetime.datetime.now(datetime.timezone.utc) - datetime.timedelta(days=7)).strftime('%Y-%m-%dT%H:%M:%SZ')
    for c in get(f'/repos/{repo}/commits?since={week}&per_page=30', token):  # newest first
        if solved(get(f'/repos/{repo}/commits/{c["sha"]}', token).get('files', [])):
            return datetime.datetime.fromisoformat(c['commit']['author']['date'].replace('Z', '+00:00')).astimezone().date()
    return None


def state(force=False, get=fetch, today=datetime.date.today):
    """{'configured', 'done', 'last': 'YYYY-MM-DD' or None, 'error': text or None}, kept for ten minutes."""
    with _lock:
        if not force and _kept['state'] and time.monotonic() - _kept['at'] < CACHE:
            return dict(_kept['state'], done=_kept['state']['last'] == str(today()))
        found = settings()
        if not found:
            return {'configured': False, 'done': False, 'last': None, 'error': 'Not set up: run python3 leetcode.py setup on the Pi.'}
        try:
            last = latest(*found, get=get)
            out = {'configured': True, 'last': str(last) if last else None, 'error': None}
        except urllib.error.HTTPError as e:
            out = {'configured': True, 'last': (_kept['state'] or {}).get('last'),
                   'error': 'GitHub did not accept the token.' if e.code in (401, 403, 404) else f'GitHub answered {e.code}.'}
        except (OSError, ValueError, KeyError):
            out = {'configured': True, 'last': (_kept['state'] or {}).get('last'), 'error': 'GitHub cannot be reached.'}
        _kept.update(at=time.monotonic(), state=out)
        return dict(out, done=out['last'] == str(today()))


def hook_ok(header):
    try:
        with open(HOOK) as f:
            secret = f.read().strip()
    except OSError:
        return False
    return bool(secret) and bool(header) and header.startswith('Bearer ') and hmac.compare_digest(header[7:], secret)


def refresh(get=fetch):
    """A recheck now, at most once every 20 seconds (GitHub's own limits are generous but not endless)."""
    again = time.monotonic() - _forced[0] > 20
    if again:
        _forced[0] = time.monotonic()
    return state(force=again, get=get)


def make_hook():
    os.makedirs(DIR, mode=0o700, exist_ok=True)
    secret = secrets.token_urlsafe(32)
    with os.fdopen(os.open(HOOK, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600), 'w') as f:
        f.write(secret + '\n')
    print('Saved. Put this in the GitHub secret PI_HOOK_KEY (shown once):\n' + secret)


def screen(dismiss=False, now=None, get=fetch):
    """The Pi page's view: state plus show=True while the full-screen reminder is up."""
    now = now or datetime.datetime.now()
    out = state(get=get, today=lambda: now.date())
    with _lock:
        if dismiss:
            _nag['open'] = False
        if _nag['day'] != now.date():  # a new day starts afresh
            _nag.update(at=-EVERY, open=False, day=now.date())
        elapsed = time.monotonic() - _nag['at']
        if _nag['open'] and elapsed > SHOWN:
            _nag['open'] = False
        # unverifiable (no key, no network and nothing known) means no nagging
        if (out['configured'] and not out['done'] and not out['error'] and FROM <= now.hour < TO
                and elapsed >= EVERY and not _nag['open']):
            _nag.update(at=time.monotonic(), open=True)
        return dict(out, show=_nag['open'])


def save():
    repo = input('GitHub repo (owner/name): ').strip()
    token = getpass.getpass('Read-only GitHub token (not shown): ').strip()
    if not re.fullmatch(r'[\w.-]+/[\w.-]+', repo) or not token:
        sys.exit('Both are needed. Nothing was saved.')
    try:
        fetch(f'/repos/{repo}/commits?per_page=1', token)
    except urllib.error.HTTPError as e:
        sys.exit(f'GitHub answered {e.code}: check the name and that the token can read this repo. Nothing was saved.')
    except OSError:
        sys.exit('GitHub could not be reached. Nothing was saved.')
    os.makedirs(DIR, mode=0o700, exist_ok=True)
    with open(CONFIG, 'w') as f:
        json.dump({'repo': repo}, f)
    with os.fdopen(os.open(KEY, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600), 'w') as f:
        f.write(token + '\n')
    os.chmod(KEY, 0o600)
    print('Saved.', state(force=True))


def selftest():
    global CONFIG, KEY, HOOK
    saved = CONFIG, KEY, HOOK
    assert solved([{'status': 'added', 'filename': '0001-two-sum/two-sum.py'}])
    assert not solved([{'status': 'added', 'filename': '0001-two-sum/README.md'}, {'status': 'modified', 'filename': '0001-two-sum/a.py'},
                       {'status': 'added', 'filename': '.github/workflows/pi.yml'},
                       {'status': 'added', 'filename': 'stats.json'}])
    with tempfile.TemporaryDirectory() as top:
        CONFIG, KEY, HOOK = os.path.join(top, 'c.json'), os.path.join(top, 'k'), os.path.join(top, 'h')
        assert not hook_ok('Bearer x')
        open(HOOK, 'w').write('s3cret\n')
        assert hook_ok('Bearer s3cret') and not hook_ok('Bearer s3cre') and not hook_ok(None) and not hook_ok('s3cret')
        try:
            assert state(force=True)['configured'] is False
            json.dump({'repo': 'me/Leetcode'}, open(CONFIG, 'w'))
            open(KEY, 'w').write('t\n')
            today = datetime.date(2026, 12, 6)
            stamp = datetime.datetime(2026, 12, 6, 12, tzinfo=datetime.timezone.utc).isoformat().replace('+00:00', 'Z')

            def get(path, token):
                if '/commits/' in path:
                    return {'files': [{'status': 'added', 'filename': '0001-x/x.py'}] if path.endswith('b') else []}
                return [{'sha': 'a', 'commit': {'author': {'date': stamp}}}, {'sha': 'b', 'commit': {'author': {'date': stamp}}}]
            got = state(force=True, get=get, today=lambda: today)
            assert got['done'] and got['last'] == '2026-12-06', got
            assert not state(today=lambda: datetime.date(2026, 12, 7))['done']  # the next day, from the kept answer
            # nagging: only inside the hours, once, then not again for two hours; never once done
            _kept.update(at=0, state=None)
            def none(path, token):
                return [] if '/commits?' in path else {}
            at = lambda h: datetime.datetime(2026, 12, 6, h)
            assert not screen(now=at(8), get=none)['show']
            _kept.update(at=0, state=None)
            assert screen(now=at(10), get=none)['show']
            assert screen(dismiss=True, now=at(10), get=none)['show'] is False
            assert not screen(now=at(10), get=none)['show']
        finally:
            CONFIG, KEY, HOOK = saved
    print('leetcode selftest ok')


if __name__ == '__main__':
    if sys.argv[1:] == ['--selftest']:
        selftest()
    elif sys.argv[1:] == ['hook']:
        make_hook()
    elif sys.argv[1:] == ['setup']:
        save()
    elif len(sys.argv) == 1:
        print(state(force=True))
    else:
        sys.exit(__doc__)
