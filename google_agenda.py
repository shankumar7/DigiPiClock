#!/usr/bin/env python3
"""Google Tasks (view and tick off) and read-only Calendar for the Tasks view.

Sign in once on a computer with a browser:
    python3 google_agenda.py auth path/to/client_secret.json
then copy ~/.config/digipi/google.json to the same path on the Pi.
"""
import base64, hashlib, json, os, secrets, sys, threading, time, webbrowser
from datetime import date, datetime, timedelta, timezone
from http.server import BaseHTTPRequestHandler, HTTPServer
from urllib.error import HTTPError
from urllib.parse import parse_qs, quote, urlencode, urlparse
from urllib.request import Request, urlopen

TOKEN_FILE = os.path.expanduser('~/.config/digipi/google.json')
TOKEN_URL = 'https://oauth2.googleapis.com/token'
SCOPES = ('https://www.googleapis.com/auth/tasks '
          'https://www.googleapis.com/auth/calendar.events.readonly')
TASKS = 'https://tasks.googleapis.com/tasks/v1'
CALENDAR = 'https://www.googleapis.com/calendar/v3/calendars/primary/events'
REFRESH_SECONDS, RETRY_SECONDS = 300, 60

_lock = threading.Lock()
_cache = {'state': 'loading', 'tasks': [], 'events': [], 'updated': None}
_next = 0
_ticked = set()  # tasks ticked off here, so that they can be un-ticked


def post(url, data):
    with urlopen(Request(url, urlencode(data).encode()), timeout=8) as r:
        return json.load(r)


def patch(url, token, data):
    req = Request(url, json.dumps(data).encode(), method='PATCH',
                  headers={'Authorization': f'Bearer {token}', 'Content-Type': 'application/json'})
    with urlopen(req, timeout=8) as r:
        return json.load(r)


def access_token():
    with open(TOKEN_FILE) as f:
        saved = json.load(f)
    return post(TOKEN_URL, dict(saved, grant_type='refresh_token'))['access_token']


def set_done(list_id, task_id, done, token=access_token, send=patch):
    """Tick a task off, or undo that. Returns None on success, else a message for the screen."""
    global _next
    with _lock:
        key = (list_id, task_id)
        # Only tasks this screen has shown may be changed.
        if key not in _ticked and key not in {(t['listId'], t['id']) for t in _cache['tasks']}:
            return 'That task is no longer in the list.'
        change = {'status': 'completed'} if done else {'status': 'needsAction', 'completed': None}
        try:
            send(f"{TASKS}/lists/{quote(list_id, safe='')}/tasks/{quote(task_id, safe='')}", token(), change)
        except FileNotFoundError:
            return 'Sign in to Google first.'
        except HTTPError as e:
            return ('Sign in to Google again to allow ticking off tasks.' if e.code in (400, 401, 403)
                    else 'Google refused the change.')
        except (OSError, ValueError, KeyError):
            return 'Google cannot be reached. Nothing was changed.'
        _ticked.add(key)
        _next = 0  # fetch fresh data next time
        return None


def get(url, token, params):
    req = Request(f'{url}?{urlencode(params)}', headers={'Authorization': f'Bearer {token}'})
    with urlopen(req, timeout=8) as r:
        return json.load(r)


def fetch(token, now, get=get):
    # shortcut: first 100 tasks per list and 20 lists, follow nextPageToken if that is ever too few.
    tasks = []
    for lst in get(f'{TASKS}/users/@me/lists', token, {'maxResults': 20}).get('items', []):
        found = get(f"{TASKS}/lists/{quote(lst['id'], safe='')}/tasks", token,
                    {'showCompleted': 'false', 'maxResults': 100})
        for t in found.get('items', []):
            if t.get('title') and t.get('status') != 'completed':
                # The API only carries a date in "due"; the time of day is not available.
                tasks.append({'id': t['id'], 'listId': lst['id'], 'title': t['title'], 'list': lst.get('title', ''),
                              'due': (t.get('due') or '')[:10] or None})
    tasks.sort(key=lambda t: (t['due'] is None, t['due'] or ''))
    stamp = lambda d: d.astimezone(timezone.utc).strftime('%Y-%m-%dT%H:%M:%SZ')
    found = get(CALENDAR, token, {'timeMin': stamp(now), 'timeMax': stamp(now + timedelta(days=7)),
                                  'singleEvents': 'true', 'orderBy': 'startTime', 'maxResults': 10})
    events = [{'title': e.get('summary') or '(No title)',
               'start': e['start'].get('dateTime') or e['start'].get('date'),
               'allDay': 'date' in e['start']}
              for e in found.get('items', []) if e.get('status') != 'cancelled']
    return tasks, events


