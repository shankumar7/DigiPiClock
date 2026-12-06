#!/usr/bin/env python3
"""Finding identical files, and making and opening zip files, on the NAS drives.

These work on real paths the caller has already checked. Nothing here deletes or overwrites a file.
"""
import hashlib
import os
import shutil
import stat
import sys
import tempfile
import zipfile

SKIP_DIRS = {'.digipi-trash', 'lost+found'}
SHOWN = 200  # duplicate groups returned, the biggest waste first
MEMBERS = 20000  # entries in one zip
PACKED = {'.jpg', '.jpeg', '.png', '.gif', '.webp', '.heic', '.mp4', '.mov', '.mkv', '.avi', '.webm', '.m4v', '.3gp',
          '.mp3', '.m4a', '.aac', '.ogg', '.opus', '.flac', '.zip', '.gz', '.7z', '.rar', '.apk', '.docx', '.xlsx', '.pptx'}


def walk(top):
    """Ordinary files under top: no links, nothing hidden (that covers the recycle bin and half-made copies)."""
    for folder, folders, names in os.walk(top):
        folders[:] = [d for d in folders if not d.startswith('.') and d not in SKIP_DIRS]
        for name in names:
            if name.startswith('.'):
                continue
            full = os.path.join(folder, name)
            try:
                info = os.lstat(full)
            except OSError:
                continue
            if stat.S_ISREG(info.st_mode):
                yield full, info


def digest(full, limit=None):
    seen, left = hashlib.sha1(), limit
    with open(full, 'rb') as f:
        while True:
            block = f.read(1 << 20 if left is None else min(left, 1 << 20))
            if not block:
                return seen.hexdigest()
            seen.update(block)
            if left is not None:
                left -= len(block)


def duplicates(top, state):
    """Fills state with done/total bytes, then groups of identical files: [{'size', 'paths'}], paths relative to top."""
    sizes, inodes = {}, set()
    for full, info in walk(top):
        if info.st_size and (info.st_dev, info.st_ino) not in inodes:  # two names for one file waste nothing
            inodes.add((info.st_dev, info.st_ino))
            sizes.setdefault(info.st_size, []).append(full)
    unread = 0

    def split(files, key):
        nonlocal unread
        found = {}
        for full in files:
            try:
                found.setdefault(key(full), []).append(full)
            except OSError:
                unread += 1
        return [group for group in found.values() if len(group) > 1]

    maybe = [(size, group) for size, files in sizes.items() if len(files) > 1
             for group in split(files, lambda f: digest(f, 65536))]
    state.update(done=0, total=sum(size * len(group) for size, group in maybe))
    groups = []

    def whole(full, size):
        found = digest(full)
        state['done'] += size
        return found

    for size, files in maybe:
        for same in split(files, lambda f: whole(f, size)):
            groups.append({'size': size, 'paths': sorted(os.path.relpath(f, top) for f in same)})
    groups.sort(key=lambda g: -g['size'] * (len(g['paths']) - 1))
    state.update(groups=groups[:SHOWN], more=max(0, len(groups) - SHOWN), unread=unread,
                 waste=sum(g['size'] * (len(g['paths']) - 1) for g in groups))


def room(folder, need):
    if shutil.disk_usage(folder).free < need + 50_000_000:
        raise OSError('not enough space')


def pack(sources, target, state):
    """A new zip at target (which must be a temporary name) holding the given files and folders."""
    wanted = []
    for source in sources:
        base = os.path.dirname(source)
        if os.path.islink(source):  # following one could pack files from outside the drives
            continue
        if os.path.isdir(source):
            wanted += [(full, os.path.relpath(full, base), info.st_size) for full, info in walk(source)]
        else:
            wanted.append((source, os.path.basename(source), os.path.getsize(source)))
    if not wanted:
        raise OSError('there are no files in that to compress')
    state.update(done=0, total=sum(size for _, _, size in wanted))
    room(os.path.dirname(target), state['total'])
    with zipfile.ZipFile(target, 'x', allowZip64=True) as z:
        for full, name, _ in wanted:
            info = zipfile.ZipInfo.from_file(full, name, strict_timestamps=False)
            info.compress_type = zipfile.ZIP_STORED if os.path.splitext(name)[1].lower() in PACKED else zipfile.ZIP_DEFLATED
            with open(full, 'rb') as source, z.open(info, 'w', force_zip64=True) as out:
                while block := source.read(1 << 20):
                    out.write(block)
                    state['done'] += len(block)


