#!/usr/bin/env python3
"""The service the phone app talks to. Listens on the Pi's Tailscale address only.

    python3 remote.py pair      show a one-time code to type into the app (valid 3 minutes)
    python3 remote.py forget    sign every phone out

Every request needs the token a phone received when it paired. Files are limited to the NAS drives.
"""
import gzip, hashlib, hmac, io, json, mimetypes, os, re, secrets, shutil, subprocess, sys, tempfile, threading, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

import cast
import leetcode
import theme
import desk_monitor
import display
import home
import namer
import nastools
import presence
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
TRASH = '.digipi-trash'  # on each drive: deleting is a rename, so it is instant and can be undone
SIDES = {'small': 320, 'large': 2048}  # a grid tile, or a full screen without sending a whole camera original
_naming = threading.Lock()
_thumbing = threading.Semaphore(3)  # a fanless Pi: two pictures at a time

RING_HOLD, RING_FRESH, RING_ANSWER = 240, 120, 10  # seconds
_ringing = threading.Condition()
_ring = {'count': int(time.time()), 'at': -1e9, 'heard': 0}  # the count only grows, also across restarts

_status = lambda: {}
_restart = lambda: 'Restart is not available.'


def ring(wait=RING_ANSWER):
    """Find my phone. None once a phone says it is ringing, else what to tell whoever tapped."""
    if presence.state() == 'away':  # only ever at home; 'unset' means the Pi cannot tell, so it tries
        return 'Your phone is not on the home Wi-Fi.'
    with _ringing:
        _ring['count'] += 1
        _ring['at'] = time.monotonic()
        mine = _ring['count']
        _ringing.notify_all()
        if _ringing.wait_for(lambda: _ring['heard'] >= mine, wait):
            return None
    return 'No phone answered. Check it is on Wi-Fi, with Tailscale on and ringing allowed in the app.'


def await_ring(since, hold=RING_HOLD):
    """The phone waits here for the next tap. Without `since` it only learns where the count stands."""
    with _ringing:
        if since is not None:
            _ringing.wait_for(lambda: _ring['count'] != since, hold)
        due = since is not None and _ring['count'] > since and time.monotonic() - _ring['at'] < RING_FRESH
        return {'count': _ring['count'], 'ring': due}


def heard(count):
    """The phone's own word that it is ringing. An answer sent down a dead connection proves nothing."""
    with _ringing:
        _ring['heard'] = max(_ring['heard'], min(count, _ring['count']))
        _ringing.notify_all()
        return {'count': _ring['count']}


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


_pairing = threading.Lock()


def pair(code, now=None):
    with _pairing:  # parallel guesses must not share one "try"
        return _pair(code, now)


def _pair(code, now):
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


def outside_trash(full):
    """Nothing is written into a recycle bin except by deleting."""
    if TRASH in full.split(os.sep):
        raise ValueError(full)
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
    target = outside_trash(resolve(path))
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


_changing = threading.Lock()  # one change to the drives at a time


# A resumable upload keeps what arrived in a hidden part file, named after the file's name and size.
# The phone compares the part's checksum with its own file before adding to it.
PART = re.compile(r'\.upload-[0-9a-f]{40}\.part')
PART_DAYS = 7
_uploading = set()


class Busy(Exception):
    pass


def part_of(path, total):
    target = outside_trash(resolve(path))
    if os.path.lexists(target):
        raise FileExistsError(path)
    key = hashlib.sha1(f'{os.path.basename(target)}|{total}'.encode('utf-8', 'surrogateescape')).hexdigest()
    return target, os.path.join(os.path.dirname(target), f'.upload-{key}.part')