def agenda():
    """Cached result for the page. Keeps the last good data while offline."""
    global _next
    with _lock:
        if time.monotonic() < _next:
            return dict(_cache)
        try:
            tasks, events = fetch(access_token(), datetime.now(timezone.utc))
            _cache.update(state='ok', tasks=tasks, events=events, updated=int(time.time()))
            _next = time.monotonic() + REFRESH_SECONDS
        except FileNotFoundError:
            _cache.update(state='signin', tasks=[], events=[], updated=None)
            _next = time.monotonic() + 10
        except HTTPError as e:
            # 400/401 from Google: the saved sign-in was revoked or expired. 403: API not enabled.
            expired = e.code in (400, 401)
            _cache.update(state='signin' if expired else 'denied' if e.code == 403 else 'offline')
            if expired:
                _cache.update(tasks=[], events=[], updated=None)
            _next = time.monotonic() + RETRY_SECONDS
        except (OSError, ValueError, KeyError):
            _cache.update(state='offline')
            _next = time.monotonic() + RETRY_SECONDS
        return dict(_cache)


def sign_in(client_file):
    with open(client_file) as f:
        client = json.load(f)['installed']
    verifier, state = secrets.token_urlsafe(64), secrets.token_urlsafe(16)
    challenge = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).rstrip(b'=').decode()
    got = {}

    class Callback(BaseHTTPRequestHandler):
        def do_GET(self):
            q = {k: v[0] for k, v in parse_qs(urlparse(self.path).query).items()}
            if q.get('state') != state:
                return self.send_error(404)
            got.update(q)
            self.send_response(200)
            self.end_headers()
            self.wfile.write(b'Done. You can close this tab.')

        def log_message(self, *args):
            pass

    server = HTTPServer(('127.0.0.1', 0), Callback)
    redirect = f'http://127.0.0.1:{server.server_port}'
    url = 'https://accounts.google.com/o/oauth2/v2/auth?' + urlencode({
        'client_id': client['client_id'], 'redirect_uri': redirect, 'response_type': 'code',
        'scope': SCOPES, 'access_type': 'offline', 'prompt': 'consent', 'state': state,
        'code_challenge': challenge, 'code_challenge_method': 'S256'})
    print(f'Open this link to sign in:\n\n{url}\n')
    webbrowser.open(url)
    while not got:
        server.handle_request()
    if 'code' not in got:
        sys.exit(f"Sign-in failed: {got.get('error')}")
    keys = {'client_id': client['client_id'], 'client_secret': client['client_secret']}
    reply = post(TOKEN_URL, dict(keys, code=got['code'], code_verifier=verifier,
                                 redirect_uri=redirect, grant_type='authorization_code'))
    if 'refresh_token' not in reply:
        sys.exit('Google returned no refresh token.')
    os.makedirs(os.path.dirname(TOKEN_FILE), mode=0o700, exist_ok=True)
    with os.fdopen(os.open(TOKEN_FILE, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600), 'w') as f:
        json.dump(dict(keys, refresh_token=reply['refresh_token']), f)
    print(f'Saved {TOKEN_FILE}')


def selftest():
    def fake(url, token, params):
        if url.endswith('/lists'):
            return {'items': [{'id': 'a/b', 'title': 'Home'}]}
        if url.endswith('/tasks'):
            assert 'a%2Fb' in url
            return {'items': [{'id': '1', 'title': 'later'}, {'id': '2', 'title': ''},
                              {'id': '3', 'title': 'done', 'status': 'completed'},
                              {'id': '4', 'title': 'soon', 'due': '2026-12-02T00:00:00.000Z'}]}
        return {'items': [{'summary': 'Holiday', 'start': {'date': '2026-12-02'}},
                          {'start': {'dateTime': '2026-12-02T10:00:00+05:30'}},
                          {'status': 'cancelled', 'start': {}}]}
    tasks, events = fetch('x', datetime.now(timezone.utc), fake)
    assert [t['title'] for t in tasks] == ['soon', 'later'] and tasks[0]['due'] == '2026-12-02'
    assert [(e['title'], e['allDay']) for e in events] == [('Holiday', True), ('(No title)', False)]
    sent = []
    _cache['tasks'] = tasks
    call = lambda *a: set_done(*a, token=lambda: 'x', send=lambda url, tok, body: sent.append((url, body)))
    assert call('a/b', 'unknown', True) and not sent
    assert call('a/b', '4', True) is None and sent[-1][1] == {'status': 'completed'} and 'a%2Fb/tasks/4' in sent[-1][0]
    _cache['tasks'] = []
    assert call('a/b', '4', False) is None and sent[-1][1]['completed'] is None  # undo after it left the list
    _ticked.clear()
    print('agenda selftest ok')


if __name__ == '__main__':
    if sys.argv[1:2] == ['auth'] and len(sys.argv) == 3:
        sign_in(sys.argv[2])
    elif sys.argv[1:] == ['--selftest']:
        selftest()
    else:
        sys.exit(__doc__)
