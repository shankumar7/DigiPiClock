#!/usr/bin/env python3
"""Local dashboard service: serves index.html and /api/status on 127.0.0.1 only."""
import json, os, subprocess, sys, threading, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

import desk_monitor
import display
import google_agenda
import home
import leetcode
import presence
import remote
import theme
import tv

PORT = 8080
PAGE = os.path.join(os.path.dirname(os.path.abspath(__file__)), 'index.html')
NAS_ROOT = '/srv/nas/'  # every /etc/fstab entry below here is shown as a drive
SERVICES = (('Samba', 'smbd'), ('Avahi', 'avahi-daemon'), ('Tailscale', 'tailscaled'))
_cpu = None


def read(path, default=''):
    try:
        with open(path) as f:
            return f.read()
    except OSError:
        return default


def run(*cmd):
    try:
        return subprocess.run(cmd, capture_output=True, text=True, timeout=3).stdout.strip()
    except (OSError, subprocess.SubprocessError):
        return ''


def table(path):
    """mountpoint -> fields, for /proc/self/mounts and /etc/fstab."""
    rows = (line.split() for line in read(path).splitlines() if not line.startswith('#'))
    return {r[1]: r for r in rows if len(r) >= 4}


def drive(name, path, mounts, fstab):
    entry, mount = fstab.get(path), mounts.get(path)
    source = entry[0] if entry else ''
    dev = '/dev/disk/by-uuid/' + source[5:] if source.startswith('UUID=') else ''
    present = bool(dev) and os.path.exists(dev)
    info = {'name': name, 'connected': present, 'mounted': False,
            'configured': bool(entry), 'fstype': entry[2] if entry else None}
    # Never statvfs an unmounted path: it would report the SD card's space.
    if not (mount and present):
        return info
    try:
        s = os.statvfs(path)
    except OSError:
        return info
    total, free = s.f_blocks * s.f_frsize, s.f_bavail * s.f_frsize
    used = (s.f_blocks - s.f_bfree) * s.f_frsize
    disk = os.path.basename(os.path.realpath(mount[0])).rstrip('0123456789')
    info.update(mounted=True, fstype=mount[2], total=total, used=used, free=free,
                percent=round(100 * used / (used + free), 1) if used + free else 0,
                readonly='ro' in mount[3].split(','),
                device=read(f'/sys/class/block/{disk}/device/model').strip() or disk)
    return info


def nas_drives(fstab):
    return [(p[len(NAS_ROOT):].upper(), p) for p in sorted(fstab) if p.startswith(NAS_ROOT)]


def cpu_percent():
    """Usage since the previous call (None on the first)."""
    global _cpu
    v = [int(x) for x in read('/proc/stat', 'cpu 0 0 0 0 0').split('\n')[0].split()[1:9]]
    now, last = (sum(v), v[3] + v[4]), _cpu
    _cpu = now
    if not last or now[0] <= last[0]:
        return None
    return round(100 * (1 - (now[1] - last[1]) / (now[0] - last[0])), 1)


def network():
    try:
        links = json.loads(run('ip', '-j', '-4', 'addr') or '[]')
    except ValueError:
        links = []
    ips = {l['ifname']: [a['local'] for a in l.get('addr_info', [])] for l in links}
    return [{'name': label, 'up': read(f'/sys/class/net/{dev}/operstate').strip() == 'up',
             'ip': (ips.get(dev) or [None])[0]}
            for label, dev in (('Ethernet', 'eth0'), ('Wi-Fi', 'wlan0'))]


def services():
    out = []
    for label, unit in SERVICES:
        if not run('systemctl', 'cat', unit):
            continue  # not installed: say nothing rather than "stopped"
        state = run('systemctl', 'is-active', unit) or 'unknown'
        level = 'ok' if state == 'active' else 'warn' if state in ('activating', 'reloading') else 'bad'
        if unit == 'tailscaled' and level == 'ok':
            try:
                backend = json.loads(run('tailscale', 'status', '--json'))['BackendState']
            except (ValueError, KeyError):
                backend = 'unknown'
            if backend != 'Running':
                state, level = backend, 'warn'
        out.append({'name': label, 'state': state, 'level': level})
    return out


def status():
    mounts, fstab = table('/proc/self/mounts'), table('/etc/fstab')
    mem = {l.split(':')[0]: int(l.split()[1]) * 1024 for l in read('/proc/meminfo').splitlines()}
    temp = read('/sys/class/thermal/thermal_zone0/temp').strip()
    flags = run('vcgencmd', 'get_throttled').partition('=')[2]
    return {
        'drives': [drive(n, p, mounts, fstab) for n, p in nas_drives(fstab)],
        'services': services(),
        'network': network(),
        'online': run('nmcli', 'networking', 'connectivity') or 'unknown',
        'temp': round(int(temp) / 1000, 1) if temp else None,
        'throttled': int(flags, 16) if flags else None,
        'cpu': cpu_percent(),
        'ram_total': mem.get('MemTotal'), 'ram_free': mem.get('MemAvailable'),
        'uptime': int(float(read('/proc/uptime', '0').split()[0])),
    }


