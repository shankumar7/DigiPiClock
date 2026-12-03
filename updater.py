#!/usr/bin/env python3
"""Update this program from its own GitHub repository, for the phone app's "Update the Pi".

Nothing from the phone chooses what is downloaded. A version is installed only if its self-tests pass here,
and the files it replaces are kept in ~/.cache/digipi/previous.
shortcut: no automatic roll-back if a version passes its tests yet fails to start; copy those files back.
"""
import io
import json
import os
import re
import shutil
import subprocess
import sys
import tarfile
import tempfile
import threading
import time
import urllib.request

REPO = 'shankumar7/DigiPiClock'
HERE = os.path.dirname(os.path.abspath(__file__))
PREVIOUS = os.path.expanduser('~/.cache/digipi/previous')
VERSION = os.path.expanduser('~/.config/digipi/version')
WANTED = re.compile(r'^[a-z_]+\.py$|^index\.html$|^kiosk\.sh$|^devices\.example\.json$')
LIMIT = 20_000_000
_busy = threading.Lock()
_seen = (0, None)  # when newest() was last asked: GitHub allows 60 unsigned requests an hour


def fetch(url, accept='*/*'):
    request = urllib.request.Request(url, headers={'Accept': accept, 'User-Agent': 'digipi-updater'})
    with urllib.request.urlopen(request, timeout=20) as r:
        data = r.read(LIMIT + 1)
    if len(data) > LIMIT:
        raise OSError('download too large')
    return data


def newest():
    commit = json.loads(fetch(f'https://api.github.com/repos/{REPO}/commits/main', 'application/vnd.github+json'))
    sha = commit['sha']
    if not re.fullmatch(r'[0-9a-f]{40}', sha):
        raise ValueError('unexpected answer from GitHub')
    return sha, commit['commit']['message'].split('\n')[0][:100]


def git(*args, here=HERE):
    return subprocess.run(['git', '-C', here, *args], check=True, timeout=60, capture_output=True, text=True).stdout.strip()


def pull(sha, here=HERE):
    """A git clone is moved forward with git, which refuses rather than overwrite anyone's own changes."""
    git('fetch', '-q', 'origin', here=here)
    changed = git('diff', '--name-only', 'HEAD', sha, here=here).split()
    git('merge', '-q', '--ff-only', sha, here=here)
    return changed


def installed(here=HERE):
    if os.path.isdir(os.path.join(here, '.git')):
        try:
            return git('rev-parse', 'HEAD', here=here)
        except (OSError, subprocess.SubprocessError):
            return ''
    try:
        with open(VERSION) as f:
            return f.read().strip()
    except OSError:
        return ''


def status():
    global _seen
    try:
        if time.time() - _seen[0] > 300:
            _seen = (time.time(), newest())
        sha, subject = _seen[1]
    except (OSError, ValueError, KeyError):
        return {'error': 'The Pi could not reach GitHub.'}
    return {'installed': installed()[:7], 'latest': sha[:7], 'subject': subject, 'available': sha != installed()}


def unpack(archive, into):
    """Only the program's own top-level files, written by name: nothing in the archive chooses a path."""
    with tarfile.open(fileobj=io.BytesIO(archive), mode='r:gz') as tar:
        for member in tar:
            parts = member.name.split('/')
            if len(parts) == 2 and member.isfile() and WANTED.match(parts[1]):
                with open(os.path.join(into, parts[1]), 'wb') as f:
                    f.write(tar.extractfile(member).read())
    names = sorted(os.listdir(into))
    if not {'monitor.py', 'remote.py', 'updater.py', 'index.html'} <= set(names):
        raise ValueError('the download is incomplete')
    return names


def check(folder, names):
    """Run the downloaded version's self-tests before any of it replaces what works."""
    for name in names:
        if name.endswith('.py'):
            subprocess.run([sys.executable, name, '--selftest'], cwd=folder, check=True, timeout=60, capture_output=True)
        elif name.endswith('.sh'):
            subprocess.run(['bash', '-n', name], cwd=folder, check=True, timeout=10, capture_output=True)


