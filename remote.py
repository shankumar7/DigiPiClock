#!/usr/bin/env python3
"""The service the phone app talks to. Listens on the Pi's Tailscale address only.

    python3 remote.py pair      show a one-time code to type into the app (valid 3 minutes)
    python3 remote.py forget    sign every phone out

Every request needs the token a phone received when it paired. Files are limited to the NAS drives.
"""
import hashlib, hmac, json, os, secrets, shutil, subprocess, sys, tempfile, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

import desk_monitor
import display
import home
import tv

PORT = 8787
DIR = os.path.expanduser('~/.config/digipi')
TOKENS = os.path.join(DIR, 'remote-tokens.json')  # hashes only
PAIRING = os.path.join(DIR, 'remote-pairing.json')
NAS_ROOT = '/srv/nas'
QUEUE = 'DigiPi'
PRINTABLE = ('.pdf', '.jpg', '.jpeg', '.png', '.txt')
PRINT_LIMIT = 50 * 1024 * 1024
CODE_SECONDS, CODE_TRIES = 180, 5

_status = lambda: {}
_restart = lambda: 'Restart is not available.'


def load(path, default):
    try:
        with open(path) as f:
            return json.load(f)
    except (OSError, ValueError):
        return default


def save(path, data):
    os.makedirs(DIR, mode=0o700, exist_ok=True)
    with os.fdopen(os.open(path + '.new', os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600), 'w') as f:
        json.dump(data, f)
    os.replace(path + '.new', path)


def digest(text):
    return hashlib.sha256(text.encode()).hexdigest()


def new_code(now=None):
    code = f'{secrets.randbelow(10 ** 8):08d}'
    save(PAIRING, {'code': digest(code), 'until': (now or time.time()) + CODE_SECONDS, 'tries': CODE_TRIES})
    return code


def pair(code, now=None):
    """A new token for a correct, unexpired code; None otherwise. A code works once."""
    waiting = load(PAIRING, None)
    if not waiting or (now or time.time()) > waiting['until'] or waiting['tries'] <= 0:
        return None
    if not hmac.compare_digest(waiting['code'], digest(str(code))):
        waiting['tries'] -= 1
        save(PAIRING, waiting)
        return None
    os.remove(PAIRING)
    token = secrets.token_urlsafe(32)
    save(TOKENS, (load(TOKENS, []) + [digest(token)])[-5:])
    return token


def allowed(header):
    if not header or not header.startswith('Bearer '):
        return False
    given = digest(header[7:])
    return any(hmac.compare_digest(given, known) for known in load(TOKENS, []))


def shares(mounted=os.path.ismount):
    try:
        return sorted(n for n in os.listdir(NAS_ROOT) if mounted(os.path.join(NAS_ROOT, n)))
    except OSError:
        return []


def resolve(path, mounted=os.path.ismount):
    """"share/folder/file" -> a real path inside a mounted share, or ValueError."""
    parts = [p for p in str(path).split('/') if p]
    if not parts or any(p in ('.', '..') or '\0' in p for p in parts) or parts[0] not in shares(mounted):
        raise ValueError(path)
    root = os.path.realpath(os.path.join(NAS_ROOT, parts[0]))
    full = os.path.realpath(os.path.join(root, *parts[1:]))
    if full != root and not full.startswith(root + os.sep):  # a link pointing outside the share
        raise ValueError(path)
    return full


def listing(path):
    if not path.strip('/'):
        return [{'name': n, 'dir': True, 'size': 0} for n in shares()]
    entries = []
    with os.scandir(resolve(path)) as found:
        for e in found:
            if e.name.startswith('.'):
                continue
            try:
                folder = e.is_dir()
                entries.append({'name': e.name, 'dir': folder, 'size': 0 if folder else e.stat().st_size})
            except OSError:
                continue
    return sorted(entries, key=lambda e: (not e['dir'], e['name'].lower()))[:2000]


def store(path, source, length):
    """Write an upload next to its destination, then name it. Never overwrites."""
    target = resolve(path)
    if os.path.exists(target):
        raise FileExistsError(path)
    if shutil.disk_usage(os.path.dirname(target)).free < length:
        raise OSError('not enough space')
    handle, part = tempfile.mkstemp(prefix='.upload-', dir=os.path.dirname(target))
    try:
        with os.fdopen(handle, 'wb') as out:
            copy(source, out, length)
        if os.path.exists(target):
            raise FileExistsError(path)
        os.rename(part, target)
    finally:
        if os.path.exists(part):
            os.remove(part)


def copy(source, out, length):
    while length > 0:
        block = source.read(min(length, 1 << 20))
        if not block:
            raise OSError('upload was cut off')
        out.write(block)
        length -= len(block)


