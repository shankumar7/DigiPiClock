#!/usr/bin/env python3
"""Restart the kiosk browser when it paints nothing. Started by kiosk.sh beside Chromium: blank.py <chromium pid>."""
import os, signal, subprocess, sys, tempfile, time

from PIL import Image

SHOT = os.path.join(tempfile.gettempdir(), 'kiosk-check.png')


def blank(path):
    """True for one flat colour; flat dark is the page's own night dimming, so it is left alone."""
    low, high = Image.open(path).convert('L').getextrema()
    return low == high and high > 40


def watch(pid, grace=90, every=30, strikes=3):
    time.sleep(grace)  # Chromium needs a while to draw after a boot
    bad = 0
    while True:
        try:
            os.kill(pid, 0)
        except ProcessLookupError:
            return
        shot = subprocess.run(['grim', SHOT], capture_output=True).returncode == 0
        bad = bad + 1 if shot and blank(SHOT) else 0
        if bad >= strikes:
            os.kill(pid, signal.SIGTERM)  # lwrespawn starts kiosk.sh again
            return
        time.sleep(every)


def selftest():
    for colour, size, want in (((60, 60, 60), None, True), ((0, 0, 0), None, False), ((12, 19, 16), None, False)):
        Image.new('RGB', (80, 48), colour).save(SHOT)
        assert blank(SHOT) is want, colour
    page = Image.new('RGB', (80, 48), (60, 60, 60))
    page.putpixel((3, 3), (240, 237, 225))
    page.save(SHOT)
    assert not blank(SHOT)
    os.remove(SHOT)
    print('blank selftest ok')


if __name__ == '__main__':
    selftest() if sys.argv[1:] == ['--selftest'] else watch(int(sys.argv[1]))