def upload_state(path, total):
    """How much of this upload is already here, and the checksum of that much."""
    part = part_of(path, total)[1]
    there = os.path.isfile(part) and not os.path.islink(part)
    # said here, because a refusal in the middle of sending often never reaches the phone
    if shutil.disk_usage(os.path.dirname(part)).free < total - (os.path.getsize(part) if there else 0):
        raise OSError('not enough space')
    if not there:
        return {'have': 0}
    sha, have = hashlib.sha1(), 0
    with open(part, 'rb') as f:
        for block in iter(lambda: f.read(1 << 20), b''):
            sha.update(block)
            have += len(block)
    return {'have': have, 'sha1': sha.hexdigest()}


def sweep(folder, now=None):
    """Removes this service's own abandoned part files, nothing else."""
    with os.scandir(folder) as found:
        for e in found:
            try:
                if (PART.fullmatch(e.name) and e.is_file(follow_symlinks=False) and e.path not in _uploading
                        and (now or time.time()) - e.stat().st_mtime > PART_DAYS * 86400):
                    os.remove(e.path)
            except OSError:
                continue


def resume(path, source, length, offset, total):
    """Adds the rest of an upload to its part file; names it once complete. Never overwrites."""
    if not 0 <= offset <= total or offset + length != total:
        raise ValueError
    target, part = part_of(path, total)
    with _changing:
        if part in _uploading:
            raise Busy
        _uploading.add(part)
    try:
        sweep(os.path.dirname(part))
        handle = os.open(part, os.O_WRONLY | os.O_CREAT | os.O_NOFOLLOW, 0o600)
        with os.fdopen(handle, 'wb') as out:
            if offset and offset != os.fstat(handle).st_size:
                raise Busy  # it changed since the phone asked: ask again
            out.truncate(offset)
            if shutil.disk_usage(os.path.dirname(part)).free < length:
                raise OSError('not enough space')
            out.seek(offset)
            copy(source, out, length)
        with _changing:
            if os.path.lexists(target):
                raise FileExistsError(path)
            os.rename(part, target)
    finally:
        _uploading.discard(part)


job = {'running': False}  # the copy in progress, or how the last one ended


def entry(path):
    """The item itself, for changing it. Its last part is not followed: a link is acted on, never its target."""
    parts = [p for p in str(path).split('/') if p]
    if len(parts) < 2 or parts[-1] in ('.', '..') or TRASH in parts:  # a drive itself is never changed
        raise ValueError(path)
    full = os.path.join(resolve('/'.join(parts[:-1])), parts[-1])
    if '\0' in full or not os.path.lexists(full):
        raise FileNotFoundError(path)
    return full


def folder_at(path):
    full = resolve(path)
    if TRASH in str(path).split('/') or not os.path.isdir(outside_trash(full)):
        raise ValueError(path)
    return full


def vacant(folder, name):
    """folder/name, only if nothing is there. shortcut: a Samba user could create it in between."""
    if not isinstance(name, str) or not name or name.startswith('.') or '/' in name or '\0' in name:
        raise ValueError(name)
    target = os.path.join(folder, name)
    if os.path.lexists(target):  # os.rename would silently replace it
        raise FileExistsError(name)
    return target


def share_of(path):
    return str(path).strip('/').split('/')[0]


def rename(path, name):
    with _changing:
        full = entry(path)
        os.rename(full, vacant(os.path.dirname(full), name))


def move(path, to):
    """Within one drive only, so nothing is ever copied and then deleted."""
    if share_of(path) != share_of(to):
        raise OSError('moving works within one drive. Use Copy, then delete the original')
    with _changing:
        full, folder = entry(path), folder_at(to)
        if folder == full or folder.startswith(full + os.sep):
            raise OSError('a folder cannot be moved into itself')
        os.rename(full, vacant(folder, os.path.basename(full)))


def tree_size(full):
    if os.path.islink(full) or not os.path.isdir(full):
        return os.lstat(full).st_size
    return sum(os.lstat(os.path.join(top, n)).st_size for top, _, names in os.walk(full) for n in names)


