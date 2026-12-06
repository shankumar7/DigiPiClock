#!/usr/bin/env python3
"""Printing for the phone app, through the CUPS queue made by setup/install-printing.sh.

Every option a phone sends is checked against a fixed list before it reaches `lp`.
"""
import os, re, socket, subprocess, sys, tempfile
from urllib.parse import urlparse

QUEUE = 'DigiPi'
PRINTABLE = ('.pdf', '.jpg', '.jpeg', '.png', '.txt')
LIMIT = 50 * 1024 * 1024
RANGES = re.compile(r'[1-9]\d{0,3}(-[1-9]\d{0,3})?(,[1-9]\d{0,3}(-[1-9]\d{0,3})?){0,19}')
# query name -> (lp option, {value the app may send: value for the printer})
CHOICES = {
    'paper': ('PageSize', {'A4': 'A4', 'Letter': 'Letter', 'Legal': 'Legal', 'A5': 'A5', '4x6': '4x6', '5x7': '5x7'}),
    'media': ('MediaType', {'plain': 'Stationery', 'glossy': 'PhotographicGlossy', 'matte': 'Com.hpMatteInkjet'}),
    'quality': ('cupsPrintQuality', {'draft': 'Draft', 'normal': 'Normal', 'high': 'High'}),
    'sides': ('Duplex', {'one': 'None', 'long': 'DuplexNoTumble', 'short': 'DuplexTumble'}),
}

run = subprocess.run  # replaced in tests
connect = socket.create_connection
_names = {}  # job id -> file name, for jobs sent by this service


def output(command):
    """The command's text, or '' if it could not run."""
    try:
        done = run(command, capture_output=True, text=True, timeout=10, env=dict(os.environ, LC_ALL='C'))
    except (OSError, subprocess.SubprocessError):
        return ''
    return done.stdout if done.returncode == 0 else ''


def options():
    """Which of CHOICES this printer really has."""
    has = {}
    for line in output(['lpoptions', '-p', QUEUE, '-l']).splitlines():
        key, _, values = line.partition(':')
        has[key.split('/')[0]] = {v.lstrip('*') for v in values.split()}
    return {name: [ours for ours, theirs in table.items() if theirs in has.get(key, ())]
            for name, (key, table) in CHOICES.items()}


def reachable():
    """Can the Pi open a connection to the printer right now? None when that cannot be told."""
    found = re.search(r'device for [^:]+: (ipps?://\S+)', output(['lpstat', '-v', QUEUE]))
    if not found:
        return None
    url = urlparse(found[1])
    try:
        connect((url.hostname, url.port or 631), timeout=3).close()
        return True
    except OSError:
        return False


def jobs():
    waiting = []
    for line in output(['lpstat', '-l', '-o', QUEUE]).splitlines():
        head = re.match(rf'({QUEUE}-\d+)\s+(\S+)\s+(\d+)\s+(.*)', line)
        if head:
            waiting.append({'id': head[1], 'name': _names.get(head[1], f'Job from {head[2]}'), 'size': int(head[3]), 'note': ''})
        elif waiting and line.strip().startswith('Status:'):
            waiting[-1]['note'] = line.split(':', 1)[1].strip()
    return waiting


def ink():
    text = output(['ipptool', '-T', '5', '-tv', f'ipp://localhost/printers/{QUEUE}', 'get-printer-attributes.test'])
    names = re.search(r'marker-names \([^)]*\) = (.*)', text)
    levels = re.search(r'marker-levels \([^)]*\) = (.*)', text)
    if not names or not levels:
        return []
    return [{'name': n.strip(), 'level': int(v)} for n, v in zip(names[1].split(','), levels[1].split(','))
            if v.strip().isdigit() and int(v) <= 100]


def status():
    queue = output(['lpstat', '-p', QUEUE])
    if not queue:
        return {'state': 'missing', 'message': 'Printing is not set up on the Pi.', 'jobs': [], 'options': {}, 'ink': []}
    waiting = jobs()
    if reachable() is False:
        state, message = 'offline', 'The Pi cannot reach the printer. Check that it is on and on the same network.'
    elif 'disabled' in queue.splitlines()[0]:
        state, message = 'stopped', 'The print queue is paused on the Pi.'
    elif waiting:
        state, message = 'printing', waiting[0]['note'] or 'Printing.'
    else:
        state, message = 'ready', 'Ready to print.'
    return {'state': state, 'message': message, 'jobs': waiting, 'options': options(), 'ink': ink()}


