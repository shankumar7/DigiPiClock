#!/usr/bin/env python3
"""Printing for the phone app, through the CUPS queue made by setup/install-printing.sh.

Every option a phone sends is checked against a fixed list before it reaches `lp`.
"""
import ipaddress, os, re, socket, subprocess, sys, tempfile, threading, time
from urllib.parse import urlparse

QUEUE = 'DigiPi'  # the first printer; others are added from the phone as Pi_<name>
EXTRA = re.compile(r'Pi_[A-Za-z0-9]{1,24}|LaserDG')  # LaserDG: the USB laser printer, set up by hand on the Pi
FACE_DOWN = {'LaserDG'}  # its tray stacks pages printed side down, so the normal order already reads right
LPADMIN = '/usr/sbin/lpadmin'
SEARCH_SECONDS = 40
FOUND_FOR = 600  # a search result can be added for this long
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
_search = {'state': 'idle', 'found': [], 'error': None}
_known = {}  # id -> (uri, when) from this Pi's own latest search: the phone never names a device address
_lock = threading.Lock()
_adding = threading.Lock()


def local(uri):
    """Only printers on this network (.local names or private addresses): nothing out on the internet."""
    host = urlparse(uri).hostname or ''
    if host.lower().endswith('.local'):
        return True
    try:
        return ipaddress.ip_address(host).is_private
    except ValueError:
        return False


def queues():
    """The printers the phone may use: our own DigiPi and the ones added from the phone."""
    have = output(['lpstat', '-e']).split()
    return [q for q in have if q == QUEUE or EXTRA.fullmatch(q)]


def pick(queue):
    """queue if it is one of ours (default: the first printer), else ValueError."""
    queue = queue or QUEUE
    if queue != QUEUE and not (EXTRA.fullmatch(queue) and queue in queues()):
        raise ValueError(queue)
    return queue


def printers():
    names, current = {}, None
    for line in output(['lpstat', '-l', '-p']).splitlines():
        if line.startswith('printer '):
            current = line.split()[1]
        elif current and line.strip().startswith('Description:'):
            names[current] = line.split(':', 1)[1].strip()
    return [{'queue': q, 'name': names.get(q) or ('Printer' if q == QUEUE else re.sub('^Pi_', '', q))} for q in queues()]


def output(command, wait=10, any_status=False):
    """The command's text, or '' if it could not run."""
    try:
        done = run(command, capture_output=True, text=True, timeout=wait, env=dict(os.environ, LC_ALL='C'))
    except (OSError, subprocess.SubprocessError):
        return ''
    return done.stdout if done.returncode == 0 or any_status else ''


def options(queue=QUEUE):
    """Which of CHOICES this printer really has."""
    has = {}
    for line in output(['lpoptions', '-p', queue, '-l']).splitlines():
        key, _, values = line.partition(':')
        has[key.split('/')[0]] = {v.lstrip('*') for v in values.split()}
    return {name: [ours for ours, theirs in table.items() if theirs in has.get(key, ())]
            for name, (key, table) in CHOICES.items()}


def reachable(queue=QUEUE):
    """Can the Pi open a connection to the printer right now? None when that cannot be told."""
    found = re.search(r'device for [^:]+: (ipps?://\S+)', output(['lpstat', '-v', queue]))
    if not found:
        return None
    url = urlparse(found[1])
    try:
        connect((url.hostname, url.port or 631), timeout=3).close()
        return True
    except OSError:
        return False


def jobs(queue=QUEUE):
    waiting = []
    for line in output(['lpstat', '-l', '-o', queue]).splitlines():
        head = re.match(rf'({re.escape(queue)}-\d+)\s+(\S+)\s+(\d+)\s+(.*)', line)
        if head:
            waiting.append({'id': head[1], 'name': _names.get(head[1], f'Job from {head[2]}'), 'size': int(head[3]), 'note': ''})
        elif waiting and line.strip().startswith('Status:'):
            waiting[-1]['note'] = line.split(':', 1)[1].strip()
    return waiting


def attributes(queue=QUEUE):
    # any_status: the laser's driver repeats an attribute, so ipptool says "failed" yet prints everything
    return output(['ipptool', '-T', '5', '-tv', f'ipp://localhost/printers/{queue}', 'get-printer-attributes.test'], any_status=True)


def mono(text):
    """True when the printer itself says it cannot print in colour."""
    return bool(re.search(r'color-supported \([^)]*\) = false', text))


def ink(queue=QUEUE, text=None):
    text = attributes(queue) if text is None else text
    names = re.search(r'marker-names \([^)]*\) = (.*)', text)
    levels = re.search(r'marker-levels \([^)]*\) = (.*)', text)
    if not names or not levels:
        return []
    return [{'name': n.strip(), 'level': int(v)} for n, v in zip(names[1].split(','), levels[1].split(','))
            if v.strip().isdigit() and int(v) <= 100]