# shortcut: a restart during a copy leaves a hidden .copy-* folder using space; sweep them if that ever happens
def copy_into(path, to, background=True):
    """Copies a file or folder, to this drive or the other. Appears under its name only once complete."""
    full, folder = entry(path), folder_at(to)
    if folder == full or folder.startswith(full + os.sep):
        raise OSError('a folder cannot be copied into itself')
    name = os.path.basename(full)
    vacant(folder, name)
    total = tree_size(full)
    if shutil.disk_usage(folder).free < total:
        raise OSError('not enough space')
    with _changing:
        if job['running']:
            raise OSError('the Pi is still busy copying or compressing')
        job.clear()
        job.update(running=True, name=name, to=to, done=0, total=total, error=None)

    def one(source, target):
        shutil.copy2(source, target)
        job['done'] += os.path.getsize(target)

    def work():
        part = None
        try:
            part = tempfile.mkdtemp(prefix='.copy-', dir=folder)
            made = os.path.join(part, name)
            if os.path.islink(full):
                os.symlink(os.readlink(full), made)
            elif os.path.isdir(full):
                shutil.copytree(full, made, symlinks=True, copy_function=one)
            else:
                one(full, made)
            with _changing:
                os.rename(made, vacant(folder, name))
        except (OSError, ValueError, shutil.Error) as e:
            if isinstance(e, shutil.Error):
                job['error'] = f'{len(e.args[0])} files could not be read; nothing was copied'
            else:
                job['error'] = getattr(e, 'strerror', None) or str(e) or 'the copy failed'
        finally:
            if part:
                shutil.rmtree(part, ignore_errors=True)  # our own half-made copy only
            job['running'] = False

    if background:
        threading.Thread(target=work, daemon=True).start()
    else:
        work()


def start_job(name, to, folder, make, background):
    """One long change at a time: make(temporary folder) builds something, which then appears under `name` in folder."""
    with _changing:
        if job['running']:
            raise OSError('the Pi is still busy copying or compressing')
        job.clear()
        job.update(running=True, name=name, to=to, done=0, total=0, error=None)

    def work():
        part = None
        try:
            part = tempfile.mkdtemp(prefix='.copy-', dir=folder)
            made = make(part)
            with _changing:
                os.rename(made, vacant(folder, name))
        except (OSError, ValueError) as e:
            job['error'] = getattr(e, 'strerror', None) or str(e) or 'it failed'
        finally:
            if part:
                shutil.rmtree(part, ignore_errors=True)  # our own half-made work only
            job['running'] = False

    if background:
        threading.Thread(target=work, daemon=True).start()
    else:
        work()


def compress(folder, names, name, background=True):
    """folder/name.zip from some of what is in folder."""
    where = folder_at(folder)
    if not isinstance(names, list) or not names or not isinstance(name, str):
        raise ValueError(names)
    for n in names:
        if not isinstance(n, str) or '/' in n:
            raise ValueError(n)
    sources = [entry(folder + '/' + n) for n in names]
    name = name if name.lower().endswith('.zip') else name + '.zip'
    vacant(where, name)

    def make(part):
        made = os.path.join(part, name)
        nastools.pack(sources, made, job)
        return made
    start_job(name, folder, where, make, background)


def extract(path, background=True):
    """A zip into a new folder beside it, named after it. Never into a folder that already exists."""
    full = entry(path)
    if os.path.islink(full) or not os.path.isfile(full) or not full.lower().endswith('.zip'):
        raise ValueError(path)
    where = os.path.dirname(full)
    name = os.path.basename(full)[:-4].strip().lstrip('.') or 'Unzipped'
    vacant(where, name)

    def make(part):
        made = os.path.join(part, name)
        os.mkdir(made)
        nastools.unpack(full, made, job)
        return made
    start_job(name, path.rsplit('/', 1)[0], where, make, background)


scan = {'running': False}  # looking for identical files only reads, so it does not hold up copies


def find_duplicates(path, background=True):
    where = folder_at(path)
    with _changing:
        if scan['running']:
            raise OSError('a search for duplicates is already running')
        scan.clear()
        scan.update(running=True, path=path, done=0, total=0, error=None)

    def work():
        try:
            nastools.duplicates(where, scan)
        except OSError as e:
            scan['error'] = e.strerror or str(e)
        finally:
            scan['running'] = False

    if background:
        threading.Thread(target=work, daemon=True).start()
    else:
        work()