def arguments(query):
    """The `lp` arguments for what the phone asked, or ValueError."""
    copies = int(query.get('copies', 1))
    if not 1 <= copies <= 20:
        raise ValueError(copies)
    command = ['-n', str(copies)]
    if copies > 1:
        command += ['-o', 'collate=true']
    if query.get('gray') == '1':
        command += ['-o', 'print-color-mode=monochrome']
    for name, (key, table) in CHOICES.items():
        if name in query:
            if query[name] not in table:
                raise ValueError(name)
            command += ['-o', f'{key}={table[query[name]]}']
    if query.get('pages'):
        if not RANGES.fullmatch(query['pages']):
            raise ValueError('pages')
        command += ['-P', query['pages']]
    if query.get('per_sheet', '1') != '1':
        if query['per_sheet'] not in ('2', '4'):
            raise ValueError('per_sheet')
        command += ['-o', f"number-up={query['per_sheet']}"]
    if 'orientation' in query:
        command += ['-o', 'orientation-requested=' + {'portrait': '3', 'landscape': '4'}[query['orientation']]]
    command += ['-o', 'print-scaling=none'] if query.get('scale') == 'actual' else ['-o', 'fit-to-page']
    if query.get('reverse') == '1':
        command += ['-o', 'outputorder=reverse']
    return command


def plain_jpeg(path):
    """A photo as a plain, upright, baseline JPEG no longer than A4 at 300 dpi, or None if it cannot be read.

    Phone photos can carry extra data (HDR gain maps, depth, odd encodings) that some printers choke on.
    """
    try:
        from PIL import Image, ImageOps
        with Image.open(path) as picture:
            picture = ImageOps.exif_transpose(picture)
            if picture.mode in ('RGBA', 'LA', 'P'):
                flat = Image.new('RGB', picture.size, 'white')
                flat.paste(picture.convert('RGBA'), mask=picture.convert('RGBA').split()[-1])
                picture = flat
            picture = picture.convert('RGB')
            picture.thumbnail((3508, 3508))
            out = tempfile.NamedTemporaryFile(suffix='.jpg')
            picture.save(out, 'JPEG', quality=92, progressive=False, subsampling=0)
            out.flush()
            return out
    except Exception:  # not an image after all, or no PIL: the original goes as it is
        return None


def submit(query, source, length, copy):
    """Queue the upload. {'error': None, 'job': id} or {'error': message}; ValueError for options not allowed."""
    name = os.path.basename(query['name'])[:80]
    extension = os.path.splitext(name)[1].lower()
    if extension not in PRINTABLE:
        return {'error': 'Only PDF, JPG, PNG and text files can be printed.'}
    if not 0 < length <= LIMIT:
        return {'error': 'The file is empty or larger than 50 MB.'}
    with tempfile.NamedTemporaryFile(suffix=extension) as f:
        copy(source, f, length)
        f.flush()
        command = ['lp', '-d', QUEUE, '-t', name] + arguments(query)
        clean = plain_jpeg(f.name) if extension in ('.jpg', '.jpeg', '.png') else None
        try:
            done = run(command + ['--', (clean or f).name], capture_output=True, text=True, timeout=60, env=dict(os.environ, LC_ALL='C'))
        except (OSError, subprocess.SubprocessError):
            return {'error': 'Printing is not set up on the Pi.'}
    if clean:
        clean.close()
    if done.returncode:
        return {'error': 'The Pi could not queue the job. Check the printer.'}
    found = re.search(rf'{QUEUE}-\d+', done.stdout or '')
    if found:
        _names[found[0]] = name
    return {'error': None, 'job': found and found[0]}


def cancel(job):
    """Only jobs that are waiting on our own queue."""
    if job not in [j['id'] for j in jobs()]:
        raise ValueError(job)
    try:
        done = run(['cancel', job], capture_output=True, text=True, timeout=15)
    except (OSError, subprocess.SubprocessError):
        return 'The Pi could not cancel it.'
    return None if done.returncode == 0 else 'The Pi was not allowed to cancel that job.'