def status(queue=QUEUE):
    queue = pick(queue)
    text = output(['lpstat', '-p', queue])
    if not text:
        return {'state': 'missing', 'message': 'Printing is not set up on the Pi.', 'jobs': [], 'options': {}, 'ink': []}
    waiting = jobs(queue)
    if reachable(queue) is False:
        state, message = 'offline', 'The Pi cannot reach the printer. Check that it is on and on the same network.'
    elif 'disabled' in text.splitlines()[0]:
        state, message = 'stopped', 'The print queue is paused on the Pi.'
    elif waiting:
        state, message = 'printing', waiting[0]['note'] or 'Printing.'
    else:
        state, message = 'ready', 'Ready to print.'
    about = attributes(queue)
    return {'state': state, 'message': message, 'jobs': waiting, 'options': options(queue), 'ink': ink(queue, about),
            'mono': mono(about)}


def arguments(query, queue=QUEUE):
    """The `lp` arguments for what the phone asked, or ValueError."""
    copies = int(query.get('copies', 1))
    if not 1 <= copies <= 20:
        raise ValueError(copies)
    command = []  # copies are the same file listed n times (see submit): the queue's own collate/copies handling is not trusted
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
    if queue not in FACE_DOWN:
        command += ['-o', 'outputorder=reverse']  # last page first, always: the tray then holds them in reading order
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
    queue = pick(query.get('queue'))
    name = os.path.basename(query['name'])[:80]
    extension = os.path.splitext(name)[1].lower()
    if extension not in PRINTABLE:
        return {'error': 'Only PDF, JPG, PNG and text files can be printed.'}
    if not 0 < length <= LIMIT:
        return {'error': 'The file is empty or larger than 50 MB.'}
    with tempfile.NamedTemporaryFile(suffix=extension) as f:
        copy(source, f, length)
        f.flush()
        command = ['lp', '-d', queue, '-t', name] + arguments(query, queue)
        clean = plain_jpeg(f.name) if extension in ('.jpg', '.jpeg', '.png') else None
        try:
            # One job holding the whole file n times prints it complete n times; -n n printed each page n times on these queues.
            done = run(command + ['--'] + [(clean or f).name] * int(query.get('copies', 1)), capture_output=True, text=True, timeout=60, env=dict(os.environ, LC_ALL='C'))
        except (OSError, subprocess.SubprocessError):
            return {'error': 'Printing is not set up on the Pi.'}
    if clean:
        clean.close()
    if done.returncode:
        return {'error': 'The Pi could not queue the job. Check the printer.'}
    found = re.search(rf'{re.escape(queue)}-\d+', done.stdout or '')
    if found:
        _names[found[0]] = name
    return {'error': None, 'job': found and found[0]}


def cancel(job, queue=None):
    """Only jobs that are waiting on one of our queues."""
    if job not in [j['id'] for j in jobs(pick(queue))]:
        raise ValueError(job)
    try:
        done = run(['cancel', job], capture_output=True, text=True, timeout=15)
    except (OSError, subprocess.SubprocessError):
        return 'The Pi could not cancel it.'
    return None if done.returncode == 0 else 'The Pi was not allowed to cancel that job.'


def identity(uri):
    """(printer-uuid, make and model) of the printer at uri, as that printer says; '' where it does not."""
    text = output(['ipptool', '-T', '5', '-tv', uri, 'get-printer-attributes.test'])
    uuid = re.search(r'printer-uuid \([^)]*\) = (\S+)', text)
    model = re.search(r'printer-make-and-model \([^)]*\) = (.*)', text)
    return (uuid[1] if uuid else ''), (model[1].strip() if model else '')


def _device(queue):
    found = re.search(r'device for [^:]+: (\S+)', output(['lpstat', '-v', queue]))
    return found[1] if found else ''


def _scan():
    try:
        mine = {identity(_device(q))[0] for q in queues()} - {''}
        found = []
        for uri in dict.fromkeys(l.strip() for l in output(['driverless'], SEARCH_SECONDS).splitlines()):
            if len(found) >= 12:
                break
            if not local(uri) or not re.fullmatch(r'ipps?://[A-Za-z0-9._ %-]{1,120}(:\d{1,5})?/[A-Za-z0-9._/-]{0,60}', uri):
                continue
            uuid, model = identity(uri)
            if not model:
                continue  # did not answer
            found.append({'uri': uri, 'name': ''.join(c for c in model if c.isprintable())[:60], 'added': uuid in mine and uuid != ''})
        with _lock:
            _known.clear()
            for i, f in enumerate(found):
                _known[f'p{i}'] = (f.pop('uri'), time.time())
                f['id'] = f'p{i}'
            _search.update(state='done', found=found, error=None)
    except Exception:
        with _lock:
            _search.update(state='done', found=[], error='The search failed.')


def find():
    """Start a search for network printers (once at a time)."""
    with _lock:
        if _search['state'] == 'searching':
            return dict(_search)
        _search.update(state='searching', found=[], error=None)
    threading.Thread(target=_scan, daemon=True).start()
    return dict(_search)


def found():
    with _lock:
        return dict(_search)