def unpack(archive, into, state):
    """Into an empty folder. Refuses, before writing anything, a name that would land outside it."""
    try:
        with zipfile.ZipFile(archive) as z:
            members = z.infolist()
            if len(members) > MEMBERS:
                raise OSError(f'it holds more than {MEMBERS} files')
            wanted = []
            for m in members:
                parts = [p for p in m.filename.replace('\\', '/').split('/') if p not in ('', '.')]
                if m.filename.startswith(('/', '\\')) or '..' in parts or '\0' in m.filename or '.digipi-trash' in parts:
                    raise OSError('it contains a file name that is not safe to open')
                if not parts or stat.S_ISLNK(m.external_attr >> 16):
                    continue
                if m.flag_bits & 1:
                    raise OSError('it is protected by a password')
                wanted.append((m, os.path.join(into, *parts)))
            state.update(done=0, total=sum(m.file_size for m, _ in wanted))
            room(into, state['total'])
            for m, target in wanted:
                if m.is_dir():
                    os.makedirs(target, exist_ok=True)
                    continue
                os.makedirs(os.path.dirname(target), exist_ok=True)
                with z.open(m) as source, open(target, 'xb') as out:  # zipfile never yields more than file_size
                    while block := source.read(1 << 20):
                        out.write(block)
                        state['done'] += len(block)
    except (zipfile.BadZipFile, NotImplementedError, RuntimeError, EOFError, ValueError):
        raise OSError('it is damaged, or made in a way the Pi cannot open')


def selftest():
    with tempfile.TemporaryDirectory() as top:
        def put(name, data):
            full = os.path.join(top, name)
            os.makedirs(os.path.dirname(full), exist_ok=True)
            with open(full, 'wb') as f:
                f.write(data)
            return full
        put('d/a', b'same' * 40000)
        put('d/sub/b', b'same' * 40000)
        put('d/c', b'same' * 39999 + b'diff')  # same start and size, different end
        put('d/.digipi-trash/x', b'same' * 40000)
        put('secret', b'key')
        os.symlink(os.path.join(top, 'd/a'), os.path.join(top, 'd/link'))
        os.symlink(os.path.join(top, 'secret'), os.path.join(top, 'd/sub/escape'))
        state = {}
        duplicates(os.path.join(top, 'd'), state)
        assert state['groups'] == [{'size': 160000, 'paths': ['a', 'sub/b']}] and state['done'] == state['total']
        made = os.path.join(top, 'd.zip')
        pack([os.path.join(top, 'd')], made, {})
        assert sorted(zipfile.ZipFile(made).namelist()) == ['d/a', 'd/c', 'd/sub/b']
        out = os.path.join(top, 'out')
        os.mkdir(out)
        unpack(made, out, {})
        assert open(os.path.join(out, 'd/sub/b'), 'rb').read() == b'same' * 40000
        for name in ('../evil', '/etc/evil', 'a/../../evil'):
            bad = os.path.join(top, 'bad.zip')
            with zipfile.ZipFile(bad, 'w') as z:
                z.writestr('fine', 'x')
                z.writestr(name, 'x')
            empty = tempfile.mkdtemp(dir=top)
            try:
                unpack(bad, empty, {})
                raise AssertionError(name)
            except OSError:
                assert os.listdir(empty) == [] and not os.path.exists(os.path.join(top, 'evil'))
        real, shutil.disk_usage = shutil.disk_usage, lambda p: type('', (), {'free': 10})
        try:
            unpack(made, tempfile.mkdtemp(dir=top), {})
            raise AssertionError('unpacked with no room')
        except OSError as e:
            assert 'space' in str(e)
        finally:
            shutil.disk_usage = real
    print('nastools selftest ok')


if __name__ == '__main__':
    selftest() if sys.argv[1:] == ['--selftest'] else sys.exit(__doc__)