def selftest():
    global run, connect
    import io
    from PIL import Image
    with tempfile.TemporaryDirectory() as top:
        big = os.path.join(top, 'big.png')
        Image.new('RGBA', (5000, 3000), (255, 0, 0, 128)).save(big)
        out = plain_jpeg(big)
        with Image.open(out.name) as made:
            assert made.format == 'JPEG' and made.mode == 'RGB' and max(made.size) == 3508 and not made.info.get('progressive')
        out.close()
        open(os.path.join(top, 'x.jpg'), 'w').write('not an image')
        assert plain_jpeg(os.path.join(top, 'x.jpg')) is None
    sent = []
    replies = {
        'lpoptions': 'PageSize/Media Size: *A4 4x6 Env10\ncupsPrintQuality/Quality: Draft *Normal High\nDuplex/Duplex: *None DuplexNoTumble\n',
        'lpstat -p': 'printer DigiPi now printing DigiPi-4.  enabled since today\n',
        'lpstat -v': 'device for DigiPi: ipp://printer.local:631/ipp/print\n',
        'lpstat -l': 'DigiPi-4   someone   2048   Wed Dec  2\n\tStatus: Waiting for paper.\n\tqueued for DigiPi\n',
        'ipptool': '    marker-names (1setOf name) = black,color\n    marker-levels (1setOf integer) = 40,-1\n',
        'lp': 'request id is DigiPi-5 (1 file(s))\n',
        'cancel': '',
    }

    def fake(command, **kw):
        sent.append(command)
        key = ' '.join(command[:2]) if command[0] == 'lpstat' else command[0]
        return subprocess.CompletedProcess(command, 0, replies[key], '')

    class Open:
        def close(self):
            pass

    saved = run, connect
    run, connect = fake, lambda *a, **k: Open()
    try:
        s = status()
        assert s['state'] == 'printing' and s['message'] == 'Waiting for paper.' and s['jobs'][0]['id'] == 'DigiPi-4'
        assert s['options'] == {'paper': ['A4', '4x6'], 'media': [], 'quality': ['draft', 'normal', 'high'], 'sides': ['one', 'long']}
        assert s['ink'] == [{'name': 'black', 'level': 40}]

        def refuse(*a, **k):
            raise OSError('down')

        connect = refuse
        assert status()['state'] == 'offline'
        query = {'name': '../a.pdf', 'copies': '3', 'gray': '1', 'sides': 'long', 'paper': 'A4', 'pages': '1-3,5',
                 'per_sheet': '2', 'orientation': 'landscape', 'quality': 'high', 'reverse': '1'}
        copy = lambda source, out, length: out.write(source.read(length))
        assert submit(query, io.BytesIO(b'x'), 1, copy) == {'error': None, 'job': 'DigiPi-5'}
        line = ' '.join(sent[-1])
        for part in ('-t a.pdf', '-n 3', 'collate=true', 'monochrome', 'Duplex=DuplexNoTumble', 'PageSize=A4', '-P 1-3,5',
                     'number-up=2', 'orientation-requested=4', 'cupsPrintQuality=High', 'outputorder=reverse', 'fit-to-page'):
            assert part in line, part
        assert sent[-1][-2] == '--'
        for bad in ({'copies': '99'}, {'paper': 'A4 -o raw'}, {'pages': '1;2'}, {'pages': '0'}, {'per_sheet': '3'},
                    {'orientation': 'x'}, {'sides': 'None'}):
            try:
                arguments(bad)
                raise AssertionError(bad)
            except (ValueError, KeyError):
                pass
        assert submit({'name': 'a.exe'}, io.BytesIO(b'x'), 1, copy)['error']
        assert cancel('DigiPi-4') is None and sent[-1] == ['cancel', 'DigiPi-4']
        try:
            cancel('-a')
            raise AssertionError('cancelled a job that is not ours')
        except ValueError:
            pass
        run = lambda *a, **k: subprocess.CompletedProcess(a, 1, '', '')
        assert status()['state'] == 'missing'
    finally:
        run, connect = saved
    print('printing selftest ok')


if __name__ == '__main__':
    selftest() if sys.argv[1:] == ['--selftest'] else sys.exit(__doc__)