def print_file(name, source, length, copies, gray, run=subprocess.run):
    """None on success, else a message."""
    extension = os.path.splitext(name)[1].lower()
    if extension not in PRINTABLE:
        return 'Only PDF, JPG, PNG and text files can be printed.'
    if not 0 < length <= PRINT_LIMIT:
        return 'The file is empty or larger than 50 MB.'
    with tempfile.NamedTemporaryFile(suffix=extension) as f:
        copy(source, f, length)
        f.flush()
        command = ['lp', '-d', QUEUE, '-n', str(min(10, max(1, copies))), '-o', 'fit-to-page',
                   '-t', os.path.basename(name)[:80]]
        if gray:
            command += ['-o', 'print-color-mode=monochrome']
        try:
            done = run(command + ['--', f.name], capture_output=True, text=True, timeout=60)
        except (OSError, subprocess.SubprocessError):
            return 'Printing is not set up on the Pi.'
    return None if done.returncode == 0 else 'The Pi could not queue the job. Check the printer.'


class Handler(BaseHTTPRequestHandler):
    timeout = 60

    def reply(self, data, code=200):
        body = json.dumps(data).encode()
        self.send_response(code)
        self.send_header('Content-Type', 'application/json')
        self.send_header('Content-Length', str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def length(self):
        n = int(self.headers.get('Content-Length', 0))
        if n < 0:
            raise ValueError
        return n

    def json_body(self):
        n = self.length()
        if not 0 < n <= 4000:
            raise ValueError
        data = json.loads(self.rfile.read(n))
        if not isinstance(data, dict):
            raise ValueError
        return data

    def handle_request_safely(self, work):
        url = urlparse(self.path)
        query = {k: v[0] for k, v in parse_qs(url.query).items()}
        try:
            if url.path != '/pair' and not allowed(self.headers.get('Authorization')):
                time.sleep(1)  # slows down guessing
                return self.reply({'error': 'Pair this phone first.'}, 401)
            work(url.path, query)
        except (ValueError, KeyError, TypeError):
            self.reply({'error': 'That request is not allowed.'}, 400)
        except FileExistsError:
            self.reply({'error': 'A file with that name already exists.'}, 409)
        except FileNotFoundError:
            self.reply({'error': 'Not found.'}, 404)
        except (BrokenPipeError, ConnectionResetError):
            pass
        except OSError as e:
            self.reply({'error': f'The Pi could not do that: {e.strerror or e}'}, 500)

    def do_GET(self):
        self.handle_request_safely(self.get)

    def do_POST(self):
        self.handle_request_safely(self.post)

    def do_PUT(self):
        self.handle_request_safely(self.put)

    def get(self, path, query):
        if path == '/api/status':
            return self.reply(_status())
        if path in ('/api/fan', '/api/tv', '/api/desk'):
            return self.reply({'/api/fan': home, '/api/tv': tv, '/api/desk': desk_monitor}[path].status())
        if path == '/api/files':
            return self.reply({'entries': listing(query.get('path', ''))})
        if path == '/api/file':
            full = resolve(query['path'])
            with open(full, 'rb') as f:
                size = os.fstat(f.fileno()).st_size
                self.send_response(200)
                self.send_header('Content-Type', 'application/octet-stream')
                self.send_header('Content-Length', str(size))
                self.end_headers()
                shutil.copyfileobj(f, self.wfile, 1 << 20)
            return None
        raise FileNotFoundError

    def post(self, path, query):
        if path == '/pair':
            token = pair(self.json_body().get('code', ''))
            if not token:
                time.sleep(1)
                return self.reply({'error': 'Wrong or expired code.'}, 403)
            return self.reply({'token': token})
        if path == '/api/print':
            error = print_file(query['name'], self.rfile, self.length(), int(query.get('copies', 1)), query.get('gray') == '1')
            return self.reply({'error': error})
        data = self.json_body()
        if path in ('/api/fan', '/api/tv', '/api/desk'):
            return self.reply({'error': {'/api/fan': home, '/api/tv': tv, '/api/desk': desk_monitor}[path].send(data)})
        if path == '/api/screen':
            return self.reply(display.change({'day': data['day']}))
        if path == '/api/restart':
            if data.get('confirm') is not True:
                raise ValueError
            return self.reply({'error': _restart()})  # restart only: nothing could switch it back on after a shutdown
        if path == '/api/mkdir':
            os.mkdir(resolve(data['path']))
            return self.reply({'error': None})
        raise FileNotFoundError

    def put(self, path, query):
        if path != '/api/file':
            raise FileNotFoundError
        store(query['path'], self.rfile, self.length())
        self.reply({'error': None})

    def log_message(self, *args):
        pass


def tailscale_address(run=subprocess.run):
    try:
        out = run(['tailscale', 'ip', '-4'], capture_output=True, text=True, timeout=5).stdout.split()
    except (OSError, subprocess.SubprocessError):
        return None
    return out[0] if out and out[0].startswith('100.') else None


def run(status, restart):
    """Thread for monitor.py. Never listens on any other address."""
    global _status, _restart
    _status, _restart = status, restart
    while True:
        address = tailscale_address()
        if address:
            try:
                ThreadingHTTPServer((address, PORT), Handler).serve_forever()
            except OSError as e:
                print(f'remote: {e}', file=sys.stderr)
        time.sleep(30)


def selftest():
    import io, threading, urllib.request
    from urllib.error import HTTPError
    global DIR, TOKENS, PAIRING, NAS_ROOT
    saved = DIR, TOKENS, PAIRING, NAS_ROOT
    with tempfile.TemporaryDirectory() as top:
        DIR, NAS_ROOT = os.path.join(top, 'cfg'), os.path.join(top, 'nas')
        TOKENS, PAIRING = os.path.join(DIR, 't.json'), os.path.join(DIR, 'p.json')
        share = os.path.join(NAS_ROOT, 'usb1')
        os.makedirs(share)
        os.symlink(top, os.path.join(share, 'escape'))
        yes = lambda p: True
        real_mounted, os.path.ismount = os.path.ismount, yes
        global shares
        real_shares, shares = shares, lambda mounted=None: ['usb1']
        try:
            assert resolve('usb1/a').endswith('usb1/a')
            for bad in ('', 'usb2/a', 'usb1/../cfg', 'usb1/escape/x', '/etc/passwd', 'usb1/a\0b'):
                try:
                    resolve(bad)
                    raise AssertionError(bad)
                except ValueError:
                    pass
            code = new_code(now=1000)
            assert pair('0' * 8 if code != '0' * 8 else '1' * 8, now=1001) is None
            assert pair(code, now=1000 + CODE_SECONDS + 1) is None
            code = new_code()
            token = pair(code)
            assert token and pair(code) is None and allowed('Bearer ' + token) and not allowed('Bearer x') and not allowed(None)
            for _ in range(CODE_TRIES):
                code = new_code() if _ == 0 else code
                pair('wrong')
            assert pair(code) is None, 'locked after too many tries'
            store('usb1/f.txt', io.BytesIO(b'hello'), 5)
            try:
                store('usb1/f.txt', io.BytesIO(b'other'), 5)
                raise AssertionError('overwrote')
            except FileExistsError:
                pass
            try:
                store('usb1/short', io.BytesIO(b'ab'), 5)
                raise AssertionError('kept a cut-off upload')
            except OSError:
                pass
            assert sorted(os.listdir(share)) == ['escape', 'f.txt']
            sent = []
            ok = lambda cmd, **kw: sent.append(cmd) or subprocess.CompletedProcess(cmd, 0)
            assert print_file('a.pdf', io.BytesIO(b'x'), 1, 99, True, ok) is None and sent[0][:5] == ['lp', '-d', QUEUE, '-n', '10']
            assert print_file('a.exe', io.BytesIO(b'x'), 1, 1, False, ok) and len(sent) == 1
            server = ThreadingHTTPServer(('127.0.0.1', 0), Handler)
            threading.Thread(target=server.serve_forever, daemon=True).start()
            base = f'http://127.0.0.1:{server.server_port}'

            def call(path, auth=None, method='GET', body=None):
                request = urllib.request.Request(base + path, body, {'Authorization': auth} if auth else {}, method=method)
                try:
                    with urllib.request.urlopen(request, timeout=10) as r:
                        return r.status, r.read()
                except HTTPError as e:
                    return e.code, e.read()
            good = 'Bearer ' + token
            assert call('/api/files?path=usb1')[0] == 401
            assert b'f.txt' in call('/api/files?path=usb1', good)[1]
            assert call('/api/file?path=usb1/f.txt', good) == (200, b'hello')
            assert call('/api/file?path=usb1/../cfg/t.json', good)[0] == 400
            assert call('/api/file?path=usb1/new.txt', good, 'PUT', b'data')[0] == 200
            assert call('/api/file?path=usb1/new.txt', good, 'PUT', b'data')[0] == 409
            assert call('/api/restart', good, 'POST', b'{}')[0] == 400
            server.shutdown()
        finally:
            os.path.ismount, shares = real_mounted, real_shares
            DIR, TOKENS, PAIRING, NAS_ROOT = saved
    print('remote selftest ok')


if __name__ == '__main__':
    if sys.argv[1:] == ['pair']:
        address = tailscale_address()
        if not address:
            sys.exit('Tailscale is not connected on this Pi.')
        print(f'In the app enter\n  Address: {address}\n  Code:    {new_code()}\nThe code works once, for 3 minutes.')
    elif sys.argv[1:] == ['forget']:
        save(TOKENS, [])
        print('Every phone is signed out.')
    elif sys.argv[1:] == ['--selftest']:
        selftest()
    else:
        sys.exit(__doc__)
