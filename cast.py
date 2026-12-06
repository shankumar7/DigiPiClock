#!/usr/bin/env python3
"""Put a video, music or the phone's screen on the Pi's own display, over the clock.

Files play in VLC, which uses the Pi's video decoder. A mirrored phone screen is an H.264 stream played
by ffplay as it arrives. One thing is shown at a time, and a tap on the screen ends it.
"""
import os
import pathlib
import re
import select
import shutil
import socket
import subprocess
import sys
import tempfile
import threading
import time

import display

FOLDER = '.digipi-cast'  # at the top of a drive: copies of phone videos, kept only until the next one
VIDEOS = {'.mp4', '.m4v', '.mkv', '.webm', '.mov', '.3gp', '.avi', '.ts', '.mpg', '.mpeg'}
SOUNDS = {'.mp3', '.m4a', '.aac', '.wav', '.flac', '.ogg', '.opus'}
RUNTIME = os.environ.get('XDG_RUNTIME_DIR') or f'/run/user/{os.getuid()}'
SOCKET = os.path.join(RUNTIME, 'digipi-vlc.sock')  # private to this user: the control interface can open anything

_lock = threading.RLock()
_talking = threading.Lock()
now = {'playing': False}
_player = None
_volume = 100


def environment():
    env = dict(os.environ)
    env.setdefault('XDG_RUNTIME_DIR', RUNTIME)
    env.setdefault('WAYLAND_DISPLAY', 'wayland-0')
    env.setdefault('DISPLAY', ':0')
    return env


def spawn(args, stdin=subprocess.DEVNULL):
    # nothing a player prints is read: an unread pipe would stall it, and VLC would take stdin for commands
    return subprocess.Popen(args, stdin=stdin, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, env=environment())


def vlc_command(full):
    # a file:// address, so a name can never be read as an option or as some other kind of stream
    return ['cvlc', '--fullscreen', '--no-video-title-show', '--no-mouse-events', '--no-keyboard-events',
            '--extraintf', 'oldrc', '--rc-unix', SOCKET, '--rc-fake-tty', '--play-and-exit',
            pathlib.Path(full).as_uri(), 'vlc://quit']


FFPLAY = ['ffplay', '-loglevel', 'quiet', '-fs', '-an', '-f', 'h264', '-framerate', '60', '-probesize', '32',
          '-analyzeduration', '0', '-fflags', 'nobuffer', '-flags', 'low_delay', '-framedrop', '-vf', 'setpts=0', '-i', 'pipe:0']


def touchscreen(devices='/proc/bus/input/devices'):
    try:
        with open(devices) as f:
            blocks = f.read().split('\n\n')
    except OSError:
        return None
    for block in blocks:
        if re.search(r'N: Name=".*(ft5x06|[Tt]ouch)', block):
            event = re.search(r'\bevent\d+', block)
            if event:
                return '/dev/input/' + event[0]
    return None


def watch_touch(player):
    """A tap on the Pi's screen ends what is on it."""
    path = touchscreen()
    try:
        fd = os.open(path, os.O_RDONLY | os.O_NONBLOCK) if path else None
    except OSError:
        fd = None
    if fd is None:
        return
    try:
        began = time.monotonic()
        while player.poll() is None:
            if select.select([fd], [], [], .5)[0]:
                os.read(fd, 4096)
                if time.monotonic() - began > 1.5:  # not the tail of an earlier touch
                    stop(player)
    except OSError:
        pass
    finally:
        os.close(fd)


def started(player, kind, name):
    global _player
    _player = player
    now.clear()
    now.update(playing=True, kind=kind, name=name, paused=False)
    display.hold(True)  # night mode and "phone has left" must not darken a film
    threading.Thread(target=watch_touch, args=(player,), daemon=True).start()
    threading.Thread(target=lambda: (player.wait(), ended(player)), daemon=True).start()


def ended(player):
    global _player
    with _lock:
        if _player is not player:
            return
        _player = None
        now.clear()
        now['playing'] = False
        display.hold(False)


def stop(only=None):
    """Ends what is showing; with `only`, just if that is still it."""
    with _lock:
        player = _player
        if player is None or only not in (None, player):
            return
        player.terminate()
        try:
            player.wait(timeout=3)
        except subprocess.TimeoutExpired:
            player.kill()
            player.wait()
        ended(player)


def tidy(full):
    """Earlier phone videos are removed once another is played. Only our own folder is ever touched."""
    folder = os.path.dirname(full)
    if os.path.basename(folder) != FOLDER or os.path.islink(folder):
        return
    with os.scandir(folder) as found:
        for e in found:
            if e.path != full and not e.name.startswith('.') and e.is_file(follow_symlinks=False):
                os.remove(e.path)