def trash(path):
    with _changing:
        full = entry(path)
        root = resolve(share_of(path))
        if os.path.islink(os.path.join(root, TRASH)):
            raise OSError('the recycle bin on this drive is a link; nothing was deleted')
        box = os.path.join(root, TRASH, f'{int(time.time())}-{secrets.token_hex(4)}')
        os.makedirs(os.path.join(box, 'files'))
        with open(os.path.join(box, 'info.json'), 'w') as f:
            json.dump({'from': os.path.relpath(full, root), 'size': tree_size(full), 'dir': os.path.isdir(full)}, f)
        try:
            os.rename(full, os.path.join(box, 'files', os.path.basename(full)))
        except OSError:
            shutil.rmtree(box, ignore_errors=True)
            raise


def trashed():
    found = []
    for share in shares():
        top = os.path.join(NAS_ROOT, share, TRASH)
        if os.path.islink(top) or not os.path.isdir(top):
            continue
        for box in os.listdir(top):
            if not re.fullmatch(r'\d+-[0-9a-f]{8}', box):
                continue
            try:  # one damaged note must not hide everything else
                info = load(os.path.join(top, box, 'info.json'), None)
                found.append({'id': f'{share}/{box}', 'path': f"{share}/{info['from']}", 'dir': bool(info['dir']),
                              'size': int(info['size']), 'time': int(box.split('-')[0])})
            except (KeyError, TypeError, ValueError):
                continue
    return sorted(found, key=lambda e: -e['time'])


def box_at(ident):
    share, _, box = str(ident).partition('/')
    if share not in shares() or not re.fullmatch(r'\d+-[0-9a-f]{8}', box):
        raise ValueError(ident)
    full = os.path.join(resolve(share), TRASH, box)
    if os.path.islink(os.path.dirname(full)) or not os.path.isdir(full):
        raise FileNotFoundError(ident)
    return share, full


def restore(ident):
    with _changing:
        share, box = box_at(ident)
        info = load(os.path.join(box, 'info.json'), None)
        if not info:
            raise FileNotFoundError(ident)
        parent, name = os.path.split(info['from'])
        folder = resolve(f'{share}/{parent}')
        os.makedirs(folder, exist_ok=True)  # the folder it came from may be gone too
        os.rename(os.path.join(box, 'files', name), vacant(folder, name))
        shutil.rmtree(box)


def erase(ident=None):
    """Permanent. One item in the trash, or all of it."""
    with _changing:
        for found in [ident] if ident else [e['id'] for e in trashed()]:
            shutil.rmtree(box_at(found)[1])


def suggest(data):
    """A suggested name for one file. Renaming stays a separate request that the phone's owner makes."""
    path = data['path']
    full = entry(path)
    if os.path.islink(full) or not os.path.isfile(full):
        raise ValueError(path)
    if not _naming.acquire(timeout=5):
        return {'name': None, 'note': 'The Pi is still naming another file.'}
    try:
        return namer.suggest(full, data.get('look') is True, lambda: thumbnail(path, 'large'))
    finally:
        _naming.release()


def casting(data):
    if data['action'] == 'play':
        path = data['path']
        cast.play(outside_trash(resolve(path)))
    else:
        cast.control(data['action'], data.get('value'))
    return {'error': None}