def add(pid, name):
    """Add a printer from this Pi's own latest search. A message, or None when added."""
    with _lock:
        uri, when = _known.get(pid, ('', 0))
    if not uri or time.time() - when > FOUND_FOR:
        raise ValueError(pid)
    label = ''.join(c for c in str(name) if c.isalnum() or c in ' -')[:24].strip()
    slug = ''.join(c for c in label if c.isalnum())
    if not slug:
        return 'Give the printer a name.'
    queue = 'Pi_' + slug
    with _adding:  # the check and the add are one step, so two phones cannot add the same name
        if queue.lower() in (q.lower() for q in output(['lpstat', '-e']).split()):
            return 'A printer with that name is already added.'
        try:
            done = run([LPADMIN, '-p', queue, '-E', '-v', uri, '-m', 'everywhere', '-D', label, '-o', 'printer-is-shared=false',
                        '-o', 'outputorder-default=reverse'],
                       capture_output=True, text=True, timeout=60)
        except (OSError, subprocess.SubprocessError):
            return 'The Pi could not add the printer.'
    return None if done.returncode == 0 else 'The Pi could not add the printer. Check that it is on.'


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
        assert s['ink'] == [{'name': 'black', 'level': 40}] and s['mono'] is False
        replies['ipptool'] += '    color-supported (boolean) = false\n'
        assert status()['mono'] is True
        replies['lpoptions'] = 'PageSize/Media Size: *A4 A5\nDuplex/Duplex: *None DuplexNoTumble DuplexTumble\n'
        assert options('LaserDG')['sides'] == ['one', 'long', 'short']  # the Brother's own list, as the real queue gives it
        run = lambda c, **k: subprocess.CompletedProcess(c, 1, replies['ipptool'], '')  # ipptool exits 1 but still answers
        assert attributes() == replies['ipptool'] and output(['x']) == ''
        run = fake

        def refuse(*a, **k):
            raise OSError('down')

        connect = refuse
        assert status()['state'] == 'offline'
        query = {'name': '../a.pdf', 'copies': '3', 'gray': '1', 'sides': 'long', 'paper': 'A4', 'pages': '1-3,5',
                 'per_sheet': '2', 'orientation': 'landscape', 'quality': 'high'}
        copy = lambda source, out, length: out.write(source.read(length))
        assert submit(query, io.BytesIO(b'x'), 1, copy) == {'error': None, 'job': 'DigiPi-5'}
        line = ' '.join(sent[-1])
        for part in ('-t a.pdf', 'monochrome', 'Duplex=DuplexNoTumble', 'PageSize=A4', '-P 1-3,5',
                     'number-up=2', 'orientation-requested=4', 'cupsPrintQuality=High', 'outputorder=reverse', 'fit-to-page'):
            assert part in line, part
        assert sent[-1][-4] == '--' and len(set(sent[-1][-3:])) == 1 and '-n' not in sent[-1]  # the file three times, no -n
        assert 'outputorder=reverse' in arguments({'reverse': '0'})  # an older app cannot turn it off
        assert 'outputorder=reverse' not in arguments({}, 'LaserDG')  # a face-down tray is already in reading order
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
        # more printers: only our own names; a device address comes from the Pi's own search, never the phone
        made = []

        def second(command, **kw):
            made.append(command)
            c = command[0]
            if c == 'lpstat':
                out = 'DigiPi\nLaserDG\nPi_Study\nOther_Queue\n' if command[1] == '-e' else 'device for DigiPi: ipp://a.local:631/ipp/print\n'
            elif c == 'driverless':
                out = 'ipps://Other._ipps._tcp.local/\nipp://a.local/ipp/print\nipp://bad;rm/x\n'
            elif c == 'ipptool':
                out = '    printer-uuid (uri) = urn:uuid:' + ('AAA' if 'a.local' in command[-2] else 'BBB') + '\n    printer-make-and-model (text) = Fake 100\n'
            else:
                out = ''
            return subprocess.CompletedProcess(command, 0, out, '')

        run = second
        assert queues() == ['DigiPi', 'LaserDG', 'Pi_Study'] and pick('Pi_Study') == 'Pi_Study' and pick('LaserDG') == 'LaserDG'
        assert pick(None) == 'DigiPi'
        for bad in ('Other_Queue', 'Pi_Gone', '-a', 'Pi_x y'):
            try:
                pick(bad)
                raise AssertionError(bad)
            except ValueError:
                pass
        _scan()
        assert [(f['id'], f['added']) for f in found()['found']] == [('p0', False), ('p1', True)], found()
        for bad in ('http://x', 'p9'):
            try:
                add(bad, 'Study')
                raise AssertionError(bad)
            except ValueError:
                pass
        assert add('p0', 'Study') == 'A printer with that name is already added.'
        assert add('p0', '!!') == 'Give the printer a name.'
        assert add('p0', 'Hall 2') is None
        line = made[-1]
        assert line[:4] == [LPADMIN, '-p', 'Pi_Hall2', '-E'] and 'ipps://Other._ipps._tcp.local/' in line
        run = lambda *a, **k: subprocess.CompletedProcess(a, 1, '', '')
        assert status()['state'] == 'missing'
    finally:
        run, connect = saved
    print('printing selftest ok')


if __name__ == '__main__':
    selftest() if sys.argv[1:] == ['--selftest'] else sys.exit(__doc__)
