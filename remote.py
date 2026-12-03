#!/usr/bin/env python3
"""The service the phone app talks to. Listens on the Pi's Tailscale address only.

    python3 remote.py pair      show a one-time code to type into the app (valid 3 minutes)
    python3 remote.py forget    sign every phone out

Every request needs the token a phone received when it paired. Files are limited to the NAS drives.
"""
import gzip, hashlib, hmac, io, json, mimetypes, os, re, secrets, shutil, subprocess, sys, tempfile, threading, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

import desk_monitor
import display
import home
import printing
import updater
import tv

PORT = 8787
DIR = os.path.expanduser('~/.config/digipi')
TOKENS = os.path.join(DIR, 'remote-tokens.json')  # hashes only
PAIRING = os.path.join(DIR, 'remote-pairing.json')
NAS_ROOT = '/srv/nas'
CODE_SECONDS, CODE_TRIES = 180, 5
THUMBS = os.path.expanduser('~/.cache/digipi/thumbs')  # on the SD card: nothing is ever written to the drives to view them
SIDES = {'small': 320, 'large': 2048}  # a grid tile, or a full screen without sending a whole camera original
_thumbing = threading.Semaphore(3)  # a fanless Pi: two pictures at a time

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
                info = e.stat()
                entries.append({'name': e.name, 'dir': folder, 'size': 0 if folder else info.st_size, 'time': int(info.st_mtime)})
            except OSError:
                continue
    return sorted(entries, key=lambda e: (not e['dir'], e['name'].lower()))[:20000]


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


def byte_range(header, size):
    """(first, last) for one "bytes=a-b" header, or None if it cannot be satisfied."""
    found = re.fullmatch(r'bytes=(\d{0,15})-(\d{0,15})', header)
    if not found or found[1] == found[2] == '':
        return None
    if found[1] == '':  # the last N bytes
        first, last = max(0, size - int(found[2])), size - 1
    else:
        first, last = int(found[1]), min(int(found[2]) if found[2] else size - 1, size - 1)
    return (first, last) if first <= last < size else None


def thumbnail(path, size='small'):
    """A smaller JPEG of a picture on a drive, cached off the drive. FileNotFoundError if none can be made."""
    side = SIDES[size]
    full = resolve(path)
    info = os.stat(full)
    name = f'{full}|{info.st_mtime_ns}|{info.st_size}' + ('' if size == 'small' else f'|{side}')
    cached = os.path.join(THUMBS, digest(name) + '.jpg')  # shortcut: never trimmed; add a cap if the SD card fills
    try:
        with open(cached, 'rb') as f:
            return f.read()
    except OSError:
        pass
    try:
        from PIL import Image, ImageOps
        Image.MAX_IMAGE_PIXELS = 50_000_000
        with _thumbing, Image.open(full) as picture:
            picture.draft('RGB', (side, side))
            small = ImageOps.exif_transpose(picture)
            small.thumbnail((side, side))
            out = io.BytesIO()
            small.convert('RGB').save(out, 'JPEG', quality=80)
    except Exception:  # no PIL, not a picture, or too large: the app shows an icon instead
        raise FileNotFoundError(path)
    try:
        os.makedirs(THUMBS, mode=0o700, exist_ok=True)
        with open(cached, 'wb') as f:
            f.write(out.getvalue())
    except OSError:
        pass
    return out.getvalue()


def copy(source, out, length):
    while length > 0:
        block = source.read(min(length, 1 << 20))
        if not block:
            raise OSError('upload was cut off')
        out.write(block)
        length -= len(block)