def manage(data):
    action = data['action']
    if action == 'rename':
        rename(data['path'], data['name'])
    elif action == 'move':
        move(data['path'], data['to'])
    elif action == 'copy':
        copy_into(data['path'], data['to'])
    elif action == 'zip':
        compress(data['folder'], data['names'], data['name'])
    elif action == 'unzip':
        extract(data['path'])
    elif action == 'duplicates':
        find_duplicates(data['path'])
    elif action == 'trash':
        trash(data['path'])
    elif action == 'restore':
        restore(data['id'])
    elif action == 'erase':
        if data.get('confirm') is not True:
            raise ValueError
        erase(data.get('id'))
    else:
        raise ValueError(action)
    return {'error': None}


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

    def json_body(self, limit=4000):
        n = self.length()
        if not 0 < n <= limit:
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
            if url.path == '/hook/leetcode' and self.command == 'POST':  # its own key, which opens nothing else
                if not leetcode.hook_ok(self.headers.get('Authorization')):
                    time.sleep(1)
                    return self.reply({'error': 'Not allowed.'}, 401)
                return self.reply(leetcode.refresh())
            if url.path != '/pair' and not allowed(self.headers.get('Authorization')):
                time.sleep(1)  # slows down guessing
                return self.reply({'error': 'Pair this phone first.'}, 401)
            work(url.path, query)
        except (ValueError, KeyError, TypeError):
            self.reply({'error': 'That request is not allowed.'}, 400)
        except Busy:
            self.reply({'error': 'This file is still uploading.'}, 423)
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
            return self.reply(printing.status(query.get('queue')))
        if path == '/api/printers':
            return self.reply({'printers': printing.printers()})
        if path == '/api/printers/find':
            return self.reply(printing.found())
        if path == '/api/update':
            return self.reply(updater.status())
        if path == '/api/screen':
            return self.reply(display.apply())
        if path == '/api/trash':
            return self.reply({'entries': trashed()})
        if path == '/api/cast':
            return self.reply(cast.status())
        if path == '/api/ring':
            if 'heard' in query:
                return self.reply(heard(int(query['heard'])))
            return self.reply(await_ring(int(query['since']) if 'since' in query else None))
        if path == '/api/leetcode':
            return self.reply(leetcode.state())
        if path == '/api/duplicates':
            return self.reply(dict(scan))
        if path == '/api/job':
            return self.reply(dict(job))
        if path == '/api/files':
            return self.reply({'entries': listing(query.get('path', ''))})
        if path == '/api/upload':
            return self.reply(upload_state(query['path'], int(query['total'])))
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
        data = self.json_body(100_000 if path == '/api/manage' else 4000)  # zipping many files names them all
        if path in ('/api/fan', '/api/tv', '/api/desk'):
            return self.reply({'error': {'/api/fan': home, '/api/tv': tv, '/api/desk': desk_monitor}[path].send(data)})
        if path == '/api/theme':
            return self.reply(theme.save(data))
        if path == '/api/print/cancel':
            return self.reply({'error': printing.cancel(data['job'], data.get('queue'))})
        if path == '/api/printers/find':
            return self.reply(printing.find())
        if path == '/api/printers/add':
            return self.reply({'error': printing.add(data['id'], data['name'])})
        if path == '/api/screen':
            return self.reply(display.change(data))  # display.clean refuses anything but its own settings
        if path == '/api/cast':
            return self.reply(casting(data))
        if path == '/api/suggest':
            return self.reply(suggest(data))
        if path == '/api/manage':
            return self.reply(manage(data))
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
            os.mkdir(outside_trash(resolve(data['path'])))
            return self.reply({'error': None})
        raise FileNotFoundError

    def put(self, path, query):
        if path == '/api/mirror':  # the answer goes first; the screen's video then follows until either side closes
            def accept():
                self.send_response(200)
                self.send_header('Connection', 'close')
                self.end_headers()
                self.wfile.flush()
            return cast.mirror(self.rfile.read1, accept)
        if path != '/api/file':
            raise FileNotFoundError
        if 'total' in query:
            resume(query['path'], self.rfile, self.length(), int(query['offset']), int(query['total']))
        else:  # app 1.5 and older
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
            assert call('/api/ring')[0] == 401
            real_state, presence.state = presence.state, lambda: 'away'
            assert 'home Wi-Fi' in ring(wait=0)
            presence.state = lambda: 'home'
            start = json.loads(call('/api/ring', good)[1])
            assert start['ring'] is False and ring(wait=0).startswith('No phone')
            assert json.loads(call(f'/api/ring?since={start["count"]}', good)[1])['ring'] is True  # tapped while reconnecting
            now = await_ring(None)['count']
            assert await_ring(now, hold=0) == {'count': now, 'ring': False}

            def phone(confirms):
                reply = await_ring(await_ring(None)['count'], hold=5)
                if confirms and reply['ring']:
                    assert call(f'/api/ring?heard={reply["count"]}', good)[0] == 200
            for confirms in (False, True):  # a dead connection takes the answer but never confirms
                waiting = threading.Thread(target=phone, args=(confirms,))
                waiting.start()
                time.sleep(0.2)
                assert (ring(wait=1) is None) is confirms
                waiting.join()
            _ring['at'] -= RING_FRESH + 1
            assert await_ring(now, hold=0)['ring'] is False  # an old tap never rings later
            presence.state = real_state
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
            assert call('/api/cast')[0] == 401 and call('/api/mirror', method='PUT', body=b'x')[0] == 401
            assert json.loads(call('/api/cast', good)[1])['playing'] is False
            for bad in ({'action': 'play', 'path': 'usb1/../cfg/t.json'}, {'action': 'play', 'path': 'usb1/f.txt'}):
                assert call('/api/cast', good, 'POST', json.dumps(bad).encode())[0] == 400
            assert call('/api/suggest', method='POST', body=b'{"path": "usb1/f.txt"}')[0] == 401
            for bad in ('usb1', 'usb1/../cfg/t.json', 'usb1/escape'):
                assert call('/api/suggest', good, 'POST', json.dumps({'path': bad}).encode())[0] == 400
            assert call('/api/update', good, 'POST', b'{}')[0] == 400 and call('/api/update', method='POST', body=b'{}')[0] == 401
            def ask(**data):
                return call('/api/manage', good, 'POST', json.dumps(data).encode())[0]
            assert call('/api/manage', method='POST', body=b'{}')[0] == 401
            os.makedirs(os.path.join(share, 'docs'))
            assert ask(action='rename', path='usb1/new.txt', name='old.txt') == 200
            assert ask(action='rename', path='usb1/old.txt', name='f.txt') == 409, 'rename overwrote'
            for name in ('..', '.hidden', 'a/b', ''):
                assert ask(action='rename', path='usb1/old.txt', name=name) == 400, name
            for path in ('usb1', 'usb1/..', 'usb1/../cfg', 'usb1/escape/cfg'):
                assert ask(action='trash', path=path) == 400, path
            assert ask(action='move', path='usb1/old.txt', to='usb1/docs') == 200
            assert ask(action='move', path='usb1/docs', to='usb1/docs') == 500
            assert ask(action='move', path='usb1/f.txt', to='usb2') == 500, 'moved across drives'
            # a link is deleted itself; what it points at stays
            assert ask(action='trash', path='usb1/escape') == 200 and os.path.isdir(os.path.join(top, 'nas'))
            assert not os.path.lexists(os.path.join(share, 'escape'))
            assert ask(action='trash', path='usb1/docs') == 200
            gone = [e for e in trashed() if e['path'] == 'usb1/docs'][0]
            assert gone['dir'] and gone['size'] == 4 and b'docs' not in call('/api/files?path=usb1', good)[1]
            assert call('/api/trash', good)[0] == 200
            assert ask(action='restore', id=gone['id']) == 200
            assert open(os.path.join(share, 'docs', 'old.txt'), 'rb').read() == b'data'
            assert ask(action='restore', id='usb1/../../x') == 400
            assert ask(action='erase') == 400 and trashed(), 'erased without being told twice'
            assert ask(action='erase', confirm=True) == 200 and not trashed() and os.path.isdir(os.path.join(top, 'nas'))
            os.makedirs(os.path.join(share, 'target'))
            copy_into('usb1/docs', 'usb1/target', background=False)
            assert job['error'] is None and job['done'] == job['total'] == 4
            assert sorted(os.listdir(os.path.join(share, 'target'))) == ['docs'] and os.path.isdir(os.path.join(share, 'docs'))
            assert ask(action='copy', path='usb1/docs', to='usb1/target') == 409
            assert call('/api/screen', good, 'POST', b'{"path": 1}')[0] == 400
            # resumable upload: what arrived is kept, continued, and never replaces a file
            def state():
                return json.loads(call('/api/upload?path=usb1/big.bin&total=10', good)[1])
            assert state() == {'have': 0}
            try:
                resume('usb1/big.bin', io.BytesIO(b'0123'), 10, 0, 10)
                raise AssertionError('named a cut-off upload')
            except OSError:
                pass
            assert state() == {'have': 4, 'sha1': hashlib.sha1(b'0123').hexdigest()}
            assert b'.upload' not in call('/api/files?path=usb1', good)[1]
            send = '/api/file?path=usb1/big.bin&total=10&offset='
            assert call(send + '2', good, 'PUT', b'23456789')[0] == 423, 'wrong offset accepted'
            assert call(send + '4', good, 'PUT', b'45')[0] == 400, 'short body accepted'
            assert call(send + '4', good, 'PUT', b'456789')[0] == 200
            assert open(os.path.join(share, 'big.bin'), 'rb').read() == b'0123456789'
            assert call(send + '0', good, 'PUT', b'XXXXXXXXXX')[0] == 409
            keep = os.path.join(share, '.upload-notes')
            old = os.path.join(share, '.upload-' + 'a' * 40 + '.part')
            for name in (keep, old):
                open(name, 'w').close()
                os.utime(name, (0, 0))
            sweep(share)
            assert os.path.exists(keep) and not os.path.exists(old)
            # nothing is written into a recycle bin, and one damaged entry does not hide the rest
            assert ask(action='trash', path='usb1/big.bin') == 200
            inside = f'usb1/{TRASH}'
            assert call(f'/api/file?path={inside}/x', good, 'PUT', b'data')[0] == 400
            assert call(f'/api/file?path={inside}/x&total=4&offset=0', good, 'PUT', b'data')[0] == 400
            assert call(f'/api/upload?path={inside}/x&total=4', good)[0] == 400
            assert call('/api/mkdir', good, 'POST', json.dumps({'path': inside + '/d'}).encode())[0] == 400
            assert ask(action='move', path='usb1/f.txt', to=inside) == 400
            assert ask(action='copy', path='usb1/f.txt', to=inside) == 400
            for box, note in (('1-00000000', '{"nope": 1}'), ('2-00000000', '[]'), ('junk', '{}')):
                os.makedirs(os.path.join(share, TRASH, box))
                with open(os.path.join(share, TRASH, box, 'info.json'), 'w') as f:
                    f.write(note)
            assert [e['path'] for e in trashed()] == ['usb1/big.bin']
            os.mkdir(os.path.join(share, 'pack'))
            for n in ('one', 'two'):
                with open(os.path.join(share, 'pack', n), 'w') as f:
                    f.write('twin')
            find_duplicates('usb1/pack', background=False)
            assert scan['groups'] == [{'size': 4, 'paths': ['one', 'two']}] and b'twin' not in call('/api/duplicates', good)[1]
            assert call('/api/duplicates')[0] == 401
            compress('usb1/pack', ['one', 'two'], 'both', background=False)
            assert job['error'] is None and os.path.isfile(os.path.join(share, 'pack', 'both.zip'))
            extract('usb1/pack/both.zip', background=False)
            assert job['error'] is None and sorted(os.listdir(os.path.join(share, 'pack', 'both'))) == ['one', 'two']
            assert ask(action='unzip', path='usb1/pack/both.zip') == 409
            assert ask(action='zip', folder='usb1/pack', names=['../x'], name='n') == 400
            assert sorted(os.listdir(os.path.join(share, 'pack'))) == ['both', 'both.zip', 'one', 'two']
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