class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        # Host check blocks DNS-rebinding pages from reading the status.
        if self.headers.get('Host') not in (f'127.0.0.1:{PORT}', f'localhost:{PORT}'):
            return self.send_error(403)
        if self.path == '/':
            body, kind = read(PAGE).encode(), 'text/html; charset=utf-8'
        elif self.path == '/api/status':
            body, kind = json.dumps(status()).encode(), 'application/json'
        elif self.path == '/api/display':
            body, kind = json.dumps(display.apply()).encode(), 'application/json'
        elif self.path == '/api/fan':
            body, kind = json.dumps(home.status()).encode(), 'application/json'
        elif self.path == '/api/desk':
            body, kind = json.dumps(desk_monitor.status()).encode(), 'application/json'
        elif self.path == '/api/tv':
            body, kind = json.dumps(tv.status()).encode(), 'application/json'
        elif self.path == '/api/leetcode':
            body, kind = json.dumps(leetcode.screen()).encode(), 'application/json'
        elif self.path == '/api/theme':
            body, kind = json.dumps(theme.state()).encode(), 'application/json'
        elif self.path == '/api/agenda':
            body, kind = json.dumps(google_agenda.agenda()).encode(), 'application/json'
        else:
            return self.send_error(404)
        self.reply(body, kind)

    def reply(self, body, kind):
        self.send_response(200)
        self.send_header('Content-Type', kind)
        self.send_header('Content-Length', str(len(body)))
        self.send_header('Cache-Control', 'no-store')
        self.end_headers()
        self.wfile.write(body)

    def do_POST(self):
        # Only this page may change things: Host and Origin must match, and the JSON type
        # forces a preflight (which is never answered) for any other website.
        hosts = (f'127.0.0.1:{PORT}', f'localhost:{PORT}')
        if (self.headers.get('Host') not in hosts
                or self.headers.get('Origin') not in [f'http://{h}' for h in hosts]
                or self.headers.get('Content-Type') != 'application/json'):
            return self.send_error(403)
        if self.path not in ('/api/task', '/api/display', '/api/wake', '/api/power', '/api/fan', '/api/tv', '/api/desk', '/api/leetcode', '/api/ring'):
            return self.send_error(404)
        try:
            length = int(self.headers.get('Content-Length', 0))
            if not 0 < length <= 2000:
                raise ValueError
            data = json.loads(self.rfile.read(length))
            if not isinstance(data, dict):
                raise ValueError
            if self.path == '/api/task':
                args = data['listId'], data['id'], data['done']
                if [type(a) for a in args] != [str, str, bool]:
                    raise ValueError
                result = {'error': google_agenda.set_done(*args)}
            elif self.path == '/api/display':
                result = display.change(data)
            elif self.path == '/api/fan':
                result = {'error': home.send(data)}
            elif self.path == '/api/desk':
                result = {'error': desk_monitor.send(data)}
            elif self.path == '/api/tv':
                result = {'error': tv.send(data)}
            elif self.path == '/api/leetcode':
                result = leetcode.screen(dismiss=True)
            elif self.path == '/api/ring':
                result = {'error': remote.ring()}
            elif self.path == '/api/power':
                result = {'error': power(data['action'])}
            else:
                result = display.wake()
        except (ValueError, KeyError, TypeError):
            return self.send_error(400)
        except OSError:
            return self.send_error(500)
        self.reply(json.dumps(result).encode(), 'application/json')

    def log_message(self, *args):
        pass


POWER_ACTIONS = ('poweroff', 'reboot')


def power(action, call=subprocess.run):
    """Shut down or restart cleanly, which also unmounts the drives. None on success."""
    if action not in POWER_ACTIONS:
        raise ValueError(action)
    try:
        # logind allows the signed-in desktop user to do this without a password.
        if call(['systemctl', action], capture_output=True, timeout=15).returncode == 0:
            return None
    except (OSError, subprocess.SubprocessError):
        pass
    return 'The Pi refused. Use the desktop menu or SSH.'


def selftest():
    gone = drive('X', '/', {'/': ['/dev/x', '/', 'ext4', 'rw']}, {})
    assert not gone['mounted'] and 'total' not in gone, 'unconfigured drive must report no sizes'
    entry = {'/': ['UUID=no-such-uuid', '/', 'vfat', 'rw']}
    gone = drive('X', '/', entry, entry)
    assert not gone['connected'] and 'total' not in gone, 'absent device must report no sizes'
    sent = []
    ok = lambda cmd, **kw: sent.append(cmd) or subprocess.CompletedProcess(cmd, 0)
    assert power('reboot', ok) is None and sent == [['systemctl', 'reboot']]
    for bad in ('halt', '--force', ''):
        try:
            power(bad, ok)
            raise AssertionError(bad)
        except ValueError:
            pass
    assert len(sent) == 1
    assert nas_drives({'/': [], '/srv/nas/usb2': [], '/srv/nas/media': []}) == [('MEDIA', '/srv/nas/media'), ('USB2', '/srv/nas/usb2')]
    assert nas_drives({'/': []}) == []
    json.dumps(status())
    print('selftest ok')


if __name__ == '__main__':
    if '--selftest' in sys.argv:
        selftest()
    else:
        server = ThreadingHTTPServer(('127.0.0.1', PORT), Handler)
        threading.Thread(target=display.run, daemon=True).start()
        threading.Thread(target=home.listen, daemon=True).start()
        threading.Thread(target=tv.run, daemon=True).start()
        threading.Thread(target=presence.run, daemon=True).start()
        threading.Thread(target=desk_monitor.run, daemon=True).start()
        threading.Thread(target=remote.run, args=(status, lambda: power('reboot')), daemon=True).start()
        server.serve_forever()