class Handler(BaseHTTPRequestHandler):
    protocol_version = 'HTTP/1.1'  # one connection serves many thumbnails; every answer states its length
    timeout = 60

    def reply(self, data, code=200):
        body = json.dumps(data).encode()
        packed = len(body) > 2000 and 'gzip' in self.headers.get('Accept-Encoding', '')
        if packed:
            body = gzip.compress(body, 5)
        self.send_response(code)
        self.send_header('Content-Type', 'application/json')
        if packed:
            self.send_header('Content-Encoding', 'gzip')
        if code >= 400 or self.close_connection:
            self.send_header('Connection', 'close')  # a refused request may have left its body unread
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
        if self.command == 'PUT' or url.path == '/api/print':
            self.close_connection = True  # never reuse a connection that carried a file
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

    def send_file(self, full):
        """The whole file, or the one part a media player asked for."""
        with open(full, 'rb') as f:
            size = os.fstat(f.fileno()).st_size
            wanted = self.headers.get('Range')
            part = byte_range(wanted, size) if wanted else (0, size - 1)
            if part is None:
                self.send_response(416)
                self.send_header('Content-Range', f'bytes */{size}')
                self.send_header('Content-Length', '0')
                return self.end_headers()
            first, last = part
            self.send_response(206 if wanted else 200)
            self.send_header('Content-Type', mimetypes.guess_type(full)[0] or 'application/octet-stream')
            self.send_header('Content-Length', str(last - first + 1))
            self.send_header('Accept-Ranges', 'bytes')
            if wanted:
                self.send_header('Content-Range', f'bytes {first}-{last}/{size}')
            self.end_headers()
            f.seek(first)
            try:
                copy(f, self.wfile, last - first + 1)
            except OSError:
                self.close_connection = True  # the player stopped reading; headers are already sent

    def get(self, path, query):
        if path == '/api/status':
            return self.reply(_status())
        if path in ('/api/fan', '/api/tv', '/api/desk'):
            return self.reply({'/api/fan': home, '/api/tv': tv, '/api/desk': desk_monitor}[path].status())
        if path == '/api/printer':
            return self.reply(printing.status())
        if path == '/api/update':
            return self.reply(updater.status())
        if path == '/api/files':
            return self.reply({'entries': listing(query.get('path', ''))})
        if path == '/api/file':
            return self.send_file(resolve(query['path']))
        if path == '/api/thumb':
            data = thumbnail(query['path'], query.get('size', 'small'))
            self.send_response(200)
            self.send_header('Content-Type', 'image/jpeg')
            self.send_header('Content-Length', str(len(data)))
            self.end_headers()
            return self.wfile.write(data)
        raise FileNotFoundError

    def post(self, path, query):
        if path == '/pair':
            token = pair(self.json_body().get('code', ''))
            if not token:
                time.sleep(1)
                return self.reply({'error': 'Wrong or expired code.'}, 403)
            return self.reply({'token': token})
        if path == '/api/print':
            return self.reply(printing.submit(query, self.rfile, self.length(), copy))
        data = self.json_body()
        if path in ('/api/fan', '/api/tv', '/api/desk'):
            return self.reply({'error': {'/api/fan': home, '/api/tv': tv, '/api/desk': desk_monitor}[path].send(data)})
        if path == '/api/print/cancel':
            return self.reply({'error': printing.cancel(data['job'])})
        if path == '/api/screen':
            return self.reply(display.change({'day': data['day']}))
        if path == '/api/restart':
            if data.get('confirm') is not True:
                raise ValueError
            return self.reply({'error': _restart()})  # restart only: nothing could switch it back on after a shutdown
        if path == '/api/update':
            if data.get('confirm') is not True:
                raise ValueError
            result = updater.update()
            self.reply(result)
            if result.get('changed'):  # let the answer leave before this process is replaced
                threading.Timer(2, subprocess.run, [['systemctl', '--user', 'restart', '--no-block', 'digipi-monitor']]).start()
            return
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

            def part(wanted, path='usb1/f.txt'):
                request = urllib.request.Request(f'{base}/api/file?path={path}', headers={'Authorization': good, 'Range': wanted})
                try:
                    with urllib.request.urlopen(request, timeout=10) as r:
                        return r.status, r.read()
                except HTTPError as e:
                    return e.code, e.read()
            assert part('bytes=1-3') == (206, b'ell') and part('bytes=2-') == (206, b'llo') and part('bytes=-2') == (206, b'lo')
            assert part('bytes=3-999') == (206, b'lo')
            for bad in ('bytes=9-', 'bytes=3-1', 'bytes=-', 'items=0-1', 'bytes=0-1,3-4'):
                assert part(bad)[0] == 416, bad
            assert part('bytes=0-1', 'usb1/../cfg/t.json')[0] == 400
            assert call('/api/thumb?path=usb1/f.txt', good)[0] == 404
            assert call('/api/thumb?path=usb1/f.txt&size=huge', good)[0] == 400
            import http.client
            line = http.client.HTTPConnection('127.0.0.1', server.server_port, timeout=10)
            for n in range(300):
                open(os.path.join(share, f'many-{n:03}'), 'w').close()
            socks = []
            for _ in range(2):
                line.request('GET', '/api/files?path=usb1', headers={'Authorization': good, 'Accept-Encoding': 'gzip'})
                answer = line.getresponse()
                assert answer.getheader('Content-Encoding') == 'gzip' and b'many-299' in gzip.decompress(answer.read())
                socks.append(line.sock)
            assert socks[0] is socks[1] is not None, 'connection not reused'
            line.request('POST', '/api/mkdir', b'{}', {})
            answer = line.getresponse()
            assert answer.status == 401 and answer.getheader('Connection') == 'close' and answer.read()
            line.close()
            assert call('/api/thumb?path=usb1/../cfg/t.json', good)[0] == 400
            assert call('/api/file?path=usb1/../cfg/t.json', good)[0] == 400
            assert call('/api/file?path=usb1/new.txt', good, 'PUT', b'data')[0] == 200
            assert call('/api/file?path=usb1/new.txt', good, 'PUT', b'data')[0] == 409
            assert call('/api/restart', good, 'POST', b'{}')[0] == 400
            assert call('/api/update', good, 'POST', b'{}')[0] == 400 and call('/api/update', method='POST', body=b'{}')[0] == 401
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