def play(full):
    """full: a checked path of a file on a drive."""
    if os.path.splitext(full)[1].lower() not in VIDEOS | SOUNDS or not os.path.isfile(full):
        raise ValueError(full)
    if not shutil.which('cvlc'):
        raise OSError('VLC is not installed on the Pi (sudo apt install vlc)')
    with _lock:
        stop()
        tidy(full)
        try:
            os.remove(SOCKET)
        except FileNotFoundError:
            pass
        started(spawn(vlc_command(full)), 'file', os.path.basename(full))


def ask(command, wait=.15):
    """One command to VLC; what it wrote back, or '' if it is not listening."""
    with _talking:
        try:
            with socket.socket(socket.AF_UNIX) as line:
                line.settimeout(1)
                line.connect(SOCKET)
                line.sendall((command + '\n').encode())
                time.sleep(wait)
                return line.recv(8000).decode(errors='replace')
        except OSError:
            return ''


def number(reply):
    """Answers come mixed with notices: the last line that is only a number."""
    found = [l.strip() for l in reply.splitlines() if l.strip().isdigit()]
    return int(found[-1]) if found else None


def control(action, value=None):
    global _volume
    if action == 'stop':
        return stop()
    if now.get('kind') != 'file':
        raise OSError('nothing is playing')
    if action in ('pause', 'resume'):
        if now['paused'] != (action == 'pause'):
            ask('pause')
            now['paused'] = action == 'pause'
        return
    if type(value) is not int or value < 0:
        raise ValueError(value)
    if action == 'seek':
        was = now['paused']
        if was:
            control('resume')  # VLC ignores a seek while paused
        ask(f'seek {value}')
        if was:
            control('pause')
    elif action == 'volume':
        _volume = min(100, value)
        ask(f'volume {_volume * 256 // 100}')
    else:
        raise ValueError(action)


def status():
    state = dict(now, volume=_volume)
    if state.get('kind') == 'file':
        state.update(position=number(ask('get_time')) or 0, duration=number(ask('get_length')) or 0)
    return state


def mirror(read, accept):
    """Shows an H.264 stream until it ends or someone stops it. accept() is called once the player runs."""
    if not shutil.which('ffplay'):
        raise OSError('ffmpeg is not installed on the Pi')
    with _lock:
        if now.get('kind') == 'mirror':
            raise OSError('a screen is already being mirrored')
        stop()
        player = spawn(FFPLAY, stdin=subprocess.PIPE)
        started(player, 'mirror', 'Phone screen')
    try:
        accept()
        while player.poll() is None:
            block = read(65536)
            if not block:
                break
            player.stdin.write(block)
            player.stdin.flush()
    except OSError:  # the phone went away, or the player was stopped
        pass
    finally:
        stop(player)


def selftest():
    assert number('status change: ( play state: 3 )\r\n12\r\n') == 12 and number('seek: returned 0\r\n') is None
    odd = vlc_command('/srv/nas/usb1/-vvv #1?.mp4')
    assert odd[-2].startswith('file:///') and '#' not in odd[-2] and ' ' not in odd[-2]
    with tempfile.TemporaryDirectory() as top:
        devices = os.path.join(top, 'devices')
        with open(devices, 'w') as f:
            f.write('N: Name="keyboard"\nH: Handlers=kbd event0\n\nN: Name="10-0038 generic ft5x06 (79)"\nH: Handlers=mouse1 event8 \n')
        assert touchscreen(devices) == '/dev/input/event8'
        folder = os.path.join(top, FOLDER)
        os.mkdir(folder)
        for n in ('old.mp4', 'new.mp4'):
            open(os.path.join(folder, n), 'w').close()
        open(os.path.join(top, 'mine.mp4'), 'w').close()
        tidy(os.path.join(top, 'mine.mp4'))
        assert os.path.exists(os.path.join(folder, 'old.mp4'))
        tidy(os.path.join(folder, 'new.mp4'))
        assert os.listdir(folder) == ['new.mp4'] and os.path.exists(os.path.join(top, 'mine.mp4'))
    for bad in ('/etc/passwd', '/nowhere/x.mp4'):
        try:
            play(bad)
            raise AssertionError(bad)
        except ValueError:
            pass
    assert status()['playing'] is False
    print('cast selftest ok')


if __name__ == '__main__':
    selftest() if sys.argv[1:] == ['--selftest'] else sys.exit(__doc__)