def install(source, names, here=HERE, previous=PREVIOUS):
    """Keep the old files, then swap each new one in whole. Returns the names that changed."""
    def read(path):
        try:
            with open(path, 'rb') as f:
                return f.read()
        except FileNotFoundError:
            return None
    changed = [n for n in names if read(os.path.join(source, n)) != read(os.path.join(here, n))]
    if not changed:
        return []
    shutil.rmtree(previous, ignore_errors=True)
    os.makedirs(previous)
    for n in changed:
        if os.path.exists(os.path.join(here, n)):
            shutil.copy2(os.path.join(here, n), previous)
    for n in changed:
        target, part = os.path.join(here, n), os.path.join(here, n + '.new')
        shutil.copyfile(os.path.join(source, n), part)
        if os.path.exists(target):
            shutil.copymode(target, part)
        os.replace(part, target)
    return changed


def update():
    """{'error': why} or {'error': None, 'changed': [...]}; the caller restarts the service."""
    if not _busy.acquire(blocking=False):
        return {'error': 'An update is already running.'}
    try:
        sha, _ = newest()
        with tempfile.TemporaryDirectory() as folder:
            names = unpack(fetch(f'https://codeload.github.com/{REPO}/tar.gz/{sha}'), folder)
            check(folder, names)
            if os.path.isdir(os.path.join(HERE, '.git')):
                try:
                    changed = pull(sha)
                except subprocess.SubprocessError:
                    return {'error': 'git could not fast-forward this copy (local changes?), so nothing was changed.'}
            else:
                changed = install(folder, names)
                os.makedirs(os.path.dirname(VERSION), exist_ok=True)
                with open(VERSION, 'w') as f:
                    f.write(sha + '\n')
        return {'error': None, 'changed': changed}
    except subprocess.SubprocessError:
        return {'error': 'The new version failed its self-test, so nothing was changed.'}
    except (OSError, ValueError, KeyError, tarfile.TarError) as e:
        print(f'update: {e}', file=sys.stderr)
        return {'error': 'The update could not be downloaded or installed.'}
    finally:
        _busy.release()


def selftest():
    def archive(files):
        out = io.BytesIO()
        with tarfile.open(fileobj=out, mode='w:gz') as tar:
            for name, text in files.items():
                info = tarfile.TarInfo(name)
                info.size = len(text)
                tar.addfile(info, io.BytesIO(text))
        return out.getvalue()
    good = {f'r-1/{n}': b'new' for n in ('monitor.py', 'remote.py', 'updater.py', 'index.html')}
    with tempfile.TemporaryDirectory() as top:
        new, here, previous = (os.path.join(top, n) for n in ('new', 'here', 'previous'))
        os.mkdir(new)
        os.mkdir(here)
        with open(os.path.join(here, 'remote.py'), 'wb') as f:
            f.write(b'old')
        names = unpack(archive({**good, 'r-1/../evil.py': b'x', '/etc/x.py': b'x', 'r-1/private/p.py': b'x', 'r-1/.env': b'x'}), new)
        assert names == ['index.html', 'monitor.py', 'remote.py', 'updater.py'] and not os.path.exists(os.path.join(top, 'evil.py'))
        assert install(new, names, here, previous) == names
        assert open(os.path.join(here, 'remote.py'), 'rb').read() == b'new'
        assert open(os.path.join(previous, 'remote.py'), 'rb').read() == b'old'
        assert install(new, names, here, previous) == [] and os.path.exists(os.path.join(previous, 'remote.py'))
        with open(os.path.join(new, 'bad.py'), 'w') as f:
            f.write('raise SystemExit(1)')
        try:
            check(new, ['bad.py'])
            raise AssertionError('accepted a failing version')
        except subprocess.CalledProcessError:
            pass
        empty = os.path.join(top, 'empty')
        os.mkdir(empty)
        try:
            unpack(archive({'r-1/monitor.py': b'x'}), empty)
            raise AssertionError('accepted an incomplete download')
        except ValueError:
            pass
    print('updater selftest ok')


if __name__ == '__main__':
    selftest() if sys.argv[1:] == ['--selftest'] else sys.exit(__doc__)
