"""
API test: fills every field the API accepts, then calls every route of every controller.
Started by run.sh against a fresh server in Docker; standard library only.

Fails on:
- any 5XX answer,
- a setup call that does not answer the way the test needs it (marked with ok=...),
- an ERROR line in the server log, except the push setup errors every local run has,
- a controller route the test never calls (a new endpoint must be added here).

At the end it prints, per collection, the fields that no stored document fills. That list is
information, not a failure: it shows where the test (or the data model) leaves fields empty.

Firebase and APNs are not configured, so pushes are attempted, never delivered. Mails are off: the
server runs like the test server (APNS_DEBUG=true), which sends none.
"""
import base64, calendar, hashlib, hmac, json, os, re, socket, struct, subprocess, sys, threading, time, urllib.error, urllib.parse, urllib.request, uuid, zlib

LOG, MONGO_CONTAINER, PORT, PASSWORD, ROOT, SERVER_CONTAINER = sys.argv[1], sys.argv[2], int(sys.argv[3]), sys.argv[4], sys.argv[5], sys.argv[6]
BASE = f'http://127.0.0.1:{PORT}'
SRC = os.path.join(ROOT, 'src/main/kotlin/com/lerchenflo/schneaggchatv3server')
NOW = int(time.time() * 1000)
MIN, HOUR, DAY = 60_000, 3_600_000, 86_400_000

# ERROR lines a local run always has: no push keys in the container
ALLOWED_ERROR_TAGS = {
    'init_apns_key_missing', 'init_apns_config_missing', 'init_apns_failed', 'init_firebase_config_missing',
    'send_fcm_unexpected', 'send_apns_failed', 'send_apns_unexpected',
}

# ─── HTTP ─────────────────────────────────────────────────────────────────────

def request(method, path, token=None, body=None, params=None, data=None, ctype=None, text=None, stream=False):
    url = BASE + path + ('?' + urllib.parse.urlencode(params) if params else '')
    headers = {}
    if token:
        headers['Authorization'] = 'Bearer ' + token
    if body is not None:
        data, ctype = json.dumps(body).encode(), 'application/json'
    if text is not None:
        data, ctype = text.encode(), 'text/plain'
    if ctype:
        headers['Content-Type'] = ctype
    req = urllib.request.Request(url, method=method, data=data, headers=headers)
    log_offset = os.path.getsize(LOG)
    try:
        with urllib.request.urlopen(req, timeout=20) as r:
            return r.status, ('' if stream else r.read().decode(errors='replace'))
    except urllib.error.HTTPError as e:
        if e.code not in (401, 429):  # those log no reason
            # Else the late line would be taken for the reason of the next refusal
            Hidden(log_offset).wait_for_reason(1)
        return e.code, e.read().decode(errors='replace')
    except Exception as e:
        return 0, f'{type(e).__name__}: {e}'


class Multipart(bytes):
    """A multipart body that remembers its parts (the wrong-value pass changes them one by one)."""


def multipart(parts):
    """parts: list of (name, value, filename or None, content type or None)."""
    boundary = '----apitest' + uuid.uuid4().hex
    out = b''
    for name, value, filename, ctype in parts:
        out += f'--{boundary}\r\nContent-Disposition: form-data; name="{name}"'.encode()
        if filename:
            out += f'; filename="{filename}"'.encode()
        out += b'\r\n'
        if ctype:
            out += f'Content-Type: {ctype}\r\n'.encode()
        out += b'\r\n' + (value if isinstance(value, bytes) else str(value).encode()) + b'\r\n'
    out = Multipart(out + f'--{boundary}--\r\n'.encode())
    out.parts = list(parts)
    return out, 'multipart/form-data; boundary=' + boundary


def json_part(name, obj):
    return (name, json.dumps(obj), None, 'application/json')


def norm(route):
    return re.sub(r'\{[^}]*\}', '{}', route.rstrip('/') or '/')


called, failures = set(), []
# The first 2XX call of every route: the wrong-value pass at the end starts from it
TEMPLATES = {}
# Every JSON body and socket frame, scanned at the end for name fields that were replaced by user ids
bodies, socket_frames = [], []
NAME_KEYS = {'memberName', 'actorName', 'userName', 'invitedUserNames', 'creatorName', 'authorName', 'updatedByName', 'requestingUserName'}


# The only texts a refusal may answer with (docs/done/error-answers-plan.md); every other reason is only in the server log
USER_MISTAKES = re.compile('|'.join((
    r'CHAT_[A-Z_]+', r'UPLOAD_(DAILY_LIMIT|STORAGE_FULL)', r'Invalid credentials', r'Too many failed login attempts for this account\. Please try again later\.', r'This entry was changed at the same time\. Please try again\.',
    # chats, extensions, events
    r'User is not in this group', r'User is already in this group', r'User is already admin', r'User is not an admin',
    r'Cannot remove the last admin\. Promote someone else first\.', r'Only the creator or a group admin can delete this (extension|item)',
    r'Sign-up is closed', r'Event is full', r"The group's delete timer is already over", r'This event has no group to join',
    r'You created this event, you are always going', r'You joined this event, leave the group chat first',
    r'You can not (edit|change) this event, you are not the creator', r'You can not access this event',
    # messages, polls
    r'This poll was deleted', r'Pick the parent option first', r'Custom answers are not allowed for this poll', r'This poll does not accept votes',
    r'Poll is closed', r'This entry is full', r'You already made the max amount of custom answers allowed',
    r'This poll has reached the maximum number of options', r'Deleting options is not allowed for this poll',
    r'You can only delete options you created', r'Only the poll creator can edit a poll', r'Only the sender can (edit|delete) a message',
    r'You can not edit a deleted message', r'Cannot react to deleted message',
    # friends, account
    r'The friendship changed at the same moment', r'Cannot send friend request - user is blocked', r'Already friends',
    r'Only the recipient can decline a friend request', r'You are not friends with this user', r'A user with this (username|email|username or email) already exists',
    r'Password can not be the same', r'You need to wait 5 minutes before sending the next mail',
    # Schneaggguess daily
    r'The day is over', r'Guess round \d first', r'Guess the rounds in order', r'Guess this round first', r'Round \d is already guessed',
    r'The daily score of that day is already submitted',
)))
# How the exception handler starts the log line with the reason of a refusal
LOGGED_REASON = re.compile(r'(Illegal argument Error|ResponseStatus Error|Validation Error|NoResourceFound Error) happened: |Server error \(|'
                           r'Wrong request method: |Unreadable request body on |Upload too large on |Bad request parameter on |Optimistic locking retries')


class Hidden(str):
    """The empty body of a refusal. str() gives the reason the server logged for it instead, so the checks
    see why a request was refused although the client does not."""

    def __new__(cls, log_offset):
        body = super().__new__(cls, '')
        body.log_offset, body.reason = log_offset, None
        return body

    def wait_for_reason(self, seconds):
        """The server writes its log a moment after the answer."""
        deadline = time.time() + seconds
        while self.reason is None:
            with open(LOG, errors='ignore') as log:
                log.seek(self.log_offset)
                self.reason = next((line[m.start():].strip() for line in log for m in [LOGGED_REASON.search(line)] if m), None)
            if self.reason is None:
                if time.time() > deadline:
                    return
                time.sleep(.01)

    def __str__(self):
        self.wait_for_reason(2)
        return self.reason or '(no reason in the server log)'


def call(method, route, token=None, ok=None, vars=None, **kw):
    """Calls a route, records it for the coverage check and fails on 5XX, an unexpected status or a refusal
    that tells its reason although it is no user mistake."""
    log_offset = os.path.getsize(LOG)
    path = route
    for k, v in (vars or {}).items():
        path = path.replace('{' + k + '}', urllib.parse.quote(str(v), safe=''))
    code, text = request(method, path, token, **kw)
    called.add((method, norm(route)))
    expected = ok if isinstance(ok, (list, tuple, set)) else ((ok,) if ok is not None else None)
    # 509 is the daily upload limit: an answer to the user, only right where the call expects it
    bad = (code >= 500 and not (code == 509 and 509 in (expected or ()))) or code == 0 or (expected is not None and code not in expected)
    label = f'{method} {path}'[:110]
    if bad:
        failures.append(f'{label} -> {code} {text[:200]}')
        print(f'FAIL {label} -> {code} {text[:200]}')
    else:
        print(f'ok   {label} -> {code}')
    if code >= 400 and text and not USER_MISTAKES.fullmatch(text) and '"rate_limited"' not in text:
        check(False, f'{label} -> {code} tells its reason: {text[:160]}')
    if 200 <= code < 300 and (method, norm(route)) not in TEMPLATES:
        TEMPLATES[(method, norm(route))] = {'route': route, 'token': token, 'vars': dict(vars or {}), 'kw': dict(kw)}
    if code >= 400 and not text:
        return code, Hidden(log_offset)
    if text[:1] in '{[':
        bodies.append((f'{method} {norm(route)}', text))
    try:
        return code, json.loads(text)
    except Exception:
        return code, text


def check(ok, label):
    """Records a content check that is not a status code."""
    if ok:
        print(f'ok   {label}')
    else:
        failures.append(label)
        print(f'FAIL {label}')


def rejected_for(body, why, label):
    """A rejection must fail for the intended reason, not for some other validation on the way.
    A CHAT_* code (plan section 2, "Refused chat actions") must be the whole body."""
    if why.startswith('CHAT_'):
        check(str(body).strip() == why, f'{label}: refused with {why} (plan 2): {str(body)[:160]}')
    else:
        check(why in str(body), f'{label}: rejected because "{why}": {str(body)[:160]}')


# docs/E2E_ROADMAP_SERVER_PLAN.md section 2: the status of every refused chat action
CHAT_STATUS = {'CHAT_NOT_FOUND': 404, 'CHAT_NOT_MEMBER': 403, 'CHAT_NOT_FRIENDS': 403, 'CHAT_DIRECT_NOT_ALLOWED': 400, 'CHAT_ADMIN_ONLY': 403}


def refused(why, method, route, tok, label, **kw):
    """A chat action the plan refuses: the code's status, exactly the code as body."""
    code, body = call(method, route, tok, ok=CHAT_STATUS[why], **kw)
    rejected_for(body, why, label)
    return body


def pic_on_sync_row(tok, user_id):
    """profilePicUpdatedAt of user_id's row in the token owner's /users/sync, 'missing' without a row."""
    code, body = call('POST', '/users/sync', tok, body=[], ok=200)
    rows = body.get('updatedUsers', []) if isinstance(body, dict) else []
    return next((r for r in rows if r.get('id') == user_id), {}).get('profilePicUpdatedAt', 'missing')


def pic_on_socket(ws, user_id):
    """profilePicUpdatedAt of the newest socket userchange for user_id, 'missing' when none came."""
    time.sleep(.6)
    rows = [m['user'] for m in ws.messages if m.get('_class') == 'userchange' and (m.get('user') or {}).get('id') == user_id]
    ws.messages.clear()
    return rows[-1].get('profilePicUpdatedAt', 'missing') if rows else 'missing'


def mongo(js):
    o = subprocess.run(['docker', 'exec', MONGO_CONTAINER, 'mongosh', '--quiet', 'db', '--eval', js], capture_output=True, text=True)
    return (o.stdout.strip() + o.stderr.strip())


def jwt_claims(token):
    p = token.split('.')[1]
    return json.loads(base64.urlsafe_b64decode(p + '=' * (-len(p) % 4)))


def forged_token():
    """A token with a valid shape and alice's id, signed with a wrong key."""
    enc = lambda obj: base64.urlsafe_b64encode(json.dumps(obj).encode()).rstrip(b'=').decode()
    claims = {**jwt_claims(A['accessToken']), 'exp': int(time.time()) + 3600}
    return enc({'alg': 'HS256', 'typ': 'JWT'}) + '.' + enc(claims) + '.' + base64.urlsafe_b64encode(os.urandom(32)).rstrip(b'=').decode()


def unsigned_token():
    enc = lambda obj: base64.urlsafe_b64encode(json.dumps(obj).encode()).rstrip(b'=').decode()
    return enc({'alg': 'none', 'typ': 'JWT'}) + '.' + enc({**jwt_claims(A['accessToken']), 'exp': int(time.time()) + 3600}) + '.'


def find_all(obj, pred):
    """Every dict in a nested response for which pred(dict) holds."""
    out = []
    if isinstance(obj, dict):
        if pred(obj):
            out.append(obj)
        for v in obj.values():
            out += find_all(v, pred)
    elif isinstance(obj, list):
        for v in obj:
            out += find_all(v, pred)
    return out

# ─── Test media ───────────────────────────────────────────────────────────────

def png(w=48, h=48):
    rows = b''.join(b'\x00' + b''.join(bytes([x * 5 % 256, y * 5 % 256, 160]) for x in range(w)) for y in range(h))

    def chunk(kind, data):
        c = kind + data
        return struct.pack('>I', len(data)) + c + struct.pack('>I', zlib.crc32(c) & 0xffffffff)
    return b'\x89PNG\r\n\x1a\n' + chunk(b'IHDR', struct.pack('>IIBBBBB', w, h, 8, 2, 0, 0, 0)) + chunk(b'IDAT', zlib.compress(rows)) + chunk(b'IEND', b'')


PNG = png()
M4A = b'\x00\x00\x00\x20ftypM4A \x00\x00\x00\x00M4A mp42isom\x00\x00\x00\x00' + os.urandom(2048)

# ─── WebSocket (only to fill the live location fields) ───────────────────────

class WS:
    def __init__(s, tok):
        s.s = socket.create_connection(('127.0.0.1', PORT), timeout=5)
        k = base64.b64encode(os.urandom(16)).decode()
        s.s.sendall(f'GET /ws HTTP/1.1\r\nHost: 127.0.0.1:{PORT}\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: {k}\r\nSec-WebSocket-Version: 13\r\nAuthorization: Bearer {tok}\r\n\r\n'.encode())
        b = b''
        while b'\r\n\r\n' not in b:
            b += s.s.recv(1)
        s.status = b.split(b'\r\n')[0].decode()
        s.s.settimeout(None)
        s.messages = []  # JSON of every text frame the server sent
        s.closed = False
        threading.Thread(target=s.drain, daemon=True).start()

    def drain(s):
        buf, part = b'', b''
        try:
            while True:
                chunk = s.s.recv(65536)
                if not chunk:
                    break
                buf += chunk
                # Server frames are never masked: opcode, length (7 bit, 16 bit or 64 bit), payload
                while len(buf) >= 2:
                    op, n, i = buf[0] & 0x0f, buf[1] & 0x7f, 2
                    if n == 126:
                        if len(buf) < 4:
                            break
                        n, i = struct.unpack('>H', buf[2:4])[0], 4
                    elif n == 127:
                        if len(buf) < 10:
                            break
                        n, i = struct.unpack('>Q', buf[2:10])[0], 10
                    if len(buf) < i + n:
                        break
                    fin, (payload, buf) = buf[0] & 0x80, (buf[i:i + n], buf[i + n:])
                    # A long text message comes in fragments: opcode 1 without FIN, then continuations (opcode 0)
                    if op in (0, 1):
                        part = (part if op == 0 else b'') + payload
                        if fin:
                            try:
                                s.messages.append(json.loads(part))
                                socket_frames.append(s.messages[-1])
                            except Exception:
                                pass
                    elif op == 8:
                        s.closed = True
                    elif op == 9:  # answer the server's ping, so a socket kept open for minutes is not dropped
                        s.send_raw(payload, opcode=10)
        except Exception:
            pass
        s.closed = True

    def send(s, obj):
        s.send_raw(json.dumps(obj).encode())

    def send_raw(s, d, opcode=1):
        """One frame of any size and opcode (1 text, 2 binary), masked like a client's."""
        m = os.urandom(4)
        if len(d) < 126:
            size = bytes([0x80 | len(d)])
        elif len(d) < 65536:
            size = bytes([0x80 | 126]) + struct.pack('>H', len(d))
        else:
            size = bytes([0x80 | 127]) + struct.pack('>Q', len(d))
        mask = (m * (len(d) // 4 + 1))[:len(d)]
        s.s.sendall(bytes([0x80 | opcode]) + size + m + bytes(a ^ b for a, b in zip(d, mask)))

    def close(s):
        try:
            m = os.urandom(4)
            d = struct.pack('>H', 1000)
            s.s.sendall(bytes([0x88, 0x80 | len(d)]) + m + bytes(c ^ m[i % 4] for i, c in enumerate(d)))
            time.sleep(.3)
            s.s.close()
        except Exception:
            pass

# ─── Routes and models read from the sources ──────────────────────────────────

def source_routes():
    routes = set()
    for dirpath, _, files in os.walk(SRC):
        for f in files:
            if not f.endswith('.kt'):
                continue
            s = open(os.path.join(dirpath, f), encoding='utf-8').read()
            if not re.search(r'^@(Rest)?Controller', s, re.M):
                continue
            m = re.search(r'^@RequestMapping\(\s*(?:value\s*=\s*)?"([^"]*)"', s, re.M)
            prefix = m.group(1) if m else ''
            for mm in re.finditer(r'@(Get|Post|Put|Delete|Patch)Mapping(?:\(([^)]*)\))?', s):
                args = (mm.group(2) or '').strip()
                pm = re.match(r'(?:value\s*=\s*|path\s*=\s*)?"([^"]*)"', args)
                routes.add((mm.group(1).upper(), norm(prefix + (pm.group(1) if pm else ''))))
    return routes


def enum_entries(path, enum_name):
    s = open(os.path.join(SRC, path), encoding='utf-8').read()
    body = s[s.index('enum class ' + enum_name):]
    end = re.search(r'^}', body, re.M)
    body = body[:end.start()] if end else body
    return re.findall(r'^ {4}([A-Z][A-Z0-9_]*)\s*(?:\(|,|;|$)', body, re.M)


def all_enums():
    enums = {}
    for dirpath, _, files in os.walk(SRC):
        for f in files:
            if f.endswith('.kt'):
                s = open(os.path.join(dirpath, f), encoding='utf-8').read()
                for m in re.finditer(r'enum class (\w+)[^{]*\{([^}]*)\}', s):
                    enums.setdefault(m.group(1), re.findall(r'^\s*([A-Z][A-Z0-9_]*)\b', m.group(2).split(';')[0], re.M))
    return enums


def camel(key):
    parts = key.lower().split('_')
    return parts[0] + ''.join(p.capitalize() for p in parts[1:])


def location_datas():
    """One LocationData per subtype from LocationData.kt, every attribute filled with a valid value."""
    s = open(os.path.join(SRC, 'schneaggmap/LocationData.kt'), encoding='utf-8').read()
    wire = dict(re.findall(r'JsonSubTypes\.Type\(value = LocationData\.(\w+)::class,\s*name = "(\w+)"\)', s))
    enums = all_enums()
    starts = [(m.start(), m.group(1)) for m in re.finditer(r'^    (?:data )?class (\w+)', s, re.M)]
    out = []
    for i, (pos, cls) in enumerate(starts):
        if cls not in wire:
            continue
        body = s[pos:starts[i + 1][0] if i + 1 < len(starts) else len(s)]
        data = {'_class': wire[cls]}
        for m in re.finditer(r'AttributeDefinition\.(\w+)Def\s*\(([^)]*(?:\([^)]*\)[^)]*)*)\)', body):
            kind, args = m.group(1), m.group(2)
            key = re.search(r'AttributeKey\.(\w+)', args).group(1)
            lo = re.search(r'min = (-?[\d.]+)', args)
            hi = re.search(r'max = (-?[\d.]+)', args)
            if kind == 'Int':
                value = {'_class': 'int', 'value': int(float(lo.group(1))) + 1 if lo else 50}
            elif kind == 'Rating':
                value = {'_class': 'int', 'value': int(hi.group(1)) if hi else 5}
            elif kind in ('Double', 'Distance', 'Price'):
                value = {'_class': 'double', 'value': 4.5}
            elif kind == 'Bool':
                value = {'_class': 'bool', 'value': True}
            elif kind in ('Long', 'DateTime'):
                value = {'_class': 'long', 'value': NOW - MIN}  # recent: also a fresh sighting
            elif kind == 'Enum':
                opts = enums.get(re.search(r'options = (\w+)\.entries', args).group(1), ['UNKNOWN'])
                value = {'_class': 'string', 'value': opts[0]}
            else:  # String, Secret
                value = {'_class': 'string', 'value': f'test {key.lower()}'}
            data[camel(key)] = value
        out.append(data)
    return out

# ─── Start ────────────────────────────────────────────────────────────────────

for _ in range(240):
    if request('GET', '/public/test')[0] == 200:
        break
    time.sleep(1)
else:
    sys.exit('server not up')
print('server up')

# Stored before this start under the names from before 3.1.3 (OLD_NAMES_JS in run.sh), one marked row each.
# The marked rows are removed again right after the check, so they change no count further down.
RENAMED = {
    'refreshTokens': 'users_refresh_tokens', 'friendships': 'users_friendships', 'friendship_settings': 'users_friendship_settings',
    'userlocations': 'users_locations', 'socketconnections': 'users_connections', 'app_logs': 'server_logs',
    'logs': 'server_user_logs', 'request_counts': 'server_request_counts', 'counters': 'server_counters',
    'chatmembers': 'chats_members', 'chat_extensions': 'chats_extensions', 'gamescores': 'games_scores',
    'map_entry_versions': 'map_entries_versions', 'faqentries': 'website_faq', 'donations': 'website_donations',
}
moved = json.loads(mongo("""print(JSON.stringify(db.getCollectionNames().flatMap(name =>
    db[name].find({oldName: {$exists: true}}).toArray().map(row => [row.oldName, name, row._class]))))"""))
check({old: new for old, new, _ in moved} == RENAMED and len(moved) == len(RENAMED), f'startup renames the collections and keeps the rows: {moved}')
check(not [x for x in moved if '.' in x[2]], f'startup gives rows with a full class name the alias: {moved}')
left_names = [x for x in json.loads(mongo('print(JSON.stringify(db.getCollectionNames()))')) if x in RENAMED]
check(left_names == [], f'startup leaves no collection under an old name: {left_names}')
indexes = json.loads(mongo('print(JSON.stringify(db.users_friendships.getIndexes().map(i => [i.name, !!i.unique])))'))
check(['old_test_idx', False] in indexes and ['userId1_userId2_unique_idx', True] in indexes, f'a renamed collection has its old indexes and those of the class: {indexes}')
start_log = open(LOG, errors='replace').read()
check('full class name deeper in a row, 1 times at part: com.lerchenflo.schneaggchatv3server.old.Part' in start_log, 'startup logs a full class name deeper in a row')
check('Collection old_test_leftover (1 rows) is used by no code' in start_log and mongo('print(db.old_test_leftover.countDocuments())').strip() == '1',
      'startup logs a collection no class belongs to and keeps it')
unused = [x for x in json.loads(mongo('print(JSON.stringify(db.getCollectionNames()))')) if x in ('migrations', 'map_subtypes')]
check(unused == [] and 'Collection migrations (2 rows) deleted' in start_log, f'startup deletes the two collections left over from earlier versions: {unused}')
mongo('db.getCollectionNames().forEach(name => db[name].deleteMany({oldName: {$exists: true}})); db.old_test_leftover.drop(); db.users_friendships.dropIndex("old_test_idx")')

# Public pages and endpoints
call('GET', '/public/test', ok=200)
code, server_version = call('GET', '/public/version', ok=200)
check(isinstance(server_version, dict) and re.fullmatch(r'\d+\.\d+\.\d+', str(server_version.get('version'))),
      f'server version: the version from build.gradle.kts without logging in: {server_version}')
call('GET', '/public/faq', ok=200)
call('GET', '/public/donations', ok=200)
# Contributors: run.sh points the server's GitHub address to a closed port, so GitHub is never asked here
started = time.time()
code, contributors = call('GET', '/public/contributors', ok=200)
check(contributors == {'updatedAt': None, 'contributors': []}, f'contributors: empty list while GitHub can not be reached: {str(contributors)[:200]}')
call('GET', '/public/contributors', ok=200)
check(time.time() - started < 5, f'contributors: a failed fetch is not repeated for every visitor ({time.time() - started:.1f} s)')
call('GET', '/stats.html', ok=200)
call('GET', '/faq.html', ok=200)
call('GET', '/donations.html', ok=200)
# Pages without data are templates too (shared header/footer fragment), each with its own route
for page in ('/', '/privacypolicy.html', '/impressum.html', '/delete_account.html', '/reset_password.html', '/reset_password_form.html'):
    call('GET', page, ok=200)
call('GET', '/chefdev.html', ok=200)
# The admin page only runs its own inlined script: the CSP names exactly that script's hash
with urllib.request.urlopen(BASE + '/chefdev.html') as resp:
    csp, page_html = resp.headers.get('Content-Security-Policy') or '', resp.read().decode()
inline = re.findall(r'<script>(.*?)</script>', page_html, re.S)
digest = base64.b64encode(__import__('hashlib').sha256(inline[0].encode()).digest()).decode() if len(inline) == 1 else ''
check(len(inline) == 1 and f"script-src 'sha256-{digest}'" in csp and "default-src 'none'" in csp and "frame-ancestors 'none'" in csp
      and 'unsafe-eval' not in csp and "'unsafe-inline'" not in csp.split('script-src')[1].split(';')[0], f'admin page CSP: only its own script runs: {csp[:200]}')
# Every other page only runs script files of this server, so none may have an inline script or handler
for path in ('/', '/privacypolicy.html', '/impressum.html', '/delete_account.html', '/reset_password.html', '/reset_password_form.html', '/stats.html', '/faq.html',
             '/donations.html', '/auth/verify_email?token=abc', '/auth/delete_account?token=abc'):
    with urllib.request.urlopen(BASE + path) as resp:
        csp, page_html = resp.headers.get('Content-Security-Policy') or '', resp.read().decode()
    rules = dict(r.strip().split(' ', 1) for r in csp.split(';') if ' ' in r.strip())
    check(rules.get('default-src') == "'none'" and rules.get('script-src') == "'self'" and rules.get('frame-ancestors') == "'none'"
          and not re.search('https?://', csp) and rules.get('connect-src') == "'self'"
          and rules.get('img-src') == ("'self' data:" if path == '/stats.html' else "'self'"), f'{path}: CSP allows only own files (statistics: and data pictures): {csp[:300]}')
    check(not re.search(r'<link[^>]+rel="stylesheet"[^>]+//|<link[^>]+//[^>]+rel="stylesheet"|<img[^>]+src="(https?:)?//', page_html), f'{path}: no styles or pictures from other servers')
    tags = [t for t in re.findall(r'<script\b[^>]*>', page_html) if 'application/ld+json' not in t]
    sources = [re.search(r'src="(/js/[^"]+)"', t) for t in tags]
    check(all(sources) and not re.search(r'<[^>]+\son[a-z]+\s*=|javascript:', page_html), f'{path}: no inline script or handler: {tags}')
    for src in filter(None, sources):
        with urllib.request.urlopen(BASE + src.group(1)) as resp:
            check(resp.status == 200 and 'javascript' in resp.headers.get('Content-Type', ''), f'{path}: {src.group(1)} is served as a script')
with urllib.request.urlopen(BASE + '/public/faq') as resp:
    check(resp.headers.get('Content-Security-Policy') is None, 'API responses carry no CSP')
for path in ('/fonts/poppins-v24/poppins.css', '/fonts/fontawesome-6.4.0/css/all.min.css'):
    with urllib.request.urlopen(BASE + path) as resp:
        css, headers = resp.read().decode(), resp.headers
    check(headers.get('Content-Type', '').startswith('text/css') and 'max-age=31536000' in headers.get('Cache-Control', ''), f'{path}: cached for a year: {headers.get("Cache-Control")}')
    for name in sorted(set(re.findall(r'url\(([^)]+\.woff2)\)', css))):
        with urllib.request.urlopen(BASE + __import__('posixpath').normpath(path.rsplit('/', 1)[0] + '/' + name)) as resp:
            check(resp.read(4) == b'wOF2' and 'max-age=31536000' in resp.headers.get('Cache-Control', ''), f'{path}: {name} is served and cached')

# Error pages: a browser (asks for HTML, no token) gets the website's 404 page for a missing page and for every path that
# needs a login, API routes included; the apps (ask for JSON, or send a token, an expired one too) keep the 401 without a
# page, so their token refresh still runs, and a missing page without an HTML Accept stays a 404 without a page
def page_get(path, accept, tok=None):
    headers = {'Accept': accept} | ({'Authorization': 'Bearer ' + tok} if tok else {})
    try:
        with urllib.request.urlopen(urllib.request.Request(BASE + path, headers=headers), timeout=20) as r:
            return r.status, r.headers.get('Content-Type', ''), r.read().decode(errors='replace')
    except urllib.error.HTTPError as e:
        return e.code, e.headers.get('Content-Type', ''), e.read().decode(errors='replace')
BROWSER_ACCEPT = 'text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8'
for path in ('/does-not-exist', '/does-not-exist.html', '/users/availableusers'):
    status, ctype, page_html = page_get(path, BROWSER_ACCEPT)
    check(status == 404 and ctype.startswith('text/html') and 'data-i18n="error_404_title"' in page_html and 'name="robots" content="noindex"' in page_html
          and "default-src 'none'" in page_html and 'does-not-exist' not in page_html, f'{path}: browser gets the 404 page (noindex, CSP, no request data): {status} {ctype}')
    tags = re.findall(r'<script\b[^>]*>', page_html)
    check(all(re.search(r'src="/js/[^"]+"', t) for t in tags) and not re.search(r'<[^>]+\son[a-z]+\s*=|javascript:', page_html), f'{path}: 404 page has no inline script or handler: {tags}')
for path in ('/does-not-exist', '/users/availableusers'):
    status, ctype, page_html = page_get(path, 'application/json')
    check(status == 401 and '<html' not in page_html, f'{path}: app without token keeps 401 without a page: {status} {ctype}')
    status, ctype, page_html = page_get(path, BROWSER_ACCEPT, tok='abc')
    check(status == 401 and '<html' not in page_html, f'{path}: a request with a token keeps 401 without a page, even asking for HTML: {status} {ctype}')
status, ctype, page_html = page_get('/does-not-exist.html', 'application/json')
check(status == 404 and '<html' not in page_html, f'missing page asked for as JSON: 404 without a page: {status} {ctype}')

# ─── Users ────────────────────────────────────────────────────────────────────
# testaccount (debug seed) becomes alice, the admin; bob, carol and dave are copies of it.
mongo("db.users.updateOne({username:'testaccount'},{$set:{role:'ADMIN'}})")
for name in ['bob', 'carol', 'dave', 'frank']:
    mongo(f"var u=db.users.findOne({{username:'testaccount'}}); u._id=new ObjectId(); u.username='{name}'; u.email='{name}@test.local'; u.role='USER'; db.users.insertOne(u)")


def login(user, device, kind, password=PASSWORD):
    code, b = call('POST', '/auth/login', body={'username': user, 'password': password, 'deviceName': device, 'deviceType': kind}, ok=200)
    return b


A = login('testaccount', 'Pixel 9 - androidId: a1', 'ANDROID')
A2 = login('testaccount', 'iPhone 16 - vendorId: a2', 'IOS')
B = login('bob', 'iPhone 15 - vendorId: b1', 'IOS')
C = login('carol', 'MacBook - macAddress: c1', 'DESKTOP')
D = login('dave', 'Galaxy S24 - androidId: d1', 'ANDROID')
a, b, c, d = (jwt_claims(x['accessToken'])['sub'] for x in (A, B, C, D))
ta, tb, tc, td = A['accessToken'], B['accessToken'], C['accessToken'], D['accessToken']
NO_CHAT = '0' * 24


def direct_chat_id(x, y):
    """The DIRECT chat of two users (created when their friendship is accepted), NO_CHAT when there is none."""
    key = ':'.join(sorted((x, y)))
    out = mongo(f"var x = db.chats.findOne({{pairKey: '{key}'}}); print(x ? x._id.toString() : '{NO_CHAT}')")
    return out.strip().splitlines()[-1] if out.strip() else NO_CHAT


def receiver_chat(tok, receiver, group_msg):
    """The chat id for a message to a group (its id) or to a user (the DIRECT chat of sender and receiver)."""
    return receiver if group_msg else direct_chat_id(jwt_claims(tok)['sub'], receiver)

# Registration with every field, then the new user logs in
code, _ = call('POST', '/auth/register', ok=200, **dict(zip(('data', 'ctype'), multipart([
    ('username', 'erin', None, None), ('password', PASSWORD, None, None), ('email', 'erin@test.local', None, None),
    ('birthDate', '2001-02-03', None, None), ('profilepic', PNG, 'erin.png', 'image/png'),
    ('phoneNumber', '+43 660 1234567', None, None), ('language', 'de', None, None)]))))
E = login('erin', 'Pixel 8 - androidId: e1', 'ANDROID')
e, te = jwt_claims(E['accessToken'])['sub'], E['accessToken']
F = login('frank', 'Pixel 7 - androidId: f1', 'ANDROID')
f, tf = jwt_claims(F['accessToken'])['sub'], F['accessToken']

code, refreshed = call('POST', '/auth/refresh', body={'refreshToken': A2['refreshToken'], 'deviceName': 'iPhone 16 - vendorId: a2', 'deviceType': 'IOS'}, ok=200)
A2 = refreshed if isinstance(refreshed, dict) else A2

# Phone requests with the headers the real clients send. The apps (Ktor: OkHttp on Android, Darwin on iOS) ask for JSON on
# every request and send their token once logged in: they never get the website's error page, a missing or bad token stays a
# bare 401 (their token refresh runs on it). Phone browsers (Safari on iOS, Chrome on Android) get the pages, and the 404
# page for every path that is not public, API routes included.
ANDROID_APP = {'Accept': 'application/json', 'Accept-Charset': 'UTF-8', 'User-Agent': 'okhttp/4.12.0'}
IOS_APP = {'Accept': 'application/json', 'Accept-Charset': 'UTF-8', 'User-Agent': 'Schneaggchat/1 CFNetwork/1568.200.51 Darwin/24.1.0'}
SAFARI_IOS = {'Accept': 'text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8',
              'User-Agent': 'Mozilla/5.0 (iPhone; CPU iPhone OS 18_1 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.1 Mobile/15E148 Safari/604.1'}
CHROME_ANDROID = {'Accept': 'text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,image/apng,*/*;q=0.8,application/signed-exchange;v=b3;q=0.7',
                  'User-Agent': 'Mozilla/5.0 (Linux; Android 14; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36'}
def as_client(method, path, headers, tok=None):
    headers = headers | ({'Authorization': 'Bearer ' + tok} if tok else {})
    try:
        with urllib.request.urlopen(urllib.request.Request(BASE + path, method=method, headers=headers), timeout=20) as r:
            return r.status, r.headers.get('Content-Type', ''), r.read().decode(errors='replace')
    except urllib.error.HTTPError as e:
        return e.code, e.headers.get('Content-Type', ''), e.read().decode(errors='replace')
# dave and bob are copies without a picture file; the testaccount has one from the start (the snail)
for app, headers, tok, own_id in (('android app', ANDROID_APP, td, d), ('ios app', IOS_APP, tb, b)):
    for method, path, want, want_type in (('GET', '/users/availableusers', 200, 'application/json'),  # logged in: data
                                          ('GET', f'/users/profilepic/{own_id}', 404, ''),          # logged in, no picture uploaded yet
                                          ('GET', '/users/does-not-exist', 404, ''),                # logged in, unknown route
                                          ('POST', '/users/availableusers', 405, '')):              # logged in, wrong method
        status, ctype, body = as_client(method, path, headers, tok)
        check(status == want and ctype.startswith(want_type) and '<html' not in body.lower(), f'{app}: {method} {path} -> {want} without a page: {status} {ctype}')
    for label, bad in (('logged out', None), ('a token with a wrong signature', forged_token()), ('garbage token', 'abc')):
        for path in ('/users/availableusers', '/does-not-exist', '/does-not-exist.html', '/ws'):
            status, ctype, body = as_client('GET', path, headers, bad)
            want = 404 if path.endswith('.html') else 401  # a missing file-like page is 404, with or without a token
            check(status == want and '<html' not in body.lower(), f'{app}, {label}: GET {path} -> {want} without a page: {status} {ctype}')
for browser, headers in (('safari ios', SAFARI_IOS), ('chrome android', CHROME_ANDROID)):
    for path in ('/', '/faq.html', '/impressum.html', '/reset_password.html', '/auth/verify_email?token=abc'):
        status, ctype, body = as_client('GET', path, headers)
        check(status == 200 and ctype.startswith('text/html') and 'error_404_title' not in body, f'{browser}: GET {path} is the page itself: {status} {ctype}')
    for path in ('/does-not-exist', '/does-not-exist.html', '/users/availableusers', f'/users/profilepic/{a}', '/ws', '/chefdev'):
        status, ctype, body = as_client('GET', path, headers)
        check(status == 404 and ctype.startswith('text/html') and 'data-i18n="error_404_title"' in body, f'{browser}: GET {path} -> the 404 page: {status} {ctype}')

# Friendships: alice-bob, alice-carol, bob-carol, alice-dave, bob-frank accepted; erin -> alice pending; carol -> dave denied
for x, y, tx, ty in [(a, b, ta, tb), (a, c, ta, tc), (b, c, tb, tc), (a, d, ta, td), (b, f, tb, tf)]:
    call('POST', '/users/addfriend/{id}', tx, vars={'id': y}, ok=200)
    call('POST', '/users/addfriend/{id}', ty, vars={'id': x}, ok=200)
call('POST', '/users/addfriend/{id}', te, vars={'id': a}, ok=200)
call('POST', '/users/addfriend/{id}', tc, vars={'id': d}, ok=200)
call('POST', '/users/denyfriend/{id}', td, vars={'id': c}, ok=200)


# Friend requests: every edge (dave and erin have no row; the pair is back to no row afterwards)
def friendship_row(x, y):
    lo_, hi_ = sorted([x, y])
    return mongo(f"print(JSON.stringify(db.users_friendships.findOne({{userId1: ObjectId('{lo_}'), userId2: ObjectId('{hi_}')}}, {{status: 1, requesterId: 1, _id: 0}})))")


def both_set_wake(tok_x, x, tok_y, y):
    """Gives both friends a settings row for the other. Returns the friendship id."""
    call('POST', '/users/setwakepermission', tok_x, body={'friendId': y, 'allowWake': True}, ok=200)
    call('POST', '/users/setwakepermission', tok_y, body={'friendId': x, 'allowWake': True}, ok=200)
    lo_, hi_ = sorted([x, y])
    fid = mongo(f"print(db.users_friendships.findOne({{userId1: ObjectId('{lo_}'), userId2: ObjectId('{hi_}')}})._id.toHexString())")
    check(settings_rows(fid) == '2', f'both friends have a settings row: {settings_rows(fid)}')
    return fid


def settings_rows(friendship_id):
    return mongo(f"print(db.users_friendship_settings.countDocuments({{friendshipId: ObjectId('{friendship_id}')}}))")


def row_status(x, y):
    row = friendship_row(x, y)
    return json.loads(row).get('status') if row.startswith('{') else None


rejected_for(call('POST', '/users/addfriend/{id}', td, vars={'id': d}, ok=400)[1], 'themselves', 'friend request to yourself')
call('POST', '/users/addfriend/{id}', td, vars={'id': 'nope'}, ok=400)
rejected_for(call('POST', '/users/addfriend/{id}', td, vars={'id': '0' * 24}, ok=404)[1], 'User not found', 'friend request to nobody')
check(row_status(d, '0' * 24) is None, 'no row for a request to nobody')
call('POST', '/users/addfriend/{id}', td, vars={'id': e}, ok=200)
check(row_status(d, e) == 'PENDING' and d in friendship_row(d, e), f'request: a pending row, dave the requester: {friendship_row(d, e)}')
call('POST', '/users/addfriend/{id}', td, vars={'id': e}, ok=200)
check(row_status(d, e) == 'PENDING', 'the same request again: still pending, no second row')
check(mongo(f"print(db.users_friendships.countDocuments({{$or: [{{userId1: ObjectId('{d}'), userId2: ObjectId('{e}')}}, "
            f"{{userId1: ObjectId('{e}'), userId2: ObjectId('{d}')}}]}}))") == '1', 'one row per pair')
rejected_for(call('POST', '/users/removefriend/{id}', td, vars={'id': f}, ok=404)[1], 'Friendship not found', 'remove without a row')
call('POST', '/users/denyfriend/{id}', td, vars={'id': e}, ok=200)
check(row_status(d, e) is None, 'cancel own request: the row is gone')
call('POST', '/users/addfriend/{id}', te, vars={'id': d}, ok=200)
call('POST', '/users/denyfriend/{id}', td, vars={'id': e}, ok=200)
check(row_status(d, e) is None, 'deny a received request: the row is gone')
call('POST', '/users/denyfriend/{id}', td, vars={'id': e}, ok=200)
check(row_status(d, e) is None, 'deny again (a resent offline deny): 200, nothing changes')
call('POST', '/users/addfriend/{id}', te, vars={'id': d}, ok=200)
call('POST', '/users/addfriend/{id}', td, vars={'id': e}, ok=200)
check(row_status(d, e) == 'ACCEPTED', 'a request back to the requester accepts it')
call('POST', '/users/addfriend/{id}', td, vars={'id': e}, ok=200)
check(row_status(d, e) == 'ACCEPTED', 'a request between friends changes nothing')
code, x = call('POST', '/users/denyfriend/{id}', td, vars={'id': e}, ok=409)
rejected_for(x, 'Already friends', 'deny between friends')
check(row_status(d, e) == 'ACCEPTED', 'deny between friends keeps the friendship')
call('POST', '/users/removefriend/{id}', te, vars={'id': d}, ok=200)
check(row_status(d, e) is None, 'remove friend: the row is gone for both')
call('POST', '/users/removefriend/{id}', te, vars={'id': d}, ok=404)

# Notification areas (docs/done/LOCATION_NOTIFICATIONS_SERVER_PLAN.md): shapes as (lat, long) points
def area(aid, poly, name=None, enabled=True, features=('RADAR', 'EVENTS')):
    return {'id': aid, 'name': name, 'polygon': [{'lat': la, 'long': lo} for la, lo in poly], 'enabled': enabled, 'features': list(features)}


def box(lat, long, half=0.1):
    return [(lat - half, long - half), (lat - half, long + half), (lat + half, long + half), (lat + half, long - half)]


# Every personal setting
settings = {
    'mdFormat': True, 'highlightTodaysMessageTimestamp': True, 'theme': 'dark', 'language': 'de',
    'mergeMapLocations': True, 'mergeMapUsers': True, 'sortMapUsersByPinned': True, 'mapSightingPush': True,
    'mapStyle': 'satellite', 'pinnedChats': [{'chatId': direct_chat_id(a, b), 'pinTimePoint': NOW}],
    'quickReactions': ['👍', '😂', '❤️', 'nice'], 'resetQuickReactions': False, 'developerSettings': True,
    'navigationBar': [{'id': 'CHATS', 'visible': True}, {'id': 'MAP', 'visible': False}, {'id': 'A_LATER_SCREEN', 'visible': True}], 'resetNavigationBar': False,
    'profilePicVisibility': 'FRIENDS_AND_GROUPS',
    'tagVisibility': {'sport': 'PUBLIC'}, 'publicEventPush': 'ALL', 'notificationAreas': [area('wien-1', box(48.2, 16.37), name=' Wien ')],
    'seen': {'onboardingSeen': True, 'tourTags': ['chat'], 'privacySetupVersion': '3.1.0', 'changelogVersion': '3.1.1', 'feedbackTabs': {'REQUESTS': NOW - 60_000},
             'lastContributePopupShown': NOW, 'lastDismissedAnnouncementId': 1},
}
# A pin names one of the user's own chats (plan 1.3): everyone pins a DIRECT chat they are in
for t, pin in ((ta, direct_chat_id(a, b)), (tb, direct_chat_id(a, b)), (tc, direct_chat_id(a, c)), (td, direct_chat_id(a, d))):
    call('POST', '/users/settings', t, body={**settings, 'pinnedChats': [{'chatId': pin, 'pinTimePoint': NOW}]}, ok=200)
# Pins of chats that are not his (another pair's chat, a user id, an unknown id) are not stored; a malformed id fails the request
call('POST', '/users/settings', td, body={'pinnedChats': [{'chatId': pin, 'pinTimePoint': NOW} for pin in (direct_chat_id(a, d), direct_chat_id(a, b), a, '0' * 24)]}, ok=200)
call('POST', '/users/settings', td, body={'pinnedChats': [{'chatId': 'nope', 'pinTimePoint': NOW}]}, ok=400)
pins_d = mongo(f"print(JSON.stringify(db.users.findOne({{_id: ObjectId('{d}')}}).settings.pinnedChats.map(p => p.chatId)))")
check(pins_d == json.dumps([direct_chat_id(a, d)]).replace(' ', ''), f'only pins of dave\'s own chats are stored (plan 1.3): {pins_d}')
code, own_sync = call('POST', '/users/sync', ta, body=[], ok=200)
rows_ = own_sync.get('updatedUsers', []) if isinstance(own_sync, dict) else []
own_s = next((r for r in rows_ if r.get('id') == a), {}).get('settings', {})
own_areas = own_s.get('notificationAreas') or [{}]
check(own_s.get('publicEventPush') == 'ALL' and len(own_areas) == 1 and own_areas[0].get('name') == 'Wien' and own_areas[0].get('id') == 'wien-1'
      and own_areas[0].get('enabled') is True and set(own_areas[0].get('features', [])) == {'RADAR', 'EVENTS'} and len(own_areas[0].get('polygon', [])) == 4,
      f'settings: notification area stored (name trimmed) and synced to the own devices: {str(own_s.get("notificationAreas"))[:200]}')
code, b_sync = call('POST', '/users/sync', tb, body=[], ok=200)
a_row_b = next((r for r in (b_sync.get('updatedUsers', []) if isinstance(b_sync, dict) else []) if r.get('id') == a), {})
check('notificationAreas' not in json.dumps(a_row_b) and 'settings' not in a_row_b, 'settings: notification areas never in another user\'s row')
call('POST', '/users/settings', ta, body={'notificationAreas': [{k: v for k, v in area('dflt-1', box(47.0, 9.0)).items() if k not in ('enabled', 'features', 'name')}]}, ok=200)
dflt = mongo(f"print(JSON.stringify(db.users.findOne({{_id: ObjectId('{a}')}}).settings.notificationAreas.map(x => [x.enabled, x.features])))")
check(dflt.strip() == '[[true,["RADAR","EVENTS"]]]', f'settings: an area without enabled / features is on for both features: {dflt.strip()}')
for t in (ta, tb, tc, td):
    call('POST', '/users/settings', t, body={'notificationAreas': []}, ok=200)
check(mongo(f"print(db.users.findOne({{_id: ObjectId('{a}')}}).settings.notificationAreas.length)").strip() == '0', 'settings: [] removes every area')


def nav_bar():
    _, synced = call('POST', '/users/sync', ta, body=[], ok=200)
    own = next((r for r in (synced.get('updatedUsers', []) if isinstance(synced, dict) else []) if r.get('id') == a), {})
    return own.get('settings', {}).get('navigationBar', 'missing')


check(own_s.get('navigationBar') == settings['navigationBar'], f'settings: navigation bar stored in its order, unknown screens too, and synced: {own_s.get("navigationBar")}')
check('navigationBar' not in json.dumps(a_row_b), 'settings: navigation bar never in another user\'s row')
call('POST', '/users/settings', ta, body={'theme': 'light'}, ok=200)
check(nav_bar() == settings['navigationBar'], 'settings: an update without navigationBar (app 3.1.0) keeps it')
call('POST', '/users/settings', ta, body={'navigationBar': [{'id': 'MAP', 'visible': True}, {'id': 'CHATS', 'visible': True}]}, ok=200)
check(nav_bar() == [{'id': 'MAP', 'visible': True}, {'id': 'CHATS', 'visible': True}], 'settings: a new navigation bar replaces the whole list')
call('POST', '/users/settings', ta, body={'resetNavigationBar': True, 'navigationBar': settings['navigationBar']}, ok=200)
check(nav_bar() is None, 'settings: resetNavigationBar sets it back to null, also with a list in the same request')

call('POST', '/users/changeprofile', ta, body={'userId': a, 'newDescription': None, 'newStatus': 'Am Testen', 'newEmail': None,
                                               'newBirthDate': '1999-05-05', 'newNickName': None, 'newPhoneNumber': '+43 664 1111111'}, ok=200)
call('POST', '/users/changeprofile', ta, body={'userId': b, 'newDescription': 'Bob baut alles', 'newStatus': None, 'newEmail': None,
                                               'newBirthDate': None, 'newNickName': 'Bobby', 'newPhoneNumber': None}, ok=200)
call('POST', '/users/changeprofile', td, body={'userId': d, 'newDescription': None, 'newStatus': 'Neu da', 'newEmail': 'dave2@test.local',
                                               'newBirthDate': '1995-12-24', 'newNickName': None, 'newPhoneNumber': '+49 151 2222222'}, ok=200)
call('POST', '/users/setnotificationtoken', ta, body={'token': 'fcm-alice-pixel', 'isAndroid': True}, ok=200)
call('POST', '/users/setnotificationtoken', tb, body={'token': 'ab' * 32, 'isAndroid': False}, ok=200)
call('POST', '/users/setprofilepic', ta, ok=200, **dict(zip(('data', 'ctype'), multipart([('profilepic', PNG, 'alice.png', 'image/png')]))))
call('GET', '/users/profilepic/{id}', ta, vars={'id': a}, ok=200)
# Profile picture privacy. erin -> alice is pending (erin sent it), and they share no group.
call('GET', '/users/profilepic/{id}', ta, vars={'id': e}, ok=200)  # the receiver sees the sender's picture
call('GET', '/users/profilepic/{id}', te, vars={'id': a}, ok=403)  # the sender does not: alice is friends and groups
call('GET', '/users/profilepic/{id}', te, vars={'id': '0' * 24}, ok=404)
call('POST', '/users/settings', te, body={'profilePicVisibility': 'EVERYONE'}, ok=400)


def alice_pic_for_erin():
    code, body = call('POST', '/users/sync', te, body=[], ok=200)
    rows = body.get('updatedUsers', []) if isinstance(body, dict) else []
    return next((r for r in rows if r.get('id') == a), {})


check(alice_pic_for_erin().get('profilePicUpdatedAt', 0) is None, 'hidden picture: null timestamp on the sync row')
ws_e = WS(te)
time.sleep(.4)
ws_e.messages.clear()
call('POST', '/users/settings', ta, body={'profilePicVisibility': 'PUBLIC'}, ok=200)
check(isinstance(pic_on_socket(ws_e, a), int), 'owner turns public: userchange to the pending sender carries the timestamp')
call('GET', '/users/profilepic/{id}', te, vars={'id': a}, ok=200)
check(isinstance(alice_pic_for_erin().get('profilePicUpdatedAt'), int), 'public picture: timestamp on the sync row')
code, found = call('GET', '/users/availableusers', te, params={'searchterm': 'bo'}, ok=200)
bob_row = next((r for r in found if r.get('id') == b), {}) if isinstance(found, list) else {}
check('profilePicUpdatedAt' in bob_row and bob_row['profilePicUpdatedAt'] is None, 'search result: hidden picture has a null timestamp')
code, found = call('GET', '/users/availableusers', te, ok=200)
check(isinstance(found, list) and found and all('profilePicUpdatedAt' in r for r in found), 'search without a term: every result has the field')
call('POST', '/users/settings', ta, body={'profilePicVisibility': 'FRIENDS_AND_GROUPS'}, ok=200)
check(pic_on_socket(ws_e, a) is None, 'owner back to friends and groups: userchange carries a null timestamp')
ws_e.close()


# User names by id: in-app data carries ids, /users/lookup resolves them
def lookup(tok, ids, ok=200):
    code, body = call('POST', '/users/lookup', tok, body={'userIds': ids}, ok=ok)
    return body if isinstance(body, dict) else {}


def looked_up(body, user_id):
    return next((u for u in body.get('users', []) if u.get('id') == user_id), {})


gone = '0' * 24
found = lookup(te, [a, b, e, gone, a])
check(sorted(u.get('id') for u in found.get('users', [])) == sorted([a, b, e]) and found.get('deletedUserIds') == [gone],
      f'lookup: every id once, unknown id in deletedUserIds: {found}')
check(looked_up(found, a).get('username') == 'testaccount' and looked_up(found, b).get('username') == 'bob', 'lookup: plain usernames')
check('profilePicUpdatedAt' in looked_up(found, a) and looked_up(found, a)['profilePicUpdatedAt'] is None,
      'lookup: pending sender does not see the hidden picture')
check(looked_up(found, b).get('profilePicUpdatedAt', 0) is None, 'lookup: no row, no shared group: hidden picture')
check(isinstance(looked_up(found, e).get('profilePicUpdatedAt'), int), 'lookup: own picture timestamp')
found = lookup(ta, [e, b])
check(isinstance(looked_up(found, e).get('profilePicUpdatedAt'), int), 'lookup: pending receiver sees the sender picture')
check(isinstance(looked_up(found, b).get('profilePicUpdatedAt'), int), 'lookup: a friend sees the picture')
found = lookup(ta, [])
check(found.get('users') == [] and found.get('deletedUserIds') == [], f'lookup: empty list gives empty lists: {found}')
lookup(ta, [a] * 101, ok=400)
lookup(ta, ['nope'], ok=400)
call('POST', '/users/lookup', ta, body={}, ok=400)
call('POST', '/users/verificationemail', te)
call('GET', '/users/availableusers', ta, params={'searchterm': 'er'}, ok=200)
call('POST', '/users/sync', ta, body=[], ok=200)
call('POST', '/users/sync', ta, body=[{'id': b, 'timeStamp': '0'}, {'id': '0' * 24, 'timeStamp': '0'}], ok=200)
for x, tx, y in [(a, ta, b), (b, tb, a), (c, tc, a)]:
    call('POST', '/users/sharelocation', tx, body={'friendId': y, 'share': True, 'shareSpeedHeading': True, 'shareSnailTrail': True}, ok=200)

# canWakeThisFriend on a friend row: the friend's master switch AND their permission for the reader
def wake_sync(tok, user_id, since=None):
    """user_id's row in the token owner's /users/sync, {} without one. since: only if it changed after that timestamp."""
    known = [] if since is None else [{'id': user_id, 'timeStamp': str(since)}]
    code, body = call('POST', '/users/sync', tok, body=known, ok=200)
    return next((r for r in body.get('updatedUsers', []) if r.get('id') == user_id), {})


def wake_step(route, body, want, label):
    """bob changes a wake setting: alice gets `want` live and in the sync after her last row, or nothing (want None)."""
    since = wake_sync(ta, b).get('updatedAt')
    wake_ws.messages.clear()
    call('POST', route, tb, body=body, ok=200)
    time.sleep(.6)
    live = [m['user'].get('canWakeThisFriend') for m in wake_ws.messages if m.get('_class') == 'userchange' and (m.get('user') or {}).get('id') == b]
    check(live == ([] if want is None else [want]), f'canWakeThisFriend live, {label}: {live}')
    synced = wake_sync(ta, b, since).get('canWakeThisFriend')
    check(synced is want, f'canWakeThisFriend in the next sync, {label}: {synced}')


wake_ws = WS(ta)
time.sleep(.6)
check(wake_sync(ta, b).get('canWakeThisFriend') is False, 'canWakeThisFriend is false by default')
wake_step('/users/setwakepermission', {'friendId': a, 'allowWake': True}, None, 'allowed with the master switch off')
wake_step('/users/setwakeglobal', {'enabled': True}, True, 'master switch on')
wake_step('/users/setwakepermission', {'friendId': a, 'allowWake': False}, False, 'permission taken away')
wake_step('/users/setwakepermission', {'friendId': a, 'allowWake': True}, True, 'permission given')
wake_step('/users/setwakepermission', {'friendId': a, 'allowWake': True}, None, 'same value again')
wake_step('/users/setwakeglobal', {'enabled': False}, False, 'master switch off')
wake_step('/users/setwakeglobal', {'enabled': True}, True, 'master switch on again')
row = wake_sync(tb, a)
check(row.get('allowWake') is True and row.get('canWakeThisFriend') is False, f'bob lets alice wake him, not the other way round: {row}')
wake_ws.close()

# Live location with every field, over the socket
for tok in (ta, tb):
    ws = WS(tok)
    time.sleep(.4)
    ws.send({'_class': 'locationupdate', 'lat': 47.4125, 'long': 9.7417, 'speed': 13.9, 'heading': 271.5, 'altitude': 431.0, 'batteryLevel': 77})
    time.sleep(.6)
    ws.close()

# ─── Events (also make the group chat) ────────────────────────────────────────
event_a = {'eventId': None, 'categoryId': 'sport', 'title': 'Kicken am See', 'description': 'Ball mitnehmen', 'location': {'lat': 47.5, 'long': 9.7},
           'startDate': NOW + 2 * DAY, 'closeDate': NOW + 2 * DAY + 3 * HOUR, 'invitedUsers': [b, c, d], 'visibility': 'INVITED_FRIENDS_ONLY',
           'maxUsers': 10, 'entryFeeCents': 1250, 'groupDeleteDelay': 'ONE_DAY', 'createGroup': True, 'reminderMinutes': [60, 1440], 'membersCanAdd': False,
           'signupDeadline': NOW + DAY + 22 * HOUR}
code, ev = call('POST', '/events/upsert', ta, ok=200, **dict(zip(('data', 'ctype'), multipart([json_part('request', event_a), ('profilepic', PNG, 'event.png', 'image/png')]))))
ev_a, group = ev.get('id'), ev.get('chatId')
check(ev.get('signupDeadline') == event_a['signupDeadline'], f'event sign-up deadline stored: {ev.get("signupDeadline")}')
check(ev.get('entryFeeCents') == 1250, f'event entry fee stored: {ev.get("entryFeeCents")}')
# Both are required (hard cut): a missing one, a null one or a fee out of range is a 400 and changes nothing
# A null required field fails while the body is read ("Cannot map `null` into type ..."), a missing one too (below)
for why, bad in [('Invalid entry fee', {'entryFeeCents': -1}), ('Invalid entry fee', {'entryFeeCents': 1_000_001}),
                 ('Cannot map `null` into type `long`', {'entryFeeCents': None}), ('Cannot map `null` into type `boolean`', {'membersCanAdd': None})]:
    code, body = call('POST', '/events/upsert', ta, ok=400, **dict(zip(('data', 'ctype'), multipart([json_part('request', {**event_a, 'eventId': ev_a, **bad})]))))
    check(why in str(body), f'event upsert {bad}: rejected because "{why}": {str(body)[:160]}')
for why, key in [("Missing required creator property 'entryFeeCents'", 'entryFeeCents'), ("Missing required creator property 'membersCanAdd'", 'membersCanAdd')]:
    code, body = call('POST', '/events/upsert', ta, ok=400, **dict(zip(('data', 'ctype'), multipart([json_part('request', {k: v for k, v in event_a.items() if k != key})]))))
    check(why in str(body), f'event upsert without {key}: rejected because "{why}": {str(body)[:160]}')
event_b = {'eventId': None, 'categoryId': 'food', 'title': 'Pizza', 'description': 'Offen für alle', 'location': None, 'startDate': NOW + 3 * DAY,
           'closeDate': None, 'invitedUsers': [], 'visibility': 'PUBLIC', 'maxUsers': None, 'entryFeeCents': 0, 'groupDeleteDelay': 'NEVER', 'createGroup': True, 'reminderMinutes': [],
           'membersCanAdd': True}
code, ev = call('POST', '/events/upsert', ta, ok=200, **dict(zip(('data', 'ctype'), multipart([json_part('request', event_b)]))))
ev_b = ev.get('id')
check(ev.get('entryFeeCents') == 0, f'free event: {ev.get("entryFeeCents")}')
# Its 5 minute reminder is due in about 20 s; the scheduler (every 60 s) sends it, checked at the end
event_c = {'eventId': None, 'categoryId': 'food', 'tagIds': ['beer'], 'targetLevels': ['PRO', 'ADVANCED'], 'title': 'Feierabendbier', 'description': 'Gleich', 'location': {'lat': 47.45, 'long': 9.75},
           'startDate': int(time.time() * 1000) + 5 * MIN + 20_000, 'closeDate': None, 'invitedUsers': [b], 'visibility': 'FRIENDS_ONLY',
           'maxUsers': None, 'entryFeeCents': 0, 'groupDeleteDelay': 'ONE_HOUR', 'createGroup': False, 'reminderMinutes': [5], 'membersCanAdd': False}
code, ev = call('POST', '/events/upsert', ta, ok=200, **dict(zip(('data', 'ctype'), multipart([json_part('request', event_c)]))))
ev_c = ev.get('id')
call('POST', '/events/participation', tb, body={'eventId': ev_c, 'status': 'ACCEPTED'}, ok=200)
# Move start and location: change alerts and system messages
ws_b = WS(tb)
time.sleep(.4)
code, ev = call('POST', '/events/upsert', ta, ok=200, **dict(zip(('data', 'ctype'), multipart([json_part('request', {**event_a, 'eventId': ev_a, 'startDate': NOW + 2 * DAY + HOUR,
                                                                                                  'location': {'lat': 47.6, 'long': 9.8}, 'title': 'Kicken am Strand'})]))))
check(ev.get('entryFeeCents') == 1250, f'edit keeps the entry fee: {ev.get("entryFeeCents")}')
time.sleep(.6)
alerts = [m for m in ws_b.messages if m.get('_class') == 'eventupdatealert']
check(bool(alerts) and all(m.get('actorId') == a for m in alerts), f'socket eventupdatealert carries the actor id: {alerts}')
ws_b.close()
for tok, status in [(tb, 'ACCEPTED'), (tc, 'DISMISSED'), (td, 'SEEN')]:
    call('POST', '/events/participation', tok, body={'eventId': ev_a, 'status': status}, ok=200)
call('POST', '/events/join', td, body={'eventId': ev_b}, ok=200)
call('POST', '/events/sync', ta, body=[], params={'page': 0, 'page_size': 400}, ok=200)
# Detach the chat but keep it, then turn the group on again: the same chat comes back, no second one
event_r = {**event_b, 'title': 'Grillen', 'groupDeleteDelay': 'ONE_DAY'}
code, ev = call('POST', '/events/upsert', ta, ok=200, **dict(zip(('data', 'ctype'), multipart([json_part('request', event_r)]))))
ev_r, group_r = ev.get('id'), ev.get('chatId')
call('POST', '/events/join', tb, body={'eventId': ev_r}, ok=200)
call('DELETE', '/events/delete', ta, params={'eventid': ev_r, 'deletegroup': 'false', 'deleteevent': 'false'}, ok=200)
code, synced = call('POST', '/events/sync', ta, body=[], params={'page': 0, 'page_size': 400}, ok=200)
detached = next((e for e in (synced or {}).get('updatedEvents', []) if e.get('id') == ev_r), {})
check(detached.get('chatId') is None and detached.get('previousChatId') == group_r, f'detached event remembers its kept chat: {detached}')
# Out of the chat's reach for now, so b can say no - reconnecting the chat makes its members going again
call('POST', '/events/participation', tb, body={'eventId': ev_r, 'status': 'DISMISSED'}, ok=200)
code, ev = call('POST', '/events/upsert', ta, ok=200, **dict(zip(('data', 'ctype'), multipart([json_part('request', {**event_r, 'eventId': ev_r})]))))
check(ev.get('chatId') == group_r and ev.get('previousChatId') is None, f'createGroup reconnects the detached chat: {ev}')
b_status = next((p.get('status') for p in ev.get('participations', []) if p.get('userId') == b), None)
check(b_status == 'ACCEPTED', f'reconnected chat member counts as going again: {b_status}')

# ─── Groups ───────────────────────────────────────────────────────────────────
mp = multipart([('name', 'Testgruppe', None, None), ('memberlist', f'{b},{c}', None, None), ('description', 'Alles zum Testen', None, None),
                ('profilepic', PNG, 'group.png', 'image/png'), ('membersCanAdd', 'false', None, None)])
code, g2 = call('POST', '/chats/create', ta, data=mp[0], ctype=mp[1], ok=200)
group2 = g2.get('id') if isinstance(g2, dict) else None
check(isinstance(g2, dict) and g2.get('membersCanAdd') is False, f'group create: membersCanAdd in the response: {g2}')
# membersCanAdd is a required part (hard cut)
mp = multipart([('name', 'Ohne Schalter', None, None), ('memberlist', f'{b},{c}', None, None), ('description', '', None, None),
                ('profilepic', PNG, 'group.png', 'image/png')])
code, body = call('POST', '/chats/create', ta, data=mp[0], ctype=mp[1], ok=400)
check('membersCanAdd' in str(body), f'group create without membersCanAdd: rejected for the missing part: {str(body)[:160]}')
# Only the event's creator and people who join are in its group chat, so messages, extensions and
# member changes go to the created group (alice, bob, carol)
group = group2 or group
group2 = group
call('POST', '/chats/sync', ta, body=[], ok=200)
call('POST', '/chats/setprofilepic', ta, ok=200, **dict(zip(('data', 'ctype'), multipart([('chatid', group, None, None), ('profilepic', PNG, 'g.png', 'image/png')]))))
call('GET', '/chats/profilepic/{id}', ta, vars={'id': group}, ok=200)
call('POST', '/chats/settings', ta, body={'chatId': group, 'name': 'Kicker', 'description': 'Neue Beschreibung', 'expiresAt': NOW + 30 * DAY,
                                          'clearExpiresAt': False, 'membersCanAdd': False}, ok=200)
# Picture access through a shared group. A pending request carol -> dave: carol sent it, so dave's
# setting (friends and groups) decides for her, and they share no group yet. Dave, the receiver,
# always sees carol's picture. Adding dave next to carol then touches their friendship row.
for tok, name in [(tc, 'carol'), (td, 'dave')]:  # seeded users have no picture file yet (404)
    call('POST', '/users/setprofilepic', tok, ok=200, **dict(zip(('data', 'ctype'), multipart([('profilepic', PNG, f'{name}.png', 'image/png')]))))
ws_d = WS(td)
time.sleep(.4)
call('POST', '/users/addfriend/{id}', tc, vars={'id': d}, ok=200)
time.sleep(.6)
requests = [m for m in ws_d.messages if m.get('_class') == 'friendrequest']
check(bool(requests) and requests[-1].get('requestingUser') == c, f'socket friendrequest carries the requester id: {requests}')
ws_d.close()
call('GET', '/users/profilepic/{id}', td, vars={'id': c}, ok=200)
call('GET', '/users/profilepic/{id}', tc, vars={'id': d}, ok=403)
check(pic_on_sync_row(tc, d) is None, 'pending sender, no shared group: null timestamp on the sync row')
check(isinstance(pic_on_sync_row(td, c), int), 'pending receiver: timestamp on the sync row')


def carol_dave_row():
    out = mongo(f"""const f = db.users_friendships.findOne({{$or: [{{userId1: ObjectId('{c}'), userId2: ObjectId('{d}')}}, {{userId1: ObjectId('{d}'), userId2: ObjectId('{c}')}}]}});
print(JSON.stringify({{date: f.updatedAt instanceof Date, keys: Object.keys(f.updatedAt).sort(), sec: Number(f.updatedAt.epochSeconds), nanos: Number(f.updatedAt.nanosecondsOfSecond)}}))""")
    try:
        return json.loads(out.splitlines()[-1])
    except Exception:
        return {'unreadable': out[:200]}


row_before = carol_dave_row()
ws_c = WS(tc)
time.sleep(.4)
ws_c.messages.clear()
call('POST', '/chats/changemembers', ta, body={'action': 'ADD_USER', 'userId': d, 'chatId': group2}, ok=200)
check(isinstance(pic_on_socket(ws_c, d), int), 'shared group joined: userchange carries the timestamp')
call('GET', '/users/profilepic/{id}', tc, vars={'id': d}, ok=200)
check(isinstance(pic_on_sync_row(tc, d), int), 'shared group: timestamp on the sync row')
check(isinstance(looked_up(lookup(tc, [d]), d).get('profilePicUpdatedAt'), int), 'lookup: shared group shows the picture')
for action, member in [('MAKE_ADMIN', b), ('REMOVE_ADMIN', b), ('MAKE_ADMIN', b), ('REMOVE_USER', d)]:
    call('POST', '/chats/changemembers', ta, body={'action': action, 'userId': member, 'chatId': group2}, ok=200)
check(pic_on_socket(ws_c, d) is None, 'shared group left: userchange carries a null timestamp')
call('GET', '/users/profilepic/{id}', tc, vars={'id': d}, ok=403)
check(pic_on_sync_row(tc, d) is None, 'shared group left: null timestamp on the sync row')
check(looked_up(lookup(tc, [d]), d).get('profilePicUpdatedAt', 0) is None, 'lookup: shared group left hides the picture')
ws_c.close()

# The touch is a MongoTemplate update: updatedAt must stay the kotlin.time.Instant sub-document,
# never a BSON Date, and it must have moved
row_after = carol_dave_row()
check(row_after.get('date') is False and row_after.get('keys') == ['epochSeconds', 'nanosecondsOfSecond'],
      f'touched friendship row keeps the kotlin.time.Instant shape: {row_after}')
check((row_after.get('sec', 0), row_after.get('nanos', 0)) > (row_before.get('sec', 0), row_before.get('nanos', 0)),
      f'shared group change moved the friendship row: {row_before} -> {row_after}')
call('POST', '/users/denyfriend/{id}', td, vars={'id': c}, ok=200)  # back to no row, as before

# ─── Group rights: settings and "members may add" ─────────────────────────────
# Own group "Rechte": alice admin, bob and carol members. Friends: bob-frank, bob-carol, alice-dave;
# bob-dave, frank-erin are not. Every rejected call is checked to have changed nothing.


def group_of(tok, gid):
    code, synced = call('POST', '/chats/sync', tok, body=[], ok=200)
    return next((g for g in (synced or {}).get('updatedChats', []) if g.get('id') == gid), {}) if isinstance(synced, dict) else {}


def members_of(gid):
    return {m.get('userId'): m.get('role') == 'ADMIN' for m in group_of(ta, gid).get('members', [])}


def add_member(tok, gid, uid, ok, why=None, action='ADD_USER'):
    code, body = call('POST', '/chats/changemembers', tok, body={'action': action, 'userId': uid, 'chatId': gid}, ok=ok)
    if why:
        rejected_for(body, why, f'{action} {uid[-4:]} in {gid[-4:]}')


def group_settings(tok, gid, ok, why=None, **fields):
    code, body = call('POST', '/chats/settings', tok, body={'chatId': gid, **fields}, ok=ok)
    if why:
        rejected_for(body, why, f'settings {sorted(fields)}')


def system_messages(gid, event_type, actor=None):
    actor_q = f", 'systemEvent.actorId': ObjectId('{actor}')" if actor else ''
    out = mongo(f"print(db.messages.countDocuments({{chatId: ObjectId('{gid}'), 'systemEvent.eventType': '{event_type}'{actor_q}}}))")
    try:
        return int(out.strip().splitlines()[-1])
    except Exception:
        return -1


mp = multipart([('name', 'Rechte', None, None), ('memberlist', f'{b},{c}', None, None), ('description', 'Wer darf was', None, None),
                ('profilepic', PNG, 'rights.png', 'image/png'), ('membersCanAdd', 'false', None, None)])
code, gr = call('POST', '/chats/create', ta, data=mp[0], ctype=mp[1], ok=200)
g_rights = gr.get('id') if isinstance(gr, dict) else None

# Flag off: a member adds nobody, not even a friend
add_member(tb, g_rights, f, 403, why='CHAT_ADMIN_ONLY')
check(f not in members_of(g_rights), 'flag off: a member can not add, frank stays out')

# Name and description: every member. Timer and flag: admins only, sending one rejects the whole request
group_settings(tb, g_rights, 200, name='Rechte2', description='von bob')
g = group_of(ta, g_rights)
check(g.get('name') == 'Rechte2' and g.get('description') == 'von bob', f'member renames and describes: {g.get("name")}, {g.get("description")}')
check(system_messages(g_rights, 'GROUP_NAME_CHANGED', b) == 1 and system_messages(g_rights, 'GROUP_DESCRIPTION_CHANGED', b) == 1,
      'member rename and description: one system message each, actor bob')
for bad in ({'name': 'Gekapert', 'membersCanAdd': True}, {'expiresAt': NOW + DAY}, {'clearExpiresAt': True}, {'membersCanAdd': False}):
    group_settings(tb, g_rights, 403, why='CHAT_ADMIN_ONLY', **bad)
g = group_of(ta, g_rights)
check(g.get('name') == 'Rechte2' and g.get('membersCanAdd') is False and g.get('expiresAt') is None,
      f'member sending admin settings: rejected, nothing changed: {g.get("name")}, {g.get("membersCanAdd")}, {g.get("expiresAt")}')
for tok in (te, tf):  # not in the group
    group_settings(tok, g_rights, 403, why='CHAT_NOT_MEMBER', name='Fremd')
group_settings(ta, 'nope', 400, name='Fremd')
for why, bad in [('Group name invalid', {'name': 'ab'}), ('Description invalid', {'description': 'x' * 201}),
                 ('Expiry date must be in the future', {'expiresAt': NOW - DAY}),
                 ('Set or clear the delete timer, not both', {'expiresAt': NOW + DAY, 'clearExpiresAt': True}),
                 ('Expiry date must be in the future', {'name': 'Gueltig', 'expiresAt': NOW - DAY})]:
    group_settings(ta, g_rights, 400, why=why, **bad)
check(group_of(ta, g_rights).get('name') == 'Rechte2', 'invalid settings: a valid field in a rejected request is not written either')
group_settings(ta, g_rights, 200, expiresAt=NOW + 30 * DAY)
check(group_of(ta, g_rights).get('expiresAt') == NOW + 30 * DAY, 'admin sets the delete timer')
# The client sends every field, the unchanged ones as explicit null: null is "unchanged", also for a member
NULLS = {'name': None, 'description': None, 'expiresAt': None, 'clearExpiresAt': None, 'membersCanAdd': None}
group_settings(tb, g_rights, 200, **{**NULLS, 'description': 'mit nulls'})
g = group_of(ta, g_rights)
check(g.get('description') == 'mit nulls' and g.get('name') == 'Rechte2' and g.get('expiresAt') == NOW + 30 * DAY and g.get('membersCanAdd') is False,
      f'explicit nulls leave the other settings alone, also for a member: {g.get("name")}, {g.get("expiresAt")}, {g.get("membersCanAdd")}')
group_settings(ta, g_rights, 200, **{**NULLS, 'clearExpiresAt': True})
check(group_of(ta, g_rights).get('expiresAt') is None, 'admin clears the delete timer (clearExpiresAt true, expiresAt null)')
group_settings(tb, g_rights, 200, **{**NULLS, 'description': 'von bob'})
before = (system_messages(g_rights, 'GROUP_NAME_CHANGED'), system_messages(g_rights, 'GROUP_DESCRIPTION_CHANGED'))
group_settings(ta, g_rights, 200, name='Rechte2', description='von bob')  # same values
after = (system_messages(g_rights, 'GROUP_NAME_CHANGED'), system_messages(g_rights, 'GROUP_DESCRIPTION_CHANGED'))
check(before == after and before[0] == 1, f'resending the same name and description: no new system message: {before} -> {after}')

# Flag on: members add their own friends, nothing else
group_settings(ta, g_rights, 200, membersCanAdd=True)
check(group_of(tb, g_rights).get('membersCanAdd') is True, 'admin turns membersCanAdd on, members see it')
add_member(tb, g_rights, d, 403, why='CHAT_NOT_FRIENDS')   # dave is not bob's friend
add_member(te, g_rights, f, 403, why='CHAT_NOT_MEMBER')   # erin is not in the group
add_member(tb, g_rights, f, 200)   # frank is bob's friend
add_member(tb, g_rights, f, 400, why='User is already in this group')
add_member(tf, g_rights, e, 403, why='CHAT_NOT_FRIENDS')   # frank and erin are not friends
check(system_messages(g_rights, 'GROUP_MEMBER_ADDED', b) == 1, 'member add: GROUP_MEMBER_ADDED with bob as actor')
for action, member in [('REMOVE_USER', c), ('MAKE_ADMIN', f), ('MAKE_ADMIN', b), ('REMOVE_ADMIN', a)]:
    add_member(tb, g_rights, member, 403, why='CHAT_ADMIN_ONLY', action=action)
refused('CHAT_ADMIN_ONLY', 'DELETE', '/chats/delete', tb, 'member deletes the group', params={'chatid': g_rights})
m = members_of(g_rights)
check(m == {a: True, b: False, c: False, f: False}, f'member add: only frank came in; remove, admin rights and delete stay admin-only: {m}')
add_member(ta, g_rights, d, 200)   # admins unchanged
call('DELETE', '/chats/delete', ta, params={'chatid': g_rights}, ok=200)

# Event group: a member only invites (no group, no participation), the friend joins later himself
event_p = {'eventId': None, 'categoryId': 'sport', 'title': 'Laufen', 'description': 'Mit Freunden', 'location': None, 'startDate': NOW + 4 * DAY,
           'closeDate': None, 'invitedUsers': [], 'visibility': 'FRIENDS_ONLY', 'maxUsers': 3, 'entryFeeCents': 500, 'groupDeleteDelay': 'ONE_DAY',
           'createGroup': True, 'reminderMinutes': [], 'membersCanAdd': True}


def upsert_event(tok, body, ok):
    return call('POST', '/events/upsert', tok, ok=ok, **dict(zip(('data', 'ctype'), multipart([json_part('request', body)]))))


def event_for(tok, eid):
    code, synced = call('POST', '/events/sync', tok, body=[], params={'page': 0, 'page_size': 400}, ok=200)
    return next((x for x in (synced or {}).get('updatedEvents', []) if x.get('id') == eid), None) if isinstance(synced, dict) else None


code, ev = upsert_event(ta, event_p, 200)
ev_p, group_p = ev.get('id'), ev.get('chatId')
check(group_of(ta, group_p).get('membersCanAdd') is True, 'event create: membersCanAdd lands on its group')
call('POST', '/events/join', tb, body={'eventId': ev_p}, ok=200)        # bob: the creator's friend
code, body = call('POST', '/events/join', tf, body={'eventId': ev_p}, ok=400)  # frank: neither the creator's friend nor invited
rejected_for(body, 'You can not access this event', 'stranger joins a FRIENDS_ONLY event')
check(event_for(tf, ev_p) is None, 'FRIENDS_ONLY event: not visible to a stranger before the invite')
ws_f = WS(tf)
time.sleep(.4)
add_member(tb, group_p, d, 403, why='CHAT_NOT_FRIENDS')    # dave is not bob's friend
add_member(tb, group_p, f, 200)    # frank is: invited
time.sleep(.6)
invites = [x for x in ws_f.messages if x.get('_class') == 'eventchange' and x.get('event', {}).get('id') == ev_p]
check(bool(invites) and invites[-1].get('newEntry') is True and invites[-1].get('inviterId') == b,
      f'invitee: eventchange as new entry naming the inviting member: {invites}')
ws_f.close()
check(f not in members_of(group_p), 'member invite in an event group: frank is not put in the group')
fe = event_for(tf, ev_p)
check(fe is not None and f in fe.get('invitedUsers', []) and not any(x.get('userId') == f for x in fe.get('participations', [])),
      f'invited friend of a member sees the FRIENDS_ONLY event, without a participation: {fe}')
check(system_messages(group_p, 'GROUP_MEMBER_ADDED') == 0, 'member invite: no system message')
add_member(tb, group_p, f, 200)    # already invited: no-op
add_member(tb, group_p, a, 200)    # already in the group: no-op
call('POST', '/events/join', tf, body={'eventId': ev_p}, ok=200)
check(f in members_of(group_p), 'the invited friend joins himself')
# Full now (alice, bob, frank = maxUsers 3): an admin can not go over the cap, a member can not invite either
add_member(ta, group_p, c, 400, why='Event is full')
check(c not in members_of(group_p), 'admin add in a full event group: rejected')
add_member(tb, group_p, c, 400, why='Event is full')
check(c not in (event_for(ta, ev_p) or {'invitedUsers': [c]}).get('invitedUsers', []) and event_for(tc, ev_p) is None,
      'invite into a full event: rejected, carol is not on the invite list and does not get the event')
# Only the creator sets it, with the event; a member's event edit is rejected and changes nothing
code, body = upsert_event(tb, {**event_p, 'eventId': ev_p, 'membersCanAdd': False}, 400)
rejected_for(body, 'you are not the creator', 'member edits the event')
check(group_of(ta, group_p).get('membersCanAdd') is True, 'member can not change the flag through the event')
upsert_event(ta, {**event_p, 'eventId': ev_p, 'membersCanAdd': False}, 200)
check(group_of(ta, group_p).get('membersCanAdd') is False, 'creator turns the flag off with the event')
add_member(tb, group_p, c, 403, why='CHAT_ADMIN_ONLY')    # flag off: members invite nobody
call('DELETE', '/events/delete', ta, params={'eventid': ev_p, 'deletegroup': 'true', 'deleteevent': 'true'}, ok=200)

# ─── Messages ─────────────────────────────────────────────────────────────────

def text_message(tok, receiver, content, group_msg=False, answer=None):
    code, m = call('POST', '/messages/send/text', tok, body={'messageId': None, 'chatId': receiver_chat(tok, receiver, group_msg), 'msgType': 'TEXT',
                                                            'content': content, 'answerId': answer, 'clientMessageId': str(uuid.uuid4())}, ok=200)
    return m.get('messageId') if isinstance(m, dict) else None


m1 = text_message(ta, b, '**Hallo** _Bob_, `code` und @Annotations')
m2 = text_message(tb, a, 'Antwort', answer=m1)
m3 = text_message(ta, group, 'Hallo Gruppe', group_msg=True)
mp = multipart([('image', PNG, 'photo.png', 'image/png'), json_part('request', {'messageId': None, 'chatId': receiver_chat(ta, b, False), 'msgType': 'IMAGE',
                                                                               'content': 'Bildtext', 'answerId': m2, 'clientMessageId': str(uuid.uuid4())})])
code, im = call('POST', '/messages/send/image', ta, data=mp[0], ctype=mp[1], ok=200)
mp = multipart([('audio', M4A, 'voice.m4a', 'audio/mp4'), json_part('request', {'messageId': None, 'chatId': group, 'msgType': 'AUDIO',
                                                                               'answerId': m3, 'clientMessageId': str(uuid.uuid4())})])
code, au = call('POST', '/messages/send/audio', ta, data=mp[0], ctype=mp[1], ok=200)
call('GET', '/messages/images/{id}', tb, vars={'id': im.get('messageId') if isinstance(im, dict) else '0' * 24}, ok=200)
call('GET', '/messages/audios/{id}', tb, vars={'id': au.get('messageId') if isinstance(au, dict) else '0' * 24}, ok=200)
check(isinstance(im, dict) and im.get('mediaExpired') is False, f"new image message: mediaExpired false: {str(im)[:120]}")

# ─── Chats: addressing (the only part that changes with chat-based chats) ────
# Every chat has its own id (chat-based chats, stage 2b): a group chat its group id, a direct pair the
# DIRECT chat created when the friendship was accepted. chat_id() resolves the tuples below to it.
USER_OF = {ta: a, tb: b, tc: c, td: d}


def dm(x, y):
    return ('dm', x, y)


def group_chat(gid):
    return ('group', gid)


def chat_id(chat):
    """Every chat has its own id: a group its group id, a direct pair its DIRECT chat (NO_CHAT without one)."""
    return chat[1] if chat[0] == 'group' else direct_chat_id(chat[1], chat[2])


def message_body(tok, chat, **fields):
    return {'messageId': None, 'chatId': chat_id(chat), 'msgType': 'TEXT',
            'answerId': None, 'clientMessageId': str(uuid.uuid4()), **fields}


def send_text(tok, chat, content, answer=None, cid=None, ok=200):
    fields = {'content': content, 'answerId': answer} | ({'clientMessageId': cid} if cid else {})
    return call('POST', '/messages/send/text', tok, body=message_body(tok, chat, **fields), ok=ok)[1]


def mark_read(tok, chat, ok=200):
    return call('POST', '/messages/setread', tok, params={'chatid': chat_id(chat), 'timestamp': int(time.time() * 1000)}, ok=ok)[1]


def synced_messages(tok, page_size=400):
    """Every message the user's sync hands out (following moreMessages): id -> message, plus the deleted ids."""
    found, deleted, since, pages = {}, set(), 0, 0
    while pages < 200:
        code, body = call('GET', '/messages/sync', tok, params={'since': since, 'page_size': page_size}, ok=200)
        if not isinstance(body, dict):
            break
        for m in body.get('updatedMessages', []):
            found[m['messageId']] = m
        deleted |= set(body.get('deletedMessages', []))
        since, pages = body.get('newVersion', since), pages + 1
        if not body.get('moreMessages'):
            break
    return found, deleted, pages


AB, AC, BC, AD, CD, GROUP = dm(a, b), dm(a, c), dm(b, c), dm(a, d), dm(c, d), group_chat(group)

# Who may write where (friends: alice-bob, alice-carol, bob-carol, alice-dave; carol-dave no row; group: alice, bob, carol)
# carol-dave never were friends and alice-alice is no pair: neither has a chat, so their "chat" is an unknown id
for tok, chat, content, status, why in [(tc, CD, 'Hallo', 404, 'CHAT_NOT_FOUND'), (td, GROUP, 'Hallo', 403, 'CHAT_NOT_MEMBER'),
                                        (ta, dm(a, a), 'Selbst', 404, 'CHAT_NOT_FOUND'), (ta, AB, '', 400, 'Content must not be blank'),
                                        (ta, AB, 'x' * 10001, 400, 'Content too long (max 10000)'), (ta, group_chat(b), 'Gruppe?', 404, 'CHAT_NOT_FOUND'),
                                        (ta, group_chat('0' * 24), 'Gruppe?', 404, 'CHAT_NOT_FOUND')]:
    rejected_for(send_text(tok, chat, content, ok=status), why, f'send text to {chat[0]}')
call('POST', '/messages/send/text', ta, body=message_body(ta, AB, content='x') | {'chatId': 'nope'}, ok=400)
rejected_for(send_text(ta, AB, 'x', cid='kein gültiger key!', ok=400), 'Invalid client message ID', 'send text')
rejected_for(send_text(ta, AB, 'x', answer='nope', ok=400), 'Invalid answer ID', 'send text')
longest = send_text(ta, AB, 'x' * 10000)
check(isinstance(longest, dict) and len(longest.get('content', '')) == 10000, 'send text: 10000 characters pass')
for tok, chat in [(ta, AB), (tb, AB), (ta, AC), (tc, AC), (tb, BC), (tc, BC), (ta, AD), (td, AD), (ta, GROUP), (tb, GROUP), (tc, GROUP)]:
    m = send_text(tok, chat, f'{chat[0]} von {USER_OF[tok][-4:]}')
    check(isinstance(m, dict) and m.get('senderId') == USER_OF[tok] and m.get('deleted') is False and m.get('edited') is False,
          f'every member can write in every chat they are part of ({chat[0]}): {str(m)[:120]}')

# Retries: the same clientMessageId is the same message (per sender)
cid = str(uuid.uuid4())
first, retry = send_text(ta, AB, 'Einmal', cid=cid), send_text(ta, AB, 'Einmal', cid=cid)
check(isinstance(first, dict) and isinstance(retry, dict) and first.get('messageId') == retry.get('messageId'),
      'send retry with the same clientMessageId: the same message, no duplicate')
other = send_text(tc, AC, 'Gleiche ID, anderer Absender', cid=cid)
check(isinstance(other, dict) and other.get('messageId') != (first or {}).get('messageId'), 'the same clientMessageId of another sender is a new message')
mx = (first or {}).get('messageId', '0' * 24)

# Delivery: each chat's messages reach exactly its members (sync)
in_ab = send_text(ta, AB, 'Nur für Bob') or {}
in_group = send_text(tb, GROUP, 'Nur für die Gruppe') or {}
answer = send_text(tb, AB, 'Antwort auf Alice', answer=in_ab.get('messageId')) or {}
check(answer.get('answerId') == in_ab.get('messageId'), 'an answer keeps its answerId')
seen = {u: synced_messages(tok)[0] for u, tok in ((a, ta), (b, tb), (c, tc), (d, td))}
check(in_ab.get('messageId') in seen[a] and in_ab.get('messageId') in seen[b], 'direct message: in the sync of both members')
check(in_ab.get('messageId') not in seen[c] and in_ab.get('messageId') not in seen[d], 'direct message: never in the sync of others')
check(all(in_group.get('messageId') in seen[u] for u in (a, b, c)) and in_group.get('messageId') not in seen[d],
      'group message: in the sync of every member, not of an outsider')
_, _, pages = synced_messages(tb, page_size=5)
check(pages > 1 and synced_messages(tb, page_size=5)[0].keys() == seen[b].keys(), f'sync in small pages: the same messages as one big page ({pages} pages)')

# Read receipts: setread marks the chat's messages read by the reader only
mark_read(tb, AB)
mark_read(tc, GROUP)
rejected_for(mark_read(td, GROUP, ok=403), 'CHAT_NOT_MEMBER', 'setread by an outsider')
seen_a = synced_messages(ta)[0]
readers = lambda mid: {r.get('userId') for r in seen_a.get(mid, {}).get('readers', [])}
check(b in readers(in_ab.get('messageId')), 'setread: the direct message is read by bob')
check(c in readers(in_group.get('messageId')) and d not in readers(in_group.get('messageId')), 'setread: the group message is read by carol, never by an outsider')
check(c not in readers(in_ab.get('messageId')), 'setread of another chat does not touch this one')
mark_read(tb, AB, ok=200)
check(len([r for r in synced_messages(ta)[0].get(in_ab.get('messageId'), {}).get('readers', []) if r.get('userId') == b]) == 1,
      'setread twice: one reader entry')
call('POST', '/messages/setread', tb, params={'chatid': 'nope', 'timestamp': int(time.time() * 1000)}, ok=400)
call('POST', '/messages/setread', tb, params={'chatid': chat_id(AB), 'timestamp': -5}, ok=400)

# Edit: only the sender, content limits, the edit reaches the other member
rejected_for(call('POST', '/messages/edit', tb, body={'messageId': mx, 'newContent': 'Fremd'}, ok=400)[1], 'Only the sender can edit', 'edit')
rejected_for(call('POST', '/messages/edit', tc, body={'messageId': mx, 'newContent': 'Fremd'}, ok=403)[1], 'CHAT_NOT_MEMBER', 'edit by an outsider')
rejected_for(call('POST', '/messages/edit', ta, body={'messageId': mx, 'newContent': 'x' * 10001}, ok=400)[1], 'Content too long (max 10000)', 'edit')
call('POST', '/messages/edit', ta, body={'messageId': mx, 'newContent': ''}, ok=400)
call('POST', '/messages/edit', ta, body={'messageId': '0' * 24, 'newContent': 'Weg'}, ok=404)
code, edited = call('POST', '/messages/edit', ta, body={'messageId': mx, 'newContent': 'Einmal (bearbeitet)'}, ok=200)
check(isinstance(edited, dict) and edited.get('edited') is True and edited.get('content') == 'Einmal (bearbeitet)', f'edit: content and edited flag: {str(edited)[:160]}')
code, x = call('POST', '/messages/edit', ta, body={'messageId': mx, 'newContent': 'Einmal (bearbeitet)'}, ok=200)
check(isinstance(x, dict) and x.get('content') == 'Einmal (bearbeitet)' and x.get('version') == (edited or {}).get('version'),
      f'edit with the same text again (offline resend): 200, nothing saved, same version: {str(x)[:160]}')
seen_b = synced_messages(tb)[0].get(mx, {})
check(seen_b.get('content') == 'Einmal (bearbeitet)' and seen_b.get('edited') is True, 'edit: the other member gets the new content')
code, x = call('POST', '/messages/edit', tb, body={'messageId': in_group.get('messageId', mx), 'newContent': 'Gruppe neu'}, ok=200)
check(isinstance(x, dict) and x.get('content') == 'Gruppe neu', 'edit of an own group message')

# Reactions: add / remove per emoji (add required, apps without it are cut off), several emojis per user, members only
reactions_of = lambda body: sorted((r.get('userId'), r.get('content')) for r in body.get('reactions', [])) if isinstance(body, dict) else body
rejected_for(call('POST', '/messages/react', tc, body={'messageId': mx, 'content': '👍', 'add': True}, ok=403)[1], 'CHAT_NOT_MEMBER', 'react to a chat of others')
rejected_for(call('POST', '/messages/react', td, body={'messageId': in_group.get('messageId', mx), 'content': '👍', 'add': True}, ok=403)[1],
             'CHAT_NOT_MEMBER', 'react in a group dave is not in')
for content in ('', 'x' * 11):
    call('POST', '/messages/react', tb, body={'messageId': mx, 'content': content, 'add': True}, ok=400)
call('POST', '/messages/react', tb, body={'messageId': '0' * 24, 'content': '👍', 'add': True}, ok=404)
call('POST', '/messages/react', tb, body={'messageId': mx, 'content': '😂'}, ok=400)  # without add (apps 3.1.1, the old toggle)
code, x = call('POST', '/messages/react', tb, body={'messageId': mx, 'content': '😂', 'add': True}, ok=200)
check(reactions_of(x) == [(b, '😂')], f'react: the reaction is on the message: {reactions_of(x)}')
code, x = call('POST', '/messages/react', tb, body={'messageId': mx, 'content': '❤️', 'add': True}, ok=200)
check(reactions_of(x) == sorted([(b, '😂'), (b, '❤️')]), f'a second emoji of the same user is added: {reactions_of(x)}')
code, x = call('POST', '/messages/react', ta, body={'messageId': mx, 'content': '😂', 'add': True}, ok=200)
check(len(reactions_of(x)) == 3, f'the sender may react too: {reactions_of(x)}')
code, x = call('POST', '/messages/react', tb, body={'messageId': mx, 'content': '😂', 'add': False}, ok=200)
check(reactions_of(x) == sorted([(a, '😂'), (b, '❤️')]), f'add=false takes it back (only that user): {reactions_of(x)}')
code, x = call('POST', '/messages/react', tc, body={'messageId': in_group.get('messageId', mx), 'content': '🎉', 'add': True}, ok=200)
check(reactions_of(x) == [(c, '🎉')], 'a group member reacts to a group message')
check(reactions_of(synced_messages(ta)[0].get(mx, {})) == sorted([(a, '😂'), (b, '❤️')]), 'reactions reach the other member through the sync')

# Reactions resent (offline queue, 3.1.2): the repeat changes nothing, no new version
def react(tok, mid, content, add):
    return call('POST', '/messages/react', tok, body={'messageId': mid, 'content': content, 'add': add}, ok=200)[1] or {}


r_on, r_again = react(tb, mx, '👍', add=True), react(tb, mx, '👍', add=True)
check((b, '👍') in reactions_of(r_on) and reactions_of(r_again) == reactions_of(r_on) and r_again.get('version') == r_on.get('version'),
      f'react add=true twice: the reaction stays, the repeat saves nothing: {reactions_of(r_again)}')
r_off, r_again = react(tb, mx, '👍', add=False), react(tb, mx, '👍', add=False)
check((b, '👍') not in reactions_of(r_off) and r_off.get('version', 0) > r_on.get('version', 0) and r_again.get('version') == r_off.get('version'),
      f'react add=false twice: the reaction is gone, the repeat saves nothing: {reactions_of(r_again)}')
x = react(tb, mx, ' ❤️', add=True)
check(reactions_of(x).count((b, '❤️')) == 1 and x.get('version') == r_off.get('version'), f'react: " ❤️" finds the stored "❤️" (no second one): {reactions_of(x)}')
x = react(tb, mx, '❤️ ', add=False)
check((b, '❤️') not in reactions_of(x), f'react: add=false with "❤️ " removes the stored "❤️": {reactions_of(x)}')

# Delete: only the sender, then gone for edits and reactions, and marked in every member's sync
rejected_for(call('DELETE', '/messages/delete', tb, params={'messageid': mx}, ok=400)[1], 'Only the sender can delete', 'delete')
rejected_for(call('DELETE', '/messages/delete', tc, params={'messageid': mx}, ok=403)[1], 'CHAT_NOT_MEMBER', 'delete by an outsider')
call('DELETE', '/messages/delete', ta, params={'messageid': '0' * 24}, ok=404)
code, tomb = call('DELETE', '/messages/delete', ta, params={'messageid': mx}, ok=200)
check(isinstance(tomb, dict) and tomb.get('messageId') == mx and tomb.get('deleted') is True and tomb.get('content') == '' and tomb.get('pollResponse') is None
      and tomb.get('reactions') == [] and tomb.get('version', 0) > (edited or {}).get('version', 0),
      f'delete answers the tombstone: deleted, content "", no poll, no reactions, a higher version (plan 2): {str(tomb)[:200]}')
rejected_for(call('POST', '/messages/edit', ta, body={'messageId': mx, 'newContent': 'Nach dem Löschen'}, ok=400)[1], 'deleted message', 'edit deleted')
rejected_for(call('POST', '/messages/react', tb, body={'messageId': mx, 'content': '👍', 'add': True}, ok=400)[1], 'deleted message', 'react deleted')
found_b, deleted_b, _ = synced_messages(tb)
check(not deleted_b and found_b.get(mx, {}).get('deleted') is True and found_b.get(mx, {}).get('content') == '',
      f'delete: the other member gets the tombstone row in updatedMessages, no deletedMessages (plan 2): {str(found_b.get(mx))[:120]}')

# Media of other chats and wrong endpoints
for path, mid, why in (('/messages/images/{id}', im.get('messageId') if isinstance(im, dict) else '0' * 24, 'CHAT_NOT_MEMBER'),
                       ('/messages/audios/{id}', au.get('messageId') if isinstance(au, dict) else '0' * 24, 'CHAT_NOT_MEMBER')):
    code, x = call('GET', path, td, vars={'id': mid}, ok=403)
    rejected_for(x, why, f'{path} of a chat dave is not in')
code, x = call('GET', '/messages/images/{id}', tb, vars={'id': m1}, ok=400)
rejected_for(x, 'not image messages', 'image endpoint with a text message')
code, x = call('GET', '/messages/audios/{id}', tb, vars={'id': m1}, ok=400)
rejected_for(x, 'not audio messages', 'audio endpoint with a text message')
call('GET', '/messages/images/{id}', tb, vars={'id': '0' * 24}, ok=404)
call('GET', '/messages/sync', ta, params={'since': -1, 'page_size': 10}, ok=400)
call('GET', '/messages/sync', ta, params={'since': 0, 'page_size': 0}, ok=400)

# Initial load and backfill (fresh install): the cursor plus the newest messages of every chat, older ones per chat
code, initial = call('GET', '/messages/initial', tb, ok=200)
init_ids = {m.get('messageId') for m in (initial or {}).get('messages', [])} if isinstance(initial, dict) else set()
check(isinstance(initial, dict) and isinstance(initial.get('cursor'), int) and in_ab.get('messageId') in init_ids
      and in_group.get('messageId') in init_ids, f'initial load: cursor and the newest messages of every chat: {str(initial)[:160]}')
check(all(m.get('deleted') is False for m in (initial or {}).get('messages', [])), 'initial load: no tombstones')
code, page = call('GET', '/chats/{id}/messages', tb, vars={'id': chat_id(AB)}, params={'limit': 2}, ok=200)
versions = [m.get('createdVersion') for m in page] if isinstance(page, list) else []
check(len(versions) == 2 and versions == sorted(versions, reverse=True), f'backfill: newest first by createdVersion, limit kept: {versions}')
code, older = call('GET', '/chats/{id}/messages', tb, vars={'id': chat_id(AB)}, params={'beforeVersion': versions[-1] if versions else 0, 'limit': 200}, ok=200)
check(isinstance(older, list) and all(m.get('createdVersion') < versions[-1] for m in older) if versions else False,
      'backfill with beforeVersion: only older messages')
call('GET', '/chats/{id}/messages', tb, vars={'id': chat_id(AB)}, params={'limit': 201}, ok=400)
refused('CHAT_NOT_MEMBER', 'GET', '/chats/{id}/messages', td, 'backfill of a chat dave is not in', vars={'id': chat_id(AB)})
refused('CHAT_NOT_FOUND', 'GET', '/chats/{id}/messages', tb, 'backfill of an unknown chat', vars={'id': NO_CHAT})

# ─── Group members: remove, leave, admins, hand-over, last member; chat access follows ──
mp = multipart([('name', 'Mitglieder', None, None), ('memberlist', f'{b},{c}', None, None), ('description', '', None, None),
                ('profilepic', PNG, 'm.png', 'image/png'), ('membersCanAdd', 'false', None, None)])
code, gm_body = call('POST', '/chats/create', ta, data=mp[0], ctype=mp[1], ok=200)
gm = gm_body.get('id') if isinstance(gm_body, dict) else '0' * 24
GM = group_chat(gm)
check(members_of(gm) == {a: True, b: False, c: False}, f'new group: the creator is the only admin: {members_of(gm)}')
add_member(tb, gm, c, 403, why='CHAT_ADMIN_ONLY', action='REMOVE_USER')
add_member(ta, gm, d, 400, why='User is not in this group', action='REMOVE_USER')
add_member(ta, gm, d, 400, why='User is not in this group', action='MAKE_ADMIN')
add_member(ta, gm, c, 400, why='User is not an admin', action='REMOVE_ADMIN')
add_member(ta, gm, a, 400, why='Cannot remove the last admin', action='REMOVE_ADMIN')
add_member(ta, gm, b, 200, action='MAKE_ADMIN')
add_member(ta, gm, b, 400, why='User is already admin', action='MAKE_ADMIN')
check(members_of(gm) == {a: True, b: True, c: False} and system_messages(gm, 'GROUP_ADMIN_GRANTED', a) == 1, 'make admin: bob is admin, one system message')
add_member(ta, gm, 'nope', 400)
call('POST', '/chats/changemembers', ta, body={'action': 'KICK', 'userId': c, 'chatId': gm}, ok=400)
add_member(ta, '0' * 24, c, 404, why='CHAT_NOT_FOUND', action='REMOVE_USER')

# Removed by an admin: out of the chat, earlier messages stay, the next ones never reach her
before_removal = send_text(tc, GM, 'Bevor ich rausfliege') or {}
add_member(tb, gm, c, 200, action='REMOVE_USER')
check(members_of(gm) == {a: True, b: True} and system_messages(gm, 'GROUP_MEMBER_REMOVED', b) == 1, 'admin removes carol: one GROUP_MEMBER_REMOVED by bob')
rejected_for(send_text(tc, GM, 'Noch da?', ok=403), 'CHAT_NOT_MEMBER', 'removed member writes')
rejected_for(call('POST', '/messages/react', tc, body={'messageId': before_removal.get('messageId', '0' * 24), 'content': '👍', 'add': True}, ok=403)[1],
             'CHAT_NOT_MEMBER', 'removed member reacts')
rejected_for(call('POST', '/messages/edit', tc, body={'messageId': before_removal.get('messageId', '0' * 24), 'newContent': 'x'}, ok=403)[1],
             'CHAT_NOT_MEMBER', 'removed member edits her old message')
rejected_for(mark_read(tc, GM, ok=403), 'CHAT_NOT_MEMBER', 'removed member marks read')
after_removal = send_text(tb, GM, 'Jetzt ohne Carol') or {}
seen_c = synced_messages(tc)[0]
check(after_removal.get('messageId') not in seen_c, 'a message after the removal never reaches the removed member')
check(before_removal.get('messageId') in synced_messages(tb)[0], 'her earlier message stays in the chat for the others')
check(group_of(tc, gm) == {}, 'removed member: the group is no longer in her updatedChats')
code, left_sync = call('POST', '/chats/sync', tc, body=[{'id': gm, 'timeStamp': 0}], ok=200)
check(isinstance(left_sync, dict) and gm in left_sync.get('leftChats', []) and gm not in left_sync.get('deletedChats', []),
      f'removed member: the chat is in leftChats (plan 2): {str(left_sync)[:160]}')
add_member(tc, gm, a, 403, why='CHAT_NOT_MEMBER')
group_settings(tc, gm, 403, why='CHAT_NOT_MEMBER', name='Zurück')

# Added back by an admin (a friend): in again, sees new messages
add_member(ta, gm, c, 200)
check(members_of(gm).get(c) is False and system_messages(gm, 'GROUP_MEMBER_ADDED', a) == 1, 'admin adds carol back as a member')
back = send_text(tb, GM, 'Willkommen zurück') or {}
check(back.get('messageId') in synced_messages(tc)[0], 'the re-added member gets new messages again')
check(isinstance(send_text(tc, GM, 'Danke'), dict), 'the re-added member writes again')

# Leaving: a member leaves herself (no admin needed), the last admin can not drop the admin right alone
add_member(tc, gm, c, 200, action='REMOVE_USER')
check(c not in members_of(gm) and system_messages(gm, 'GROUP_MEMBER_LEFT', c) == 1, 'a member leaves: GROUP_MEMBER_LEFT by herself')
add_member(tb, gm, a, 200, action='REMOVE_ADMIN')
check(members_of(gm) == {a: False, b: True}, 'an admin takes the admin right of another admin')
add_member(tb, gm, b, 400, why='Cannot remove the last admin', action='REMOVE_ADMIN')
# The last admin leaves: the longest remaining member takes over
add_member(tb, gm, b, 200, action='REMOVE_USER')
check(members_of(gm) == {a: True}, f'last admin leaves: the longest member becomes admin: {members_of(gm)}')
# The last member leaves: the group is gone
add_member(ta, gm, a, 200, action='REMOVE_USER')
check(group_of(ta, gm) == {} and mongo(f"print(db.chats.findOne({{_id: ObjectId('{gm}')}}).deleted)") == 'true'
      and mongo(f"print(db.messages.countDocuments({{chatId: ObjectId('{gm}')}}))") == '0', 'the last member leaves: the group is deleted with its messages')
rejected_for(send_text(ta, GM, 'Hallo?', ok=404), 'CHAT_NOT_FOUND', 'writing into a deleted group')
refused('CHAT_NOT_FOUND', 'DELETE', '/chats/delete', ta, 'delete a deleted group', params={'chatid': gm})
code, del_sync = call('POST', '/chats/sync', ta, body=[{'id': gm, 'timeStamp': 0}], ok=200)
check(isinstance(del_sync, dict) and gm in del_sync.get('deletedChats', []), f'deleted chat: in deletedChats (plan 2): {str(del_sync)[:160]}')
call('DELETE', '/chats/delete', ta, params={'chatid': 'nope'}, ok=400)

# ─── Chat images: stored as uploaded, 6 MB cap, content checked ──────────────

def raw_get(path, tok):
    """Status, content type and raw bytes (call() decodes the body as text)."""
    req = urllib.request.Request(BASE + path, headers={'Authorization': 'Bearer ' + tok})
    try:
        with urllib.request.urlopen(req, timeout=20) as r:
            return r.status, r.headers.get('Content-Type', ''), r.read()
    except urllib.error.HTTPError as e:
        return e.code, e.headers.get('Content-Type', ''), e.read()


def jpeg(w, h, app1=b''):
    """A flat grey baseline JPEG built by hand (standard library only): one-symbol Huffman tables,
    every 8x8 block is "DC difference 0, end of block"."""
    def seg(marker, data):
        return bytes([0xFF, marker]) + struct.pack('>H', len(data) + 2) + data
    bits = '00' * (((w + 7) // 8) * ((h + 7) // 8))
    bits += '1' * (-len(bits) % 8)
    scan = bytes(int(bits[i:i + 8], 2) for i in range(0, len(bits), 8)).replace(b'\xff', b'\xff\x00')
    one_code = b'\x01' + b'\x00' * 15 + b'\x00'  # one code of length 1 for symbol 0
    return (b'\xff\xd8' + seg(0xE0, b'JFIF\x00\x01\x01\x00\x00\x01\x00\x01\x00\x00') + app1
            + seg(0xDB, b'\x00' + bytes([1] * 64))
            + seg(0xC0, b'\x08' + struct.pack('>HH', h, w) + b'\x01\x01\x11\x00')
            + seg(0xC4, b'\x00' + one_code) + seg(0xC4, b'\x10' + one_code)
            + seg(0xDA, b'\x01\x01\x00\x00\x3f\x00') + scan + b'\xff\xd9')


def exif_app1():
    """APP1 with an EXIF orientation (6 = rotated) and a GPS latitude: the server must keep both."""
    tiff = b'II*\x00' + struct.pack('<I', 8)
    tiff += struct.pack('<H', 2) + struct.pack('<HHII', 0x0112, 3, 1, 6) + struct.pack('<HHII', 0x8825, 4, 1, 38) + struct.pack('<I', 0)
    tiff += struct.pack('<H', 2) + struct.pack('<HHI', 0x0001, 2, 2) + b'N\x00\x00\x00' + struct.pack('<HHII', 0x0002, 5, 3, 68) + struct.pack('<I', 0)
    tiff += struct.pack('<6I', 47, 1, 24, 1, 0, 1)
    data = b'Exif\x00\x00' + tiff
    return b'\xff\xe1' + struct.pack('>H', len(data) + 2) + data


def png_chunk(kind, data):
    c = kind + data
    return struct.pack('>I', len(data)) + c + struct.pack('>I', zlib.crc32(c) & 0xffffffff)


def noise_png(w, h):
    """Random pixels barely compress, so the file is about w * h * 3 bytes."""
    rows = b''.join(b'\x00' + os.urandom(w * 3) for _ in range(h))
    return b'\x89PNG\r\n\x1a\n' + png_chunk(b'IHDR', struct.pack('>IIBBBBB', w, h, 8, 2, 0, 0, 0)) + png_chunk(b'IDAT', zlib.compress(rows, 1)) + png_chunk(b'IEND', b'')


def send_image(tok, receiver, data, filename, ctype, ok=200, why=None, caption='Bild', group_msg=False):
    mp = multipart([('image', data, filename, ctype), json_part('request', {'messageId': None, 'chatId': receiver_chat(tok, receiver, group_msg), 'msgType': 'IMAGE',
                                                                         'content': caption, 'answerId': None, 'clientMessageId': str(uuid.uuid4())})])
    code, body = call('POST', '/messages/send/image', tok, data=mp[0], ctype=mp[1], ok=ok)
    if why:
        rejected_for(body, why, f'image upload {filename} ({len(data)} bytes)')
    return body.get('messageId') if isinstance(body, dict) else None


def image_back(mid, sent, ctype, label):
    code, got_type, got = raw_get(f'/messages/images/{mid}', tb)
    check(code == 200 and got == sent, f'{label}: stored byte for byte ({code}, {len(got)} of {len(sent)} bytes)')
    check(got_type.startswith(ctype), f'{label}: served as {ctype}: {got_type}')
    return got


MB = 1024 * 1024
JPG_EXIF = jpeg(64, 48, exif_app1())
got = image_back(send_image(ta, b, JPG_EXIF, 'photo.jpg', 'image/jpeg'), JPG_EXIF, 'image/jpeg', 'JPEG with EXIF')
check(b'Exif\x00\x00' in got and b'N\x00\x00\x00' in got, 'JPEG with EXIF: EXIF orientation and GPS kept')
image_back(im.get('messageId') if isinstance(im, dict) else '0' * 24, PNG, 'image/png', 'PNG')
# The type comes from the bytes, not from what the upload claims
image_back(send_image(ta, b, JPG_EXIF, 'claimed.png', 'image/png'), JPG_EXIF, 'image/jpeg', 'JPEG sent as image/png')
BIG = noise_png(1250, 1250)
check(3 * MB < len(BIG) < 6 * MB, f'big test image is between the old 3 MB and the new 6 MB cap: {len(BIG)} bytes')
image_back(send_image(ta, b, BIG, 'big.png', 'image/png'), BIG, 'image/png', 'big image (no downscale)')
# Not trusted: size, real format, pixel count and decodability are checked on the server
send_image(ta, b, b'\x89PNG\r\n\x1a\n' + b'\x00' * (6 * MB), 'huge.png', 'image/png', ok=413, why='Upload too large')
send_image(ta, b, b'this is not an image' * 50, 'fake.png', 'image/png', ok=400, why='Unsupported image format')
send_image(ta, b, b'RIFF\x00\x00\x00\x00WEBPVP8 ' + b'\x00' * 200, 'pic.webp', 'image/webp', ok=400, why='Unsupported image format')
send_image(ta, b, b'\xff\xd8\xff' + b'\x00' * 500, 'broken.jpg', 'image/jpeg', ok=400, why='Invalid image data')
BOMB = (b'\x89PNG\r\n\x1a\n' + png_chunk(b'IHDR', struct.pack('>IIBBBBB', 12000, 10000, 8, 2, 0, 0, 0))
        + png_chunk(b'IDAT', zlib.compress(b'\x00' * 1000)) + png_chunk(b'IEND', b''))
send_image(ta, b, BOMB, 'bomb.png', 'image/png', ok=400, why='Image has too many pixels')
send_image(ta, b, PNG, 'photo.bmp', 'image/png', ok=400, why='Invalid image')
# Profile pictures keep their 3 MB cap
code, body = call('POST', '/users/setprofilepic', ta, ok=400, **dict(zip(('data', 'ctype'), multipart([('profilepic', BIG, 'big.png', 'image/png')]))))
rejected_for(body, 'New picture is invalid', 'profile picture over 3 MB')

# ─── Media retention: files of image and voice messages go after 60 days ─────
# run.sh starts the job every 2 seconds (MEDIA_RETENTION_CRON); sendDate is moved back in Mongo.

def mongo_ids(ids):
    return '[' + ', '.join(f"ObjectId('{i}')" for i in ids) + ']'


def backdate(ids, days, hours=0):
    seconds = days * 86400 + hours * 3600
    mongo(f"db.messages.updateMany({{_id: {{$in: {mongo_ids(ids)}}}}}, {{$set: {{'sendDate.epochSeconds': {int(time.time()) - seconds}}}}})")


def media_ids(query):
    """Ids of the IMAGE/AUDIO messages matching an extra Mongo filter (as JS object text)."""
    out = mongo("print(db.messages.find({msgType: {$in: ['IMAGE', 'AUDIO']}, ...%s}, {_id: 1}).toArray().map(d => d._id.toString()).join(','))" % query)
    return set(filter(None, out.split(',')))


def stored_field(mid, field):
    return mongo(f"print(String(db.messages.findOne({{_id: ObjectId('{mid}')}}).{field}))")


def server_files(folder):
    o = subprocess.run(['docker', 'exec', SERVER_CONTAINER, 'ls', folder], capture_output=True, text=True)
    return o.stdout


def synced_message(tok, mid):
    code, body = call('GET', '/messages/sync', tok, params={'since': 0, 'page_size': 400}, ok=200)
    return next((m for m in body.get('updatedMessages', []) if m.get('messageId') == mid), {}) if isinstance(body, dict) else {}


old_img = send_image(ta, b, JPG_EXIF, 'old.jpg', 'image/jpeg', caption='Altes Bild')
mp = multipart([('audio', M4A, 'old.m4a', 'audio/mp4'), json_part('request', {'messageId': None, 'chatId': group, 'msgType': 'AUDIO',
                                                                             'answerId': None, 'clientMessageId': str(uuid.uuid4())})])
code, old_au = call('POST', '/messages/send/audio', ta, data=mp[0], ctype=mp[1], ok=200)
old_au = old_au.get('messageId') if isinstance(old_au, dict) else None
old_group_img = send_image(ta, group, PNG, 'old-group.png', 'image/png', caption='Altes Gruppenbild', group_msg=True)
young_img = send_image(ta, b, PNG, 'young.png', 'image/png', caption='59 Tage')
edge_img = send_image(ta, b, PNG, 'edge.png', 'image/png', caption='60 Tage minus 1 Stunde')
deleted_img = send_image(ta, b, PNG, 'deleted.png', 'image/png', caption='gelöscht')
old_txt = text_message(ta, b, 'Alter Text')
call('DELETE', '/messages/delete', ta, params={'messageid': deleted_img}, ok=200)
version_before = synced_message(tb, old_img).get('version', 0)
backdate([old_img, old_au, old_group_img, deleted_img, old_txt], 61)
backdate([young_img], 59)
backdate([edge_img], 60, hours=-1)
EXPECTED_EXPIRED = {old_img, old_au, old_group_img}
for _ in range(30):
    if all(stored_field(m, 'mediaExpired') == 'true' for m in EXPECTED_EXPIRED):
        break
    time.sleep(.5)
check(stored_field(old_img, 'mediaExpired') == 'true', 'retention: 61 day old image marked mediaExpired')
check(stored_field(old_au, 'mediaExpired') == 'true', 'retention: 61 day old voice message (group) marked mediaExpired')
check(stored_field(old_group_img, 'mediaExpired') == 'true', 'retention: 61 day old group image marked mediaExpired')
code, body = call('GET', '/messages/images/{id}', tb, vars={'id': old_img}, ok=410)
rejected_for(body, 'Media expired', 'expired image download')
code, body = call('GET', '/messages/audios/{id}', tb, vars={'id': old_au}, ok=410)
rejected_for(body, 'Media expired', 'expired voice download')
images_left, audios_left = server_files('/app/images_messages'), server_files('/app/audio_messages')
check(old_img not in images_left and old_group_img not in images_left, 'retention: old direct and group image files deleted')
check(young_img in images_left and edge_img in images_left, 'retention: 59 day and 60 days minus 1 hour old image files kept')
check(old_au not in audios_left, 'retention: old voice file deleted')
image_back(young_img, PNG, 'image/png', '59 day old image')
image_back(edge_img, PNG, 'image/png', '60 days minus 1 hour old image')
check(stored_field(young_img, 'mediaExpired') in ('false', 'undefined'), 'retention: 59 day old image not marked')
check(stored_field(edge_img, 'mediaExpired') in ('false', 'undefined'), 'retention: 60 days minus 1 hour old image not marked')
check(stored_field(deleted_img, 'mediaExpired') in ('false', 'undefined'), 'retention: deleted message not touched')
check(stored_field(old_txt, 'mediaExpired') in ('false', 'undefined'), 'retention: text message not touched')
expired = synced_message(tb, old_img)
check(expired.get('mediaExpired') is True and expired.get('version', 0) > version_before,
      f"retention: sync delivers mediaExpired with a new version ({version_before} -> {expired.get('version')})")
check(expired.get('content') == 'Altes Bild' and expired.get('deleted') is False, 'retention: caption kept, message not deleted')
call('POST', '/messages/react', tb, body={'messageId': old_img, 'content': '👍', 'add': True}, ok=200)
call('POST', '/messages/edit', ta, body={'messageId': old_img, 'newContent': 'Altes Bild (bearbeitet)'}, ok=200)
version_after = stored_field(old_img, 'version')
time.sleep(2.5)
check(stored_field(old_img, 'version') == version_after, 'retention: a marked message is not written again by the next run')
# Database-wide, after many more runs: only the backdated messages lost their file, every other image
# and voice message still has its file. Guards against a query that matches too much.
marked = media_ids("{mediaExpired: true}")
check(marked == EXPECTED_EXPIRED, f'retention: exactly the {len(EXPECTED_EXPIRED)} backdated messages are marked, nothing else: {len(marked)} marked')
kept = media_ids("{deleted: false, mediaExpired: {$ne: true}}")
images_left, audios_left = server_files('/app/images_messages'), server_files('/app/audio_messages')
missing = [m for m in kept if m not in images_left and m not in audios_left]
check(len(kept) >= 7 and {young_img, edge_img} <= kept and not missing, f'retention: all {len(kept)} other image and voice messages still have their file (missing: {missing})')

# ─── Files: every type, 25 MB, always a download, gone after 5 days ──────────
FILES_DIR = '/app/files_messages'


def file_upload(chat, data, filename, ctype, caption='', cid=None, kind='FILE'):
    """The multipart arguments of /messages/send/file for call()."""
    return dict(zip(('data', 'ctype'), multipart([('file', data, filename, ctype), json_part('request', {
        'messageId': None, 'chatId': chat, 'msgType': kind, 'content': caption, 'answerId': None, 'clientMessageId': cid or str(uuid.uuid4())})])))


def send_file(tok, chat, data=b'%PDF-1.7 test', filename='a.pdf', ctype='application/pdf', ok=200, **kw):
    return call('POST', '/messages/send/file', tok, ok=ok, **file_upload(chat, data, filename, ctype, **kw))[1]


def file_back(mid, tok):
    """Status, headers and bytes of a download."""
    req = urllib.request.Request(f'{BASE}/messages/files/{mid}', headers={'Authorization': 'Bearer ' + tok})
    try:
        with urllib.request.urlopen(req, timeout=20) as r:
            return r.status, r.headers, r.read()
    except urllib.error.HTTPError as e:
        return e.code, e.headers, e.read()


FILE_AB = direct_chat_id(a, b)
PDF = b'%PDF-1.7\n' + os.urandom(5000)
sent_file = send_file(ta, FILE_AB, PDF, 'Rechnung März 2026.pdf', 'application/pdf', caption='Bitte zahlen') or {}
fid = sent_file.get('messageId', '0' * 24)
check(sent_file.get('msgType') == 'FILE' and sent_file.get('content') == 'Bitte zahlen' and sent_file.get('mediaExpired') is False
      and sent_file.get('file') == {'name': 'Rechnung März 2026.pdf', 'size': len(PDF), 'mimeType': 'application/pdf'}, f'file: answer with name, size, type and caption: {str(sent_file)[:300]}')
check(synced_message(tb, fid).get('file') == sent_file.get('file'), 'file: the other member gets the same in the sync')
call('GET', '/messages/files/{id}', tb, vars={'id': fid}, ok=200)
code, head, got = file_back(fid, tb)
check(code == 200 and got == PDF, f'file: loaded byte for byte ({code}, {len(got)} of {len(PDF)} bytes)')
check(head.get('Content-Type') == 'application/octet-stream' and head.get('Content-Length') == str(len(PDF)) and head.get('X-Content-Type-Options') == 'nosniff',
      f'file: unknown type, length for the progress bar, no type guessing: {dict(head)}')
check((head.get('Content-Disposition') or '').startswith('attachment;') and "filename*=UTF-8''Rechnung%20M%C3%A4rz%202026.pdf" in head.get('Content-Disposition', ''),
      f"file: a download with its name: {head.get('Content-Disposition')}")
check(fid in server_files(FILES_DIR).split(), 'file: stored under the message id only')
page = send_file(ta, group, b'<script>alert(1)</script>', '../../etc/seite.html', 'text/html') or {}
code, head, got = file_back(page.get('messageId'), tb)
check((page.get('file') or {}).get('name') == 'seite.html' and page.get('content') == '' and head.get('Content-Type') == 'application/octet-stream'
      and (head.get('Content-Disposition') or '').startswith('attachment;'), f'file: a web page never opens on our address, its path is cut: {page.get("file")} {dict(head)}')
long_name = (send_file(ta, FILE_AB, filename='ü' * 250 + '.pdf', ctype=None) or {}).get('file') or {}
check(long_name.get('name', '').endswith('ü.pdf') and len(long_name.get('name', '').encode()) <= 200 and long_name.get('mimeType') == 'application/octet-stream',
      f'file: a long name is shortened with its ending, no type becomes octet-stream: {long_name}')
# Sizes: the file route alone takes 25 MB
big = os.urandom(25 * MB)
big_file = send_file(ta, FILE_AB, big, 'film.mp4', 'video/mp4') or {}
code, head, got = file_back(big_file.get('messageId'), tb)
check((big_file.get('file') or {}).get('size') == 25 * MB and got == big, f'file: 25 MB there and back ({code}, {len(got)} bytes)')
rejected_for(send_file(ta, FILE_AB, big + b'x', 'film.mp4', 'video/mp4', ok=413), 'Upload too large', 'file over 25 MB')
code, body = call('POST', '/users/setprofilepic', ta, ok=413, **dict(zip(('data', 'ctype'), multipart([('profilepic', b'\x89PNG' + b'0' * (7 * MB), 'big.png', 'image/png')]))))
rejected_for(body, 'Upload too large', 'the other upload routes keep their 6 MB')
# Refusals
rejected_for(send_file(ta, FILE_AB, b'', 'leer.txt', 'text/plain', ok=400), 'Empty file', 'an empty file')
rejected_for(send_file(ta, FILE_AB, caption='x' * 10_001, ok=400), 'Content too long', 'file: caption over 10000 characters')
rejected_for(send_file(ta, 'nope', ok=400), 'Invalid chat ID', 'file: chat id not an id')
rejected_for(send_file(ta, FILE_AB, cid='!' * 10, ok=400), 'Invalid client message ID', 'file: bad client message id')
rejected_for(send_file(td, group, ok=403), 'CHAT_NOT_MEMBER', 'file: into a chat dave is not in')
parts = multipart([json_part('request', {'messageId': None, 'chatId': FILE_AB, 'msgType': 'FILE', 'content': '', 'answerId': None, 'clientMessageId': str(uuid.uuid4())})])
rejected_for(call('POST', '/messages/send/file', ta, data=parts[0], ctype=parts[1], ok=400)[1], "Missing request part 'file'", 'file: no file part')
refused('CHAT_NOT_MEMBER', 'GET', '/messages/files/{id}', td, 'file of a group dave is not in', vars={'id': page.get('messageId')})
refused('CHAT_NOT_MEMBER', 'GET', '/messages/files/{id}', tc, 'file of a direct chat carol is not in', vars={'id': fid})
rejected_for(call('GET', '/messages/files/{id}', tb, vars={'id': young_img}, ok=400)[1], 'not file messages', 'file route with an image message')
rejected_for(call('GET', '/messages/images/{id}', tb, vars={'id': fid}, ok=400)[1], 'not image messages', 'image route with a file message')
rejected_for(call('GET', '/messages/files/{id}', tb, vars={'id': 'nope'}, ok=400)[1], 'Invalid message ID', 'file route with a bad id')
rejected_for(call('GET', '/messages/files/{id}', tb, vars={'id': '0' * 24}, ok=404)[1], 'Message not found', 'file route with an unknown id')
# The caption can be edited, a repeated send is one message and one file, a deleted one takes its file along
edited = call('POST', '/messages/edit', ta, body={'messageId': fid, 'newContent': 'Schon bezahlt'}, ok=200)[1] or {}
check(edited.get('content') == 'Schon bezahlt' and edited.get('file') == sent_file.get('file'), 'file: caption edited, the file stays')
count, key = len(server_files(FILES_DIR).split()), str(uuid.uuid4())
twice = [(send_file(ta, FILE_AB, cid=key) or {}).get('messageId') for _ in range(2)]
check(twice[0] and twice[0] == twice[1] and len(server_files(FILES_DIR).split()) == count + 1, f'file: a repeated send is one message and one file: {twice}')
gone = call('DELETE', '/messages/delete', ta, params={'messageid': twice[0]}, ok=200)[1] or {}
check(gone.get('deleted') is True and gone.get('file') is None and stored_field(twice[0], 'file') == 'null' and twice[0] not in server_files(FILES_DIR), f'file: a deleted message has no file any more: {str(gone)[:200]}')
# Retention: 5 days, pictures keep their 60
six_day_img = send_image(ta, b, PNG, 'six.png', 'image/png', caption='6 Tage')
young_file = (send_file(ta, FILE_AB, filename='jung.pdf') or {}).get('messageId')
version_before = synced_message(tb, fid).get('version', 0)
backdate([young_file], 5, hours=-1)
backdate([six_day_img], 6)
backdate([fid], 5, hours=1)
for _ in range(30):
    if stored_field(fid, 'mediaExpired') == 'true':
        break
    time.sleep(.5)
time.sleep(2.5)
expired = synced_message(tb, fid)
check(expired.get('mediaExpired') is True and expired.get('version', 0) > version_before and expired.get('file') == sent_file.get('file') and expired.get('content') == 'Schon bezahlt',
      f'file retention: after 5 days marked with a new version, name, size and caption stay: {str(expired)[:300]}')
rejected_for(call('GET', '/messages/files/{id}', tb, vars={'id': fid}, ok=410)[1], 'Media expired', 'expired file')
check(fid not in server_files(FILES_DIR) and young_file in server_files(FILES_DIR), 'file retention: the old file is deleted, one of 5 days minus 1 hour is kept')
check(stored_field(young_file, 'mediaExpired') != 'true' and stored_field(six_day_img, 'mediaExpired') != 'true', 'file retention: younger files and a 6 day old picture are not touched')


def poll(title, visibility, sub=True):
    return {'title': title, 'description': 'Bitte abstimmen', 'maxAnswers': 2, 'customAnswersEnabled': True, 'maxAllowedCustomAnswers': 3,
            'visibility': visibility, 'closeDate': NOW + DAY, 'allowDeleteOptions': True, 'showCheckboxes': True, 'visibleToAll': True,
            'voteOptions': [{'text': 'Ja', 'maxVoters': 5, 'subPoll': {'title': 'Wann?', 'description': 'Tag wählen', 'maxAnswers': 1, 'customAnswersEnabled': True,
                                                                         'maxAllowedCustomAnswers': 2, 'visibility': visibility, 'closeDate': None,
                                                                         'allowDeleteOptions': True, 'showCheckboxes': True, 'visibleToAll': False,
                                                                         'voteOptions': [{'text': 'Morgen'}, {'text': 'Übermorgen'}]} if sub else None},
                            {'text': 'Nein', 'maxVoters': None}]}


polls = {}
for vis in ('PUBLIC', 'PRIVATE', 'ANONYMOUS'):
    code, pm = call('POST', '/messages/send/poll', ta, body={'chatId': group, 'msgType': 'POLL', 'answerId': None,
                                                             'poll': poll(f'Umfrage {vis}', vis), 'clientMessageId': str(uuid.uuid4())}, ok=200)
    polls[vis] = pm if isinstance(pm, dict) else {}
pmsg = polls['PUBLIC']
options = {o['text']: o['id'] for o in find_all(pmsg, lambda x: 'id' in x and 'text' in x and isinstance(x.get('text'), str))}
pid = pmsg.get('messageId')
call('POST', '/messages/pollvote', tb, body={'messageId': pid, 'id': options.get('Ja'), 'text': None, 'maxAllowedAnswers': None, 'selected': True}, ok=200)
call('POST', '/messages/pollvote', tb, body={'messageId': pid, 'id': options.get('Morgen'), 'text': None, 'maxAllowedAnswers': None, 'selected': True}, ok=200)
code, voted = call('POST', '/messages/pollvote', tc, body={'messageId': pid, 'id': None, 'text': 'Vielleicht', 'maxAllowedAnswers': 2, 'selected': True}, ok=200)
call('POST', '/messages/pollvote', tb, body={'messageId': pid, 'id': None, 'text': 'Sonntag', 'maxAllowedAnswers': 1, 'selected': True, 'parentOptionId': options.get('Ja')}, ok=200)
call('POST', '/messages/pollvote', tb, body={'messageId': pid, 'id': options.get('Ja'), 'text': None, 'maxAllowedAnswers': None, 'selected': False}, ok=200)
custom = [o['id'] for o in find_all(voted, lambda x: x.get('text') == 'Vielleicht' and 'id' in x)]
call('POST', '/messages/polloption/delete', ta, body={'messageId': pid, 'optionId': custom[0] if custom else '0' * 24}, ok=200)
edited = poll('Umfrage PUBLIC (geändert)', 'PUBLIC', sub=False)
edited['voteOptions'] = [{'text': 'Ja, sicher', 'maxVoters': 6, 'id': options.get('Ja')}, {'text': 'Nein', 'id': options.get('Nein')}, {'text': 'Neu'}]
call('POST', '/messages/edit/poll', ta, body={'messageId': pid, 'poll': edited, 'deletedOptionIds': []}, ok=200)
call('POST', '/messages/edit', ta, body={'messageId': m1, 'newContent': 'Hallo Bob (bearbeitet)'}, ok=200)
call('POST', '/messages/react', tb, body={'messageId': m1, 'content': '👍', 'add': True}, ok=200)
call('POST', '/messages/react', tc, body={'messageId': m3, 'content': 'super', 'add': True}, ok=200)
call('POST', '/messages/setread', tb, params={'chatid': direct_chat_id(a, b), 'timestamp': int(time.time() * 1000)}, ok=200)
call('POST', '/messages/setread', tb, params={'chatid': group, 'timestamp': int(time.time() * 1000)}, ok=200)
call('GET', '/messages/sync', ta, params={'since': 0, 'page_size': 400}, ok=200)

# ─── Message privacy: nobody reaches a message of a chat they are not in ─────
# Top priority. Every way to a message is attacked by an outsider: sync, socket, media, edit, react,
# delete, polls, read receipts, a spoofed sender, a reused id. Chats: AB (alice-bob), GROUP (alice,
# bob, carol); carol is outside AB, dave outside both.
secret_dm, secret_group = f'GEHEIM-DM-{uuid.uuid4().hex}', f'GEHEIM-GRUPPE-{uuid.uuid4().hex}'
ws_spy = {u: WS(tok) for u, tok in ((b, tb), (c, tc), (d, td))}
time.sleep(.5)
for w in ws_spy.values():
    w.messages.clear()
cid_secret = str(uuid.uuid4())
dm_secret = send_text(ta, AB, secret_dm, cid=cid_secret) or {}
group_secret = send_text(ta, GROUP, secret_group) or {}
time.sleep(1)
frames = {u: json.dumps(w.messages) for u, w in ws_spy.items()}
check(secret_dm in frames[b] and secret_dm not in frames[c] and secret_dm not in frames[d], 'socket: a direct message reaches the other member only')
check(secret_group in frames[b] and secret_group in frames[c] and secret_group not in frames[d], 'socket: a group message reaches members only')
for w in ws_spy.values():
    w.close()
sync_text = {u: json.dumps(synced_messages(tok), default=list) for u, tok in ((a, ta), (b, tb), (c, tc), (d, td))}
check(secret_dm in sync_text[a] and secret_dm in sync_text[b] and secret_dm not in sync_text[c] and secret_dm not in sync_text[d],
      'sync: a direct message only in the sync of its two members')
check(all(secret_group in sync_text[u] for u in (a, b, c)) and secret_group not in sync_text[d], 'sync: a group message never in an outsider\'s sync')
dm_id, group_id_msg = dm_secret.get('messageId', '0' * 24), group_secret.get('messageId', '0' * 24)
for tok, mid in [(tc, dm_id), (td, dm_id), (td, group_id_msg)]:
    for label, (method, path, kw) in {
        'edit': ('POST', '/messages/edit', {'body': {'messageId': mid, 'newContent': 'gekapert'}}),
        'edit through send': ('POST', '/messages/send/text', {'body': {**message_body(ta, AB, content='gekapert'), 'messageId': mid}}),
        'react': ('POST', '/messages/react', {'body': {'messageId': mid, 'content': '👀', 'add': True}}),
        'delete': ('DELETE', '/messages/delete', {'params': {'messageid': mid}}),
        'image': ('GET', '/messages/images/{id}', {'vars': {'id': mid}}),
        'audio': ('GET', '/messages/audios/{id}', {'vars': {'id': mid}}),
        'file': ('GET', '/messages/files/{id}', {'vars': {'id': mid}}),
        'poll vote': ('POST', '/messages/pollvote', {'body': {'messageId': mid, 'id': None, 'text': 'x', 'maxAllowedAnswers': 1, 'selected': True}}),
        'poll option delete': ('POST', '/messages/polloption/delete', {'body': {'messageId': mid, 'optionId': '0' * 24}}),
    }.items():
        code, x = call(method, path, tok, ok=403, **kw)
        check(secret_dm not in str(x) and secret_group not in str(x), f'outsider {label}: refused without the content: {code} {str(x)[:100]}')
        rejected_for(x, 'CHAT_NOT_MEMBER', f'outsider {label}')
after = {u: json.dumps(synced_messages(tok), default=list) for u, tok in ((a, ta), (b, tb))}
check(secret_dm in after[a] and 'gekapert' not in after[a] and 'gekapert' not in after[b] and '👀' not in after[a],
      'after every attack: the messages are unchanged for their members')
# A spoofed sender, a body full of foreign ids, a reused clientMessageId: the token decides who sends
spoof = call('POST', '/messages/send/text', tc, body={**message_body(tc, BC, content='Ich bin Alice'), 'senderId': a, 'userId': a}, ok=200)[1]
check(isinstance(spoof, dict) and spoof.get('senderId') == c, f'a senderId in the body is ignored: {str(spoof)[:120]}')
stolen = send_text(tc, BC, 'Klau', cid=cid_secret) or {}
check(isinstance(stolen, dict) and stolen.get('messageId') != dm_id and secret_dm not in str(stolen), 'another sender\'s clientMessageId never returns her message')
# Answering a message of another chat: refused (plan 1.3: answerId must be a visible message of the same chat)
code, cross = call('POST', '/messages/send/text', tc, body=message_body(tc, BC, content='Antwort auf fremd', answerId=dm_id), ok=(403, 404))
check(secret_dm not in json.dumps(cross) and not any(m.get('content') == 'Antwort auf fremd' for m in synced_messages(tb)[0].values()),
      f'an answer to a message of another chat is refused, without its content: {str(cross)[:120]}')
# Read receipts of an outsider never land on the chat
rejected_for(mark_read(td, GROUP, ok=403), 'CHAT_NOT_MEMBER', 'setread of a group dave is not in')
call('POST', '/messages/setread', td, params={'chatid': direct_chat_id(a, d), 'timestamp': int(time.time() * 1000)}, ok=200)  # dave-alice chat, not AB
seen_a = synced_messages(ta)[0]
dm_readers = {r.get('userId') for r in seen_a.get(dm_id, {}).get('readers', [])}
group_readers = {r.get('userId') for r in seen_a.get(group_id_msg, {}).get('readers', [])}
check(d not in dm_readers | group_readers and c not in dm_readers, f'outsiders never show up as readers: {dm_readers}, {group_readers}')
# Polls: outsiders can not vote, edit or delete options; anonymous and private voters stay hidden
anon, priv = polls.get('ANONYMOUS', {}), polls.get('PRIVATE', {})
anon_opt = next(iter(o['id'] for o in find_all(anon, lambda x: x.get('text') == 'Ja' and 'id' in x)), None)
priv_opt = next(iter(o['id'] for o in find_all(priv, lambda x: x.get('text') == 'Ja' and 'id' in x)), None)
for poll_msg, opt in ((anon, anon_opt), (priv, priv_opt)):
    call('POST', '/messages/pollvote', tb, body={'messageId': poll_msg.get('messageId'), 'id': opt, 'text': None, 'maxAllowedAnswers': None, 'selected': True}, ok=200)
seen_by_c = synced_messages(tc)[0]
check(b not in json.dumps(seen_by_c.get(anon.get('messageId'), {}).get('pollResponse')), 'anonymous poll: no voter id for another member')
check(b not in json.dumps(seen_by_c.get(priv.get('messageId'), {}).get('pollResponse')), 'private poll: no voter id for another member')
check(b in json.dumps(synced_messages(ta)[0].get(priv.get('messageId'), {}).get('pollResponse')), 'private poll: the creator sees who voted')
check(b not in json.dumps(synced_messages(ta)[0].get(anon.get('messageId'), {}).get('pollResponse')), 'anonymous poll: not even the creator sees voter ids')
for label, body in [('vote', {'messageId': pid, 'id': options.get('Nein'), 'text': None, 'maxAllowedAnswers': None, 'selected': True}),
                    ('custom answer', {'messageId': pid, 'id': None, 'text': 'Fremd', 'maxAllowedAnswers': 1, 'selected': True})]:
    rejected_for(call('POST', '/messages/pollvote', td, body=body, ok=403)[1], 'CHAT_NOT_MEMBER', f'outsider poll {label}')
rejected_for(call('POST', '/messages/polloption/delete', td, body={'messageId': pid, 'optionId': options.get('Nein') or '0' * 24}, ok=403)[1],
             'CHAT_NOT_MEMBER', 'outsider deletes a poll option')
rejected_for(call('POST', '/messages/edit/poll', td, body={'messageId': pid, 'poll': edited, 'deletedOptionIds': []}, ok=403)[1],
             'CHAT_NOT_MEMBER', 'outsider edits a poll')
code, x = call('POST', '/messages/edit/poll', tb, body={'messageId': pid, 'poll': edited, 'deletedOptionIds': []}, ok=400)
check(code == 400, 'a member who did not create the poll can not edit it')
rejected_for(call('POST', '/messages/pollvote', tb, body={'messageId': group_id_msg, 'id': None, 'text': 'x', 'maxAllowedAnswers': 1, 'selected': True}, ok=400)[1],
             'not a poll message', 'vote on a text message')
call('POST', '/wake/send', ta, body={'chatId': chat_id(AB), 'reason': 'Aufstehen!'}, ok=200)
call('POST', '/wake/send', ta, body={'chatId': group, 'reason': 'Alle aufstehen'}, ok=200)
refused('CHAT_NOT_MEMBER', 'POST', '/wake/send', td, 'wake of a chat dave is not in', body={'chatId': group, 'reason': 'x'})

# ─── Chat-based chats: the plan's rules (docs/E2E_ROADMAP_SERVER_PLAN.md 1.3, 2, 3.1, 3.3) ──
# Every expectation here is taken from the plan, not from the code: a failure is a deviation of the
# server. Own users: ina, jon, kim (friends of each other), lea (ina's friend only), zed (ina's friend,
# deleted at the end), out (in no chat of theirs). ina and lea each have a second device.
print('\n== Chat-based chats (plan)')
CHAT_KEYS = {'id', 'type', 'name', 'description', 'updatedAt', 'profilePicUpdatedAt', 'createdAt', 'creatorId', 'expiresAt', 'membersCanAdd',
             'membershipVersion', 'historyVisibility', 'ownMuted', 'members', 'forkInfo'}
MEMBER_KEYS = {'userId', 'joinedAt', 'role', 'color'}
MESSAGE_KEYS = {'messageId', 'chatId', 'senderId', 'createdVersion', 'msgType', 'content', 'pollResponse', 'systemEventResponse', 'file', 'answerId',
                'sendDate', 'lastChanged', 'deleted', 'edited', 'version', 'readers', 'reactions', 'clientMessageId', 'mediaExpired'}
GROUP_ONLY = ('name', 'description', 'creatorId', 'expiresAt', 'membersCanAdd', 'profilePicUpdatedAt')


def make_user(name):
    """A fresh account: a copy of bob's user document under a new id, name and email, logged in."""
    mongo(f"var u = db.users.findOne({{username: 'bob'}}); u._id = new ObjectId(); u.username = '{name}'; u.email = '{name}@test.local'; db.users.insertOne(u)")
    x = login(name, f'{name} phone - androidId: {name}1', 'ANDROID')
    return jwt_claims(x['accessToken'])['sub'], x['accessToken']


def befriend(x, tx, y, ty):
    call('POST', '/users/addfriend/{id}', tx, vars={'id': y}, ok=200)
    call('POST', '/users/addfriend/{id}', ty, vars={'id': x}, ok=200)


def chats_of(tok, known=()):
    code, body = call('POST', '/chats/sync', tok, body=[{'id': k, 'timeStamp': 0} for k in known], ok=200)
    return body if isinstance(body, dict) else {}


def chat_row(tok, cid):
    return next((x for x in chats_of(tok).get('updatedChats', []) if x.get('id') == cid), None)


def create_chat(tok, name, members, history=None):
    parts = [('name', name, None, None), ('memberlist', ','.join(members), None, None), ('description', '', None, None),
             ('profilepic', PNG, 'g.png', 'image/png'), ('membersCanAdd', 'false', None, None)]
    if history:
        parts.append(('historyVisibility', history, None, None))
    mp = multipart(parts)
    code, body = call('POST', '/chats/create', tok, data=mp[0], ctype=mp[1], ok=200)
    return body if isinstance(body, dict) else {}


def fork_form(parent, name, members, **changed):
    """The multipart body of /chats/create with parentChatId (a fork) as call() arguments; changed replaces single parts."""
    values = {'parentChatId': parent, 'name': name, 'memberlist': ','.join(members), 'description': '', 'membersCanAdd': 'false', **changed}
    return dict(zip(('data', 'ctype'), multipart([(k, v, None, None) for k, v in values.items()] + [('profilepic', PNG, 'g.png', 'image/png')])))


def send_to(tok, cid, content, ok=200, **fields):
    body = {'messageId': None, 'chatId': cid, 'msgType': 'TEXT', 'content': content, 'answerId': None, 'clientMessageId': str(uuid.uuid4()), **fields}
    return call('POST', '/messages/send/text', tok, body=body, ok=ok)[1]


def image_to(tok, cid, ok=200):
    mp = multipart([('image', PNG, 'p.png', 'image/png'), json_part('request', {'messageId': None, 'chatId': cid, 'msgType': 'IMAGE', 'content': 'Bild',
                                                                              'answerId': None, 'clientMessageId': str(uuid.uuid4())})])
    return call('POST', '/messages/send/image', tok, data=mp[0], ctype=mp[1], ok=ok)[1]


def audio_to(tok, cid, ok=200):
    mp = multipart([('audio', M4A, 'v.m4a', 'audio/mp4'), json_part('request', {'messageId': None, 'chatId': cid, 'msgType': 'AUDIO', 'answerId': None,
                                                                              'clientMessageId': str(uuid.uuid4())})])
    return call('POST', '/messages/send/audio', tok, data=mp[0], ctype=mp[1], ok=ok)[1]


def poll_to(tok, cid, title):
    body = {'chatId': cid, 'msgType': 'POLL', 'answerId': None, 'poll': poll(title, 'PUBLIC', sub=False), 'clientMessageId': str(uuid.uuid4())}
    return call('POST', '/messages/send/poll', tok, body=body, ok=200)[1]


def read_chat(tok, cid, ok=200):
    return call('POST', '/messages/setread', tok, params={'chatid': cid, 'timestamp': int(time.time() * 1000)}, ok=ok)[1]


def initial(tok):
    code, body = call('GET', '/messages/initial', tok, ok=200)
    return body if isinstance(body, dict) else {}


def backfill_all(tok, cid, limit=50):
    """Every page of the backfill, newest first: (rows, pages, the size of the last page)."""
    rows, before, pages, last = [], None, 0, 0
    while pages < 100:
        params = {'limit': limit} | ({'beforeVersion': before} if before is not None else {})
        code, page = call('GET', '/chats/{id}/messages', tok, vars={'id': cid}, params=params, ok=200)
        page = page if isinstance(page, list) else []
        rows += page
        pages, last = pages + 1, len(page)
        if len(page) < limit:
            break
        before = page[-1].get('createdVersion')
    return rows, pages, last


def counter():
    out = mongo("print(Number(db.server_counters.findOne({_id: 'messages'}).seq))")
    try:
        return int(out.strip().splitlines()[-1])
    except Exception:
        return -1


def frames(ws, cls):
    return [m for m in ws.messages if m.get('_class') == cls]


def frame_ids(ws):
    """Every message id that reached this socket (messagechange and messageschange)."""
    ids = {(m.get('message') or {}).get('messageId') for m in frames(ws, 'messagechange')}
    return ids | {r.get('messageId') for m in frames(ws, 'messageschange') for r in m.get('messages', [])}


def chat_frames(ws, cid):
    return [m for m in frames(ws, 'chatchange') if (m.get('chat') or {}).get('id') == cid]


def sysmsg_id(cid, event_type, target=None):
    target_q = f", 'systemEvent.targets.userId': ObjectId('{target}')" if target else ''
    out = mongo(f"var x = db.messages.find({{chatId: ObjectId('{cid}'), 'systemEvent.eventType': '{event_type}'{target_q}}}).sort({{createdVersion: -1}}).limit(1).toArray()[0]; print(x ? x._id.toString() : '')")
    return out.strip().splitlines()[-1] if out.strip() else ''


ui, ti = make_user('ina')
uj, tj = make_user('jon')
uk, tk = make_user('kim')
ul, tl = make_user('lea')
uz, tz = make_user('zed')
uo, to = make_user('out')
ti2 = login('ina', 'ina desktop - macAddress: i2', 'DESKTOP')['accessToken']
tl2 = login('lea', 'lea desktop - macAddress: l2', 'DESKTOP')['accessToken']
ws_i, ws_i2, ws_j, ws_k, ws_l, ws_l2, ws_o = WS(ti), WS(ti2), WS(tj), WS(tk), WS(tl), WS(tl2), WS(to)
ALL_WS = (ws_i, ws_i2, ws_j, ws_k, ws_l, ws_l2, ws_o)


def settle():
    time.sleep(.8)


def clear_ws():
    for w in ALL_WS:
        w.messages.clear()


time.sleep(.4)

# 1.3 Friendship accept: the DIRECT chat first, to both sides, then the system message in it
clear_ws()
befriend(ui, ti, uj, tj)
settle()
IJ = direct_chat_id(ui, uj)
check(IJ != NO_CHAT, f'accept: a DIRECT chat with pairKey "<smallerHex>:<largerHex>" exists (plan 1.2): {IJ}')
row = chat_row(ti, IJ) or {}
check(set(row) == CHAT_KEYS, f'chat response: exactly the plan fields (plan 2): extra {sorted(set(row) - CHAT_KEYS)}, missing {sorted(CHAT_KEYS - set(row))}')
check(row.get('type') == 'DIRECT' and row.get('historyVisibility') == 'FULL' and all(row.get(k) is None for k in GROUP_ONLY),
      f'DIRECT chat: FULL, GROUP-only fields null (plan 1.2, 2): {row}')
check(sorted(m.get('userId') for m in row.get('members', [])) == sorted([ui, uj])
      and all(set(m) == MEMBER_KEYS and m.get('role') == 'MEMBER' and isinstance(m.get('joinedAt'), int) for m in row.get('members', [])),
      f'DIRECT chat: two MEMBER rows {{userId, joinedAt (number), role, color}} (plan 1.2, 2): {row.get("members")}')
for w, who in ((ws_i, 'ina'), (ws_i2, 'ina 2nd device'), (ws_j, 'jon')):
    kinds = [m.get('_class') for m in w.messages if m.get('_class') in ('chatchange', 'messagechange')]
    check('chatchange' in kinds and 'messagechange' in kinds and kinds.index('chatchange') < kinds.index('messagechange'),
          f'accept: {who} gets the chatchange before the system message (plan 1.3): {kinds}')
check(not chat_frames(ws_k, IJ) and not chat_frames(ws_o, IJ), 'accept: nobody else gets the chatchange')
accepted = sysmsg_id(IJ, 'FRIENDSHIP_ACCEPTED')
first_sync = {m['messageId']: m for m in synced_messages(ti)[0].values() if m.get('chatId') == IJ}
check(accepted in first_sync and first_sync[accepted].get('senderId') is None, f'the accept system message is in the DIRECT chat, senderId null (plan 1.2): {first_sync.get(accepted)}')
for x, tx, y, ty in ((ui, ti, uk, tk), (uj, tj, uk, tk), (ui, ti, ul, tl), (ui, ti, uz, tz)):
    befriend(x, tx, y, ty)
IK, IL, IZ = direct_chat_id(ui, uk), direct_chat_id(ui, ul), direct_chat_id(ui, uz)

# 2 Write answers: the full row; createdVersion == version on insert, every later change higher
clear_ws()
m0 = send_to(ti, IJ, 'Hallo Jon') or {}
check(set(m0) == MESSAGE_KEYS, f'message response: exactly the plan fields (plan 2): extra {sorted(set(m0) - MESSAGE_KEYS)}, missing {sorted(MESSAGE_KEYS - set(m0))}')
check(m0.get('chatId') == IJ and m0.get('senderId') == ui and isinstance(m0.get('version'), int) and m0.get('createdVersion') == m0.get('version'),
      f'send: chatId, sender from the token, createdVersion == version (plan 1.3): {str(m0)[:200]}')
mid0, versions = m0.get('messageId', NO_CHAT), [m0.get('version', 0)]
code, x = call('POST', '/messages/edit', ti, body={'messageId': mid0, 'newContent': 'Hallo Jon!'}, ok=200)
versions.append((x or {}).get('version', 0) if isinstance(x, dict) else 0)
check(isinstance(x, dict) and set(x) == MESSAGE_KEYS and x.get('createdVersion') == m0.get('createdVersion'), f'edit answers the full row, createdVersion kept: {str(x)[:160]}')
code, x = call('POST', '/messages/react', tj, body={'messageId': mid0, 'content': '👍', 'add': True}, ok=200)
versions.append((x or {}).get('version', 0) if isinstance(x, dict) else 0)
check(isinstance(x, dict) and set(x) == MESSAGE_KEYS and x.get('createdVersion') == m0.get('createdVersion'), f'react answers the full row, createdVersion kept: {str(x)[:160]}')
read_chat(tj, IJ)
versions.append(synced_messages(ti)[0].get(mid0, {}).get('version', 0))
code, x = call('DELETE', '/messages/delete', ti, params={'messageid': mid0}, ok=200)
versions.append((x or {}).get('version', 0) if isinstance(x, dict) else 0)
check(isinstance(x, dict) and x.get('deleted') is True and x.get('content') == '' and x.get('pollResponse') is None and x.get('reactions') == []
      and x.get('createdVersion') == m0.get('createdVersion'), f'delete answers the tombstone, createdVersion kept (plan 1.2, 2): {str(x)[:200]}')
check(all(v2 > v1 for v1, v2 in zip(versions, versions[1:])), f'send, edit, react, read, delete: every change a higher version (plan 1.3): {versions}')
settle()
tomb_frames = [m for m in frames(ws_i2, 'messagechange') if (m.get('message') or {}).get('messageId') == mid0]
check(bool(tomb_frames) and tomb_frames[-1]['message'].get('deleted') is True and tomb_frames[-1]['message'].get('content') == '',
      'F12: the changer\'s other device gets every change, the delete as the tombstone row (plan 1.3, 2)')
first_frame = lambda w: next((m for m in frames(w, 'messagechange') if (m.get('message') or {}).get('messageId') == mid0), {})
for w, who, new in ((ws_i, 'the sender', False), (ws_i2, 'the sender\'s other device', False), (ws_j, 'the other member', True)):
    f0 = first_frame(w)
    row0 = f0.get('message') or {}
    check(f0.get('newMessage') is new and f0.get('deleted') is False and row0.get('content') == 'Hallo Jon' and set(row0) == MESSAGE_KEYS
          and row0.get('version') == row0.get('createdVersion') == m0.get('version'),
          f'new message: {who} gets the full row with newMessage = {new}, createdVersion == version: {str(f0)[:200]}')
check(not any(m.get('newMessage') for w in (ws_i, ws_i2, ws_j) for m in frames(w, 'messagechange') if (m.get('message') or {}).get('messageId') == mid0 and m is not first_frame(w)),
      'edit, reaction and delete: newMessage = false for everyone')
check(mid0 not in frame_ids(ws_k) | frame_ids(ws_o) | frame_ids(ws_l), 'live: no change of the DIRECT chat reaches a non-member')
au0 = audio_to(ti, IJ) or {}
check(au0.get('content') == '' and au0.get('msgType') == 'AUDIO', f'AUDIO content is "" (plan 1.3): {str(au0)[:160]}')
# Parallel changes to one message: version-guarded writes never lose one
emojis = ['😀', '😃', '😄', '😁', '😆', '😅', '🤣', '😂', '🙂', '🙃', '😉', '😊']
target = (send_to(tj, IJ, 'Viele Reaktionen') or {}).get('messageId', NO_CHAT)
threads = [threading.Thread(target=call, args=('POST', '/messages/react', ti), kwargs={'body': {'messageId': target, 'content': em, 'add': True}, 'ok': 200}) for em in emojis]
threads += [threading.Thread(target=read_chat, args=(ti, IJ)), threading.Thread(target=call, args=('POST', '/messages/edit', tj),
                                                                               kwargs={'body': {'messageId': target, 'newContent': 'Viele Reaktionen!'}, 'ok': 200})]
for t_ in threads:
    t_.start()
for t_ in threads:
    t_.join()
final = synced_messages(tj)[0].get(target, {})
check(sorted(r.get('content') for r in final.get('reactions', [])) == sorted(emojis) and final.get('content') == 'Viele Reaktionen!'
      and ui in {r.get('userId') for r in final.get('readers', [])}, f'12 reactions, an edit and a read at once: none is lost (plan 1.3): {str(final)[:200]}')

# 2 /chats/sync answers three lists; /messages/sync has no deletedMessages
check(set(chats_of(ti)) == {'updatedChats', 'leftChats', 'deletedChats'}, f'/chats/sync: updatedChats, leftChats, deletedChats (plan 2): {sorted(chats_of(ti))}')
code, body = call('GET', '/messages/sync', ti, params={'since': 0, 'page_size': 400}, ok=200)
check(isinstance(body, dict) and set(body) == {'updatedMessages', 'newVersion', 'moreMessages'}, f'/messages/sync: updatedMessages, newVersion, moreMessages (plan 2): {sorted(body) if isinstance(body, dict) else body}')
code, body = call('GET', '/messages/sync', to, params={'since': 0, 'page_size': 400}, ok=200)
check(isinstance(body, dict) and body.get('updatedMessages') == [] and body.get('moreMessages') is False and body.get('newVersion', -1) >= versions[-1],
      f'sync of a user in no chat: nothing, but the cursor passes the changes he can not see (plan 2): {str(body)[:160]}')

# 1.2, 2 GROUP chats: SINCE_JOIN by default, FULL when picked, fixed for good
GS_row = create_chat(ti, 'Seit Beitritt', [uj, uk])
GF_row = create_chat(ti, 'Alles sichtbar', [uj, uk], history='FULL')
GS, GF = GS_row.get('id', NO_CHAT), GF_row.get('id', NO_CHAT)
check(set(GS_row) == CHAT_KEYS and GS_row.get('type') == 'GROUP' and GS_row.get('historyVisibility') == 'SINCE_JOIN' and GS_row.get('creatorId') == ui,
      f'create: GROUP chat, SINCE_JOIN by default (plan 1.2, 2): {str(GS_row)[:200]}')
check(GF_row.get('historyVisibility') == 'FULL', f'create with historyVisibility FULL (plan 2): {GF_row.get("historyVisibility")}')
# The 3.1.0 app sends exactly these parts and never parentChatId: they must stay enough
mp = multipart([('name', 'App 3.1.0', None, None), ('description', '', None, None), ('memberlist', f'{uj},{uk}', None, None), ('membersCanAdd', 'false', None, None),
                ('historyVisibility', 'SINCE_JOIN', None, None), ('profilepic', PNG, 'g.png', 'image/png')])
code, old_app = call('POST', '/chats/create', ti, data=mp[0], ctype=mp[1], ok=200)
check(isinstance(old_app, dict) and set(old_app) == CHAT_KEYS and old_app.get('forkInfo') is None and len(old_app.get('members', [])) == 3,
      f'create with exactly the parts of the 3.1.0 app: a normal group, forkInfo null: {str(old_app)[:200]}')
check({m.get('userId'): m.get('role') for m in GS_row.get('members', [])} == {ui: 'ADMIN', uj: 'MEMBER', uk: 'MEMBER'}, f'create: the creator is ADMIN: {GS_row.get("members")}')
call('POST', '/chats/settings', ti, body={'chatId': GS, 'historyVisibility': 'FULL'}, ok=(200, 400))
check((chat_row(ti, GS) or {}).get('historyVisibility') == 'SINCE_JOIN', 'historyVisibility can not be changed through /chats/settings (plan 2)')

# Before lea joins: a text, an image, a poll in both groups
pre = {g: send_to(tj, g, f'Vor Lea in {g[-4:]}') or {} for g in (GS, GF)}
pre_img = {g: image_to(tj, g) or {} for g in (GS, GF)}
pre_poll = poll_to(ti, GS, 'Vor Lea') or {}
pre_ids = {GS: {pre[GS].get('messageId'), pre_img[GS].get('messageId'), pre_poll.get('messageId')}, GF: {pre[GF].get('messageId'), pre_img[GF].get('messageId')}}
mv0 = (chat_row(ti, GS) or {}).get('membershipVersion', 0)
clear_ws()
call('POST', '/chats/changemembers', ti, body={'action': 'ADD_USER', 'chatId': GS, 'userId': ul}, ok=200)
call('POST', '/chats/changemembers', ti, body={'action': 'ADD_USER', 'chatId': GF, 'userId': ul}, ok=200)
settle()
lea_row = chat_row(tl, GS) or {}
check(lea_row.get('membershipVersion') == mv0 + 1, f'a join: membershipVersion +1 (plan 1.2): {mv0} -> {lea_row.get("membershipVersion")}')
check(bool(chat_frames(ws_l, GS)) and bool(chat_frames(ws_l2, GS)) and bool(chat_frames(ws_j, GS)) and not chat_frames(ws_o, GS),
      'a join: chatchange to the members and the joiner, nobody else')
joined = sysmsg_id(GS, 'GROUP_MEMBER_ADDED', ul)
lea_sync = synced_messages(tl)[0]
lea_init = {m.get('messageId'): m for m in initial(tl).get('messages', [])}
lea_back = {m.get('messageId') for m in backfill_all(tl, GS)[0]}
check(joined and joined in lea_sync and joined in lea_init and joined in lea_back, f'SINCE_JOIN: the join system message is visible to the joiner (plan 1.3): {joined}')
for where, ids in (('sync', set(lea_sync)), ('initial load', set(lea_init)), ('backfill', lea_back)):
    check(not (pre_ids[GS] & ids), f'SINCE_JOIN: no pre-join message in the {where} (plan 3.3)')
check(pre_ids[GF] <= set(lea_sync) and pre_ids[GF] <= {m.get('messageId') for m in backfill_all(tl, GF)[0]}, 'FULL: the joiner gets the older messages')
code, x = call('GET', '/messages/images/{id}', tl, vars={'id': pre_img[GS].get('messageId', NO_CHAT)}, ok=(403, 404))
check(code in (403, 404) and not str(x).startswith('\x89PNG'), f'SINCE_JOIN: the image of a pre-join message is refused (plan 3.3): {code}')
call('GET', '/messages/images/{id}', tl, vars={'id': pre_img[GF].get('messageId', NO_CHAT)}, ok=200)
# Every write on an invisible message: refused, nothing of it in the answer (plan 3.3)
secret_pre = pre[GS].get('content', 'Vor Lea')
pre_id, poll_id = pre[GS].get('messageId', NO_CHAT), pre_poll.get('messageId', NO_CHAT)
poll_opt = next(iter(o['id'] for o in find_all(pre_poll, lambda o: 'id' in o and 'text' in o and isinstance(o.get('text'), str))), NO_CHAT)
for label, (method, path, kw) in {
    'react': ('POST', '/messages/react', {'body': {'messageId': pre_id, 'content': '👀', 'add': True}}),
    'edit': ('POST', '/messages/edit', {'body': {'messageId': pre_id, 'newContent': 'x'}}),
    'delete': ('DELETE', '/messages/delete', {'params': {'messageid': pre_id}}),
    'vote': ('POST', '/messages/pollvote', {'body': {'messageId': poll_id, 'id': poll_opt, 'text': None, 'maxAllowedAnswers': None, 'selected': True}}),
    'poll edit': ('POST', '/messages/edit/poll', {'body': {'messageId': poll_id, 'poll': poll('x', 'PUBLIC', sub=False), 'deletedOptionIds': []}}),
    'poll option delete': ('POST', '/messages/polloption/delete', {'body': {'messageId': poll_id, 'optionId': poll_opt}}),
    'answer': ('POST', '/messages/send/text', {'body': {'messageId': None, 'chatId': GS, 'msgType': 'TEXT', 'content': 'Antwort', 'answerId': pre_id,
                                                        'clientMessageId': str(uuid.uuid4())}}),
}.items():
    code, x = call(method, path, tl, ok=(403, 404), **kw)
    check(secret_pre not in str(x) and 'Vor Lea' not in str(x), f'SINCE_JOIN {label} of a pre-join message: refused without content (plan 3.3): {code} {str(x)[:100]}')
# Later changes to the old messages do not make them visible (createdVersion decides, plan 1.3)
call('POST', '/messages/react', tk, body={'messageId': pre_id, 'content': '🎉', 'add': True}, ok=200)
call('POST', '/messages/edit', tj, body={'messageId': pre_id, 'newContent': 'Vor Lea (neu)'}, ok=200)
call('POST', '/messages/pollvote', tk, body={'messageId': poll_id, 'id': poll_opt, 'text': None, 'maxAllowedAnswers': None, 'selected': True}, ok=200)
read_chat(tk, GS)
call('DELETE', '/messages/delete', tj, params={'messageid': pre_img[GS].get('messageId', NO_CHAT)}, ok=200)
settle()
check(not (pre_ids[GS] & set(synced_messages(tl)[0])) and not (pre_ids[GS] & frame_ids(ws_l)) and not (pre_ids[GS] & frame_ids(ws_l2)),
      'SINCE_JOIN: reactions, edit, vote, read and delete of pre-join messages never reach the joiner (sync, sockets)')

# Rejoin: a new joinedAt, nothing from the time away (plan 1.3, 3.3)
first_join = next((m.get('joinedAt') for m in lea_row.get('members', []) if m.get('userId') == ul), None)
seen_by_lea = (send_to(tj, GS, 'Lea ist da') or {}).get('messageId')
lea_img = (image_to(tj, GS) or {}).get('messageId', NO_CHAT)
clear_ws()
call('POST', '/chats/changemembers', ti, body={'action': 'REMOVE_USER', 'chatId': GS, 'userId': ul}, ok=200)
settle()
left = chat_frames(ws_l, GS) + chat_frames(ws_l2, GS)
check(len(left) >= 2 and all(m.get('left') is True and m.get('deleted') is False for m in left), f'removed: chatchange left=true on both of her devices (plan 2): {left}')
check(all(m.get('left') is False for m in chat_frames(ws_j, GS)) and bool(chat_frames(ws_j, GS)), 'removed: the others get chatchange left=false')
check(GS in chats_of(tl, [GS]).get('leftChats', []), 'removed: the chat is in her leftChats (plan 2)')
while_out = (send_to(tj, GS, 'Lea ist weg') or {}).get('messageId')
settle()
check(while_out not in frame_ids(ws_l) | frame_ids(ws_l2), 'removed: no live frame of the chat any more (plan 3.3)')
check(while_out not in synced_messages(tl)[0] and while_out not in {m.get('messageId') for m in initial(tl).get('messages', [])},
      'removed: the chat\'s new messages are in neither her sync nor her initial load (plan 1.3)')
for label, (method, path, kw) in {
    'backfill': ('GET', '/chats/{id}/messages', {'vars': {'id': GS}}),
    'image of a message she saw': ('GET', '/messages/images/{id}', {'vars': {'id': lea_img}}),
    'file route': ('GET', '/messages/files/{id}', {'vars': {'id': lea_img}}),
    'send': ('POST', '/messages/send/text', {'body': {'messageId': None, 'chatId': GS, 'msgType': 'TEXT', 'content': 'x', 'answerId': None,
                                                      'clientMessageId': str(uuid.uuid4())}}),
    'react to a message she saw': ('POST', '/messages/react', {'body': {'messageId': seen_by_lea or NO_CHAT, 'content': '👀', 'add': True}}),
    'setread': ('POST', '/messages/setread', {'params': {'chatid': GS, 'timestamp': int(time.time() * 1000)}}),
    'settings': ('POST', '/chats/settings', {'body': {'chatId': GS, 'muted': True}}),
    'wake': ('POST', '/wake/send', {'body': {'chatId': GS, 'reason': 'x'}}),
}.items():
    refused('CHAT_NOT_MEMBER', method, path, tl, f'removed member: {label}', **kw)
call('POST', '/chats/changemembers', ti, body={'action': 'ADD_USER', 'chatId': GS, 'userId': ul}, ok=200)
rejoined = chat_row(tl, GS) or {}
second_join = next((m.get('joinedAt') for m in rejoined.get('members', []) if m.get('userId') == ul), None)
check(isinstance(second_join, int) and second_join != first_join, f'rejoin: a new joinedAt (plan 1.3): {first_join} -> {second_join}')
after_back = (send_to(tj, GS, 'Lea ist zurück') or {}).get('messageId')
lea_now = set(synced_messages(tl)[0]) | {m.get('messageId') for m in backfill_all(tl, GS)[0]} | {m.get('messageId') for m in initial(tl).get('messages', [])}
check(while_out not in lea_now and after_back in lea_now, 'rejoin (SINCE_JOIN): nothing from the time away, the new messages again (plan 3.3)')

# Mute: private, both types; chatchange only to the muting user's devices (plan 1.3, 2, 3.1)
before = chat_row(ti, IJ) or {}
clear_ws()
call('POST', '/chats/settings', ti, body={'chatId': IJ, 'muted': True}, ok=200)
settle()
muted_row = chat_row(ti, IJ) or {}
check(muted_row.get('ownMuted') is True and (chat_row(tj, IJ) or {}).get('ownMuted') is False, 'mute: ownMuted for the muting user only')
check(muted_row.get('membershipVersion') == before.get('membershipVersion') and muted_row.get('updatedAt', 0) > before.get('updatedAt', 0),
      f'mute: updatedAt moves, membershipVersion does not (plan 1.2, 1.3): {before.get("updatedAt")} -> {muted_row.get("updatedAt")}')
check(bool(chat_frames(ws_i, IJ)) and bool(chat_frames(ws_i2, IJ)) and not chat_frames(ws_j, IJ), 'mute: chatchange only to the muting user\'s devices (plan 3.1)')
check('muted' not in json.dumps(muted_row.get('members')), 'mute stays private: no muted flag on member rows')
call('POST', '/chats/settings', tj, body={'chatId': GS, 'muted': True}, ok=200)
call('POST', '/chats/settings', ti, body={'chatId': IJ, 'muted': False}, ok=200)

# GROUP-only routes and fields on a DIRECT chat: CHAT_DIRECT_NOT_ALLOWED; nobody enters a DIRECT chat (plan 2, 3.3)
for label, (method, path, kw) in {
    'settings name': ('POST', '/chats/settings', {'body': {'chatId': IJ, 'name': 'Umbenannt'}}),
    'settings description': ('POST', '/chats/settings', {'body': {'chatId': IJ, 'description': 'x'}}),
    'settings expiresAt': ('POST', '/chats/settings', {'body': {'chatId': IJ, 'expiresAt': NOW + DAY}}),
    'settings membersCanAdd': ('POST', '/chats/settings', {'body': {'chatId': IJ, 'membersCanAdd': True}}),
    'setprofilepic': ('POST', '/chats/setprofilepic', dict(zip(('data', 'ctype'), multipart([('chatid', IJ, None, None), ('profilepic', PNG, 'g.png', 'image/png')])))),
    'add a third user': ('POST', '/chats/changemembers', {'body': {'action': 'ADD_USER', 'chatId': IJ, 'userId': uk}}),
    'remove the partner': ('POST', '/chats/changemembers', {'body': {'action': 'REMOVE_USER', 'chatId': IJ, 'userId': uj}}),
    'leave': ('POST', '/chats/changemembers', {'body': {'action': 'REMOVE_USER', 'chatId': IJ, 'userId': ui}}),
    'make admin': ('POST', '/chats/changemembers', {'body': {'action': 'MAKE_ADMIN', 'chatId': IJ, 'userId': uj}}),
    'delete': ('DELETE', '/chats/delete', {'params': {'chatid': IJ}}),
}.items():
    refused('CHAT_DIRECT_NOT_ALLOWED', method, path, ti, f'DIRECT chat: {label}', **kw)
code, _ = call('GET', '/chats/profilepic/{id}', ti, vars={'id': IJ}, ok=(200, 404))
check(code != 400, 'DIRECT chat: /chats/profilepic/{id} is allowed (plan 2)')
row = chat_row(tj, IJ) or {}
check(sorted(m.get('userId') for m in row.get('members', [])) == sorted([ui, uj]) and row.get('name') is None, 'DIRECT chat unchanged after every refused call')

# Outsider: no way into anyone's chats; unknown ids answer CHAT_NOT_FOUND (plan 2, 3.3)
for cid in (IJ, GS):
    for label, (method, path, kw) in {
        'backfill': ('GET', '/chats/{id}/messages', {'vars': {'id': cid}}),
        'send': ('POST', '/messages/send/text', {'body': {'messageId': None, 'chatId': cid, 'msgType': 'TEXT', 'content': 'x', 'answerId': None,
                                                          'clientMessageId': str(uuid.uuid4())}}),
        'setread': ('POST', '/messages/setread', {'params': {'chatid': cid, 'timestamp': int(time.time() * 1000)}}),
        'mute': ('POST', '/chats/settings', {'body': {'chatId': cid, 'muted': True}}),
        'wake': ('POST', '/wake/send', {'body': {'chatId': cid, 'reason': 'x'}}),
    }.items():
        refused('CHAT_NOT_MEMBER', method, path, to, f'outsider {label} in {cid[-4:]}', **kw)
refused('CHAT_NOT_MEMBER', 'POST', '/chats/settings', to, 'outsider renames a group', body={'chatId': GS, 'name': 'Gekapert'})
refused('CHAT_NOT_MEMBER', 'POST', '/chats/changemembers', to, 'outsider adds himself', body={'action': 'ADD_USER', 'chatId': GS, 'userId': uo})
refused('CHAT_NOT_MEMBER', 'DELETE', '/chats/delete', to, 'outsider deletes a group', params={'chatid': GS})
random_id = uuid.uuid4().hex[:24]
for label, (method, path, kw) in {
    'backfill': ('GET', '/chats/{id}/messages', {'vars': {'id': random_id}}),
    'send': ('POST', '/messages/send/text', {'body': {'messageId': None, 'chatId': random_id, 'msgType': 'TEXT', 'content': 'x', 'answerId': None,
                                                      'clientMessageId': str(uuid.uuid4())}}),
    'setread': ('POST', '/messages/setread', {'params': {'chatid': random_id, 'timestamp': int(time.time() * 1000)}}),
    'settings': ('POST', '/chats/settings', {'body': {'chatId': random_id, 'muted': True}}),
    'changemembers': ('POST', '/chats/changemembers', {'body': {'action': 'ADD_USER', 'chatId': random_id, 'userId': uj}}),
    'delete': ('DELETE', '/chats/delete', {'params': {'chatid': random_id}}),
    'wake': ('POST', '/wake/send', {'body': {'chatId': random_id, 'reason': 'x'}}),
    'a user id as chat id': ('GET', '/chats/{id}/messages', {'vars': {'id': uj}}),
}.items():
    refused('CHAT_NOT_FOUND', method, path, ti, f'random chat id: {label}', **kw)
out_chats = chats_of(to, [IJ, GS, GF])
everything_out = json.dumps([synced_messages(to)[0], initial(to), out_chats])
check(not any(x in everything_out for x in ('Hallo Jon', 'Vor Lea', 'Lea ist', 'Viele Reaktionen', 'Seit Beitritt', 'Alles sichtbar'))
      and out_chats.get('updatedChats') == [], f'outsider: sync, initial load and chat sync carry nothing of the others (plan 3.3): {str(out_chats)[:200]}')
check(not (frame_ids(ws_o) - {None}) and not frames(ws_o, 'chatchange'), 'outsider: not one message or chat frame reached his socket (plan 3.3)')

# F5: admins too add only their own friends; an unknown user is no friend (plan 1.3)
refused('CHAT_NOT_FRIENDS', 'POST', '/chats/changemembers', ti, 'admin adds a non-friend', body={'action': 'ADD_USER', 'chatId': GS, 'userId': uo})
refused('CHAT_NOT_FRIENDS', 'POST', '/chats/changemembers', ti, 'admin adds an unknown user', body={'action': 'ADD_USER', 'chatId': GS, 'userId': NO_CHAT})
check(uo not in {m.get('userId') for m in (chat_row(ti, GS) or {}).get('members', [])}, 'F5: the non-friend stays out')

# Fork (client plan group-fork-plan.md): lea, no admin of GS and no friend of jon and kim, takes both along and leaves ina out
def messages_in(cid):
    return mongo(f"print(db.messages.countDocuments({{chatId: ObjectId('{cid}')}}))").strip()


parent_before, parent_messages = chat_row(ti, GS) or {}, messages_in(GS)
mp = multipart([('name', 'Ohne Parent', None, None), ('memberlist', f'{uj},{uk}', None, None), ('description', '', None, None),
                ('profilepic', PNG, 'g.png', 'image/png'), ('membersCanAdd', 'false', None, None)])
refused('CHAT_NOT_FRIENDS', 'POST', '/chats/create', tl, 'create still refuses the non-friends a fork may take', data=mp[0], ctype=mp[1])
clear_ws()
code, fork = call('POST', '/chats/create', tl, ok=200, **fork_form(GS, 'Abspaltung', [uj, uk]))
settle()
fork = fork if isinstance(fork, dict) else {}
FK, info = fork.get('id', NO_CHAT), fork.get('forkInfo') or {}
check(set(fork) == CHAT_KEYS and fork.get('type') == 'GROUP' and fork.get('creatorId') == ul and fork.get('historyVisibility') == 'SINCE_JOIN' and FK != GS,
      f'fork: a new GROUP chat, SINCE_JOIN by default: {str(fork)[:200]}')
check({m.get('userId'): m.get('role') for m in fork.get('members', [])} == {ul: 'ADMIN', uj: 'MEMBER', uk: 'MEMBER'}, f'fork: the forker is the only ADMIN: {fork.get("members")}')
check(set(info) == {'parentChatId', 'parentName', 'forkedAt', 'forkedBy'} and info.get('parentChatId') == GS and info.get('parentName') == parent_before.get('name')
      and info.get('forkedBy') == ul and info.get('forkedAt') == fork.get('createdAt'), f'fork: forkInfo names the parent, the time and the forker: {info}')
check((chat_row(tj, FK) or {}).get('forkInfo') == info, 'fork: /chats/sync of a member carries forkInfo')
fork_frames = chat_frames(ws_j, FK)
check(bool(fork_frames) and fork_frames[-1]['chat'].get('forkInfo') == info, 'fork: the chatchange carries forkInfo')
check(system_messages(FK, 'GROUP_CREATED', ul) == 1 and messages_in(FK) == '1', 'fork: starts with GROUP_CREATED, no message is copied')
check((chat_row(ti, GS) or {}) == parent_before and messages_in(GS) == parent_messages, 'fork: the parent is unchanged (updatedAt too), no system message in it')
check(not any(chat_frames(w, GS) for w in ALL_WS), 'fork: no chatchange of the parent')
check(not any(frames(w, 'chatchange') or (frame_ids(w) - {None}) for w in (ws_i, ws_i2, ws_o)) and chat_row(ti, FK) is None,
      'fork: the member left out learns nothing of it (sockets, sync)')
refused('CHAT_NOT_MEMBER', 'GET', '/chats/{id}/messages', ti, 'fork: the member left out can not read it', vars={'id': FK})
refused('CHAT_NOT_MEMBER', 'GET', '/chats/profilepic/{id}', ti, 'fork: the member left out does not get its picture', vars={'id': FK})
check((parent_before.get('forkInfo'), (chat_row(ti, IJ) or {}).get('forkInfo', 'missing')) == (None, None), 'a chat that is no fork: forkInfo null')

# Fork of a fork: points to its direct parent, nothing of the parent's settings comes along
call('POST', '/chats/settings', tl, body={'chatId': FK, 'description': 'Nur hier', 'expiresAt': NOW + 30 * DAY, 'membersCanAdd': True}, ok=200)
call('POST', '/chats/changemembers', tl, body={'action': 'MAKE_ADMIN', 'chatId': FK, 'userId': uk}, ok=200)
# request(), not call(): the wrong-value pass must not replay this one, its chat is deleted below
code, text = request('POST', '/chatextensions/upsert', tl, body={'extensionId': None, 'chatId': FK, 'type': 'QUOTES', 'title': 'Nur im Parent', 'settings': {'_class': 'none'}})
check(code == 200, f'fork: an extension in the parent: {code} {text[:160]}')
code, fork2 = call('POST', '/chats/create', tj, ok=200, **fork_form(FK, 'Nochmal', [uk, ul], historyVisibility='FULL'))
fork2 = fork2 if isinstance(fork2, dict) else {}
FK2, info2 = fork2.get('id', NO_CHAT), fork2.get('forkInfo') or {}
check(info2.get('parentChatId') == FK and info2.get('parentName') == 'Abspaltung' and info2.get('forkedBy') == uj, f'fork of a fork: the direct parent: {info2}')
check(fork2.get('description') == '' and fork2.get('expiresAt') is None and fork2.get('membersCanAdd') is False and fork2.get('historyVisibility') == 'FULL'
      and {m.get('userId'): m.get('role') for m in fork2.get('members', [])} == {uj: 'ADMIN', uk: 'MEMBER', ul: 'MEMBER'},
      f'fork: description, delete timer, membersCanAdd and admins are not copied, historyVisibility as sent: {str(fork2)[:200]}')
code, text = request('POST', '/chatextensions/sync', tj, body=[], params={'page': 0, 'page_size': 100})
ext_chats = [x.get('chatId') for x in json.loads(text).get('updatedExtensions', [])] if code == 200 else None
check(ext_chats is not None and FK in ext_chats and FK2 not in ext_chats, f'fork: chat extensions are not copied: {code} {ext_chats}')
call('POST', '/chats/settings', tl, body={'chatId': FK, 'name': 'Umbenannt'}, ok=200)
check((chat_row(tj, FK2) or {}).get('forkInfo') == info2 and (chat_row(tj, FK) or {}).get('forkInfo') == info, 'fork: forkInfo stays when the parent or the fork is renamed')

# Refusals
refused('CHAT_NOT_MEMBER', 'POST', '/chats/create', to, 'fork by an outsider', **fork_form(GS, 'Geklaut', [uj, uk]))
refused('CHAT_NOT_FRIENDS', 'POST', '/chats/create', ti, 'fork with a friend who is not in the parent', **fork_form(GS, 'Geklaut', [uj, uk, uz]))
refused('CHAT_NOT_FRIENDS', 'POST', '/chats/create', tl, 'fork with a stranger', **fork_form(GS, 'Geklaut', [uj, uk, uo]))
refused('CHAT_NOT_FRIENDS', 'POST', '/chats/create', tl, 'fork with an unknown user', **fork_form(GS, 'Geklaut', [uj, uk, NO_CHAT]))
refused('CHAT_DIRECT_NOT_ALLOWED', 'POST', '/chats/create', ti, 'fork of a DIRECT chat', **fork_form(IJ, 'Geklaut', [uj, uk]))
refused('CHAT_NOT_FOUND', 'POST', '/chats/create', ti, 'fork of an unknown chat', **fork_form(random_id, 'Geklaut', [uj, uk]))
call('POST', '/chats/changemembers', tj, body={'action': 'REMOVE_USER', 'chatId': FK, 'userId': uj}, ok=200)
refused('CHAT_NOT_MEMBER', 'POST', '/chats/create', tj, 'fork of a chat the requester left', **fork_form(FK, 'Geklaut', [uk, ul]))
refused('CHAT_NOT_FRIENDS', 'POST', '/chats/create', tl, 'fork with someone who left the parent', **fork_form(FK, 'Geklaut', [uj, uk]))
call('DELETE', '/chats/delete', tl, params={'chatid': FK}, ok=200)
refused('CHAT_NOT_FOUND', 'POST', '/chats/create', tl, 'fork of a deleted chat', **fork_form(FK, 'Geklaut', [uj, uk]))
check((chat_row(tj, FK2) or {}).get('forkInfo') == info2, 'fork: forkInfo stays when the parent is deleted')
check(mongo("print(db.chats.countDocuments({name: 'Geklaut'}))").strip() == '0', 'fork: a refused fork leaves no chat behind')

# Fork of an event's chat: a plain group without the timer, the event keeps its chat and its people
code, fev = upsert_event(ti, {'eventId': None, 'categoryId': 'sport', 'title': 'Inas Wanderung', 'description': 'Auf den Berg', 'location': None, 'startDate': NOW + 6 * DAY,
                              'closeDate': None, 'invitedUsers': [], 'visibility': 'FRIENDS_ONLY', 'maxUsers': 10, 'entryFeeCents': 0, 'groupDeleteDelay': 'ONE_DAY',
                              'createGroup': True, 'reminderMinutes': [], 'membersCanAdd': True}, 200)
fev = fev if isinstance(fev, dict) else {}
fev_id, fev_chat = fev.get('id', NO_CHAT), fev.get('chatId') or NO_CHAT
# Whoever joins an event reads its whole chat, also what was written before (user 2026-12-19)
fev_img = (image_to(ti, fev_chat) or {}).get('messageId', NO_CHAT)
fev_pre = {(send_to(ti, fev_chat, 'Vor den anderen') or {}).get('messageId'), fev_img}
refused('CHAT_NOT_MEMBER', 'GET', '/chats/{id}/messages', tj, 'event chat: nothing before the join', vars={'id': fev_chat}, params={'limit': 50})
for tok in (tj, tl):
    call('POST', '/events/join', tok, body={'eventId': fev_id}, ok=200)
check((chat_row(tj, fev_chat) or {}).get('historyVisibility') == 'FULL', 'event chat: created with historyVisibility FULL')
for where, ids in (('sync', set(synced_messages(tj)[0])), ('initial load', {m.get('messageId') for m in initial(tj).get('messages', [])}),
                   ('backfill', {m.get('messageId') for m in backfill_all(tj, fev_chat)[0]})):
    check(fev_pre <= ids, f'event chat: the joiner gets the messages from before the join in the {where}')
call('GET', '/messages/images/{id}', tj, vars={'id': fev_img}, ok=200)
ev_before, ev_chat_before = event_for(ti, fev_id) or {}, chat_row(ti, fev_chat) or {}
code, ev_fork = call('POST', '/chats/create', tj, ok=200, **fork_form(fev_chat, 'Wanderung Fork', [ui, ul]))
ev_fork = ev_fork if isinstance(ev_fork, dict) else {}
check(ev_chat_before.get('expiresAt') is not None and ev_fork.get('expiresAt') is None and ev_fork.get('description') == '' and ev_fork.get('membersCanAdd') is False
      and (ev_fork.get('forkInfo') or {}).get('parentName') == 'Inas Wanderung', f'fork of an event chat: a plain group without the timer: {str(ev_fork)[:200]}')
check((event_for(ti, fev_id) or {}) == ev_before and ev_before.get('chatId') == fev_chat and (chat_row(ti, fev_chat) or {}) == ev_chat_before,
      'fork of an event chat: the event and its chat are unchanged')
check(mongo(f"print(db.events.countDocuments({{chatId: ObjectId('{ev_fork.get('id', NO_CHAT)}')}}))").strip() == '0', 'fork of an event chat: no event points to the fork')

# /users/sync: users who share a chat with me, in the simple shape (plan 1.3, 2): lea and jon share GS
code, us = call('POST', '/users/sync', tl, body=[], ok=200)
jon_row = next((r for r in (us or {}).get('updatedUsers', []) if r.get('id') == uj), None) if isinstance(us, dict) else None
check(jon_row is not None, f'/users/sync of lea carries jon (co-member, no friend) (plan 1.3): {sorted(r.get("id", "")[-4:] for r in (us or {}).get("updatedUsers", []))}')
check(jon_row is None or not ({'nickName', 'nickname', 'location', 'lastOnline', 'lastSeen', 'wakeAllowed'} & set(jon_row)),
      f'co-member row: no friend-only fields (plan 2): {sorted(jon_row or {})}')

# Unfriend: the DIRECT chat stays with both members, read-only; untouched; the same chat on re-accept (plan 1.2, 1.3)
last_ij = (send_to(tj, IJ, 'Vor dem Entfreunden') or {}).get('messageId', NO_CHAT)
# Chat extensions in a DIRECT chat (docs/done/CHAT_EXTENSIONS_PLAN.md): both partners write, only the creators delete (no admins)
code, dx = call('POST', '/chatextensions/upsert', ti, body={'extensionId': None, 'chatId': IJ, 'type': 'QUOTES', 'title': 'Zitate zu zweit',
                                                            'settings': {'_class': 'none'}}, ok=200)
dx = dx if isinstance(dx, dict) else {}
dxid = dx.get('id', NO_CHAT)
check(dx.get('chatId') == IJ and 'ownerId' not in dx and 'ownerType' not in dx, f'DIRECT chat extension: created with chatId: {str(dx)[:160]}')
check(system_messages(IJ, 'CHAT_EXTENSION_CREATED', ui) == 1, 'DIRECT chat extension: CHAT_EXTENSION_CREATED system message in the chat')
d_quote = {'_class': 'quote', 'text': 'Passt scho', 'saidByUserId': ui, 'saidByName': None, 'saidAt': None, 'context': None}
code, dx2 = call('POST', '/chatextensions/items/upsert', tj, body={'extensionId': dxid, 'itemId': None, 'data': d_quote}, ok=200)
check(len(dx2.get('items', [])) == 1 if isinstance(dx2, dict) else False, 'DIRECT chat extension: the partner adds an item')
rejected_for(call('POST', '/chatextensions/items/upsert', tj, body={'extensionId': dxid, 'itemId': None, 'data': {**d_quote, 'saidByUserId': uo}}, ok=400)[1],
             'users not in this chat', 'DIRECT chat extension: quote of an outsider')
rejected_for(call('DELETE', '/chatextensions/delete', tj, params={'extensionid': dxid}, ok=400)[1],
             'Only the creator or a group admin can delete this extension', 'DIRECT chat extension: the partner can not delete it')
refused('CHAT_NOT_MEMBER', 'POST', '/chatextensions/upsert', to, 'DIRECT chat extension: an outsider creates one',
        body={'extensionId': None, 'chatId': IJ, 'type': 'QUOTES', 'title': 'Fremd', 'settings': {'_class': 'none'}})
before = chat_row(ti, IJ) or {}
clear_ws()
call('POST', '/users/removefriend/{id}', ti, vars={'id': uj}, ok=200)
settle()
after_rm = chat_row(ti, IJ) or {}
check(sorted(m.get('userId') for m in after_rm.get('members', [])) == sorted([ui, uj]) and after_rm.get('membershipVersion') == before.get('membershipVersion')
      and after_rm.get('updatedAt') == before.get('updatedAt'), f'unfriend: chat untouched, both members stay (plan 1.2): {after_rm}')
check(not chat_frames(ws_i, IJ) and not chat_frames(ws_j, IJ), 'unfriend: no chatchange (plan 1.2)')
for tok, who in ((ti, 'ina'), (tj, 'jon')):
    rejected_for(send_to(tok, IJ, 'Noch da?', ok=403), 'CHAT_NOT_FRIENDS', f'unfriended: {who} sends')
    for label, (method, path, kw) in {
        'react': ('POST', '/messages/react', {'body': {'messageId': last_ij, 'content': '👀', 'add': True}}),
        'edit': ('POST', '/messages/edit', {'body': {'messageId': last_ij, 'newContent': 'x'}}),
        'delete': ('DELETE', '/messages/delete', {'params': {'messageid': last_ij}}),
        'wake': ('POST', '/wake/send', {'body': {'chatId': IJ, 'reason': 'x'}}),
        'extension rename': ('POST', '/chatextensions/upsert', {'body': {'extensionId': dxid, 'chatId': IJ, 'type': 'QUOTES', 'title': 'Neu',
                                                                          'settings': {'_class': 'none'}}}),
        'extension item': ('POST', '/chatextensions/items/upsert', {'body': {'extensionId': dxid, 'itemId': None, 'data': d_quote}}),
        'extension delete': ('DELETE', '/chatextensions/delete', {'params': {'extensionid': dxid}}),
    }.items():
        if who == 'ina' and label in ('edit', 'delete'):
            continue  # not her message: that refusal would not prove the rule
        refused('CHAT_NOT_FRIENDS', method, path, tok, f'unfriended: {who} {label}', **kw)
read_chat(ti, IJ, ok=200)
code, dsync = call('POST', '/chatextensions/sync', tj, body=[], params={'page': 0, 'page_size': 100}, ok=200)
check(dxid in {x.get('id') for x in (dsync.get('updatedExtensions', []) if isinstance(dsync, dict) else [])},
      'unfriended: the DIRECT chat extension stays visible, read-only')
check(last_ij in {m.get('messageId') for m in backfill_all(ti, IJ)[0]}, 'unfriended: setread and backfill still work in the read-only chat (plan 2)')
mongo(f"db.users_friendships.insertOne({{userId1: ObjectId('{min(ui, uj)}'), userId2: ObjectId('{max(ui, uj)}'), requesterId: ObjectId('{ui}'), status: 'BLOCKED', "
      f"createdAt: {{epochSeconds: NumberLong({NOW // 1000}), nanosecondsOfSecond: 0}}, updatedAt: {{epochSeconds: NumberLong({NOW // 1000}), nanosecondsOfSecond: 0}}}})")
rejected_for(send_to(tj, IJ, 'Blockiert?', ok=403), 'CHAT_NOT_FRIENDS', 'blocked: jon sends')
mongo(f"db.users_friendships.deleteMany({{userId1: ObjectId('{min(ui, uj)}'), userId2: ObjectId('{max(ui, uj)}')}})")
befriend(ui, ti, uj, tj)
check(direct_chat_id(ui, uj) == IJ and isinstance(send_to(tj, IJ, 'Wieder Freunde'), dict), 're-accept: the same DIRECT chat, writable again (plan 1.2)')
check(mongo(f"print(db.chats.countDocuments({{pairKey: '{':'.join(sorted((ui, uj)))}'}}))") == '1', 're-accept: still one DIRECT chat for the pair')

# Initial load: the newest 100 visible per chat, tombstones out, cursor = watermark (plan 1.3, 2, 3.1)
burst = []
for i in range(210):
    burst.append((send_to(tk, GF, f'Burst {i}') or {}).get('messageId'))
call('DELETE', '/messages/delete', tk, params={'messageid': burst[-1]}, ok=200)
c_before = counter()
init = initial(tl)
c_after = counter()
by_chat = {}
for m in init.get('messages', []):
    by_chat.setdefault(m.get('chatId'), []).append(m)
gf_rows = by_chat.get(GF, [])
check(set(init) == {'cursor', 'messages'} and c_before <= init.get('cursor', -1) <= c_after, f'initial load: {{cursor, messages}}, cursor = the watermark (plan 2): {c_before} <= {init.get("cursor")} <= {c_after}')
check(len(gf_rows) == 100 and burst[-1] not in {m.get('messageId') for m in gf_rows} and set(burst[-101:-1]) == {m.get('messageId') for m in gf_rows},
      f'initial load: exactly the newest 100 visible messages of a long chat, no tombstone (plan 1.3): {len(gf_rows)}')
check(all(not m.get('deleted') for m in init.get('messages', [])) and all(set(m) == MESSAGE_KEYS for m in init.get('messages', [])), 'initial load: full rows, no tombstones')
lea_chats = {GS, GF, IL, FK2, fev_chat, ev_fork.get('id', NO_CHAT)}  # the last three: fork of a fork, event chat and its fork
check(set(by_chat) <= lea_chats, f'initial load: only lea\'s chats (plan 3.3): {sorted(set(by_chat) - lea_chats)}')
# A message sent while the initial load runs is in it or comes through the sync from its cursor (plan 3.1)
during, stop = [], threading.Event()


def keep_sending():
    while not stop.is_set() and len(during) < 40:
        during.append((send_to(tj, IJ, f'Während {len(during)}') or {}).get('messageId'))


sender = threading.Thread(target=keep_sending)
sender.start()
time.sleep(.05)
init_i = initial(ti)
stop.set()
sender.join()
got = {m.get('messageId') for m in init_i.get('messages', [])}
since = init_i.get('cursor', 0)
for _ in range(50):
    code, page = call('GET', '/messages/sync', ti, params={'since': since, 'page_size': 50}, ok=200)
    got |= {m.get('messageId') for m in (page or {}).get('updatedMessages', [])}
    since = (page or {}).get('newVersion', since)
    if not (page or {}).get('moreMessages'):
        break
check(len(during) > 0 and set(during) <= got, f'initial load during sends: every message is in it or in the sync from its cursor (plan 1.3): {len(set(during) - got)} of {len(during)} missing')

# Backfill: newest first by createdVersion, beforeVersion exclusive, limit 1..200 (default 50), tombstones out (plan 2, 3.1)
rows, pages, last = backfill_all(tl, GF, limit=40)
cv = [m.get('createdVersion') for m in rows]
check(cv == sorted(cv, reverse=True) and len(cv) == len(set(cv)) and last < 40, f'backfill paging: strictly newest first, no duplicates, short last page ({pages} pages, last {last})')
expected = int(mongo(f"print(db.messages.countDocuments({{chatId: ObjectId('{GF}'), deleted: false}}))").strip().splitlines()[-1] or -1)
check(len(rows) == expected and burst[-1] not in {m.get('messageId') for m in rows}, f'backfill (FULL): every visible non-deleted message, no tombstone: {len(rows)} of {expected}')
code, page = call('GET', '/chats/{id}/messages', tl, vars={'id': GF}, ok=200)
check(isinstance(page, list) and len(page) == 50, f'backfill: limit 50 by default (plan 2): {len(page) if isinstance(page, list) else page}')
code, page = call('GET', '/chats/{id}/messages', tl, vars={'id': GF}, params={'limit': 200}, ok=200)
check(isinstance(page, list) and len(page) == 200, 'backfill: limit 200 is allowed')
for bad in (0, -1, 201):
    call('GET', '/chats/{id}/messages', tl, vars={'id': GF}, params={'limit': bad}, ok=400)
top = rows[10].get('createdVersion') if len(rows) > 10 else 0
code, page = call('GET', '/chats/{id}/messages', tl, vars={'id': GF}, params={'beforeVersion': top, 'limit': 5}, ok=200)
check(isinstance(page, list) and [m.get('createdVersion') for m in page] == cv[11:16], 'backfill: beforeVersion is exclusive, compared to createdVersion')

# Sync: paging through many changes gives the same rows as one page; tombstones are rows (plan 3.1)
small, _, small_pages = synced_messages(tl, page_size=7)
big = synced_messages(tl, page_size=400)[0]
check(small_pages > 30 and small.keys() == big.keys() and big.get(burst[-1], {}).get('deleted') is True,
      f'sync: {small_pages} small pages = one big page, the tombstone is a row in it')

# setread: messageschange frames of at most 200 rows to every member, the reader's other device included (plan 1.3, 3.1)
clear_ws()
read_chat(tl, GF)
time.sleep(1.5)
for w, who in ((ws_l2, 'the reader\'s other device'), (ws_i, 'another member'), (ws_j, 'another member')):
    fs = frames(w, 'messageschange')
    rows_ = {r.get('messageId') for f_ in fs for r in f_.get('messages', [])}
    check(len(fs) >= 2 and all(len(f_.get('messages', [])) <= 200 for f_ in fs) and set(burst[:-1]) <= rows_,
          f'setread of 209 messages: {who} gets messageschange frames of at most 200 rows with all of them ({[len(f_.get("messages", [])) for f_ in fs]})')
check(not frames(ws_o, 'messageschange') and not frames(ws_l, 'messagechange'), 'setread: no frame to an outsider, no single frame per message (F16)')

# F8 Account deletion: tombstones, DIRECT rows kept, GROUP left, own events deleted, removed from others' events, token dead (plan 1.3, 3.3)
call('POST', '/chats/changemembers', ti, body={'action': 'ADD_USER', 'chatId': GS, 'userId': uz}, ok=200)
zed_dm = (send_to(tz, IZ, 'Zed privat') or {}).get('messageId', NO_CHAT)
zed_gm = (send_to(tz, GS, 'Zed in der Gruppe') or {}).get('messageId', NO_CHAT)
zed_ev = {'eventId': None, 'categoryId': 'sport', 'title': 'Zeds Lauf', 'description': '', 'location': None, 'startDate': NOW + 5 * DAY, 'closeDate': None,
          'invitedUsers': [ui], 'visibility': 'FRIENDS_ONLY', 'maxUsers': 10, 'entryFeeCents': 0, 'groupDeleteDelay': 'ONE_DAY', 'createGroup': True,
          'reminderMinutes': [], 'membersCanAdd': False}
code, zev = upsert_event(tz, zed_ev, 200)
# A soft-deleted event of his must be erased with the account too
code, zold = upsert_event(tz, {**zed_ev, 'title': 'Zeds alter Lauf', 'createGroup': False}, 200)
call('DELETE', '/events/delete', tz, params={'eventid': (zold or {}).get('id', NO_CHAT), 'deleteevent': 'true'}, ok=200)
check(mongo(f"print(db.events.countDocuments({{creatorId: ObjectId('{uz}')}}))") == '2', 'event delete keeps the document')
ina_ev = {**zed_ev, 'title': 'Inas Lauf', 'invitedUsers': [uz]}
code, iev = upsert_event(ti, ina_ev, 200)
zev_id, iev_id = (zev or {}).get('id', NO_CHAT), (iev or {}).get('id', NO_CHAT)
zev_chat = (zev or {}).get('chatId')
call('POST', '/events/join', ti, body={'eventId': zev_id}, ok=200)
call('POST', '/events/join', tz, body={'eventId': iev_id}, ok=200)
iz_friendship = both_set_wake(ti, ui, tz, uz)
mv_before = (chat_row(ti, GS) or {}).get('membershipVersion', 0)
ws_z = WS(tz)
time.sleep(.4)
clear_ws()
now_s = int(time.time())
enc = lambda obj: base64.urlsafe_b64encode(json.dumps(obj, separators=(',', ':')).encode()).rstrip(b'=').decode()
head = enc({'alg': 'HS256'}) + '.' + enc({'sub': uz, 'type': 'accountdeletionconfirm', 'email': 'zed@test.local', 'iat': now_s, 'exp': now_s + 600})
confirm = head + '.' + base64.urlsafe_b64encode(hmac.new(os.environ.get('JWT_SECRET', '').encode(), head.encode(), hashlib.sha256).digest()).rstrip(b'=').decode()
call('POST', '/auth/confirm_delete_account', params={'confirmToken': confirm}, ok=200)
time.sleep(1.5)
check(mongo(f"print(db.users.countDocuments({{_id: ObjectId('{uz}')}}))") == '0', 'account deletion ran (signed confirm link)')
check(settings_rows(iz_friendship) == '0', f'account deletion: the friendship settings of both sides are gone: {settings_rows(iz_friendship)}')
ina_view = synced_messages(ti)[0]
for mid, where in ((zed_dm, 'DIRECT'), (zed_gm, 'GROUP')):
    row = ina_view.get(mid, {})
    check(row.get('deleted') is True and row.get('content') == '' and row.get('reactions') == [], f'F8: the deleted user\'s {where} message is a tombstone without content: {str(row)[:160]}')
check({mid for f_ in frames(ws_i, 'messageschange') for mid in [r.get('messageId') for r in f_.get('messages', [])]} >= {zed_dm, zed_gm},
      'F8: the tombstones reach online members as messageschange (plan 1.3)')
check(not ({zed_dm, zed_gm} & frame_ids(ws_o)), 'F8: no tombstone frame to an outsider')
iz_row = chat_row(ti, IZ) or {}
check(sorted(m.get('userId') for m in iz_row.get('members', [])) == sorted([ui, uz]), f'F8: the DIRECT chat keeps both member rows (plan 1.2): {iz_row.get("members")}')
rejected_for(send_to(ti, IZ, 'Bist du da?', ok=403), 'CHAT_NOT_FRIENDS', 'F8: the partner\'s DIRECT chat is read-only')
gs_row = chat_row(ti, GS) or {}
check(uz not in {m.get('userId') for m in gs_row.get('members', [])} and gs_row.get('membershipVersion') == mv_before + 1,
      f'F8: the user left the GROUP chat, membershipVersion +1 (plan 1.2): {mv_before} -> {gs_row.get("membershipVersion")}')
check(event_for(ti, zev_id) is None and (not zev_chat or chat_row(ti, zev_chat) is not None), 'F8: his own event is gone, its chat stays a GROUP chat')
check(mongo(f"print(db.events.countDocuments({{creatorId: ObjectId('{uz}')}}))") == '0', 'F8: his events are erased for good, the soft-deleted one too')
ie = event_for(ti, iev_id) or {}
check(uz not in ie.get('invitedUsers', []) and uz not in {p.get('userId') for p in ie.get('participations', [])}, f'F8: removed from the invite and participant lists of other events: {str(ie)[:160]}')
code, _ = call('POST', '/chats/sync', tz, body=[], ok=(200, 401, 403))
check(code == 401, f'F8: the deleted account\'s token stops working at once (plan 3.3): {code}')

# Group delete: deletedChats, chatchange deleted=true to members only, nothing delivered afterwards (plan 2, 3.3)
clear_ws()
call('DELETE', '/chats/delete', ti, params={'chatid': GF}, ok=200)
settle()
gone = chat_frames(ws_j, GF) + chat_frames(ws_l, GF)
check(len(gone) >= 2 and all(m.get('deleted') is True for m in gone) and not chat_frames(ws_o, GF), 'group delete: chatchange deleted=true to the members only')
check(GF in chats_of(tj, [GF]).get('deletedChats', []), 'group delete: in deletedChats (plan 2)')
rejected_for(send_to(tj, GF, 'Hallo?', ok=404), 'CHAT_NOT_FOUND', 'deleted chat: send')
refused('CHAT_NOT_FOUND', 'GET', '/chats/{id}/messages', tj, 'deleted chat: backfill', vars={'id': GF})
check(GF not in {m.get('chatId') for m in initial(tl).get('messages', [])} and GF not in {m.get('chatId') for m in synced_messages(tl)[0].values()},
      'deleted chat: nothing in the initial load or the sync (plan 3.3)')

# gzip for JSON answers when asked (plan 1.3)
req = urllib.request.Request(BASE + '/messages/initial', headers={'Authorization': 'Bearer ' + ti, 'Accept-Encoding': 'gzip'})
called.add(('GET', norm('/messages/initial')))
try:
    with urllib.request.urlopen(req, timeout=20) as r:
        enc_, raw = r.headers.get('Content-Encoding'), r.read()
    check(enc_ == 'gzip' and json.loads(zlib.decompress(raw, 16 + zlib.MAX_WBITS)).get('messages') is not None, f'gzip: the initial load comes compressed when asked: {enc_}')
except Exception as ex:
    check(False, f'gzip request failed: {ex}')
for w in ALL_WS + (ws_z,):
    w.close()

# ─── Token invalidation: an access token dies with its session, at once (plan 3.3) ──────────
# Every way to end a session: one device, logout, logout of all devices, password change,
# password reset, admin logout, account deletion. Each time the ended tokens get 401 on HTTP and
# at the socket handshake, the refresh token is refused, and a session that was not ended keeps working.
def sign(claims):
    """A token signed with the server's key, like the server's own."""
    enc = lambda obj: base64.urlsafe_b64encode(json.dumps(obj, separators=(',', ':')).encode()).rstrip(b'=').decode()
    head = enc({'alg': 'HS256'}) + '.' + enc(claims)
    return head + '.' + base64.urlsafe_b64encode(hmac.new(os.environ.get('JWT_SECRET', '').encode(), head.encode(), hashlib.sha256).digest()).rstrip(b'=').decode()


def token_status(tok):
    """Status codes of everyday routes and the socket handshake: {200, 101} alive, {401} dead."""
    codes = {call('POST', '/users/sync', tok, body=[], ok=(200, 401))[0],
             call('POST', '/chats/sync', tok, body=[], ok=(200, 401))[0],
             call('GET', '/messages/initial', tok, ok=(200, 401))[0],
             call('GET', '/messages/sync', tok, params={'since': 0, 'page_size': 10}, ok=(200, 401))[0]}
    w = WS(tok)
    codes.add(int(w.status.split(' ')[1]))
    w.close()
    return codes


def refresh_code(rt):
    return call('POST', '/auth/refresh', body={'refreshToken': rt, 'deviceName': 'Test', 'deviceType': 'ANDROID'}, ok=(200, 401))[0]


ALIVE, DEAD = {200, 101}, {401}
ut, _ = make_user('tia')
T1, T2, T3 = (login('tia', f'tia {n} - androidId: t{n}', 'ANDROID') for n in (1, 2, 3))
for n, x in enumerate((T1, T2, T3), 1):
    check(token_status(x['accessToken']) == ALIVE, f'tokens: device {n} works before anything ends')

# One device ended in the session list: only that device dies
call('DELETE', '/sessions/{sessionId}', T1['accessToken'], vars={'sessionId': jwt_claims(T3['accessToken'])['sid']}, ok=200)
check(token_status(T3['accessToken']) == DEAD, 'tokens: an ended device gets 401 at once, HTTP and socket')
check(refresh_code(T3['refreshToken']) == 401, 'tokens: an ended device can not refresh')
check(token_status(T1['accessToken']) == ALIVE and token_status(T2['accessToken']) == ALIVE, 'tokens: the other devices keep working')

# Logout of this device only
call('POST', '/auth/logout', T2['accessToken'], body={'refreshToken': T2['refreshToken'], 'allDevices': False}, ok=200)
check(token_status(T2['accessToken']) == DEAD, 'tokens: after logout the device\'s access token gets 401 at once')
check(token_status(T1['accessToken']) == ALIVE, 'tokens: logout of one device leaves the others alive')

# Logout of all devices
T4 = login('tia', 'tia 4 - androidId: t4', 'ANDROID')
call('POST', '/auth/logout', T1['accessToken'], body={'refreshToken': T1['refreshToken'], 'allDevices': True}, ok=200)
check(token_status(T1['accessToken']) == DEAD and token_status(T4['accessToken']) == DEAD, 'tokens: logout of all devices kills every token at once')
check(refresh_code(T4['refreshToken']) == 401, 'tokens: no device can refresh after logout of all devices')

# Password change: every device dies, the changing one too; the new password logs in again
T5, T6 = (login('tia', f'tia {n} - androidId: t{n}', 'ANDROID') for n in (5, 6))
call('POST', '/users/changepassword', T5['accessToken'], body={'oldPassword': PASSWORD, 'newPassword': 'TiaNeu1234!'}, ok=200)
check(token_status(T5['accessToken']) == DEAD and token_status(T6['accessToken']) == DEAD, 'tokens: a password change kills every token, the changing device too')
check(refresh_code(T6['refreshToken']) == 401, 'tokens: no refresh after a password change')
T7 = login('tia', 'tia 7 - androidId: t7', 'ANDROID', password='TiaNeu1234!')
check(token_status(T7['accessToken']) == ALIVE, 'tokens: login with the new password works')

# Password reset by the email link: every device dies
now_s = int(time.time())


def pw_mark(uid):  # a reset link carries the fingerprint of the password hash it was made for
    return base64.b64encode(hashlib.sha256(mongo(f"print(db.users.findOne({{_id: ObjectId('{uid}')}}).hashedPassword)").strip().encode()).digest()).decode()


reset = sign({'sub': ut, 'type': 'passwordreset', 'email': 'tia@test.local', 'iat': now_s, 'exp': now_s + 600, 'pw': pw_mark(ut)})
code, body = call('POST', '/auth/confirm_reset_password', params={'token': reset, 'newPassword': 'TiaReset1234!'}, ok=200)
check(str(body).strip().lower() == 'true', f'tokens: the signed reset link changes the password: {body}')
check(token_status(T7['accessToken']) == DEAD, 'tokens: a password reset kills every token at once')
T8 = login('tia', 'tia 8 - androidId: t8', 'ANDROID', password='TiaReset1234!')
code, body = call('POST', '/auth/confirm_reset_password', params={'token': reset, 'newPassword': 'TiaNochmal1234!'}, ok=200)
check(str(body).strip().lower() == 'false' and token_status(T8['accessToken']) == ALIVE, f'tokens: a reset link works only once: {body}')

# Admin logout: every device dies
call('POST', '/chefdev/api/users/{id}/logout', ta, vars={'id': ut}, ok=200)
check(token_status(T8['accessToken']) == DEAD, 'tokens: an admin logout kills every token at once')

# Signed tokens the server never handed out for a live session: unknown session, no session, deleted user
T9 = login('tia', 'tia 9 - androidId: t9', 'ANDROID', password='TiaReset1234!')
live = jwt_claims(T9['accessToken'])
check(token_status(sign({**live, 'sid': '0' * 24})) == DEAD, 'tokens: a signed token of an unknown session gets 401')
no_sid = {k: v for k, v in live.items() if k != 'sid'}
check(token_status(sign({**no_sid, 'sub': '0' * 24})) == DEAD, 'tokens: a signed token without a session (admin-panel style) of a user who does not exist gets 401')

# Account deletion: every token dies
now_s = int(time.time())
confirm = sign({'sub': ut, 'type': 'accountdeletionconfirm', 'email': 'tia@test.local', 'iat': now_s, 'exp': now_s + 600})
call('POST', '/auth/confirm_delete_account', params={'confirmToken': confirm}, ok=200)
time.sleep(1)
check(token_status(T9['accessToken']) == DEAD, 'tokens: account deletion kills every token at once')
check(refresh_code(T9['refreshToken']) == 401, 'tokens: no refresh after account deletion')
check(token_status(ta) == ALIVE, 'tokens: nothing of this touched another user\'s session')

# ─── Map: one entry per location type, every attribute filled ────────────────
map_ids = []
for i, data in enumerate(location_datas()):
    code, me = call('POST', '/map/upsert', tb, body={'entryId': None, 'name': f'Ort {data["_class"]}', 'description': f'Test für {data["_class"]}',
                                                     'coordinates': {'lat': 47.40 + i * 0.001, 'long': 9.70 + i * 0.001}, 'locationData': [data]}, ok=200)
    if isinstance(me, dict):
        map_ids.append(me['id'])
code, me = call('POST', '/map/upsert', tc, body={'entryId': map_ids[0], 'name': 'Ort geändert', 'description': 'von Carol bearbeitet',
                                                 'coordinates': {'lat': 47.41, 'long': 9.71}, 'locationData': [location_datas()[0], location_datas()[-1]]}, ok=200)


# Radar / police push by area: testaccount has mapSightingPush and an FCM token (attempts are logged with her name)
def fcm_of(username):
    pattern = re.compile(r'\s' + re.escape(username) + r'\s+\|.*send_fcm_unexpected')
    return sum(1 for line in open(LOG, errors='ignore') if pattern.search(line))


police = next(x for x in location_datas() if x['_class'] == 'police')


def sighting(lat, long, name):
    fresh = {k: ({'_class': 'long', 'value': int(time.time() * 1000) - 60000} if isinstance(v, dict) and v.get('_class') == 'long' else v) for k, v in police.items()}
    before = fcm_of('testaccount')
    call('POST', '/map/upsert', tb, body={'entryId': None, 'name': name, 'description': '', 'coordinates': {'lat': lat, 'long': long}, 'locationData': [fresh]}, ok=200)
    time.sleep(1.5)
    return fcm_of('testaccount') - before


call('POST', '/users/settings', ta, body={'notificationAreas': [area('radar-1', box(47.0, 9.0), name='Testtal', features=['RADAR'])]}, ok=200)
check(sighting(47.0, 9.0, 'Polizei drin') > 0, 'radar push: a sighting inside a RADAR area reaches the owner')
check(sighting(46.0, 8.0, 'Polizei draussen') == 0, 'radar push: outside every RADAR area, nothing')
check(sighting(47.1, 9.1, 'Polizei am Rand') > 0, 'radar push: a sighting on the area\'s corner counts as inside')
call('POST', '/users/settings', ta, body={'notificationAreas': [area('radar-1', box(47.0, 9.0), features=['EVENTS'])]}, ok=200)
check(sighting(46.0, 8.1, 'Polizei ohne Radargebiet') > 0, 'radar push: an EVENTS-only area never limits radar')
call('POST', '/users/settings', ta, body={'notificationAreas': [area('radar-1', box(47.0, 9.0), enabled=False, features=['RADAR'])]}, ok=200)
check(sighting(47.0, 9.05, 'Polizei in der Pause') == 0, 'radar push: every RADAR area off, nothing (pause)')
call('POST', '/users/settings', ta, body={'notificationAreas': [], 'mapSightingPush': False}, ok=200)
check(sighting(47.0, 9.0, 'Polizei ohne Push') == 0, 'radar push: mapSightingPush off, nothing')
call('POST', '/users/settings', ta, body={'mapSightingPush': True}, ok=200)



# ─── Map sync by version (docs/done/map-version-sync-plan.md) ────────────────────────────────────
def version_sync(route, tok, since=0, page_size=400):
    """Every entry of a version sync from `since`, following moreEntries: (updated, deleted, newVersion, pages)."""
    updated, deleted, version, pages = [], [], since, 0
    while pages < 50:
        code, body = call('GET', route, tok, params={'since': version, 'page_size': page_size}, ok=200)
        if not isinstance(body, dict):
            break
        updated += body.get('updatedEntries', [])
        deleted += body.get('deletedEntries', [])
        version = body.get('newVersion', version)
        pages += 1
        if not body.get('moreEntries'):
            break
    return updated, deleted, version, pages


def map_since(since):
    """What bob's next map sync brings: ([(id, name)], [deleted ids], newVersion)."""
    updated, deleted, version, _ = version_sync('/map/sync', tb, since)
    return [(x['id'], x['name']) for x in updated], deleted, version


def save_spot(tok, name, data, entry_id=None, ok=200):
    code, body = call('POST', '/map/upsert', tok, ok=ok, body={'entryId': entry_id, 'name': name, 'description': 'Sync-Test', 'coordinates': {'lat': 47.5, 'long': 9.8}, 'locationData': [data]})
    return body if isinstance(body, dict) else {'error': str(body)}


def change_log(entry_id):
    """The change log rows of a spot, oldest first: id, type, editedAt in ms, old and new name."""
    return json.loads(mongo(f"print(JSON.stringify(db.map_entries_versions.find({{entryId: ObjectId('{entry_id}')}}).sort({{_id: 1}}).toArray().map(v => {{"
                            "const name = v.changes.find(c => c.field === 'name') || {}; const text = (s) => s ? JSON.parse(s) : null;"
                            "return {id: v._id.toString(), type: v.changeType, at: Number(v.editedAt.epochSeconds) * 1000 + Math.floor(Number(v.editedAt.nanosecondsOfSecond) / 1e6),"
                            " old: text(name.oldValue), new: text(name.newValue)}; })))"))


def map_traces():
    """Rows every real change of the map adds: (change log, server log)."""
    return mongo("print(db.map_entries_versions.countDocuments() + '|' + db.server_user_logs.countDocuments({logType: /^MAP_ENTRY_/}))").strip()


def mapchanges(ws):
    """The mapchange frames since the last look."""
    time.sleep(.6)
    frames = [m for m in ws.messages if m.get('_class') == 'mapchange']
    ws.messages.clear()
    return frames


versions_ok = mongo("print(db.map_entries.distinct('version').length === db.map_entries.countDocuments() && db.map_entries.countDocuments({version: {$not: {$gte: 1}}}) === 0)").strip()
check(versions_ok == 'true', 'map: every spot has a version of its own')

# First sync: all live spots, oldest change first, the same for every page size, no deleted ones
live_ids = json.loads(mongo("print(JSON.stringify(db.map_entries.find({deleted: false}).sort({version: 1}).toArray().map(e => e._id.toString())))"))
full, gone, map_head, _ = version_sync('/map/sync', tb)
check([x['id'] for x in full] == live_ids and gone == [], f'map sync from 0: every live spot once, oldest change first, no deleted ids: {len(full)} of {len(live_ids)}, {gone}')
small = version_sync('/map/sync', tb, page_size=3)
check(small[0] == full and small[1] == [] and small[2] == map_head and small[3] >= len(full) // 3, f'map sync: pages of 3 bring the same spots as one page: {len(small[0])} spots in {small[3]} pages')
check(map_since(map_head) == ([], [], map_head), 'map sync at the newest version: nothing, the cursor stays')
ahead = version_sync('/map/sync', tb, since=map_head + 1000)
check(ahead[0] == full and ahead[2] == map_head, f'map sync ahead of the server (database reset): every live spot again, newVersion {ahead[2]}')

# Every change arrives exactly once. A save without a change changes nothing, also for a kind without attributes
camping = next(x for x in location_datas() if x['_class'] == 'camping')
ws_map = WS(ta)
time.sleep(.4)
ws_map.messages.clear()
greek, camp = save_spot(tc, 'Grieche', {'_class': 'food_greek'}), save_spot(tc, 'Camping', camping)
new, gone, v1 = map_since(map_head)
check(new == [(greek.get('id'), 'Grieche'), (camp.get('id'), 'Camping')] and gone == [] and v1 > map_head, f'map sync after two new spots: exactly those: {new} {gone}')
check(len(mapchanges(ws_map)) == 2, 'map: one mapchange per new spot')
traces = map_traces()
for spot, data in ((greek, {'_class': 'food_greek'}), (camp, camping)):
    check(save_spot(tb, spot.get('name'), data, spot.get('id')) == spot, f'map save without a change ({data["_class"]}): the unchanged spot, still last edited by carol')
check(map_since(v1) == ([], [], v1) and mapchanges(ws_map) == [] and map_traces() == traces, 'map save without a change: no new version, no mapchange, no log row')
save_spot(tb, 'Camping am See', camping, camp.get('id'))
new, gone, v2 = map_since(v1)
check(new == [(camp.get('id'), 'Camping am See')] and gone == [] and v2 > v1, f'map sync after an edit: exactly that spot: {new} {gone}')
check(len(mapchanges(ws_map)) == 1, 'map: one mapchange for the edit')
call('DELETE', '/map/delete', tc, params={'entryid': camp.get('id')}, ok=200)
new, gone, v3 = map_since(v2)
check(new == [] and gone == [camp.get('id')] and v3 > v2, f'map sync after a delete: exactly that id: {new} {gone}')
check(len(mapchanges(ws_map)) == 1, 'map: one mapchange for the delete')
traces = map_traces()
call('DELETE', '/map/delete', tb, params={'entryid': camp.get('id')}, ok=200)
rejected_for(save_spot(tb, 'Wieder da', camping, camp.get('id'), ok=404), 'Map entry not found', 'map: edit of a deleted spot')
check(map_since(v3) == ([], [], v3) and mapchanges(ws_map) == [] and map_traces() == traces, 'map: a second delete and an edit of a deleted spot change nothing')
everything = version_sync('/map/sync', tb)
check(camp.get('id') not in [x['id'] for x in everything[0]] and everything[1] == [], 'map sync from 0 after the delete: the spot is gone, its id is not sent')
deleted_spot = camp.get('id')
ws_map.close()


def at_once(*fns):
    out, start = [None] * len(fns), threading.Barrier(len(fns))

    def one(i):
        start.wait()
        out[i] = fns[i]()
    threads = [threading.Thread(target=one, args=(i,)) for i in range(len(fns))]
    [t.start() for t in threads]
    [t.join() for t in threads]
    return out


# Edits at the same moment: none is lost. Every edit starts from the result of the one before it, so the old
# names in the change log are the first name and every new name but the last
names = [f'Gleichzeitig {i}' for i in range(8)]
answers = at_once(*[lambda n=n, t=t: save_spot(t, n, {'_class': 'food_greek'}, greek.get('id')) for n, t in zip(names, [tb, tc] * 4)])
check([x.get('name') for x in answers] == names, f'map: 8 edits of one spot at once, each answers its own name: {[x.get("name", x) for x in answers]}')
new, gone, v4 = map_since(v3)
check(len(new) == 1 and new[0][0] == greek.get('id') and new[0][1] in names and gone == [], f'map sync after 8 edits at once: the spot once, in one of the 8 states: {new} {gone}')
edits = [x for x in change_log(greek.get('id')) if x['type'] == 'UPDATE']
check(sorted(x['new'] for x in edits) == names and sorted(x['old'] for x in edits) == sorted(['Grieche'] + [n for n in names if n != new[0][1]]),
      f'map: 8 edits at once, each logged once and built on the one before: {[(x["old"], x["new"]) for x in edits]}')
for i in range(4):
    spot = save_spot(tc, f'Wettlauf {i}', {'_class': 'food_greek'}).get('id')
    at_once(lambda: save_spot(tb, f'Wettlauf {i} neu', {'_class': 'food_greek'}, spot, ok=(200, 404)), lambda: call('DELETE', '/map/delete', tc, params={'entryid': spot}, ok=200))
    check(mongo(f"print(db.map_entries.findOne({{_id: ObjectId('{spot}')}}).deleted)").strip() == 'true', f'map race {i}: an edit and a delete at once, the spot stays deleted')

# Admin: undone changes arrive with the next sync like any other change
undo = save_spot(tc, 'Original', {'_class': 'food_greek'}).get('id')
save_spot(tb, 'Verunstaltet', {'_class': 'food_greek'}, undo)
cursor = map_since(v4)[2]
call('POST', '/chefdev/api/map/changelog/{versionId}/revert', ta, vars={'versionId': change_log(undo)[-1]['id']}, ok=200)
new, gone, cursor = map_since(cursor)
check((new, gone) == ([(undo, 'Original')], []), f'map sync after an admin revert: the spot with its old name: {new} {gone}')
call('DELETE', '/map/delete', tb, params={'entryid': undo}, ok=200)
new, gone, cursor = map_since(cursor)
check((new, gone) == ([], [undo]), f'map sync after the delete: {new} {gone}')
call('POST', '/chefdev/api/map/changelog/{versionId}/revert', ta, vars={'versionId': change_log(undo)[-1]['id']}, ok=200)
new, gone, cursor = map_since(cursor)
check((new, gone) == ([(undo, 'Original')], []), f'map sync after an admin restored the deleted spot: it is back: {new} {gone}')
before_edit = change_log(undo)[-1]['at'] + 1
time.sleep(.05)
save_spot(tb, 'Wieder verunstaltet', {'_class': 'food_greek'}, undo)
cursor = map_since(cursor)[2]
call('POST', '/chefdev/api/map/restore-to-timestamp', ta, body={'timestampMillis': before_edit}, ok=200)
new, gone, cursor = map_since(cursor)
check((new, gone) == ([(undo, 'Original')], []), f'map sync after "restore map to a time": only the spot changed since: {new} {gone}')
time.sleep(.05)
save_spot(tb, 'Noch einmal', {'_class': 'food_greek'}, undo)
cursor, edited_at = map_since(cursor)[2], change_log(undo)[-1]['at']
call('POST', '/chefdev/api/map/revert-user', ta, body={'userId': b, 'fromMillis': edited_at, 'toMillis': edited_at + 1}, ok=200)
new, gone, cursor = map_since(cursor)
check((new, gone) == ([(undo, 'Original')], []), f'map sync after the changes of a user were undone: {new} {gone}')

# ─── Chat extensions (group chat) ─────────────────────────────────────────────────────────
ext = {}
for etype, settings_ in [('SHARED_TEXT', {'_class': 'none'}), ('SPLIT', {'_class': 'split', 'currency': 'EUR'}),
                         ('QUOTES', {'_class': 'none'}), ('ROUTE_PLANNER', {'_class': 'route', 'transportMode': 'car', 'startDate': NOW + DAY}),
                         ('GIFT_LIST', {'_class': 'gift_list', 'birthdayUserId': c, 'currency': 'EUR'})]:
    code, x = call('POST', '/chatextensions/upsert', ta, body={'extensionId': None, 'chatId': group, 'type': etype,
                                                               'title': etype.title(), 'settings': settings_}, ok=200)
    ext[etype] = x.get('id') if isinstance(x, dict) else None
call('POST', '/chatextensions/upsert', ta, body={'extensionId': ext['QUOTES'], 'chatId': group, 'type': 'QUOTES',
                                                 'title': 'Zitate der Woche', 'settings': {'_class': 'none'}}, ok=200)
items = [
    (ext['SHARED_TEXT'], {'_class': 'shared_text', 'text': 'Einkaufsliste: Brot, Käse', 'writers': []}),
    (ext['SPLIT'], {'_class': 'split_expense', 'title': 'Pizza', 'amountCents': 2400, 'paidBy': a,
                    'shares': {a: {'weight': 1, 'fixedCents': 0}, b: {'weight': 2, 'fixedCents': 100}}, 'date': NOW, 'isSettlement': False, 'emoji': '🍕'}),
    (ext['SPLIT'], {'_class': 'split_expense', 'title': 'Zurückgezahlt', 'amountCents': 900, 'paidBy': b,
                    'shares': {a: {'weight': 1, 'fixedCents': 0}}, 'date': NOW, 'isSettlement': True, 'emoji': None}),
    (ext['QUOTES'], {'_class': 'quote', 'text': 'Des goht scho', 'saidByUserId': b, 'saidByName': None, 'saidAt': NOW - DAY, 'context': 'beim Grillen'}),
    (ext['QUOTES'], {'_class': 'quote', 'text': 'Früher war alles besser', 'saidByUserId': None, 'saidByName': 'Opa', 'saidAt': None, 'context': None}),
    (ext['ROUTE_PLANNER'], {'_class': 'route_point', 'coordinates': {'lat': 47.5, 'long': 9.7}, 'name': 'Start', 'description': 'Parkplatz',
                            'sortIndex': 0, 'kind': 'STOP', 'plannedAt': NOW + DAY, 'mapEntryId': map_ids[1] if len(map_ids) > 1 else None, 'transportMode': None}),
    (ext['ROUTE_PLANNER'], {'_class': 'route_point', 'coordinates': {'lat': 47.6, 'long': 9.9}, 'name': 'Hütte', 'description': 'Übernachtung',
                            'sortIndex': 1, 'kind': 'ACCOMMODATION', 'plannedAt': NOW + DAY + 5 * HOUR, 'mapEntryId': None, 'transportMode': 'CAR'}),
]
item_ids = []
for ext_id, data in items:
    code, x = call('POST', '/chatextensions/items/upsert', tb, body={'extensionId': ext_id, 'itemId': None, 'data': data}, ok=200)
    item_ids += [(ext_id, i['id']) for i in (x.get('items', []) if isinstance(x, dict) else [])]
    if ext_id == ext['ROUTE_PLANNER'] and isinstance(x, dict):
        route_points = [i['id'] for i in x.get('items', []) if i.get('data', {}).get('_class') == 'route_point']

# Edge cases: membership, rights, settings and item validation (group: alice creator, alice and bob admins, carol member; dave outside)
def ext_upsert(tok, body, ok):
    return call('POST', '/chatextensions/upsert', tok, body={'extensionId': None, 'chatId': group, 'title': 'X',
                                                              'settings': {'_class': 'none'}, **body}, ok=ok)[1]


def item_upsert(tok, ext_id, data, ok, item_id=None):
    return call('POST', '/chatextensions/items/upsert', tok, body={'extensionId': ext_id, 'itemId': item_id, 'data': data}, ok=ok)[1]


rejected_for(ext_upsert(td, {'type': 'QUOTES'}, 403), 'CHAT_NOT_MEMBER', 'extension of a group dave is not in')
rejected_for(ext_upsert(ta, {'type': 'SPLIT'}, 400), 'settings do not fit', 'extension with settings of another type')
rejected_for(ext_upsert(ta, {'type': 'SPLIT', 'extensionId': ext['QUOTES'], 'settings': {'_class': 'split', 'currency': 'EUR'}}, 400),
             'can not be changed', 'extension type change')
ext_upsert(ta, {'type': 'QUOTES', 'chatId': 'nope'}, 400)
quote = {'_class': 'quote', 'text': 'Zitat', 'saidByUserId': b, 'saidByName': None, 'saidAt': None, 'context': None}
expense = {'_class': 'split_expense', 'title': 'Essen', 'amountCents': 1000, 'paidBy': a, 'shares': {a: {'weight': 1, 'fixedCents': 0}},
           'date': NOW, 'isSettlement': False, 'emoji': None}
rejected_for(item_upsert(td, ext['QUOTES'], quote, 403), 'CHAT_NOT_MEMBER', 'item of a group dave is not in')
rejected_for(item_upsert(tb, ext['SPLIT'], quote, 400), 'does not fit', 'quote in a split extension')
for change, why in [({'amountCents': -1}, 'amountCents'), ({'shares': {}}, 'needs 1..100 participants'),
                    ({'shares': {a: {'weight': 1, 'fixedCents': 2000}}}, 'fixed amounts exceed the total'),
                    ({'shares': {a: {'weight': 0, 'fixedCents': 0}}}, 'the rest has no weights'),
                    ({'title': '  '}, 'title: required for an expense'), ({'paidBy': d}, 'users not in this chat'),
                    ({'isSettlement': True, 'shares': {b: {'weight': 1, 'fixedCents': 0}, c: {'weight': 1, 'fixedCents': 0}}}, 'exactly one other user'),
                    ({'emoji': 'x' * 33}, 'emoji')]:
    rejected_for(item_upsert(tb, ext['SPLIT'], {**expense, **change}, 400), why, f'split expense {list(change)}')
for change, why in [({'text': ''}, 'text: must be 1..1000'), ({'saidByUserId': None, 'saidByName': '  '}, 'saidBy: user or name required'),
                    ({'saidByName': 'x' * 51, 'saidByUserId': None}, 'saidByName'), ({'context': 'x' * 501}, 'context'), ({'saidByUserId': d}, 'users not in this chat')]:
    rejected_for(item_upsert(tb, ext['QUOTES'], {**quote, **change}, 400), why, f'quote {list(change)}')
shared_item = next((i for e_id, i in item_ids if e_id == ext['SHARED_TEXT']), None)
rejected_for(item_upsert(tb, ext['SHARED_TEXT'], {'_class': 'shared_text', 'text': 'abc', 'writers': []}, 409), 'at most 1 items', 'a second shared text')
rejected_for(item_upsert(tb, ext['SHARED_TEXT'], {'_class': 'shared_text', 'text': 'x' * 20001, 'writers': []}, 400, item_id=shared_item),
             'exceeds maximum 20000', 'shared text too long')
x = item_upsert(tc, ext['SHARED_TEXT'], {'_class': 'shared_text', 'text': 'Einkaufsliste: Brot, Käse, Milch', 'writers': []}, 200, item_id=shared_item)
runs = next((i.get('data', {}).get('writers') for i in (x.get('items', []) if isinstance(x, dict) else []) if i.get('id') == shared_item), None)
check(isinstance(runs, list) and sum(r.get('length', 0) for r in runs) == len('Einkaufsliste: Brot, Käse, Milch') and any(r.get('writtenBy') == c for r in runs)
      and any(r.get('writtenBy') == b for r in runs), f'shared text: the server sets the writers, the kept start stays bob\'s, the new end is carol\'s: {runs}')
rejected_for(item_upsert(tb, ext['ROUTE_PLANNER'], {'_class': 'route_point', 'coordinates': {'lat': 100, 'long': 9.7}, 'name': 'X', 'description': '',
                                                     'sortIndex': 0, 'kind': 'STOP', 'plannedAt': None, 'mapEntryId': None, 'transportMode': None},
                         400), 'coordinates: invalid', 'route point coordinates')
rejected_for(item_upsert(tb, ext['QUOTES'], quote, 404, item_id='0' * 24), 'Item not found', 'update of an unknown item')

# Presents: two people are in, one of them bought it
gift = {'_class': 'gift', 'title': 'Buch', 'priceCents': 5000, 'link': 'https://example.com/buch', 'isImportant': True}
x = item_upsert(tb, ext['GIFT_LIST'], gift, 200)
gift_id = next((i['id'] for i in x.get('items', [])), None) if isinstance(x, dict) else None
vote = {'_class': 'gift_vote', 'giftId': gift_id, 'boughtAt': None, 'paidCents': None}
item_upsert(ta, ext['GIFT_LIST'], vote, 200)
x = item_upsert(tb, ext['GIFT_LIST'], {**vote, 'boughtAt': NOW, 'paidCents': 4500}, 200)
rows = x.get('items', []) if isinstance(x, dict) else []
check([(i.get('createdBy'), i.get('data')) for i in rows] == [(b, gift), (a, vote), (b, {**vote, 'boughtAt': NOW, 'paidCents': 4500})],
      f'presents: who added it, who is in and who bought it: {rows}')
for change, why in [({'title': ' '}, 'title'), ({'priceCents': -1}, 'priceCents'), ({'priceCents': 100_000_001}, 'priceCents'), ({'link': 'javascript:alert(1)'}, 'link'),
                    ({'link': 'https://a/' + 'x' * 2000}, 'link')]:
    rejected_for(item_upsert(tb, ext['GIFT_LIST'], {**gift, **change}, 400), why, f'present {list(change)}')
for change, why in [({'giftId': 'nope'}, 'giftId: invalid id'), ({'giftId': '0' * 24}, 'no Gift item'), ({'boughtAt': -1}, 'boughtAt'), ({'paidCents': -1}, 'paidCents')]:
    rejected_for(item_upsert(tb, ext['GIFT_LIST'], {**vote, **change}, 400), why, f'present vote {list(change)}')
rejected_for(item_upsert(td, ext['GIFT_LIST'], gift, 403), 'CHAT_NOT_MEMBER', 'present in a group dave is not in')
quote_item = next((i for e_id, i in item_ids if e_id == ext['QUOTES']), None)
if quote_item:
    code, x = call('DELETE', '/chatextensions/items/delete', tc, params={'extensionid': ext['QUOTES'], 'itemid': quote_item}, ok=400)
    rejected_for(x, 'Only the creator or a group admin can delete this item', 'item delete by another member')
    call('DELETE', '/chatextensions/items/delete', ta, params={'extensionid': ext['QUOTES'], 'itemid': '0' * 24}, ok=404)
code, x = call('DELETE', '/chatextensions/delete', tc, params={'extensionid': ext['QUOTES']}, ok=400)
rejected_for(x, 'Only the creator or a group admin can delete this extension', 'extension delete by another member')
code, x = call('DELETE', '/chatextensions/delete', ta, params={'extensionid': '0' * 24}, ok=404)
rejected_for(x, 'Extension not found', 'delete of an unknown extension')

# Route planner phase 2: unnamed drive-through, transfer, alternative path with its own point
def route_item(tok, data, ok=200):
    code, x = call('POST', '/chatextensions/items/upsert', tok, body={'extensionId': ext['ROUTE_PLANNER'], 'itemId': None, 'data': data}, ok=ok)
    return x if isinstance(x, dict) else {}
x = route_item(tb, {'_class': 'route_point', 'coordinates': {'lat': 47.55, 'long': 9.8}, 'name': '   ', 'description': '', 'sortIndex': 2,
                    'kind': 'WAYPOINT', 'plannedAt': None, 'mapEntryId': None, 'transportMode': None, 'continueTransportMode': 'CAR', 'pathId': None})
waypoint = (x.get('items') or [{}])[-1].get('data', {})
check('name' in waypoint and waypoint['name'] is None and waypoint.get('continueTransportMode') is None,
      'blank WAYPOINT name is stored as null, continueTransportMode cleared off TRANSFER')
route_item(tb, {'_class': 'route_point', 'coordinates': {'lat': 47.58, 'long': 9.85}, 'name': 'Bahnhof', 'description': 'Umstieg', 'sortIndex': 3,
                'kind': 'TRANSFER', 'plannedAt': NOW + DAY + HOUR, 'mapEntryId': None, 'transportMode': 'CAR', 'continueTransportMode': 'FOOT', 'pathId': None})
route_item(tb, {'_class': 'route_point', 'coordinates': {'lat': 47.58, 'long': 9.85}, 'sortIndex': 4, 'kind': 'STOP'}, ok=400)  # name required
x = route_item(tc, {'_class': 'route_path', 'name': 'Über den Pass', 'description': 'die schöne Strecke', 'transportMode': 'MOTORBIKE',
                    'fromItemId': route_points[0] if route_points else '0' * 24, 'toItemId': route_points[-1] if route_points else '0' * 24,
                    'memberIds': [b, c]})
path_id = next((i['id'] for i in x.get('items', []) if i.get('data', {}).get('_class') == 'route_path'), '0' * 24)
route_item(tc, {'_class': 'route_point', 'coordinates': {'lat': 47.62, 'long': 9.95}, 'name': 'Passhöhe', 'description': '', 'sortIndex': 0,
                'kind': 'POI', 'plannedAt': None, 'mapEntryId': None, 'transportMode': 'MOTORBIKE', 'continueTransportMode': None, 'pathId': path_id})
route_item(tc, {'_class': 'route_path', 'name': 'Falsch', 'fromItemId': path_id, 'toItemId': path_id}, ok=400)  # from/to must be route points
route_item(tc, {'_class': 'route_point', 'coordinates': {'lat': 47.6, 'long': 9.9}, 'name': 'X', 'sortIndex': 0,
                'pathId': route_points[0] if route_points else '0' * 24}, ok=400)  # pathId must be a route path
call('POST', '/chatextensions/items/upsert', tc, body={'extensionId': ext['SHARED_TEXT'], 'itemId': item_ids[0][1] if item_ids else None,
                                                       'data': {'_class': 'shared_text', 'text': 'Einkaufsliste: Brot, Käse, Bier', 'writers': []}}, ok=200)
quote_items = [i for x, i in item_ids if x == ext['QUOTES']]
call('DELETE', '/chatextensions/items/delete', ta, params={'extensionid': ext['QUOTES'], 'itemid': quote_items[-1] if quote_items else '0' * 24}, ok=200)
call('POST', '/chatextensions/sync', ta, body=[], params={'page': 0, 'page_size': 100}, ok=200)

# ─── Feedback ─────────────────────────────────────────────────────────────────
code, fs = call('POST', '/feedback/sync', ta, body=[], params={'page': 0, 'page_size': 400}, ok=200)
seeded_rows = [x for x in (fs.get('updatedEntries', []) if isinstance(fs, dict) else []) if x.get('isSeeded')]
seeded = [x['id'] for x in seeded_rows]
check(all(isinstance(x.get('seedKey'), str) and x['seedKey'] for x in seeded_rows), 'seeded feedback entries carry their seedKey')
check(any(x.get('seedKey') == 'about-me-tags' and 'ABOUT_ME' in x.get('tags', []) for x in seeded_rows), 'seeded entry "about-me-tags" has the tag ABOUT_ME')
code, fe = call('POST', '/feedback/create', tb, body={'type': 'FEATURE', 'title': 'Dunkler Kartenmodus', 'description': 'Die Karte auch dunkel',
                                                      'tags': ['MAP', 'UI'], 'location': 'Karte', 'premium': True, 'appVersion': '3.0.19', 'platform': 'iOS'}, ok=200)
code, fb = call('POST', '/feedback/create', tc, body={'type': 'BUG', 'title': 'Chat lädt nicht', 'description': 'Nach dem Start leer',
                                                      'tags': ['CHAT', 'PERFORMANCE'], 'location': None, 'premium': False, 'appVersion': '3.0.18', 'platform': 'Desktop'}, ok=200)
check(isinstance(fe, dict) and 'seedKey' in fe and fe['seedKey'] is None, 'user-created feedback entry has seedKey null')
code, fn = call('POST', '/feedback/create', td, body={'type': 'FEATURE', 'title': 'Ohne Beschreibung', 'description': '   ', 'tags': ['UI']}, ok=200)
check(isinstance(fn, dict) and fn.get('description') == '', 'feedback entry without description: blank stored and sent back as ""')
code, fn2 = call('POST', '/feedback/create', td, body={'type': 'BUG', 'title': 'Auch ohne', 'tags': ['CHAT']}, ok=200)
check(isinstance(fn2, dict) and fn2.get('description') == '', 'feedback entry with missing description sent back as ""')
code, fam = call('POST', '/feedback/create', td, body={'type': 'FEATURE', 'title': 'Mehr Hobbys', 'tags': ['ABOUT_ME']}, ok=200)
fam = fam if isinstance(fam, dict) else {}
check(fam.get('tags') == ['ABOUT_ME'], 'feedback entry created with the tag ABOUT_ME')
code, fam2 = call('POST', '/feedback/edit', td, body={'entryId': fam.get('id'), 'type': 'FEATURE', 'title': 'Mehr Hobbys', 'tags': ['UI', 'ABOUT_ME']}, ok=200)
check(isinstance(fam2, dict) and fam2.get('tags') == ['UI', 'ABOUT_ME'], 'feedback entry edited with the tag ABOUT_ME')
fe, fb = (x.get('id') if isinstance(x, dict) else None for x in (fe, fb))
for tok, vote in [(ta, 'UP'), (tc, 'DOWN'), (td, 'NOT_NEEDED'), (te, 'UP'), (te, 'NONE')]:
    call('POST', '/feedback/vote', tok, body={'entryId': fe, 'vote': vote}, ok=200)
if seeded:
    call('POST', '/feedback/vote', tb, body={'entryId': seeded[0], 'vote': 'DIDNT_KNOW'}, ok=200)
call('POST', '/feedback/vote', ta, body={'entryId': fb, 'vote': 'UP'}, ok=200)
code, cm = call('POST', '/feedback/comment', tc, body={'entryId': fe, 'text': 'Ja bitte', 'appVersion': '3.0.18', 'platform': 'Desktop'}, ok=200)
call('POST', '/feedback/comment', ta, body={'entryId': fe, 'text': 'Kommt im nächsten Update', 'appVersion': '3.0.19', 'platform': 'Android'}, ok=200)
call('POST', '/feedback/status', ta, body={'entryId': fe, 'status': 'PLANNED'}, ok=200)
call('POST', '/feedback/status', ta, body={'entryId': fb, 'status': 'CONFIRMED'}, ok=200)
code, detail = call('GET', '/feedback/details', tb, params={'entryid': fe}, ok=200)
detail = detail if isinstance(detail, dict) else {}
check((detail.get('entry') or {}).get('creatorId') == b, 'feedback entry carries the creator id')
check(all(x.get('authorId') for x in detail.get('comments', [])), 'feedback comments carry the author id')
before = detail.get('entry') or {}
check(before.get('canEdit') is True and before.get('editedAt') is None, 'feedback creator can edit, entry not edited yet')

# Edits: the creator and admins edit entries, never a seeded one; authors edit their own comments
edit_body = {'entryId': fe, 'type': 'FEATURE', 'title': 'Dunkler Kartenmodus', 'description': 'Die Karte auch dunkel, mit Nachtfarben',
             'tags': ['MAP', 'UI'], 'location': ' Karte '}
code, edited = call('POST', '/feedback/edit', tb, body=edit_body, ok=200)
edited = edited if isinstance(edited, dict) else {}
check(edited.get('editedAt') and edited.get('updatedAt', 0) > before.get('updatedAt', 0) and edited.get('activityAt') == before.get('activityAt'),
      'feedback edit sets editedAt and moves updatedAt, not activityAt')
check(edited.get('isPremium') is True, 'feedback edit without premium keeps the stored premium')
code, again = call('POST', '/feedback/edit', tb, body=edit_body, ok=200)
check(isinstance(again, dict) and again.get('editedAt') == edited.get('editedAt') and again.get('updatedAt') == edited.get('updatedAt'),
      'feedback edit without a change writes nothing')
code, unprem = call('POST', '/feedback/edit', tb, body={**edit_body, 'premium': False}, ok=200)
unprem = unprem if isinstance(unprem, dict) else {}
check(unprem.get('isPremium') is False and unprem.get('updatedAt', 0) > edited.get('updatedAt', 0)
      and unprem.get('editedAt', 0) > edited.get('editedAt', 0) and unprem.get('activityAt') == before.get('activityAt'),
      'feedback premium change alone is an edit: moves updatedAt and editedAt, not activityAt')
code, unprem2 = call('POST', '/feedback/edit', tb, body={**edit_body, 'premium': False}, ok=200)
check(isinstance(unprem2, dict) and unprem2.get('editedAt') == unprem.get('editedAt'), 'feedback edit with the stored premium writes nothing')
call('POST', '/feedback/edit', tc, body=edit_body, ok=404)
call('POST', '/feedback/edit', tb, body={**edit_body, 'title': 'ab'}, ok=400)
call('POST', '/feedback/edit', tb, body={**edit_body, 'entryId': 'nope'}, ok=400)
if seeded:
    call('POST', '/feedback/edit', ta, body={**edit_body, 'entryId': seeded[0]}, ok=403)
code, as_bug = call('POST', '/feedback/edit', ta, body={**edit_body, 'type': 'BUG', 'premium': True}, ok=200)
as_bug = as_bug if isinstance(as_bug, dict) else {}
check(as_bug.get('status') == 'OPEN' and as_bug.get('isPremium') is False and as_bug.get('notNeededCount') == 0
      and as_bug.get('upvotes') == edited.get('upvotes') and as_bug.get('downvotes') == edited.get('downvotes'),
      'feedback type change by an admin: start status, no premium, up/down votes kept')
code, as_feat = call('POST', '/feedback/edit', ta, body={**edit_body, 'premium': True}, ok=200)
check(isinstance(as_feat, dict) and as_feat.get('type') == 'FEATURE' and as_feat.get('isPremium') is True, 'feedback switch back to a feature sets premium again when sent')
as_feat = as_feat if isinstance(as_feat, dict) else {}
code, nodesc = call('POST', '/feedback/edit', ta, body={**edit_body, 'description': ''}, ok=200)
nodesc = nodesc if isinstance(nodesc, dict) else {}
check(nodesc.get('description') == '' and nodesc.get('editedAt', 0) > as_feat.get('editedAt', 0) and nodesc.get('activityAt') == as_feat.get('activityAt'),
      'feedback edit to an empty description is an edit: moves editedAt, not activityAt')
code, nodesc2 = call('POST', '/feedback/edit', ta, body={**edit_body, 'description': None}, ok=200)
check(isinstance(nodesc2, dict) and nodesc2.get('description') == '' and nodesc2.get('editedAt') == nodesc.get('editedAt'),
      'feedback edit from empty to missing description writes nothing')
code, ce = call('POST', '/feedback/editcomment', tc, body={'commentId': cm.get('id') if isinstance(cm, dict) else '0' * 24, 'text': ' Ja bitte, gern '}, ok=200)
check(isinstance(ce, dict) and ce.get('text') == 'Ja bitte, gern' and ce.get('editedAt') and ce.get('canEdit') is True, 'feedback comment edit by the author')
call('POST', '/feedback/editcomment', ta, body={'commentId': cm.get('id') if isinstance(cm, dict) else '0' * 24, 'text': 'Admin'}, ok=404)
call('POST', '/feedback/editcomment', tc, body={'commentId': '0' * 24, 'text': 'Weg'}, ok=404)
code, detail = call('GET', '/feedback/details', ta, params={'entryid': fe}, ok=200)
comments = detail.get('comments', []) if isinstance(detail, dict) else []
check(any(x.get('editedAt') and x.get('canEdit') is False for x in comments) and any(x.get('canEdit') is True for x in comments),
      'feedback details: comment editedAt, canEdit only on own comments')
call('DELETE', '/feedback/deletecomment', tc, params={'commentid': cm.get('id') if isinstance(cm, dict) else '0' * 24}, ok=200)
call('POST', '/feedback/sync', tb, body=[{'id': fe, 'timeStamp': '0'}], params={'page': 0, 'page_size': 400}, ok=200)

# Being done is the only status change that counts as news: it sets doneAt and moves activityAt
def set_status(entry_id, status):
    code, x = call('POST', '/feedback/status', ta, body={'entryId': entry_id, 'status': status}, ok=200)
    return x if isinstance(x, dict) else {}


fresh_rows = {x['id']: x for x in (fs.get('updatedEntries', []) if isinstance(fs, dict) else [])}
check(seeded and all('doneAt' in fresh_rows[i] and fresh_rows[i]['doneAt'] is None for i in seeded), 'seeded feedback entries: doneAt null')
for created, between, done in ((fn, ('PLANNED', 'REQUESTED'), 'IMPLEMENTED'), (fn2, ('CONFIRMED', 'OPEN'), 'FIXED')):
    created = created if isinstance(created, dict) else {}
    last = created
    check('doneAt' in created and created['doneAt'] is None, f'feedback {done}: a new entry has doneAt null')
    for status in between:
        x = set_status(created.get('id'), status)
        check(x.get('status') == status and x.get('updatedAt', 0) > last.get('updatedAt', 0) and x.get('activityAt') == created.get('activityAt') and x.get('doneAt') is None,
              f'feedback {status}: moves updatedAt, not activityAt, doneAt stays null')
        last = x
    x = set_status(created.get('id'), done)
    check(x.get('doneAt') and x['doneAt'] == x.get('activityAt') == x.get('updatedAt') and x['doneAt'] > last.get('updatedAt', 0), f'feedback {done}: doneAt and activityAt are the time of the change')
    again = set_status(created.get('id'), done)
    check(again.get('doneAt') == x.get('doneAt') and again.get('activityAt') == x.get('activityAt'), f'feedback {done} set again: doneAt and activityAt stay')
    code, y = call('POST', '/feedback/sync', td, body=[{'id': created.get('id'), 'timeStamp': str(last.get('updatedAt', 0))}], params={'page': 0, 'page_size': 400}, ok=200)
    synced = next((r for r in (y.get('updatedEntries', []) if isinstance(y, dict) else []) if r.get('id') == created.get('id')), {})
    check(synced.get('doneAt') == x.get('doneAt'), f'feedback {done}: the sync brings doneAt to a client with the older row')
    code, y = call('GET', '/feedback/details', td, params={'entryid': created.get('id')}, ok=200)
    check(isinstance(y, dict) and (y.get('entry') or {}).get('doneAt') == x.get('doneAt'), f'feedback {done}: details carry doneAt')
    back = set_status(created.get('id'), between[0])
    check('doneAt' in back and back['doneAt'] is None and back.get('activityAt') == x.get('activityAt'), f'feedback {done} taken back: doneAt null, activityAt stays')
    x2 = set_status(created.get('id'), done)
    check(x2.get('doneAt', 0) > x.get('doneAt', 0) and x2.get('activityAt') == x2.get('doneAt'), f'feedback {done} a second time: a new doneAt')
    edit = {'entryId': created.get('id'), 'type': created.get('type'), 'title': 'Erledigt', 'description': 'Text', 'tags': ['UI']}
    code, y = call('POST', '/feedback/edit', td, body=edit, ok=200)
    check(isinstance(y, dict) and y.get('doneAt') == x2.get('doneAt') and y.get('activityAt') == x2.get('activityAt'), f'feedback {done}: a text edit keeps doneAt')
    code, y = call('POST', '/feedback/edit', td, body={**edit, 'type': 'BUG' if created.get('type') == 'FEATURE' else 'FEATURE'}, ok=200)
    check(isinstance(y, dict) and 'doneAt' in y and y['doneAt'] is None and y.get('activityAt') == x2.get('activityAt'), f'feedback {done}: a changed type clears doneAt')

# ─── Announcements ────────────────────────────────────────────────────────────
texts = {lang: {'title': f'Neu ({lang})', 'body': f'Text ({lang})'} for lang in ('german', 'austrian', 'english', 'italian')}
code, an = call('POST', '/announcements/admin/create', ta, body={'id': None, **texts, 'expiresAt': NOW + 7 * DAY, 'platforms': ['ANDROID', 'IOS', 'DESKTOP']}, ok=200)
an_id = an.get('id') if isinstance(an, dict) else 1
call('POST', '/announcements/admin/update', ta, body={'id': an_id, **texts, 'german': {'title': 'Neu (geändert)', 'body': 'Mehr Text'}, 'expiresAt': NOW + 8 * DAY}, ok=200)
code, listed = call('GET', '/announcements/admin/list', ta, ok=200)
check(isinstance(listed, list) and any(x.get('creatorId') == a for x in listed), 'admin announcement list carries the creator id')
code, latest = call('GET', '/announcements/latest', tb, ok=200)
shown = (latest or {}).get('announcement') if isinstance(latest, dict) else None
check(shown is None or shown.get('creatorId', 'missing') is None, 'latest announcement hides the creator')

# Per platform: dave has an Android phone, bob an iPhone, carol a Mac; a browser login has no device session
EVERY_PLATFORM = ['ANDROID', 'IOS', 'DESKTOP']
tweb = login('dave', 'Browser', 'WEB')['accessToken']


def announce(expect, label, ann_id=None, **platforms):
    """Creates (or edits) an announcement and checks the platforms of the reply."""
    route = '/announcements/admin/create' if ann_id is None else '/announcements/admin/update'
    code, x = call('POST', route, ta, body={'id': ann_id, **texts, 'expiresAt': NOW + 7 * DAY, **platforms}, ok=200)
    x = x if isinstance(x, dict) else {}
    check(x.get('platforms') == expect, f'announcement {label}: platforms {x.get("platforms")}')
    return x.get('id')


def sees(android, iphone, mac, browser, label):
    got = []
    for tok in (td, tb, tc, tweb):
        code, x = call('GET', '/announcements/latest', tok, ok=200)
        got.append(((x if isinstance(x, dict) else {}).get('announcement') or {}).get('id'))
    check(got == [android, iphone, mac, browser], f'latest announcement, {label}: Android, iPhone, Mac, browser get {got}')


an_all = announce(EVERY_PLATFORM, 'without platforms')
sees(an_all, an_all, an_all, an_all, 'for everyone')
an_some = announce(['ANDROID'], 'Android only, sent twice', platforms=['ANDROID', 'ANDROID'])
sees(an_some, an_all, an_all, an_all, 'Android only, the others keep the older one')
announce(['IOS', 'DESKTOP'], 'edited to Desktop and iOS', ann_id=an_some, platforms=['DESKTOP', 'IOS'])
sees(an_all, an_some, an_some, an_all, 'edited to Desktop and iOS')
# Stored before the field existed: for everyone
mongo(f'db.announcements.updateOne({{_id: {an_some}}}, {{$unset: {{platforms: 1}}}})')
sees(an_some, an_some, an_some, an_some, 'stored without platforms')
code, listed = call('GET', '/announcements/admin/list', ta, ok=200)
check(isinstance(listed, list) and [x.get('platforms') for x in listed if x.get('id') == an_some] == [EVERY_PLATFORM], 'admin list: stored without platforms answers all three')
# One dismissal number per account: the newer one takes the older one with it
call('POST', '/users/settings', tb, body={'seen': {'lastDismissedAnnouncementId': an_some}}, ok=200)
sees(an_some, None, an_some, an_some, 'bob dismissed it')
call('POST', '/users/settings', tc, body={'seen': {'lastDismissedAnnouncementId': an_all}}, ok=200)
sees(an_some, None, an_some, an_some, 'carol dismissed the older one')
call('POST', '/users/settings', tc, body={'seen': {'lastDismissedAnnouncementId': an_some}}, ok=200)
sees(an_some, None, None, an_some, 'carol dismissed both (seen block)')
for x in (an_some, an_all):
    call('DELETE', '/announcements/admin/delete', ta, params={'id': x}, ok=200)

# ─── Games ────────────────────────────────────────────────────────────────────
games = enum_entries('games/model/Game.kt', 'Game')
difficulties = enum_entries('games/model/Difficulty.kt', 'Difficulty') if os.path.exists(os.path.join(SRC, 'games/model/Difficulty.kt')) else ['MEDIUM']
periods = enum_entries('games/model/LeaderboardPeriod.kt', 'LeaderboardPeriod')
for game in games:
    call('POST', '/games/upsert', tb, body={'gameId': game, 'difficulty': 'MEDIUM', 'score': 120, 'timeMillis': 61_000})
    call('POST', '/games/upsertbatch', ta, body={'gameId': game, 'difficulty': 'HIGH', 'scores': [{'userId': a, 'score': 30, 'timeMillis': 0}, {'userId': b, 'score': 25, 'timeMillis': 0}]})
    for period in periods:
        call('GET', '/games/highscores', ta, params={'gameid': game, 'difficulty': difficulties[0], 'period': period}, ok=200)
for period in periods:
    call('GET', '/games/globalranking', ta, params={'period': period}, ok=200)
_, live = call('GET', '/games/live/overview', ta, ok=200)
check(live == {'playersOnline': 0, 'openLobbies': 0, 'runningMatches': 0}, f'live games overview: nobody plays yet ({live})')
# Edge cases: unknown ids, every score bound, batch rules, ascending boards, summed wins
def score(tok, game, value, millis=60_000, difficulty='LOW', ok=200):
    return call('POST', '/games/upsert', tok, body={'gameId': game, 'difficulty': difficulty, 'score': value, 'timeMillis': millis}, ok=ok)[1]


def batch(tok, game, scores, difficulty='LOW', ok=200):
    return call('POST', '/games/upsertbatch', tok, body={'gameId': game, 'difficulty': difficulty, 'scores': scores}, ok=ok)[1]


def board(game, difficulty='LOW', period='ALL_TIME'):
    code, x = call('GET', '/games/highscores', ta, params={'gameid': game, 'difficulty': difficulty, 'period': period}, ok=200)
    return [(e.get('userId'), e.get('score')) for e in x.get('entries', [])] if isinstance(x, dict) else x


rejected_for(score(ta, 'PACMAN', 1, ok=400), 'Unknown game id', 'score of an unknown game')
rejected_for(score(ta, 'TETRIS', 1, difficulty='NIGHTMARE', ok=400), 'Unknown difficulty', 'score with an unknown difficulty')
rejected_for(score(ta, 'TETRIS', -1, ok=400), 'Score must not be negative', 'negative score')
score(ta, 'TETRIS', 1, millis=-1, ok=400)
for game, value, millis, why in [('WORDLE', 4, 1000, 'cannot be below 5'), ('WORDLE', 31, 1000, 'cannot exceed 30'),
                                 ('SCHNEAGG_RODEO', 201, 3000, 'points per second'), ('SCHNEAGG_RODEO', 500_001, 10**9, 'cannot exceed 500000'),
                                 ('SNAIL_RUSH', 1801, 3000, 'points per second'), ('SNAIL_RUSH', 2_000_001, 10**9, 'cannot exceed 2000000'),
                                 ('UNDERCOVER', 0, 1000, 'positive number of wins'), ('UNDERCOVER', 2, 1000, 'cannot exceed 1'),
                                 ('JASS_COUNTER', 0, 0, 'positive number of wins'), ('JASS_COUNTER', 2, 0, 'cannot exceed 1'),
                                 ('YATZI', 1001, 1000, 'cannot exceed 1000'),
                                 ('HONEYCOMB', 1, 60_000, 'cannot exceed 0'), ('HONEYCOMB', 0, 4_999, 'cannot be below 5000 ms')]:
    rejected_for(score(ta, game, value, millis, ok=400), why, f'{game} score {value}')
check(isinstance(score(ta, 'SCHNEAGG_RODEO', 200, 3000), dict), 'rodeo: exactly the points per second of the run (plus a second of grace) pass')
call('GET', '/games/highscores', ta, params={'gameid': 'TETRIS', 'difficulty': 'LOW', 'period': 'FOREVER'}, ok=400)
call('GET', '/games/globalranking', ta, params={'period': 'FOREVER'}, ok=400)
# WORDLE ranks ascending: fewer letters win, the floor and the ceiling are enforced above
score(ta, 'WORDLE', 9, 50_000)
score(tb, 'WORDLE', 5, 90_000)
wordle = board('WORDLE')
check(wordle[:2] == [(b, 5), (a, 9)] if isinstance(wordle, list) else False, f'WORDLE board: fewer letters first: {wordle}')
# SNAIL_RUSH: more points win, the shorter run ranks equal points; exactly the rate of the run passes
score(ta, 'SNAIL_RUSH', 1800, 3000, difficulty='MEDIUM')
score(tb, 'SNAIL_RUSH', 1800, 60_000, difficulty='MEDIUM')
score(tc, 'SNAIL_RUSH', 5000, 90_000, difficulty='MEDIUM')
snail = board('SNAIL_RUSH', difficulty='MEDIUM')
check(snail[:3] == [(c, 5000), (a, 1800), (b, 1800)] if isinstance(snail, list) else False, f'SNAIL_RUSH board: points, then the shorter run: {snail}')
rejected_for(batch(ta, 'SNAIL_RUSH', [{'userId': b, 'score': 1, 'timeMillis': 1000}], ok=400), 'Batch submission is not allowed', 'SNAIL_RUSH: no friend scores')
# HONEYCOMB: score always 0, only the time ranks (lower wins); exactly the floor passes
score(ta, 'HONEYCOMB', 0, 90_000)
score(tb, 'HONEYCOMB', 0, 5_000)
honeycomb = board('HONEYCOMB')
check(honeycomb[:2] == [(b, 0), (a, 0)] if isinstance(honeycomb, list) else False, f'HONEYCOMB board: faster time first: {honeycomb}')
# Win-counting games sum the wins of every submission
for _ in range(3):
    score(tc, 'TIC_TAC_TOE', 2, 10_000)
ttt = dict(board('TIC_TAC_TOE')) if isinstance(board('TIC_TAC_TOE'), list) else {}
check(ttt.get(c) == 6, f'TIC_TAC_TOE: wins are summed per user: {ttt}')
# JASS_COUNTER: the winning team (requester and a friend) gets one win each per upload, summed on the board
for _ in range(2):
    batch(ta, 'JASS_COUNTER', [{'userId': a, 'score': 1, 'timeMillis': 0}, {'userId': b, 'score': 1, 'timeMillis': 0}], difficulty='MEDIUM')
jass = board('JASS_COUNTER', difficulty='MEDIUM')
jass = dict(jass) if isinstance(jass, list) else {}
check(jass.get(a) == 2 and jass.get(b) == 2, f'JASS_COUNTER: team wins are summed per user: {jass}')
rejected_for(batch(ta, 'TETRIS', [{'userId': a, 'score': 1, 'timeMillis': 0}], ok=400), 'Batch submission is not allowed', 'batch for a ranked game')
rejected_for(batch(ta, 'YATZI', [{'userId': a, 'score': 1, 'timeMillis': 0}, {'userId': a, 'score': 2, 'timeMillis': 0}], ok=400),
             'only appear once', 'batch with a player twice')
rejected_for(batch(ta, 'YATZI', [{'userId': f, 'score': 1, 'timeMillis': 0}], ok=403), 'yourself and your friends', 'batch for a stranger')
rejected_for(batch(ta, 'YATZI', [{'userId': e, 'score': 1, 'timeMillis': 0}], ok=403), 'yourself and your friends', 'batch for a pending requester')
batch(ta, 'YATZI', [], ok=400)
batch(ta, 'YATZI', [{'userId': 'nope', 'score': 1, 'timeMillis': 0}], ok=400)
rejected_for(batch(ta, 'YATZI', [{'userId': b, 'score': 1001, 'timeMillis': 0}], ok=400), 'cannot exceed 1000', 'batch score over the ceiling')
saved_batch = batch(ta, 'SCHNEAGG_RODEO', [{'userId': a, 'score': 100, 'timeMillis': 5000}, {'userId': b, 'score': 100, 'timeMillis': 5000}])
check(isinstance(saved_batch, list) and len(saved_batch) == 2, 'rodeo batch: a friend riding along gets the score too')
call('GET', '/recap', ta)
call('GET', '/recap', ta, params={'year': 2026})

# ─── Tags ──────────────────────────────────────────────────────────────────
# Catalog sync and create, own tags, privacy on every way to them, the tag filter of the
# friend search, event tags, the tag push, the EventType migration and the admin cleanup.
print('\n== Tags')


def catalog(tok, since=0, page_size=500):
    return version_sync('/tags/sync', tok, since, page_size)


def fcm_attempts():
    return len(re.findall(r'send_fcm_unexpected', open(LOG, errors='ignore').read()))


def hob(tag_id, level, note=None, fav=False):
    return {'tagId': tag_id, 'level': level, 'note': note, 'favourite': fav}


def set_tags(tok, tags, ok=200, why=None):
    code, body = call('POST', '/tags/mine', tok, body={'tags': tags}, ok=ok)
    if why:
        rejected_for(body, why, 'own tags')
    return body


def core(tags):
    """Only the fields hob() sets, for comparing rows that also carry partnerId / linkedTagIds / expiresAt."""
    keep = ('tagId', 'level', 'note', 'favourite')
    return [{k: t.get(k) for k in keep} for t in tags] if isinstance(tags, list) else tags


def ids_of(tags):
    return [h.get('tagId') for h in tags] if isinstance(tags, list) else tags


def popup(tok, user_id):
    code, body = call('GET', '/tags/user/{id}', tok, vars={'id': user_id}, ok=200)
    return ids_of(body.get('tags')) if isinstance(body, dict) else 'error'


def sync_row(tok, user_id):
    code, body = call('POST', '/users/sync', tok, body=[], ok=200)
    rows = body.get('updatedUsers', []) if isinstance(body, dict) else []
    return next((r for r in rows if r.get('id') == user_id), None)


def sync_tags(tok, user_id):
    row = sync_row(tok, user_id)
    return ids_of(row.get('tags', 'missing')) if row else 'no row'


def found_by_tag(tok, tag_ids, term=None, ok=200):
    params = [('tagids', x) for x in tag_ids] + ([('searchterm', term)] if term else [])
    code, body = call('GET', '/users/availableusers', tok, params=params, ok=ok)
    return body if isinstance(body, list) else []


def user_updated_at(user_id):
    return mongo(f"print(Number(db.users.findOne({{_id: ObjectId('{user_id}')}}).updatedAt.epochSeconds))")


# Catalog: the seed, its flags and its creator; paging, the watermark and a client ahead of the server
entries, tombstones, v0, pages = catalog(ta, page_size=50)
by_id = {x['id']: x for x in entries}
cats = [x for x in entries if x.get('parentId') is None]
seed_tags = [x['id'] for x in entries if x.get('parentId') is not None]
check(len(cats) == 20 and len(seed_tags) == 156 and pages == 4 and not tombstones,
      f'catalog first sync: 20 groups and 156 tags in 4 pages of 50, no tombstones: {len(cats)}, {len(seed_tags)}, {pages}, {len(tombstones)}')
check({x['id'] for x in cats if x['group'].get('forProfile') is False} == {'trip'}, 'catalog: only trip is event-only')
FIXED_GROUPS = {'relationship', 'looking-for', 'gender'}
PROFILE_GROUPS = [x['id'] for x in cats if x['group'].get('forProfile')]
vis_all = lambda v: {g: v for g in PROFILE_GROUPS}
check(all(x['group'].get('forEvents') is (x['id'] not in FIXED_GROUPS) for x in cats) and all(by_id[h].get('group') is None for h in seed_tags),
      'catalog: the flags sit on categories only')
check(by_id.get('football', {}).get('nameDe') == 'Fußball' and by_id['football'].get('nameIt') == 'Calcio' and by_id['football'].get('nameDeAt') == 'Fuaßball',
      f'catalog: seed names in all four languages: {by_id.get("football")}')
# Stored before this start without all names (OLD_TAGS_JS in run.sh), at the versions 1 to 3
old_tags = {x: [by_id.get(x, {}).get(k) for k in ('nameDe', 'nameIt', 'nameDeAt')] for x in ('chess', 'aquariums', 'beekeeping')}
check(old_tags == {'chess': ['Schach', 'Scacchi', 'Schach'], 'aquariums': ['Aquarien', 'Acquariofilia', None], 'beekeeping': ['Imkern', 'Apicoltura', 'Bienla']},
      f'startup fills the missing names of stored tags, set names and a renamed tag stay: {old_tags}')
since_old = {x['id'] for x in catalog(ta, since=3)[0]}
check({'chess', 'beekeeping'} <= since_old and 'aquariums' not in since_old, 'the filled tags have new versions (a client that has the old ones gets them), the renamed one keeps its version')
# Stored before this start with the fields of the old addressing (OLD_MESSAGES_JS in run.sh)
old_message = mongo("var m = db.messages.findOne({_id: ObjectId('0000000000000000000000c1')}); print(JSON.stringify(m && [m.content, ['receiverId', 'groupMessage', 'legacySenderId'].filter(f => f in m)]))").strip()
left_over = mongo("print(db.messages.countDocuments({$or: [{receiverId: {$exists: true}}, {groupMessage: {$exists: true}}, {legacySenderId: {$exists: true}}]}))").strip()
check(old_message == '["alte Felder",[]]' and left_over == '0', f'startup removes the old message fields and keeps the message: {old_message}, {left_over} left')
check(by_id.get('gender', {}).get('group', {}).get('defaultVisibility') == 'FRIENDS_AND_GROUPS', f'catalog: gender is limited to friends and groups by default: {by_id.get("gender")}')
check(by_id.get('beer', {}).get('parentId') == 'food' and by_id.get('horse-riding', {}).get('parentId') == 'animals', 'catalog: the beer and horse-riding tags exist')
SPORT_BRANCHES = {'ball-sports', 'winter-sports', 'water-sports', 'mountain-sports', 'fitness-endurance', 'cycling'}
with_children = {x.get('parentId') for x in entries}
branches = {h for h in seed_tags if h in with_children}
check({x['id'] for x in entries if x.get('parentId') == 'sport'} == SPORT_BRANCHES
      and branches == SPORT_BRANCHES | {'motorcycling', 'making-music', 'trades'}
      and by_id.get('skiing', {}).get('parentId') == 'winter-sports' and by_id.get('hiking', {}).get('parentId') == 'outdoor'
      and all(by_id[b].get('group') is None and by_id[by_id[b]['parentId']].get('parentId') is None for b in branches),
      f'catalog: Sport has only its 6 branches, motor, music and work one each, nothing deeper than group -> branch -> tag: {sorted(branches)}')
seeded_by_a = mongo(f"print(db.tags.countDocuments({{createdBy: ObjectId('{a}')}}))").strip()
check(seeded_by_a == '173', f'catalog seed: createdBy is the testaccount (no admin at startup), the 3 entries stored before keep theirs: {seeded_by_a}')
check(mongo("print(typeof db.tags.findOne({_id: 'football'})._id)") == 'string', 'catalog: slug id stored as a string')
code, body = call('GET', '/tags/sync', tb, params={'since': v0}, ok=200)
check(isinstance(body, dict) and body.get('updatedEntries') == [] and body.get('newVersion') == v0 and body.get('moreEntries') is False,
      f'catalog sync at the newest version: nothing new: {str(body)[:120]}')
code, body = call('GET', '/tags/sync', tb, params={'since': v0 + 1000}, ok=200)
check(isinstance(body, dict) and len(body.get('updatedEntries', [])) == 176 and body.get('newVersion') == v0,
      'catalog sync ahead of the server (database reset): full resync')
call('GET', '/tags/sync', tb, params={'since': -1}, ok=400)
call('GET', '/tags/sync', tb, params={'page_size': 0}, ok=400)
call('GET', '/tags/sync', ok=(401, 403))

# Create: an ObjectId-hex id, the broadcast, the delta, an existing name, every rejection, the daily limit
ws_b = WS(tb)
time.sleep(.4)
ws_b.messages.clear()
code, created = call('POST', '/tags/create', tc, body={'parentId': 'motor', 'nameEn': '  Sidecar ', 'nameDe': 'Beiwagen',
                                                          'nameIt': 'Motocarrozzetta', 'nameDeAt': 'Biwaga'}, ok=200)
sm = created.get('id', 'none') if isinstance(created, dict) else 'none'
check(re.fullmatch(r'[0-9a-f]{24}', sm) is not None and created.get('nameEn') == 'Sidecar' and created.get('parentId') == 'motor'
      and created.get('group') is None and created.get('nameDeAt') == 'Biwaga', f'create tag: ObjectId-hex id, trimmed names: {created}')
check(mongo(f"print(typeof db.tags.findOne({{_id: '{sm}'}})._id)") == 'string', 'created tag: hex id stored as a string, not an ObjectId')
time.sleep(.6)
changes = [m for m in ws_b.messages if m.get('_class') == 'tagcatalogchange']
check(bool(changes) and changes[-1].get('newVersion', 0) > v0, f'create tag: tagcatalogchange to every session: {changes}')
new, _, v1, _ = catalog(tb, since=v0)
check([x['id'] for x in new] == [sm] and v1 > v0, f'catalog delta: only the new tag: {[x["id"] for x in new]}')
code, again = call('POST', '/tags/create', td, body={'parentId': 'other', 'nameEn': 'SIDECAR'}, ok=200)
check(isinstance(again, dict) and again.get('id') == sm, 'create with an existing name (other case): the existing tag comes back')
code, again = call('POST', '/tags/create', td, body={'parentId': 'sport', 'nameEn': 'Soccer', 'nameDe': 'fußball'}, ok=200)
check(isinstance(again, dict) and again.get('id') == 'football', 'create with the German name of a tag: that tag comes back')
code, jump = call('POST', '/tags/create', td, body={'parentId': 'winter-sports', 'nameEn': 'Ski jumping', 'nameDe': 'Skispringen'}, ok=200)
check(isinstance(jump, dict) and jump.get('parentId') == 'winter-sports', f'create tag below a branch (2026-12-06): {jump}')
NOT_HERE = "Tags can't be created here"
for body, why in [({'parentId': 'trip', 'nameEn': 'Rave'}, NOT_HERE), ({'parentId': 'football', 'nameEn': 'Futsal'}, NOT_HERE),
                  ({'parentId': 'hiking', 'nameEn': 'Klettersteig'}, NOT_HERE),
                  ({'parentId': 'nope', 'nameEn': 'Nix'}, NOT_HERE), ({'parentId': 'gender', 'nameEn': 'Divers'}, NOT_HERE),
                  ({'parentId': 'relationship', 'nameEn': 'Offen'}, NOT_HERE), ({'parentId': 'looking-for', 'nameEn': 'Babysitter'}, NOT_HERE),
                  ({'parentId': 'single', 'nameEn': 'Frisch getrennt'}, NOT_HERE), ({'parentId': 'other', 'nameEn': '   '}, 'Name required'),
                  ({'parentId': 'other', 'nameEn': 'x' * 41}, 'Name too long'), ({'parentId': 'other', 'nameEn': 'Zwei\nZeilen'}, 'Name must be one line'),
                  ({'parentId': 'other', 'nameEn': 'Yodeling', 'nameDeAt': 'Jodla'}, 'Austrian name needs a German name')]:
    code, rejected = call('POST', '/tags/create', td, body=body, ok=400)
    rejected_for(rejected, why, 'create tag')
by_frank = []
for i in range(30):
    code, x = call('POST', '/tags/create', tf, body={'parentId': 'other', 'nameEn': f'Testtag {i}'}, ok=200)
    by_frank.append(x.get('id') if isinstance(x, dict) else None)
code, rejected = call('POST', '/tags/create', tf, body={'parentId': 'other', 'nameEn': 'Testtag 30'}, ok=429)
rejected_for(rejected, 'Too many new tags today', 'create tag: the 31st of the day')
code, x = call('POST', '/tags/create', tf, body={'parentId': 'other', 'nameEn': 'testtag 3'}, ok=200)
check(isinstance(x, dict) and x.get('id') == by_frank[3], 'over the daily limit an existing name still comes back')
set_role = lambda user_id, role: mongo(f"db.users.updateOne({{_id: ObjectId('{user_id}')}}, {{$set: {{role: '{role}'}}}})")
set_role(f, 'ADMIN')
call('POST', '/tags/create', tf, body={'parentId': 'other', 'nameEn': 'Testtag 30'}, ok=200)    # admins have no daily limit
set_role(f, 'USER')
# The testaccount is the creator of the seed entries, created at this start: they do not count for its limit
set_role(a, 'USER')
call('POST', '/tags/create', ta, body={'parentId': 'other', 'nameEn': 'Seed creator tag'}, ok=200)
set_role(a, 'ADMIN')

# Own tags: stored trimmed, out over the socket, every limit, the catalog check, no-op
ws_a = WS(ta)
time.sleep(.4)
ws_a.messages.clear()
stored = set_tags(tc, [hob('motorcycling', 'PRO', '  nur Supermoto, keine Harleys  ', True), hob('beer', 'BEGINNER', '   ')])
check(core(stored) == [hob('motorcycling', 'PRO', 'nur Supermoto, keine Harleys', True), hob('beer', 'BEGINNER')], f'own tags: trimmed note, blank note null: {stored}')
time.sleep(.6)
rows = [m['user'] for m in ws_a.messages if m.get('_class') == 'userchange' and (m.get('user') or {}).get('id') == c]
check(bool(rows) and ids_of(rows[-1].get('tags')) == ['motorcycling', 'beer'], 'own tags: the friend gets them with userchange')
own = sync_row(tc, c) or {}
check(own.get('tags') == stored and isinstance(own.get('settings', {}).get('tagVisibility'), dict) and own.get('settings', {}).get('publicEventPush') == 'ALL',
      f'own row: tags and both tag settings: {str(own)[:200]}')
def tag_group_of(tag_id):
    entry = by_id.get(tag_id)
    while entry and entry.get('parentId'):
        entry = by_id.get(entry['parentId'])
    return entry


# Only tags of normal groups with levels (fixed groups allow one tag / no level)
choice = [t for t in seed_tags if (tag_group_of(t) or {}).get('group', {}).get('kind') == 'NORMAL'] + by_frank
set_tags(td, [hob(h, 'INTERESTED') for h in choice[:121]], 400, 'Too many tags')
set_tags(td, [hob(h, 'INTERESTED', fav=True) for h in choice[:11]], 400, 'Too many favourites')
set_tags(td, [hob('cars', 'PRO'), hob('cars', 'BEGINNER')], 400, 'Duplicate tag')
set_tags(td, [hob('cars', 'PRO', 'x' * 201)], 400, 'Invalid note')
set_tags(td, [hob('sport', 'PRO')], 409, 'Catalog outdated')
set_tags(td, [hob('nope', 'PRO')], 409, 'Catalog outdated')
call('POST', '/tags/mine', td, body={'tags': [{'tagId': 'cars', 'level': 'GURU', 'note': None, 'favourite': False}]}, ok=400)
full = set_tags(td, [hob(h, 'INTERESTED', fav=i < 10) for i, h in enumerate(choice[:120])])
check(isinstance(full, list) and len(full) == 120, '120 tags with 10 favourites pass')
dave_tags = [hob('cars', 'BEGINNER'), hob('hiking', 'ADVANCED', 'Gerne Gipfel')]
set_tags(td, dave_tags)
before = user_updated_at(d)
time.sleep(1.1)
set_tags(td, dave_tags)
check(user_updated_at(d) == before, 'own tags sent unchanged: no new updatedAt')
set_tags(ta, [hob('motorcycling', 'ADVANCED')])
set_tags(tb, [hob('motorcycling', 'PRO')])
set_tags(te, [hob(sm, 'INTERESTED')])
call('POST', '/users/settings', tc, body={'tagVisibility': {'sport': 'EVERYONE'}}, ok=400)

# Privacy of carol's tags: alice is a friend, frank shares a group with her (made here), erin shares nothing
mp = multipart([('name', 'Tag-Gruppe', None, None), ('memberlist', f'{c},{f}', None, None), ('description', '', None, None),
                ('profilepic', PNG, 'g.png', 'image/png'), ('membersCanAdd', 'false', None, None)])
code, tag_group = call('POST', '/chats/create', tb, data=mp[0], ctype=mp[1], ok=200)
carol = ['motorcycling', 'beer']
for vis, group_sees, stranger_sees in [('PUBLIC', True, True), ('FRIENDS_AND_GROUPS', True, False), ('FRIENDS', False, False)]:
    call('POST', '/users/settings', tc, body={'tagVisibility': vis_all(vis)}, ok=200)
    check(popup(tf, c) == (carol if group_sees else []), f'{vis}: popup of a group co-member')
    check(popup(te, c) == (carol if stranger_sees else []), f'{vis}: popup of a stranger')
    check(popup(ta, c) == carol and sync_tags(ta, c) == carol, f'{vis}: a friend always sees them (popup, sync row)')
    check((c in [u.get('id') for u in found_by_tag(tf, ['motor'])]) == group_sees, f'{vis}: tag search of a group co-member')
    check((c in [u.get('id') for u in found_by_tag(te, ['motor'])]) == stranger_sees, f'{vis}: tag search of a stranger')
    plain = next((u for u in found_by_tag(te, []) if u.get('id') == c), {})
    check(ids_of(plain.get('tags')) == (carol if stranger_sees else []), f'{vis}: unfiltered search of a stranger: {plain}')
call('POST', '/users/settings', tc, body={'tagVisibility': vis_all('PUBLIC')}, ok=200)
# Pending erin -> alice: the receiver always sees the sender's, the sender only what the receiver allows
call('POST', '/users/settings', ta, body={'tagVisibility': vis_all('FRIENDS')}, ok=200)
check(sync_tags(te, a) == [], 'pending sender: receiver hides them with FRIENDS')
ws_a.messages.clear()
call('POST', '/users/settings', te, body={'tagVisibility': vis_all('FRIENDS')}, ok=200)
time.sleep(.6)
rows = [m['user'] for m in ws_a.messages if m.get('_class') == 'userchange' and (m.get('user') or {}).get('id') == e]
check(sync_tags(ta, e) == [sm] and bool(rows) and ids_of(rows[-1].get('tags')) == [sm],
      'pending receiver sees the sender\'s tags with FRIENDS (sync row and userchange)')
call('POST', '/users/settings', ta, body={'tagVisibility': vis_all('PUBLIC')}, ok=200)
check(sync_tags(te, a) == ['motorcycling'], 'pending sender: receiver shows them with PUBLIC')
call('POST', '/users/settings', te, body={'tagVisibility': vis_all('PUBLIC')}, ok=200)
call('GET', '/tags/user/{id}', ta, vars={'id': 'nope'}, ok=400)
call('GET', '/tags/user/{id}', ta, vars={'id': '0' * 24}, ok=404)

# Tag filter of the friend search (frank's pool: everyone but bob)
res = found_by_tag(tf, ['motor'])
ids = [u.get('id') for u in res]
check(c in ids and d in ids and e in ids and a in ids and ids[0] == c,
      f'tag search: a category finds every tag below it, the starred match first: {ids}')
row = next((u for u in res if u.get('id') == c), {})
check(ids_of(row.get('tags')) == carol and 'commonFriendCount' in row and 'profilePicUpdatedAt' in row, f'tag search result fields: {row}')
check(b not in ids and f not in ids, 'tag search: never yourself or someone with a friendship row')
check([u.get('id') for u in found_by_tag(tf, ['motor'], term='car')] == [c], 'tag filter and username term together')
check([u.get('id') for u in found_by_tag(tf, ['beer'])] == [c], 'tag search by one tag')
check(found_by_tag(tf, ['nope']) == [], 'tag search with unknown ids only: empty')
found_by_tag(tf, [f'x{i}' for i in range(21)], ok=400)
check(all('tags' in u for u in found_by_tag(tf, [])), 'search without a tag filter: every result carries tags')

# Group rules: relationship (partner), looking for (linked tags, 30-day expiry, renew), gender, levels,
# visibility per group and the AND search across groups. alice and carol are friends, frank shares a
# group with carol, erin shares nothing with her. Tags and settings of everyone are restored at the end.
def own_tags(tok, user_id):
    row = sync_row(tok, user_id) or {}
    return [{k: v for k, v in t.items() if k != 'expiresAt'} for t in row.get('tags') or []]


def tag_of(tags, tag_id):
    return next((t for t in tags if t.get('tagId') == tag_id), None) if isinstance(tags, list) else None


def popup_tags(tok, user_id):
    code, body = call('GET', '/tags/user/{id}', tok, vars={'id': user_id}, ok=200)
    return body.get('tags') if isinstance(body, dict) else []


def expire(user_id, tag_id):
    mongo(f"db.users.updateOne({{_id: ObjectId('{user_id}'), 'tags.tagId': '{tag_id}'}}, "
          f"{{$set: {{'tags.$.expiresAt': {{epochSeconds: NumberLong(1000), nanosecondsOfSecond: 0}}}}}})")


lf = lambda tag_id, links=(), renew=False: {'tagId': tag_id, 'linkedTagIds': list(links), 'renew': renew}
saved = {u: own_tags(tok, u) for u, tok in ((a, ta), (c, tc), (e, te), (f, tf))}
for tok in (ta, tc, te):
    call('POST', '/users/settings', tok, body={'tagVisibility': {}}, ok=200)
check(isinstance(by_id.get('gender'), dict) and by_id['gender']['group'] == {'kind': 'GENDER', 'selection': 'ONE', 'levels': False, 'userCreatable': False,
      'defaultVisibility': 'FRIENDS_AND_GROUPS', 'forProfile': True, 'forEvents': False}, f'catalog: gender group rules: {by_id.get("gender")}')
check(by_id.get('relationship', {}).get('group', {}).get('defaultVisibility') == 'FRIENDS'
      and by_id.get('looking-for', {}).get('group', {}).get('selection') == 'MANY'
      and by_id.get('looking-for', {}).get('group', {}).get('defaultVisibility') == 'FRIENDS_AND_GROUPS'
      and by_id.get('languages', {}).get('group', {}).get('levels') is True and by_id.get('languages', {}).get('parentId') is None
      and {x['id'] for x in entries if x.get('parentId') == 'gender'} == {'male', 'female', 'non-binary'}
      and by_id.get('looking-for', {}).get('nameDe') == 'Ich suche', 'catalog: relationship, looking for, languages and gender seeded with their rules')
check(by_id.get('partner', {}).get('parentId') == 'looking-for' and by_id.get('date', {}).get('parentId') == 'looking-for' and 'love' not in by_id,
      'catalog: partner and date are looking-for entries, no love group (2026-12-06)')

# Every rule of /tags/mine, each on top of carol's normal tags
base_c = saved[c]
for extra, status, why in [
    ([{'tagId': 'single'}, {'tagId': 'married'}], 400, 'Only one tag allowed in group'),
    ([{'tagId': 'male'}, {'tagId': 'female'}], 400, 'Only one tag allowed in group'),
    ([{'tagId': 'single', 'level': 'PRO'}], 400, 'Invalid level'),
    ([{'tagId': 'english'}], 400, 'Invalid level'),
    ([{'tagId': 'single', 'favourite': True}], 400, 'Invalid favourite'),
    ([{'tagId': 'sports-partner', 'favourite': True}], 400, 'Invalid favourite'),
    ([{'tagId': 'female', 'note': 'x'}], 400, 'Invalid note'),
    ([{'tagId': 'single', 'note': 'n' * 201}], 400, 'Invalid note'),
    ([{'tagId': 'english', 'level': 'PRO', 'partnerId': a}], 400, 'Invalid partner'),
    ([{'tagId': 'single', 'partnerId': c}], 400, 'Invalid partner'),
    ([{'tagId': 'single', 'partnerId': 'nope'}], 400, 'Invalid partner'),
    ([{'tagId': 'single', 'partnerId': f}], 409, 'Partner must be a friend'),
    ([{'tagId': 'single', 'partnerId': e}], 409, 'Partner must be a friend'),
    ([{'tagId': 'single', 'partnerId': '0' * 24}], 409, 'Partner must be a friend'),
    ([{'tagId': 'english', 'level': 'PRO', 'linkedTagIds': ['skiing']}], 400, 'Invalid linked tag'),
    ([lf('sports-partner', ['skiing', 'hiking', 'climbing', 'cars', 'beer', 'female'])], 400, 'Invalid linked tag'),
    ([lf('sports-partner', ['skiing', 'skiing'])], 400, 'Invalid linked tag'),
    ([lf('sports-partner', ['single'])], 400, 'Invalid linked tag'),
    ([lf('sports-partner', ['new-friends'])], 400, 'Invalid linked tag'),
    ([lf('sports-partner', ['sport'])], 400, 'Invalid linked tag'),
    ([lf('sports-partner', ['trip'])], 400, 'Invalid linked tag'),
    ([lf('sports-partner', ['nope'])], 409, 'Catalog outdated'),
    ([{'tagId': 'relationship'}], 409, 'Catalog outdated'),
    ([{'tagId': 'trip', 'level': 'PRO'}], 409, 'Catalog outdated'),
    ([{'tagId': 'gender'}], 409, 'Catalog outdated'),
]:
    set_tags(tc, base_c + extra, status, why)
check(core((sync_row(tc, c) or {}).get('tags')) == core(base_c), 'rejected saves change nothing')

# A valid save of every kind: partner (one-sided first), looking-for entry with links, gender, a language
before_a = user_updated_at(a)
full_c = base_c + [{'tagId': 'in-relationship', 'partnerId': a, 'note': 'seit 2020'}, lf('sports-partner', ['skiing', 'female']),
                   {'tagId': 'female'}, {'tagId': 'english', 'level': 'ADVANCED'}]
mine = set_tags(tc, full_c)
sp, rel = tag_of(mine, 'sports-partner'), tag_of(mine, 'in-relationship')
in_30_days = (time.time() + 30 * 86400) * 1000
check(isinstance(sp, dict) and abs((sp.get('expiresAt') or 0) - in_30_days) < 300000 and sp.get('linkedTagIds') == ['skiing', 'female']
      and sp.get('level') is None, f'looking-for entry: expires in 30 days, linked tags kept, no level: {sp}')
check(isinstance(rel, dict) and rel.get('partnerId') == a and rel.get('level') is None and rel.get('expiresAt') is None and rel.get('note') == 'seit 2020',
      f'own view: own partner, no level, no expiry: {rel}')
check(tag_of(mine, 'female') == {'tagId': 'female', 'level': None, 'note': None, 'favourite': False, 'partnerId': None, 'linkedTagIds': [], 'expiresAt': None},
      f'gender tag: every field in the reply: {tag_of(mine, "female")}')
check(user_updated_at(a) == before_a, 'a one-sided link does not touch the partner')

# Visibility per group: relationship FRIENDS, looking-for and gender FRIENDS_AND_GROUPS, the rest PUBLIC by default
visible_c = set(carol + ['sports-partner', 'female', 'english'])
stranger_c = set(carol + ['english'])
check(set(ids_of(popup_tags(tf, c))) == visible_c, 'group defaults: a co-member sees everything but the relationship')
check(set(ids_of(popup_tags(te, c))) == stranger_c, 'group defaults: a stranger sees neither the relationship nor gender and looking-for')
check(c not in [u.get('id') for u in found_by_tag(te, ['sports-partner'])] + [u.get('id') for u in found_by_tag(te, ['female'])],
      'group defaults: a stranger does not find her by gender or looking-for')
check(set(sync_tags(ta, c)) == visible_c | {'in-relationship'}, 'a friend also sees the relationship (sync row)')
rel_a = tag_of(popup_tags(ta, c), 'in-relationship')
check(isinstance(rel_a, dict) and rel_a.get('partnerId') is None and rel_a.get('note') == 'seit 2020',
      f'one-sided link: the friend sees the status, never the partner id: {rel_a}')
check(set(ids_of(next((u for u in found_by_tag(te, []) if u.get('id') == c), {}).get('tags'))) == stranger_c, 'search result: same view as the popup')
before_c = user_updated_at(c)
time.sleep(1.1)
set_tags(ta, saved[a] + [{'tagId': 'married', 'partnerId': c}])
time.sleep(.6)
rel_a = tag_of(popup_tags(ta, c), 'in-relationship')
check(isinstance(rel_a, dict) and rel_a.get('partnerId') == a, f'mutual link: the partner id shows: {rel_a}')
check((tag_of((sync_row(ta, c) or {}).get('tags'), 'in-relationship') or {}).get('partnerId') == a, 'mutual link on the sync row')
check(user_updated_at(c) > before_c, 'linking back bumps the partner, so cached rows of her get the partner')
call('POST', '/users/settings', tc, body={'tagVisibility': {'relationship': 'PUBLIC', 'gender': 'FRIENDS'}}, ok=200)
seen_by_f = popup_tags(tf, c)
check(tag_of(seen_by_f, 'in-relationship') is not None and tag_of(seen_by_f, 'in-relationship').get('partnerId') == a and tag_of(seen_by_f, 'female') is None,
      f'own choices per group: relationship shown with the mutual partner, gender hidden: {ids_of(seen_by_f)}')
check((sync_row(tc, c) or {}).get('settings', {}).get('tagVisibility') == {'relationship': 'PUBLIC', 'gender': 'FRIENDS'}, 'own row: only own choices in tagVisibility')
for bad in ({'nope': 'PUBLIC'}, {'football': 'PUBLIC'}, {'relationship': 'EVERYONE'}):
    code, x = call('POST', '/users/settings', tc, body={'tagVisibility': bad}, ok=400)
    if 'EVERYONE' not in str(bad):
        rejected_for(x, 'Invalid tag group', 'tagVisibility key')
set_tags(ta, saved[a])
time.sleep(.3)
check(isinstance(tag_of(popup_tags(tf, c), 'in-relationship'), dict) and tag_of(popup_tags(tf, c), 'in-relationship').get('partnerId') is None,
      'the partner unlinks: one-sided again, the id disappears')

# Friend search: AND across groups, OR inside one, looking-for entries, hidden groups, expiry (frank's pool; erin and carol show him theirs).
# A gender filter only matches the own gender tag, never the gender somebody looks for
call('POST', '/users/settings', te, body={'tagVisibility': {'gender': 'PUBLIC', 'looking-for': 'PUBLIC'}}, ok=200)
call('POST', '/users/settings', tc, body={'tagVisibility': {'gender': 'PUBLIC'}}, ok=200)
set_tags(te, saved[e] + [{'tagId': 'skiing', 'level': 'BEGINNER'}, lf('new-friends', ['female'])])
ids = [u.get('id') for u in found_by_tag(tf, ['skiing', 'female'])]
check(c in ids and e not in ids, f'AND with a gender: a woman whose entry links skiing; not a skier without a gender tag who looks for women: {ids}')
ids = [u.get('id') for u in found_by_tag(tf, ['skiing', 'snowboarding'])]
check(c in ids and e in ids, f'OR inside one group: own skiing or a linked one: {ids}')
ids = [u.get('id') for u in found_by_tag(tf, ['winter-sports', 'sports-partner'])]
check(c in ids and e not in ids, f'a branch filter and a looking-for filter: the entry with a linked winter sport: {ids}')
ids = [u.get('id') for u in found_by_tag(tf, ['new-friends'])]
check(e in ids and c not in ids, f'filter on a looking-for entry itself: {ids}')
set_tags(te, saved[e] + [{'tagId': 'skiing', 'level': 'BEGINNER'}, lf('new-friends', ['female']), {'tagId': 'female'}])
ids = [u.get('id') for u in found_by_tag(tf, ['skiing', 'female'])]
check(c in ids and e in ids, f'AND by the own profile: a skier who is female: {ids}')
for label, links, want in (('a skier with an unrelated "cars" entry does not match', ['cars'], False), ('one entry that links both matches', ['skiing', 'cars'], True)):
    set_tags(te, saved[e] + ([] if want else [{'tagId': 'skiing', 'level': 'BEGINNER'}]) + [lf('new-friends', links)])
    check((e in [u.get('id') for u in found_by_tag(tf, ['skiing', 'cars'])]) is want, f'AND across groups: {label}')
set_tags(te, saved[e] + [lf('date', ['female']), {'tagId': 'male'}])
found = {x: [u.get('id') for u in found_by_tag(tf, x.split('+'))] for x in ('date+female', 'female', 'date+male', 'date', 'sports-partner+female')}
check(e not in found['date+female'] + found['female'], 'gender filter: a man with the entry "Date, Female" is not found by "female"')
check(e in found['date+male'] and e in found['date'], 'gender filter: he is found by his own gender and by the entry')
check(c in found['sports-partner+female'] and c in found['female'], 'gender filter: a woman with a "sports partner" entry is found by both together and by her gender')
check(c not in [u.get('id') for u in found_by_tag(tf, ['female'], term='zzz')], 'tag filter with a username term that matches nobody')
check(c in [u.get('id') for u in found_by_tag(tf, ['english'])], 'search by a language')
call('POST', '/users/settings', tc, body={'tagVisibility': {'languages': 'FRIENDS', 'gender': 'FRIENDS'}}, ok=200)
check(c not in [u.get('id') for u in found_by_tag(tf, ['english'])], 'a group hidden from the requester never matches')
check(c not in [u.get('id') for u in found_by_tag(tf, ['female'])], 'a hidden gender never matches, also not through the gender in her looking-for entry')
check(c in [u.get('id') for u in found_by_tag(tf, ['skiing'])], 'the other linked tags of that entry still match')
expire(c, 'sports-partner')
check(c not in [u.get('id') for u in found_by_tag(tf, ['skiing'])], 'an expired looking-for entry never matches')
check(tag_of(popup_tags(tf, c), 'sports-partner') is None and tag_of((sync_row(ta, c) or {}).get('tags'), 'sports-partner') is None,
      'expired entry hidden from others (popup, friend row)')
own_sp = tag_of((sync_row(tc, c) or {}).get('tags'), 'sports-partner')
check(isinstance(own_sp, dict) and own_sp.get('expiresAt') == 1000000, f'the owner still sees the expired entry: {own_sp}')
again = set_tags(tc, own_tags(tc, c))
check(tag_of(again, 'sports-partner').get('expiresAt') == 1000000 if tag_of(again, 'sports-partner') else False,
      'an old list sent back (offline phone) never revives an expired entry')
renewed = set_tags(tc, [{**t, 'renew': t.get('tagId') == 'sports-partner'} for t in own_tags(tc, c)])
check(abs((tag_of(renewed, 'sports-partner') or {}).get('expiresAt', 0) - in_30_days) < 300000, 'renew: a new 30 days')
removed = set_tags(tc, [t for t in own_tags(tc, c) if t.get('tagId') != 'sports-partner'])
expire_back = set_tags(tc, removed + [lf('sports-partner', ['skiing'])]) if isinstance(removed, list) else None
check(abs((tag_of(expire_back, 'sports-partner') or {}).get('expiresAt', 0) - in_30_days) < 300000, 'remove + add: a new entry, a new 30 days')
for u, tok in ((a, ta), (c, tc), (e, te), (f, tf)):
    set_tags(tok, saved[u])
for tok in (ta, tc, te):
    call('POST', '/users/settings', tok, body={'tagVisibility': vis_all('PUBLIC')}, ok=200)
# A branch is picked like a tag and matches the tags below it, never the other way round (2026-12-06)
set_tags(te, saved[e] + [hob('winter-sports', 'BEGINNER')])
check(e in [u.get('id') for u in found_by_tag(tf, ['winter-sports'])], 'branch on a profile: found by the branch')
check(e not in [u.get('id') for u in found_by_tag(tf, ['skiing'])], 'branch on a profile: a tag below it does not find it')
set_tags(te, saved[e])

# Event type and event tags
ev_h = {'eventId': None, 'categoryId': 'motor', 'title': 'Ausfahrt', 'description': 'Kurven', 'location': None, 'startDate': NOW + 5 * DAY,
        'closeDate': None, 'invitedUsers': [], 'visibility': 'PUBLIC', 'maxUsers': None, 'entryFeeCents': 0, 'groupDeleteDelay': 'ONE_DAY',
        'createGroup': False, 'reminderMinutes': [], 'membersCanAdd': False, 'tagIds': ['motor'], 'targetLevels': ['PRO', 'ADVANCED', 'INTERESTED']}
for patch, status, why in [({'categoryId': 'beer'}, 400, 'Invalid event category'), ({'categoryId': 'nope'}, 400, 'Invalid event category'),
                           ({'tagIds': seed_tags[:11]}, 400, 'Too many event tags'), ({'tagIds': ['nope']}, 409, 'Catalog outdated'),
                           ({'tagIds': ['trip']}, 409, 'Catalog outdated'), ({'categoryId': 'gender'}, 400, 'Invalid event category'),
                           ({'categoryId': 'looking-for'}, 400, 'Invalid event category'), ({'categoryId': 'relationship'}, 400, 'Invalid event category'),
                           ({'tagIds': ['female']}, 409, 'Catalog outdated'), ({'tagIds': ['sports-partner']}, 409, 'Catalog outdated'),
                           ({'tagIds': ['single']}, 409, 'Catalog outdated'), ({'tagIds': ['gender']}, 409, 'Catalog outdated'),
                           ({'categoryId': 'skiing'}, 400, 'Invalid event category'), ({'categoryId': 'winter-sports'}, 400, 'Invalid event category')]:
    code, rejected = upsert_event(tf, {**ev_h, **patch, 'visibility': 'FRIENDS_ONLY'}, status)
    rejected_for(rejected, why, 'event tags')
bare = {k: v for k, v in ev_h.items() if k not in ('tagIds', 'targetLevels')}
code, ev_bare = upsert_event(tf, {**bare, 'visibility': 'FRIENDS_ONLY', 'title': 'Ohne Tags'}, 200)
check(isinstance(ev_bare, dict) and ev_bare.get('categoryId') == 'motor' and ev_bare.get('tagIds') == [] and len(ev_bare.get('targetLevels', [])) == 5
      and 'type' not in ev_bare, f'event without tags and levels: no tags, all five levels: {str(ev_bare)[:200]}')
code, ev_dup = upsert_event(tf, {**ev_h, 'visibility': 'FRIENDS_ONLY', 'title': 'Doppelt', 'tagIds': ['beer', 'beer'], 'targetLevels': ['PRO', 'PRO']}, 200)
check(isinstance(ev_dup, dict) and ev_dup.get('tagIds') == ['beer'] and ev_dup.get('targetLevels') == ['PRO'], 'event: duplicate tags and levels dropped')

# Public event push, hobby part. Tags: motor, levels PRO / ADVANCED / INTERESTED, created by frank (friend: bob only).
# alice (ADVANCED, offline, FCM token): push. erin (sidecar INTERESTED, below motor, connected): socket.
# bob (PRO, frank's friend): only the normal event. carol (PRO): push off. dave (cars BEGINNER): level.
call('POST', '/users/settings', tc, body={'publicEventPush': 'OFF'}, ok=200)
ws_a.close()
ws_e, ws_c, ws_d = WS(te), WS(tc), WS(td)
time.sleep(.5)
for ws in (ws_b, ws_c, ws_d, ws_e):
    ws.messages.clear()
fcm0 = fcm_attempts()
code, ev_push = upsert_event(tf, ev_h, 200)
evp = ev_push.get('id') if isinstance(ev_push, dict) else None
time.sleep(1.5)


def tag_frames(ws, event_id):
    return [m for m in ws.messages if m.get('_class') == 'publicevent' and (m.get('event') or {}).get('id') == event_id]


pushed = tag_frames(ws_e, evp)
check(len(pushed) == 1 and pushed[0].get('tagId') == sm and pushed[0].get('areaName') is None and pushed[0]['event'].get('tagIds') == ['motor'],
      f'tag push: connected receiver gets one publicevent with the event, naming her tag below the tag: {str(pushed)[:200]}')
check(not tag_frames(ws_b, evp) and any(m.get('_class') == 'eventchange' and (m.get('event') or {}).get('id') == evp for m in ws_b.messages),
      'tag push: the creator\'s friend only gets the normal event')
check(not tag_frames(ws_c, evp), 'tag push: setting off, nothing')
check(not tag_frames(ws_d, evp), 'tag push: level not targeted, nothing')
check(fcm_attempts() > fcm0, 'tag push: offline receiver with an FCM token, push attempted')
ws_e.messages.clear()
upsert_event(tf, {**ev_h, 'eventId': evp, 'title': 'Ausfahrt neu', 'tagIds': ['motor', 'motorcycling']}, 200)
code, ev_fo = upsert_event(tf, {**ev_h, 'visibility': 'FRIENDS_ONLY', 'title': 'Nur Freunde'}, 200)
# Nobody can join these two from the start: no public push, and the creator's friend does not hear of them
unjoinable = [(upsert_event(tf, {**ev_h, **patch}, 200)[1] or {}).get('id') for patch in ({'title': 'Nur ich', 'maxUsers': 1}, {'title': 'Zu spät', 'signupDeadline': NOW - HOUR})]
time.sleep(1)
check(not [m for m in ws_e.messages if m.get('_class') == 'publicevent'], 'tag push: never on an edit, for a FRIENDS_ONLY event or for one nobody can join')
check(not [m for m in ws_b.messages if m.get('_class') == 'eventchange' and (m.get('event') or {}).get('id') in unjoinable], 'a new event nobody can join: nothing for the creator\'s friend')
lo, hi = sorted([e, f])
instant = '{epochSeconds: NumberLong(1), nanosecondsOfSecond: NumberInt(0)}'
mongo(f"db.users_friendships.insertOne({{userId1: ObjectId('{lo}'), userId2: ObjectId('{hi}'), requesterId: ObjectId('{e}'), status: 'BLOCKED', createdAt: {instant}, updatedAt: {instant}}})")
code, ev_blocked = upsert_event(tf, {**ev_h, 'title': 'Geblockt'}, 200)
for tok, other in ((te, f), (tf, e)):
    code, x = call('POST', '/users/addfriend/{id}', tok, vars={'id': other}, ok=403)
    rejected_for(x, 'user is blocked', 'friend request over a blocked row (both sides)')
check(row_status(e, f) == 'BLOCKED', 'a request never turns a blocked row into a request')
for tok, other in ((te, f), (tf, e)):
    code, x = call('POST', '/users/denyfriend/{id}', tok, vars={'id': other}, ok=400)
    rejected_for(x, 'Cannot decline - friendship status is BLOCKED', 'deny over a blocked row (both sides)')
check(row_status(e, f) == 'BLOCKED', 'a deny never removes a blocked row')
time.sleep(1)
check(not [m for m in ws_e.messages if m.get('_class') == 'publicevent'], 'tag push: nothing over a blocked row')
mongo(f"db.users_friendships.deleteOne({{userId1: ObjectId('{lo}'), userId2: ObjectId('{hi}'), status: 'BLOCKED'}})")
call('POST', '/users/settings', tc, body={'publicEventPush': 'ALL'}, ok=200)

# Public event push by area: EVENTS areas limit hobby matches, ALL adds every public event inside an
# area, one push per receiver, areaName names the matching area. erin: HOBBIES + EVENTS area,
# dave: ALL + area (no hobby match), carol: RADAR-only area, bob: frank's friend with an area.
inside, outside = {'lat': 47.5, 'long': 9.75}, {'lat': 46.0, 'long': 8.0}


def new_public(title, base=None, **over):
    for ws in (ws_b, ws_c, ws_d, ws_e):
        ws.messages.clear()
    code, ev = upsert_event(tf, {**(base or ev_h), 'title': title, **over}, 200)
    time.sleep(1.5)
    return ev.get('id') if isinstance(ev, dict) else None


call('POST', '/users/settings', te, body={'publicEventPush': 'HOBBIES', 'notificationAreas': [area('e-1', box(47.5, 9.75), name='Bregenz', features=['EVENTS'])]}, ok=200)
call('POST', '/users/settings', td, body={'notificationAreas': [area('d-0', box(40.0, 5.0), name='Anderswo'), area('d-1', box(47.5, 9.75)),
                                                                  area('d-2', box(47.5, 9.75, 0.2), name='Bodensee')]}, ok=200)
call('POST', '/users/settings', tc, body={'notificationAreas': [area('c-1', box(46.0, 8.0), name='Radarland', features=['RADAR'])]}, ok=200)
call('POST', '/users/settings', tb, body={'notificationAreas': [area('b-1', box(47.5, 9.75), name='Bregenz')]}, ok=200)
evi = new_public('Ausfahrt Bregenz', location=inside)
pe_e, pe_d, pe_c = tag_frames(ws_e, evi), tag_frames(ws_d, evi), tag_frames(ws_c, evi)
check(len(pe_e) == 1 and pe_e[0].get('tagId') == sm and pe_e[0].get('areaName') == 'Bregenz',
      f'public event push: hobby match inside her EVENTS area, once, with tag and area name: {str(pe_e)[:200]}')
check(len(pe_d) == 1 and pe_d[0].get('tagId') is None and pe_d[0].get('areaName') == 'Bodensee' and (pe_d[0].get('event') or {}).get('location') == inside,
      f'public event push: ALL reaches an area owner without a hobby match, naming the first named matching area: {str(pe_d)[:200]}')
check(len(pe_c) == 1 and pe_c[0].get('tagId') == 'motorcycling' and pe_c[0].get('areaName') is None,
      f'public event push: a RADAR-only area never limits events: {str(pe_c)[:200]}')
check(not tag_frames(ws_b, evi), 'public event push: the creator\'s friend never gets it, also inside his area')
evo = new_public('Ausfahrt weit weg', location=outside)
check(not tag_frames(ws_e, evo) and not tag_frames(ws_d, evo), 'public event push: outside every EVENTS area, nothing (hobby match too)')
check(len(tag_frames(ws_c, evo)) == 1, 'public event push: no EVENTS area, hobby match from everywhere')
evn = new_public('Treffen ohne Tags', base=bare, location=inside)
check([f.get('tagId') for f in tag_frames(ws_d, evn)] == [None] and not tag_frames(ws_e, evn) and not tag_frames(ws_c, evn),
      'public event push: an event without tags reaches ALL area owners only (not HOBBIES, not users without an EVENTS area)')
evl = new_public('Ausfahrt ohne Ort', location=None)
check(len(tag_frames(ws_e, evl)) == 1 and not tag_frames(ws_d, evl), 'public event push: no location, hobby matches only')
call('POST', '/users/settings', te, body={'notificationAreas': [area('e-1', box(47.5, 9.75), name='Bregenz', enabled=False, features=['EVENTS'])]}, ok=200)
call('POST', '/users/settings', td, body={'publicEventPush': 'OFF'}, ok=200)
evq = new_public('Ausfahrt in der Pause', location=inside)
check(not tag_frames(ws_e, evq), 'public event push: her EVENTS areas all off, nothing (pause)')
check(not tag_frames(ws_d, evq), 'public event push: OFF, nothing inside the area either')
evf = new_public('Ausfahrt nur Freunde', location=inside, visibility='FRIENDS_ONLY')
check(not any(tag_frames(w, evf) for w in (ws_b, ws_c, ws_d, ws_e)), 'public event push: never for a FRIENDS_ONLY event inside an area')
for t in (tb, tc, td, te):
    call('POST', '/users/settings', t, body={'notificationAreas': [], 'publicEventPush': 'ALL'}, ok=200)
# An event tag on a branch reaches users with a tag below it, Sport as category (Wintersport is none any more)
set_tags(te, saved[e] + [hob('skiing', 'ADVANCED')])
evw = new_public('Skitour', categoryId='sport', tagIds=['winter-sports'], location=None)
check([x.get('tagId') for x in tag_frames(ws_e, evw)] == ['skiing'], f'public event push: a branch event tag matches a tag below it (2026-12-06): {tag_frames(ws_e, evw)}')
set_tags(te, saved[e])
for ws in (ws_c, ws_d, ws_e):
    ws.close()

# Admin cleanup: list, usage, create (category, sub-tag), translate, move, merge, delete
print('\n== Tag admin')
call('GET', '/chefdev/api/tags', tb, ok=404)
code, admin_list = call('GET', '/chefdev/api/tags', ta, ok=200)
check(isinstance(admin_list, list) and len(admin_list) == 176 + 34 and all('createdByUsername' in x and 'deleted' in x for x in admin_list),
      f'admin list: the whole catalog with creator names: {len(admin_list) if isinstance(admin_list, list) else admin_list}')
check(next((x for x in admin_list if x.get('id') == sm), {}).get('createdByUsername') == 'carol', 'admin list: name of the creating user')
code, usage = call('GET', '/chefdev/api/tags/usage', ta, ok=200)
check(isinstance(usage, dict) and usage.get('motorcycling', {}).get('users') == 3 and usage.get('motor', {}).get('events', 0) >= 4,
      f'admin usage: users per tag, active events per type and tag: {usage.get("motorcycling") if isinstance(usage, dict) else usage}, {usage.get("motor") if isinstance(usage, dict) else ""}')
admin_create = lambda body, ok: call('POST', '/chefdev/api/tags', ta, body=body, ok=ok)
code, wellness = admin_create({'id': 'wellness', 'parentId': None, 'nameEn': 'Wellness', 'nameDe': 'Wellness', 'nameIt': 'Benessere',
                               'nameDeAt': 'Wellness', 'group': {'kind': 'NORMAL', 'forProfile': True, 'forEvents': False}}, 200)
check(isinstance(wellness, dict) and (wellness.get('group') or {}).get('forProfile') is True and (wellness.get('group') or {}).get('forEvents') is False, 'admin: new tag-only category')
code, x = admin_create({'id': 'wellness', 'parentId': None, 'nameEn': 'Again', 'group': {'kind': 'NORMAL', 'forProfile': True, 'forEvents': True}}, 409)
rejected_for(x, 'Id already used', 'admin create')
code, x = admin_create({'id': 'Bad Id', 'parentId': None, 'nameEn': 'X', 'group': {'kind': 'NORMAL', 'forProfile': True, 'forEvents': True}}, 400)
rejected_for(x, 'Invalid id', 'admin create')
code, x = admin_create({'id': 'nothing', 'parentId': None, 'nameEn': 'Nothing', 'group': {'kind': 'NORMAL', 'forProfile': False, 'forEvents': False}}, 400)
rejected_for(x, 'for the profile, events or both', 'admin create')
code, x = admin_create({'id': 'rave', 'parentId': 'trip', 'nameEn': 'Rave'}, 400)
rejected_for(x, 'Parent must be in a profile group', 'admin create')
code, x = upsert_event(tf, {**ev_h, 'categoryId': 'wellness', 'visibility': 'FRIENDS_ONLY'}, 400)
rejected_for(x, 'Invalid event category', 'event type of a tag-only category')
code, x = admin_create({'id': 'chopper', 'parentId': 'motorcycling', 'nameEn': 'Chopper', 'nameDe': 'Chopper'}, 200)
check(isinstance(x, dict) and x.get('parentId') == 'motorcycling' and x.get('group') is None, 'admin: sub-tag below a tag (split)')
TOO_DEEP = 'Too deep: one sub-level at most'
code, x = admin_create({'id': 'chopper-custom', 'parentId': 'chopper', 'nameEn': 'Custom chopper'}, 400)
rejected_for(x, TOO_DEEP, 'admin create below a tag of a branch')
admin_create({'id': 'chopper-custom', 'parentId': 'motor', 'nameEn': 'Custom chopper'}, 200)
admin_create({'id': 'custom-paint', 'parentId': 'chopper-custom', 'nameEn': 'Custom paint'}, 200)
admin_create({'id': 'sidecar-racing', 'parentId': sm, 'nameEn': 'Sidecar racing'}, 200)
set_tags(td, dave_tags + [hob('chopper', 'PRO')])
check(d in [u.get('id') for u in found_by_tag(te, ['motorcycling'])], 'tag search by a tag finds the sub-tags below it')

admin_put = lambda tag_id, body, ok: call('PUT', '/chefdev/api/tags/{id}', ta, vars={'id': tag_id}, body=body, ok=ok)
_, _, v2, _ = catalog(ta, since=v1)
admin_put('football', {'nameEn': 'Football', 'nameDe': 'Fußball', 'nameIt': 'Calcio', 'nameDeAt': 'Tschutta'}, 200)
delta, _, v3, _ = catalog(ta, since=v2)
check([(x['id'], x.get('nameDeAt')) for x in delta] == [('football', 'Tschutta')], f'admin translate: the entry comes in the delta: {delta}')
code, x = admin_put('football', {'nameEn': 'Football', 'nameDeAt': 'Tschutta'}, 400)
rejected_for(x, 'Austrian name needs a German name', 'admin translate')
code, x = admin_put('sport', {'nameEn': 'Sport', 'nameDe': 'Sport', 'group': {'kind': 'NORMAL', 'forProfile': False, 'forEvents': True}}, 400)
rejected_for(x, 'Category still has tags', 'admin flags')
admin_put('0' * 24, {'nameEn': 'X'}, 404)

# Group rules on the admin page: kind / selection fixed, fixed shapes, gender lock, flat fixed groups,
# compatible moves and merges, the levels switch rewriting the users' levels
rules_of = lambda gid: dict(by_id[gid]['group'])
names_of = lambda gid: {k: by_id[gid].get(k) for k in ('nameEn', 'nameDe', 'nameIt', 'nameDeAt')}
for gid, change, status, why in [('languages', {'kind': 'GENDER'}, 400, 'keeps its kind and selection'),
                                 ('languages', {'selection': 'ONE'}, 400, 'keeps its kind and selection'),
                                 ('relationship', {'forEvents': True}, 400, 'is fixed'),
                                 ('relationship', {'levels': True}, 400, 'is fixed'),
                                 ('gender', {'userCreatable': True}, 400, 'is fixed')]:
    code, x = admin_put(gid, {**names_of(gid), 'group': {**rules_of(gid), **change}}, status)
    rejected_for(x, why, f'admin rules {gid} {change}')
code, x = admin_put('gender', {**names_of('gender'), 'group': {**rules_of('gender'), 'defaultVisibility': 'FRIENDS'}}, 200)
check(isinstance(x, dict) and x.get('group', {}).get('defaultVisibility') == 'FRIENDS', 'admin: a fixed group keeps its default visibility editable')
admin_put('gender', {**names_of('gender'), 'group': rules_of('gender')}, 200)
admin_put('male', names_of('male'), 200)
for body, status, why in [({'id': 'diverse', 'parentId': 'gender', 'nameEn': 'Diverse'}, 400, 'gender group is fixed'),
                          ({'id': 'single-again', 'parentId': 'single', 'nameEn': 'Single again'}, 400, 'directly below it'),
                          ({'id': 'fixed-new', 'parentId': None, 'nameEn': 'Fixed', 'group': {'kind': 'RELATIONSHIP', 'selection': 'ONE', 'levels': False,
                            'userCreatable': False, 'forEvents': False}}, 400, 'NORMAL'),
                          ({'id': 'no-rules', 'parentId': None, 'nameEn': 'No rules'}, 400, 'NORMAL')]:
    code, x = admin_create(body, status)
    rejected_for(x, why, f'admin create {body["id"]}')
code, x = admin_create({'id': 'hiking-buddies', 'parentId': 'looking-for', 'nameEn': 'Hiking buddies', 'nameDe': 'Wanderbegleitung'}, 200)
check(isinstance(x, dict) and x.get('parentId') == 'looking-for', 'admin: a new looking-for entry directly below the group')
code, likes = admin_create({'id': 'likes', 'parentId': None, 'nameEn': 'Likes', 'nameDe': 'Mag ich',
                            'group': {'kind': 'NORMAL', 'levels': False, 'defaultVisibility': 'FRIENDS'}}, 200)
check((likes or {}).get('group', {}).get('levels') is False if isinstance(likes, dict) else False, 'admin: a new group without levels')
admin_move = lambda tag_id, parent, ok: call('POST', '/chefdev/api/tags/{id}/move', ta, vars={'id': tag_id}, body={'parentId': parent}, ok=ok)
for tag_id, parent, status, why in [('single', 'sport', 400, 'fixed groups can not move'), ('skiing', 'looking-for', 400, 'fixed groups can not move'),
                                    ('beer', 'likes', 409, 'Groups not compatible'), ('english', 'trip', 400, 'profile group')]:
    code, x = admin_move(tag_id, parent, status)
    rejected_for(x, why, f'admin move {tag_id}')
merge_x = lambda source, target, ok: call('POST', '/chefdev/api/tags/{id}/merge', ta, vars={'id': source}, body={'targetId': target}, ok=ok)
for source, target, status, why in [('skiing', 'single', 409, 'Groups not compatible'), ('male', 'female', 400, 'gender group is fixed'),
                                    ('new-friends', 'single', 409, 'Groups not compatible'), ('hiking-buddies', 'skiing', 409, 'Groups not compatible')]:
    code, x = merge_x(source, target, status)
    rejected_for(x, why, f'admin merge {source}')
for gone in ('male', 'gender'):
    code, x = call('DELETE', '/chefdev/api/tags/{id}', ta, vars={'id': gone}, ok=400)
    rejected_for(x, 'gender group is fixed', f'admin delete {gone}')
call('DELETE', '/chefdev/api/tags/{id}', ta, vars={'id': 'hiking-buddies'}, ok=200)
call('DELETE', '/chefdev/api/tags/{id}', ta, vars={'id': 'likes'}, ok=200)
# Levels switch: off removes every user's level in the group, on gives the tags without one INTERESTED
keep_c = own_tags(tc, c)
set_tags(tc, keep_c + [{'tagId': 'english', 'level': 'PRO'}])
before_c = user_updated_at(c)
time.sleep(1.1)
code, x = admin_put('languages', {**names_of('languages'), 'group': {**rules_of('languages'), 'levels': False}}, 200)
english = tag_of((sync_row(tc, c) or {}).get('tags'), 'english')
check(isinstance(english, dict) and english.get('level') is None and user_updated_at(c) > before_c, f'levels off: the level is gone, updatedAt moved: {english}')
beer_now = tag_of((sync_row(tc, c) or {}).get('tags'), 'beer')
check(core([beer_now] if beer_now else []) == core([t for t in keep_c if t['tagId'] == 'beer']), 'levels off: tags of other groups keep their level')
set_tags(tc, keep_c + [{'tagId': 'english', 'level': 'PRO'}], 400, 'Invalid level')
set_tags(tc, keep_c + [{'tagId': 'english'}])
admin_put('languages', {**names_of('languages'), 'group': rules_of('languages')}, 200)
english = tag_of((sync_row(tc, c) or {}).get('tags'), 'english')
check(isinstance(english, dict) and english.get('level') == 'INTERESTED', f'levels on: tags without a level get INTERESTED: {english}')
set_tags(tc, keep_c)

admin_move = lambda tag_id, parent, ok: call('POST', '/chefdev/api/tags/{id}/move', ta, vars={'id': tag_id}, body={'parentId': parent}, ok=ok)
code, x = admin_move('motorcycling', 'chopper', 400)
rejected_for(x, 'below itself', 'admin move')
code, x = admin_move('sport', 'motor', 400)
rejected_for(x, 'Categories can not be moved', 'admin move')
code, x = admin_move('beer', 'trip', 400)
rejected_for(x, 'Parent must be in a profile group', 'admin move')
for tag_id, parent, why in [('chopper-custom', 'motorcycling', 'an entry with sub-tags below a tag'), ('motorcycling', 'cars', 'a branch below a tag'),
                            ('custom-paint', 'chopper', 'below a tag of a branch')]:
    code, x = admin_move(tag_id, parent, 400)
    rejected_for(x, TOO_DEEP, f'admin move: {why}')
code, x = admin_move('custom-paint', 'motorcycling', 200)
check(isinstance(x, dict) and x.get('parentId') == 'motorcycling', 'admin move: new parent')
admin_move('custom-paint', 'chopper-custom', 200)

# Merge sidecar into motorcycling. bob had both: one entry at the earlier place, the higher level,
# starred because one was, both notes in full (over 200). erin had sidecar only: replaced in place.
long_sm, long_moto = 'S' * 150, 'M' * 100
set_tags(tb, [hob('beer', 'INTERESTED'), hob(sm, 'BEGINNER', long_sm, True), hob('motorcycling', 'ADVANCED', long_moto)])
code, ev_merge = upsert_event(tf, {**ev_h, 'visibility': 'FRIENDS_ONLY', 'title': 'Merge', 'tagIds': [sm, 'motorcycling', 'chopper']}, 200)
evm = ev_merge.get('id') if isinstance(ev_merge, dict) else None
admin_merge = lambda source, target, ok: call('POST', '/chefdev/api/tags/{id}/merge', ta, vars={'id': source}, body={'targetId': target}, ok=ok)
code, x = admin_merge('motor', 'sport', 400)
rejected_for(x, 'Only tags can be merged', 'admin merge')
code, x = admin_merge('beer', 'beer', 400)
rejected_for(x, 'into itself', 'admin merge')
code, x = admin_merge('motorcycling', 'chopper', 400)
rejected_for(x, 'below it', 'admin merge')
code, x = admin_merge('chopper-custom', 'chopper', 400)
rejected_for(x, TOO_DEEP, 'admin merge: the sub-tags would go below a tag of a branch')
admin_merge('0' * 24, 'beer', 404)
frank_keep = own_tags(tf, f)
set_tags(tf, frank_keep + [lf('band-members', [sm, 'chopper', 'motorcycling'])])
before_b, before_e = user_updated_at(b), user_updated_at(e)
time.sleep(1.1)
code, merged = admin_merge(sm, 'motorcycling', 200)
links = (tag_of((sync_row(tf, f) or {}).get('tags'), 'band-members') or {}).get('linkedTagIds')
check(links == ['motorcycling', 'chopper'], f'merge: linked tags of looking-for entries point at the target, no duplicate: {links}')
check(isinstance(merged, dict) and merged.get('deleted') is True and merged.get('mergedIntoId') == 'motorcycling', f'admin merge: tombstone: {merged}')
bob_now = (sync_row(tb, b) or {}).get('tags')
check(core(bob_now) == [hob('beer', 'INTERESTED'), hob('motorcycling', 'ADVANCED', long_moto + '\n' + long_sm, True)],
      f'merge, user had both: earlier place, higher level, star, notes joined in full: {str(bob_now)[:160]}')
check(ids_of((sync_row(te, e) or {}).get('tags')) == ['motorcycling'], 'merge, user had the source only: replaced in place')
check(user_updated_at(b) > before_b and user_updated_at(e) > before_e, 'merge: updatedAt of the affected users moved')
tags = mongo(f"print(JSON.stringify(db.events.findOne({{_id: ObjectId('{evm}')}}).tagIds))") if evm else ''
check(tags == '["motorcycling","chopper"]', f'merge: event tags rewritten, no duplicate: {tags}')
delta, gone_entries, v4, _ = catalog(ta, since=v3)
check({'id': sm, 'mergedIntoId': 'motorcycling'} in gone_entries and any(x['id'] == 'sidecar-racing' and x.get('parentId') == 'motorcycling' for x in delta),
      f'merge in the catalog delta: tombstone with mergedIntoId, sub-tag moved: {gone_entries}')
check(isinstance(set_tags(tb, bob_now), list), 'a merged note over 200 passes while unchanged')
if isinstance(bob_now, list) and len(bob_now) == 2:
    code, x = call('POST', '/tags/mine', tb, body={'tags': [bob_now[0], {**bob_now[1], 'note': bob_now[1]['note'] + '!'}]}, ok=400)
    rejected_for(x, 'Invalid note', 'edited merged note')
set_tags(tb, [hob(sm, 'PRO')], 409, 'Catalog outdated')

# Delete: a tag goes from users and events, its sub-tags move up; a category only when empty
admin_delete = lambda tag_id, ok: call('DELETE', '/chefdev/api/tags/{id}', ta, vars={'id': tag_id}, ok=ok)
admin_delete('chopper', 200)
links = (tag_of((sync_row(tf, f) or {}).get('tags'), 'band-members') or {}).get('linkedTagIds')
check(links == ['motorcycling'], f'delete: the tag is dropped from linked tags: {links}')
set_tags(tf, frank_keep)
check(ids_of((sync_row(td, d) or {}).get('tags')) == ['cars', 'hiking'], 'delete: tag removed from the user')
tags = mongo(f"print(JSON.stringify(db.events.findOne({{_id: ObjectId('{evm}')}}).tagIds))") if evm else ''
check(tags == '["motorcycling"]', f'delete: event tag removed: {tags}')
admin_delete('chopper-custom', 200)
delta, gone_entries, v5, _ = catalog(ta, since=v4)
check({'id': 'chopper', 'mergedIntoId': None} in gone_entries and {'id': 'chopper-custom', 'mergedIntoId': None} in gone_entries
      and any(x['id'] == 'custom-paint' and x.get('parentId') == 'motor' for x in delta),
      f'delete in the catalog delta: tombstones, sub-tag moved up: {gone_entries}')
code, x = admin_delete('motor', 409)
rejected_for(x, 'Category not empty', 'delete a category with tags')
code, ev_trip = upsert_event(tf, {**ev_h, 'categoryId': 'trip', 'visibility': 'FRIENDS_ONLY', 'title': 'Ausflug'}, 200)
code, x = admin_delete('trip', 409)
rejected_for(x, 'Category not empty', 'delete a category an active event uses')
admin_delete('wellness', 200)
admin_delete('wellness', 404)
_, gone_entries, _, _ = catalog(ta, since=v5)
check({'id': 'wellness', 'mergedIntoId': None} in gone_entries, 'deleted category in the catalog delta')
first, first_gone, _, _ = catalog(tf)
check(not first_gone and sm not in [x['id'] for x in first] and 'wellness' not in [x['id'] for x in first], 'first sync after deletes: no tombstones, deleted entries gone')
ws_b.close()
for event in (ev_bare, ev_dup, ev_push, ev_fo, ev_blocked, ev_merge, ev_trip):
    if isinstance(event, dict) and event.get('id'):
        call('DELETE', '/events/delete', tf, params={'eventid': event['id'], 'deletegroup': 'false', 'deleteevent': 'true'}, ok=200)
call('DELETE', '/chats/delete', tb, params={'chatid': tag_group.get('id') if isinstance(tag_group, dict) else 'x'}, ok=200)

# ─── Recap: event numbers, soft delete, common hobbies ─────────────────────────
# Own users, so every number is known. An event can only be created for later, so it is moved into the
# past in the database. The recap season ends on 14 Dec, so a run after that uses a date inside it.
print('\n== Recap: events and common hobbies')
RECAP_YEAR = time.gmtime(NOW / 1000).tm_year
RECAP_PAST = min(NOW - 2 * DAY, calendar.timegm((RECAP_YEAR, 12, 14, 10, 0, 0)) * 1000) // 1000 * 1000
rita, t_rita = make_user('rita')
sven, t_sven = make_user('sven')
tilo, t_tilo = make_user('tilo')
befriend(rita, t_rita, sven, t_sven)
befriend(rita, t_rita, tilo, t_tilo)


def mongo_instant(ms):
    return f"{{epochSeconds: NumberLong('{ms // 1000}'), nanosecondsOfSecond: NumberInt(0)}}"


def move_event(eid, start, close):
    mongo(f"db.events.updateOne({{_id: ObjectId('{eid}')}}, {{$set: {{startDate: {mongo_instant(start)}, closeDate: {mongo_instant(close)}}}}})")


def stored_event(eid):
    """What the database still holds of an event, null when the document is gone."""
    return json.loads(mongo(f"var e = db.events.findOne({{_id: ObjectId('{eid}')}}); print(JSON.stringify(e ? {{deleted: !!e.deletedAt, chatId: e.chatId ? e.chatId.toString() : null, "
                            "participations: Object.fromEntries(e.participations.map(p => [p.userId.toString(), p.status]))} : null))"))


def recap_of(tok, **params):
    code, body = call('GET', '/recap', tok, params=params, ok=200)
    return body if isinstance(body, dict) else {}


def recap_event(tok, title, **changed):
    code, body = upsert_event(tok, {'eventId': None, 'categoryId': 'sport', 'title': title, 'description': '', 'location': None, 'startDate': NOW + 5 * DAY,
                                    'closeDate': NOW + 5 * DAY + HOUR, 'invitedUsers': [], 'visibility': 'FRIENDS_ONLY', 'maxUsers': None, 'entryFeeCents': 0,
                                    'groupDeleteDelay': 'ONE_DAY', 'createGroup': True, 'reminderMinutes': [], 'membersCanAdd': False, **changed}, 200)
    return (body or {}).get('id', NO_CHAT), (body or {}).get('chatId')


empty = recap_of(t_rita)
check(empty.get('events') == {'eventsCreatedThisYear': 0, 'eventsCreatedAllTime': 0, 'eventsJoinedThisYear': 0, 'eventsJoinedAllTime': 0,
                              'biggestEvent': None, 'topBuddy': None, 'favouriteCategory': None, 'guestsThisYear': 0}, f'recap without events: {empty.get("events")}')

# rita's event that took place, with sven and tilo. Leaving its chat afterwards keeps the accept.
big, big_chat = recap_event(t_rita, 'Recap gross', invitedUsers=[sven])
for tok in (t_sven, t_tilo):
    call('POST', '/events/join', tok, body={'eventId': big}, ok=200)
move_event(big, RECAP_PAST, RECAP_PAST + 3 * HOUR)
call('POST', '/chats/changemembers', t_sven, body={'action': 'REMOVE_USER', 'chatId': big_chat, 'userId': sven}, ok=200)
check(stored_event(big)['participations'].get(sven) == 'ACCEPTED', f'leaving the chat after the event ended keeps the accept: {stored_event(big)}')

# Cancelled: deleted while it was running. Leaving the chat before the end takes the accept back.
cancelled, cancelled_chat = recap_event(t_rita, 'Recap abgesagt')
for tok in (t_sven, t_tilo):
    call('POST', '/events/join', tok, body={'eventId': cancelled}, ok=200)
call('POST', '/chats/changemembers', t_tilo, body={'action': 'REMOVE_USER', 'chatId': cancelled_chat, 'userId': tilo}, ok=200)
check(stored_event(cancelled)['participations'].get(tilo) == 'DISMISSED', f'leaving the chat before the end takes the accept back: {stored_event(cancelled)}')
move_event(cancelled, RECAP_PAST, NOW + DAY)
call('DELETE', '/events/delete', t_rita, params={'eventid': cancelled, 'deletegroup': 'true', 'deleteevent': 'true'}, ok=200)

# sven's event without a chat, accepted by rita; and one of rita that has not started
svens, _ = recap_event(t_sven, 'Recap geheim', visibility='INVITED_FRIENDS_ONLY', invitedUsers=[rita], createGroup=False)
call('POST', '/events/participation', t_rita, body={'eventId': svens, 'status': 'ACCEPTED'}, ok=200)
move_event(svens, RECAP_PAST - DAY, RECAP_PAST - DAY + HOUR)
upcoming, _ = recap_event(t_rita, 'Recap kommt noch', createGroup=False)
call('POST', '/events/participation', t_sven, body={'eventId': upcoming, 'status': 'ACCEPTED'}, ok=200)

# Deleted after its end: gone for every route, but still in the database and in the recap
call('DELETE', '/events/delete', t_rita, params={'eventid': big, 'deletegroup': 'true', 'deleteevent': 'true'}, ok=200)
check(stored_event(big) == {'deleted': True, 'chatId': None, 'participations': {rita: 'ACCEPTED', sven: 'ACCEPTED', tilo: 'ACCEPTED'}},
      f'event delete is a soft delete without the chat link: {stored_event(big)}')
rejected_for(call('POST', '/events/join', t_sven, body={'eventId': big}, ok=404)[1], 'Event not found', 'join a deleted event')
rejected_for(call('POST', '/events/participation', t_sven, body={'eventId': big, 'status': 'DISMISSED'}, ok=404)[1], 'Event not found', 'answer a deleted event')
rejected_for(call('DELETE', '/events/delete', t_rita, params={'eventid': big, 'deleteevent': 'true'}, ok=404)[1], 'Event not found', 'delete a deleted event')
rejected_for(upsert_event(t_rita, {**event_p, 'eventId': big}, 404)[1], 'Existing event not found', 'edit a deleted event')

numbers = recap_of(t_rita).get('events')
check(numbers == {'eventsCreatedThisYear': 1, 'eventsCreatedAllTime': 1, 'eventsJoinedThisYear': 1, 'eventsJoinedAllTime': 1,
                  'biggestEvent': {'title': 'Recap gross', 'goingCount': 3, 'startDate': RECAP_PAST},
                  'topBuddy': {'id': sven, 'name': 'sven', 'group': False, 'count': 2},
                  'favouriteCategory': {'categoryId': 'sport', 'count': 2}, 'guestsThisYear': 2},
      f'recap events: deleted after the end counts, cancelled and upcoming ones do not: {numbers}')
before = recap_of(t_rita, year=RECAP_YEAR - 1).get('events') or {}
check((before.get('eventsCreatedThisYear'), before.get('eventsCreatedAllTime'), before.get('biggestEvent')) == (0, 1, None), f'recap events of the year before: {before}')

# Common hobbies: same tag at any level, NORMAL groups only (no gender), friends only, most first
set_tags(t_rita, [hob('karting', 'PRO'), hob('fishing', 'PRO'), hob('camping', 'PRO'), hob('female', None)])
set_tags(t_sven, [hob('camping', 'INTERESTED'), hob('fishing', 'BEGINNER'), hob('female', None)])
set_tags(t_tilo, [hob('karting', 'PRO'), hob('female', None)])
row_sven = {'id': sven, 'name': 'sven', 'count': 2, 'tagIds': ['fishing', 'camping']}
row_tilo = {'id': tilo, 'name': 'tilo', 'count': 1, 'tagIds': ['karting']}
common = recap_of(t_rita).get('commonHobbies')
check(common == [row_sven, row_tilo], f'recap common hobbies: {common}')

# A lost friendship: the title of rita's FRIENDS_ONLY event is no longer sent to tilo, the numbers stay
seen = recap_of(t_tilo).get('events') or {}
check((seen.get('biggestEvent') or {}).get('title') == 'Recap gross', f'recap: a friend gets the title of the event: {seen}')
call('POST', '/users/removefriend/{id}', t_tilo, vars={'id': rita}, ok=200)
seen = recap_of(t_tilo).get('events') or {}
check(seen.get('biggestEvent') is None and seen.get('eventsJoinedThisYear') == 1, f'recap: no title of an event without access, it still counts: {seen}')
check(recap_of(t_rita).get('commonHobbies') == [row_sven] and recap_of(t_tilo).get('commonHobbies') == [], 'recap common hobbies: only current friends')
for tok in (t_rita, t_sven, t_tilo):
    set_tags(tok, [])
call('DELETE', '/events/delete', t_rita, params={'eventid': upcoming, 'deleteevent': 'true'}, ok=200)

# New users of the season and the one before (a season ends on 14 Dec, 24:00 in Vienna = 23:00 UTC)
def season_end(year):
    return calendar.timegm((year, 12, 14, 23, 0, 0))


def joined_in(year):
    return int(mongo(f"print(db.users.countDocuments({{'createdAt.epochSeconds': {{$gte: {season_end(year - 1)}, $lt: {season_end(year)}}}}}))"))


mongo(f"db.users.updateOne({{_id: ObjectId('{rita}')}}, {{$set: {{createdAt: {mongo_instant(RECAP_PAST)}}}}})")
for uid in (sven, tilo):
    mongo(f"db.users.updateOne({{_id: ObjectId('{uid}')}}, {{$set: {{createdAt: {mongo_instant((season_end(RECAP_YEAR - 1) - 1) * 1000)}}}}})")
joined, joined_before = joined_in(RECAP_YEAR), joined_in(RECAP_YEAR - 1)
growth = int((joined - joined_before) * 100 / joined_before + 0.5) if joined >= joined_before else None
glob = recap_of(t_rita).get('global') or {}
check(joined >= 1 and joined_before >= 2 and glob.get('newUsersThisYear') == joined and glob.get('newUsersLastYear') == joined_before
      and (glob.get('newUsersGrowthPercent') == growth if growth is not None else (glob.get('newUsersGrowthPercent') or 0) < 0),
      f'recap global: new users {joined}, the year before {joined_before}: {glob}')

# The chat's delete timer (every 60 s) soft-deletes the ended event too, checked at the end
timed, timed_chat = recap_event(t_rita, 'Recap Timer')
move_event(timed, RECAP_PAST, RECAP_PAST + HOUR)
mongo(f"db.chats.updateOne({{_id: ObjectId('{timed_chat}')}}, {{$set: {{expiresAt: {mongo_instant(NOW - HOUR)}}}}})")

# ─── Admin panel API ──────────────────────────────────────────────────────────
call('GET', '/chefdev/api/users', ta, ok=200)
call('GET', '/chefdev/api/friends-tree', ta, ok=200)
call('GET', '/chefdev/api/connected-users', ta, ok=200)
call('GET', '/chefdev/api/connected-users/stream', ta, ok=200, stream=True)
call('GET', '/chefdev/api/logs/types', ta, ok=200)
call('GET', '/chefdev/api/logs', ta, ok=200)
call('GET', '/chefdev/api/logs', ta, params={'logType': 'USER_LOGIN', 'sort': 'USER', 'ascending': 'true', 'page': 0, 'pageSize': 10}, ok=200)
for path in ('overview', 'endpoints', 'metrics'):
    call('GET', f'/chefdev/api/monitoring/{path}', ta, params={'range': 'HOUR_1'}, ok=200)
call('GET', '/chefdev/api/monitoring/errors', ta, params={'range': 'HOUR_1', 'levels': 'WARN,ERROR'}, ok=200)
code, logs = call('GET', '/chefdev/api/monitoring/logs', ta, params={'range': 'HOUR_1', 'levels': 'INFO,WARN', 'page': 0, 'pageSize': 20}, ok=200)
call('GET', '/chefdev/api/monitoring/logs', ta, params={'range': 'HOURS_24', 'kind': 'REQUEST', 'levels': '', 'tag': 'auth', 'user': a, 'q': 'login'})
request_ids = [x['requestId'] for x in find_all(logs, lambda x: x.get('requestId'))]
call('GET', '/chefdev/api/monitoring/trace/{requestId}', ta, vars={'requestId': request_ids[0] if request_ids else 'none'}, ok=200)
call('GET', '/chefdev/api/scores/games', ta, ok=200)
code, scores = call('GET', '/chefdev/api/scores', ta, params={'game': games[0], 'difficulty': 'MEDIUM', 'userId': b, 'sort': 'DATE', 'ascending': 'false'}, ok=200)
code, scores = call('GET', '/chefdev/api/scores', ta, ok=200)
score_ids = [x['id'] for x in find_all(scores, lambda x: 'id' in x and 'score' in x)]
call('PUT', '/chefdev/api/scores/{id}', ta, vars={'id': score_ids[0] if score_ids else '0' * 24}, body={'score': 99, 'timeMillis': 1000}, ok=200)
call('DELETE', '/chefdev/api/scores/{id}', ta, vars={'id': score_ids[-1] if score_ids else '0' * 24}, ok=200)
code, don = call('POST', '/chefdev/api/donations', ta, body={'name': 'Anna', 'amountCents': 1500, 'donatedAt': NOW - DAY, 'message': 'Weiter so!'}, ok=200)
don = don.get('id') if isinstance(don, dict) else '0' * 24
call('PUT', '/chefdev/api/donations/{id}', ta, vars={'id': don}, body={'name': 'Anna M.', 'amountCents': 2000, 'donatedAt': NOW - DAY, 'message': None}, ok=200)
call('GET', '/chefdev/api/donations', ta, ok=200)
faq_text = {'question': 'Testfrage?', 'answer': 'Testantwort.'}
call('GET', '/chefdev/api/faq/categories', ta, ok=200)
code, faq = call('POST', '/chefdev/api/faq', ta, body={'category': 'GENERAL', 'sortOrder': 9, 'german': faq_text, 'austrian': faq_text, 'english': faq_text}, ok=200)
faq = faq.get('id') if isinstance(faq, dict) else '0' * 24
call('PUT', '/chefdev/api/faq/{id}', ta, vars={'id': faq}, body={'category': 'MAP', 'sortOrder': 3, 'german': faq_text, 'austrian': None, 'english': None}, ok=200)
call('GET', '/chefdev/api/faq', ta, ok=200)
call('GET', '/chefdev/api/map/changelog/editors', ta, ok=200)
call('GET', '/chefdev/api/map/changelog', ta, params={'editedBy': c, 'page': 0, 'pageSize': 20}, ok=200)
code, changelog = call('GET', '/chefdev/api/map/changelog', ta, ok=200)
versions = [x['id'] for x in (changelog.get('entries', []) if isinstance(changelog, dict) else [])]
call('POST', '/chefdev/api/map/changelog/{versionId}/revert', ta, vars={'versionId': versions[0] if versions else '0' * 24}, ok=200)
call('POST', '/chefdev/api/map/revert-user', ta, body={'userId': c, 'fromMillis': NOW - HOUR, 'toMillis': int(time.time() * 1000)}, ok=200)
call('POST', '/chefdev/api/map/restore-to-timestamp', ta, body={'timestampMillis': int(time.time() * 1000) - 5_000}, ok=200)
call('POST', '/chefdev/api/server/update', ta, ok=200)
call('DELETE', '/chefdev/api/server/update', ta, ok=200)

# ─── Sessions and account actions ─────────────────────────────────────────────
code, sessions = call('GET', '/sessions', ta, ok=200)
other = [x['id'] for x in (sessions if isinstance(sessions, list) else []) if x.get('id') != jwt_claims(ta).get('sid')]
# Attacks on sessions and tokens: another user's session, refresh with the wrong kind of token, a logged-out token
alice_sessions = {x.get('id') for x in (sessions if isinstance(sessions, list) else []) if isinstance(x, dict)}
for sid in list(alice_sessions)[:2]:
    rejected_for(call('DELETE', '/sessions/{sessionId}', tb, vars={'sessionId': sid}, ok=404)[1], 'Session not found', 'bob ends a session of alice')
call('DELETE', '/sessions/{sessionId}', tb, vars={'sessionId': 'nope'}, ok=400)
check({x.get('id') for x in (call('GET', '/sessions', ta, ok=200)[1] or []) if isinstance(x, dict)} == alice_sessions,
      'alice\'s sessions survive every attempt of bob')
check(not ({x.get('id') for x in (call('GET', '/sessions', tb, ok=200)[1] or []) if isinstance(x, dict)} & alice_sessions), 'bob never sees alice\'s sessions')
refresh_body = lambda token: {'refreshToken': token, 'deviceName': 'Angreifer', 'deviceType': 'ANDROID'}
for label, token in [('garbage', 'abc'), ('an access token', A2['accessToken']), ('a forged refresh token', forged_token())]:
    call('POST', '/auth/refresh', body=refresh_body(token), ok=(400, 401))
call('POST', '/auth/logout', A2['accessToken'], body={'refreshToken': A2['refreshToken'], 'notificationToken': 'cd' * 32, 'isAndroid': False, 'allDevices': False}, ok=200)
call('POST', '/auth/refresh', body=refresh_body(A2['refreshToken']), ok=401)
code, x = call('POST', '/auth/login', body={'username': 'testaccount', 'password': 'Falsch1234!', 'deviceName': 'Angreifer', 'deviceType': 'ANDROID'}, ok=(400, 401, 403))
check('accessToken' not in str(x), 'login with a wrong password: no token')
code, x = call('POST', '/auth/login', body={'username': 'niemand-hier', 'password': PASSWORD, 'deviceName': 'Angreifer', 'deviceType': 'ANDROID'}, ok=(400, 401, 403))
check('accessToken' not in str(x), 'login of an unknown user: no token')
# Account changes: the old password must match, no reuse, no taken or "admin" username
rejected_for(call('POST', '/users/changepassword', tb, body={'oldPassword': 'Falsch1234!', 'newPassword': 'Neu1234567!'}, ok=400)[1],
             'Old password does not match', 'change password with a wrong old one')
rejected_for(call('POST', '/users/changepassword', tb, body={'oldPassword': PASSWORD, 'newPassword': PASSWORD}, ok=400)[1],
             'can not be the same', 'change password to the same one')
call('POST', '/users/changepassword', tb, body={'oldPassword': PASSWORD, 'newPassword': 'kurz'}, ok=400)
rejected_for(call('POST', '/users/changeusername', tb, text='testaccount', ok=409)[1], 'already exists', 'take alice\'s username')
rejected_for(call('POST', '/users/changeusername', tb, text='TestAccount', ok=409)[1], 'already exists', 'take a username in other case')
rejected_for(call('POST', '/users/changeusername', tb, text='superadmin', ok=400)[1], 'must not contain', 'username with admin in it')
A3 = login('testaccount', 'Old tablet - androidId: a3', 'ANDROID')
other = [x['id'] for x in (call('GET', '/sessions', ta, ok=200)[1] or []) if isinstance(x, dict) and x.get('id') == jwt_claims(A3['accessToken']).get('sid')]
call('DELETE', '/sessions/{sessionId}', ta, vars={'sessionId': other[0] if other else '0' * 24}, ok=200)
call('POST', '/chefdev/api/users/{id}/logout', ta, vars={'id': e}, ok=200)
call('POST', '/users/sync', te, body=[], ok=401)  # an ended session stops its access token at once
te = login('erin', 'erin phone - androidId: e2', 'ANDROID')['accessToken']
call('POST', '/users/changeusername', tc, text='caroline', ok=200)
call('POST', '/users/changepassword', td, body={'oldPassword': PASSWORD, 'newPassword': 'NewPass1234!'}, ok=200)
call('POST', '/users/sync', td, body=[], ok=401)  # a password change ends every session, this one too
td = login('dave', 'Galaxy S24 - androidId: d1', 'ANDROID', password='NewPass1234!')['accessToken']
USER_OF[td] = d
call('POST', '/auth/send_reset_email', params={'email': 'carol@test.local'}, ok=200)
call('POST', '/auth/send_delete_email', params={'email': 'carol@test.local'}, ok=200)
call('GET', '/auth/reset_password', params={'token': 'not-a-token'})
call('POST', '/auth/confirm_reset_password', params={'token': 'not-a-token', 'newPassword': 'NewPass1234!'})
call('GET', '/auth/verify_email', params={'token': 'not-a-token'})
call('GET', '/auth/delete_account', params={'token': 'not-a-token'})
call('POST', '/auth/confirm_delete_account', params={'confirmToken': 'not-a-token'})

# ─── Clean up through the API (the delete routes) ─────────────────────────────
call('DELETE', '/messages/delete', tb, params={'messageid': m2}, ok=200)
call('DELETE', '/chatextensions/delete', ta, params={'extensionid': ext['QUOTES']}, ok=200)
call('DELETE', '/map/delete', tb, params={'entryid': map_ids[-1]}, ok=200)
call('DELETE', '/feedback/delete', tc, params={'entryid': fb}, ok=200)
call('DELETE', '/announcements/admin/delete', ta, params={'id': an_id}, ok=200)
call('DELETE', '/chefdev/api/donations/{id}', ta, vars={'id': don}, ok=200)
call('DELETE', '/chefdev/api/faq/{id}', ta, vars={'id': faq}, ok=200)
call('DELETE', '/events/delete', ta, params={'eventid': ev_b, 'deletegroup': 'false', 'deleteevent': 'true'}, ok=200)
call('DELETE', '/chats/delete', ta, params={'chatid': group2}, ok=200)
keep_a, keep_d = own_tags(ta, a), own_tags(td, d)
set_tags(ta, keep_a + [{'tagId': 'married', 'partnerId': d}])
set_tags(td, keep_d + [{'tagId': 'married', 'partnerId': a}])
ad_friendship = both_set_wake(ta, a, td, d)
before_a, before_d = user_updated_at(a), user_updated_at(d)
time.sleep(1.1)
call('POST', '/users/removefriend/{id}', ta, vars={'id': d}, ok=200)
check(settings_rows(ad_friendship) == '0', f'unfriend: the friendship settings of both sides are gone: {settings_rows(ad_friendship)}')
married_a = tag_of((sync_row(ta, a) or {}).get('tags'), 'married')
married_d = tag_of((sync_row(td, d) or {}).get('tags'), 'married')
check(isinstance(married_a, dict) and married_a.get('partnerId') is None and isinstance(married_d, dict) and married_d.get('partnerId') is None
      and user_updated_at(a) > before_a and user_updated_at(d) > before_d, f'unfriend: the partner link is gone on both sides, status kept: {married_a}, {married_d}')
set_tags(ta, keep_a + [{'tagId': 'married', 'partnerId': d}], 409, 'Partner must be a friend')
set_tags(ta, keep_a)
set_tags(td, keep_d)

# ─── Events: strangers, uninvited friends, non-creators, full events, ended friendships ──
print('\n== Event attacks')
secret_title = 'Geheimes Treffen'
ev_secret = {**event_p, 'title': secret_title, 'description': 'Nur für Bob', 'visibility': 'INVITED_FRIENDS_ONLY', 'invitedUsers': [b],
             'maxUsers': 2, 'createGroup': True, 'membersCanAdd': False}
ev_s = upsert_event(ta, ev_secret, 200)[1] or {}
ev_s, group_s = ev_s.get('id', '0' * 24), ev_s.get('chatId')
# carol is alice's friend but not invited, frank a stranger to alice
for tok, who in [(tc, 'an uninvited friend'), (tf, 'a stranger')]:
    check(event_for(tok, ev_s) is None, f'INVITED_FRIENDS_ONLY: {who} never syncs it')
    rejected_for(call('POST', '/events/join', tok, body={'eventId': ev_s}, ok=400)[1], 'You can not access this event', f'{who} joins it')
    for status in ('ACCEPTED', 'SEEN', 'DISMISSED', 'MAYBE'):
        rejected_for(call('POST', '/events/participation', tok, body={'eventId': ev_s, 'status': status}, ok=400)[1],
                     'You can not access this event', f'{who} sets {status} on it')
    # Sending its id along: told it is gone, nothing of it comes back
    code, synced = call('POST', '/events/sync', tok, body=[{'id': ev_s, 'timeStamp': '0'}], params={'page': 0, 'page_size': 400}, ok=200)
    check(ev_s in (synced or {}).get('deletedEvents', []) and secret_title not in json.dumps(synced), f'{who} sending the id: listed as gone, no content')
members_s = members_of(group_s)
check(c not in members_s and f not in members_s, f'nobody uninvited got into the event chat: {members_s}')
check(not any(x.get('userId') in (c, f) for x in (event_for(ta, ev_s) or {}).get('participations', [])), 'no participation of theirs on the event')
# The invited friend joins (twice is a no-op); a member still can not change, detach or delete the event
call('POST', '/events/join', tb, body={'eventId': ev_s}, ok=200)
joined_msgs = system_messages(group_s, 'GROUP_MEMBER_JOINED_EVENT')
again = call('POST', '/events/join', tb, body={'eventId': ev_s}, ok=200)[1] or {}
check((again.get('event') or {}).get('id') == ev_s and (again.get('chat') or {}).get('id') == group_s
      and system_messages(group_s, 'GROUP_MEMBER_JOINED_EVENT') == joined_msgs, 'join a second time: same answer, no second system message')
check(len(group_of(ta, group_s).get('members', [])) == 2, 'joining twice: one membership')
rejected_for(call('POST', '/events/participation', tb, body={'eventId': ev_s, 'status': 'DISMISSED'}, ok=400)[1],
             'leave the group chat first', 'member dismisses the event he is in')
for tok, who in [(tb, 'a joined member'), (tc, 'an uninvited friend'), (tf, 'a stranger')]:
    for label, params in [('delete it', {'deletegroup': 'false', 'deleteevent': 'true'}), ('delete it with its chat', {'deletegroup': 'true', 'deleteevent': 'true'}),
                          ('delete its chat', {'deletegroup': 'true', 'deleteevent': 'false'}), ('detach its chat', {'deletegroup': 'false', 'deleteevent': 'false'})]:
        rejected_for(call('DELETE', '/events/delete', tok, params={'eventid': ev_s, **params}, ok=400)[1], 'you are not the creator', f'{who}: {label}')
    hijack = {**ev_secret, 'eventId': ev_s, 'title': 'Gekapert', 'invitedUsers': [b, c, f], 'visibility': 'PUBLIC', 'maxUsers': 1000, 'createGroup': False}
    rejected_for(upsert_event(tok, hijack, 400)[1], 'you are not the creator', f'{who} edits it')
kept = event_for(ta, ev_s) or {}
check(kept.get('title') == secret_title and kept.get('visibility') == 'INVITED_FRIENDS_ONLY' and kept.get('invitedUsers') == [b]
      and kept.get('maxUsers') == 2 and kept.get('chatId') == group_s and kept.get('creatorId') == a, f'after every attack: the event is unchanged: {kept}')
check(group_of(ta, group_s).get('deleted') is not True and set(members_of(group_s)) == {a, b}, 'after every attack: its chat and members are unchanged')
# Full (alice + bob = 2): an invited friend can not join any more, an admin add neither
upsert_event(ta, {**ev_secret, 'eventId': ev_s, 'invitedUsers': [b, c]}, 200)
rejected_for(call('POST', '/events/join', tc, body={'eventId': ev_s}, ok=400)[1], 'Event is full', 'join a full event')
add_member(ta, group_s, c, 400, why='Event is full')
check(c not in members_of(group_s), 'full event: nobody got in')


def hidden_from(tok, eid, title):
    """No access: nothing of the event comes back, and a device that still has it is told to remove it."""
    code, synced = call('POST', '/events/sync', tok, body=[{'id': eid, 'timeStamp': '0'}], params={'page': 0, 'page_size': 400}, ok=200)
    return eid in (synced or {}).get('deletedEvents', []) and title not in json.dumps(synced) and event_for(tok, eid) is None


def changes_of(ws, eid):
    return [m for m in ws.messages if m.get('_class') == 'eventchange' and (m.get('event') or {}).get('id') == eid]


# The app decodes the whole event before it looks at the id, so each of these has to be there
EVENT_KEYS = {'id', 'creatorId', 'categoryId', 'title', 'description', 'chatId', 'location', 'startDate', 'closeDate', 'invitedUsers', 'visibility',
              'groupDeleteDelay', 'updatedBy'}


def only_removed(ws, eid):
    """The socket only said that the event is gone: every key is there, and none but the id says anything about it."""
    frames = changes_of(ws, eid)
    return bool(frames) and all(
        m.get('deleted') is True and m.get('newEntry') is False and EVENT_KEYS <= set(m['event'])
        and {k for k, v in m['event'].items() if v not in (None, '', 0, [])} == {'id', 'visibility', 'groupDeleteDelay'}
        and m['event']['visibility'] == 'INVITED_FRIENDS_ONLY' and m['event']['groupDeleteDelay'] == 'NEVER' for m in frames)


def got_event(ws, eid):
    """The socket brought the event with its content, and nothing about a removal."""
    frames = changes_of(ws, eid)
    return bool(frames) and all(m.get('deleted') is False and m['event'].get('title') for m in frames)


def clear(*sockets):
    time.sleep(.6)
    for ws in sockets:
        ws.messages.clear()


# Full: only who is in still gets it (3.1.2), so nobody without a place sees where and when it is
check(hidden_from(tc, ev_s, secret_title), 'full event: the invited friend without a place loses it')
check(event_for(ta, ev_s) is not None and event_for(tb, ev_s) is not None, 'full event: the creator and the member keep it')
# carol is invited and has not answered: news about a full event are not for her
ws_b, ws_c = WS(tb), WS(tc)
time.sleep(.4)
upsert_event(ta, {**ev_secret, 'eventId': ev_s, 'invitedUsers': [b, c], 'startDate': ev_secret['startDate'] + HOUR}, 200)
time.sleep(.6)
moved = [[m.get('changes') for m in ws.messages if m.get('_class') == 'eventupdatealert' and m.get('eventId') == ev_s] for ws in (ws_b, ws_c)]
check(moved == [[['START']], []] and got_event(ws_b, ev_s) and only_removed(ws_c, ev_s), f'full event moved: alert and event for the member, only the removal for the invited friend: {moved}')
ws_b.close()
ws_c.close()
def status_of(event, uid):
    return next((x.get('status') for x in (event or {}).get('participations', []) if x.get('userId') == uid), None)


# A groupless event with room for one: the creator holds the only place
solo = upsert_event(ta, {**ev_secret, 'title': 'Allein', 'invitedUsers': [b, c], 'maxUsers': 1, 'createGroup': False}, 200)[1] or {}
rejected_for(call('POST', '/events/participation', tb, body={'eventId': solo.get('id'), 'status': 'ACCEPTED'}, ok=400)[1], 'Event is full', 'accept a full groupless event')
check(hidden_from(tb, solo.get('id'), 'Allein') and event_for(ta, solo.get('id')) is not None, 'full from the start (maxUsers 1): only the creator gets it')
# The answer of someone without access is saved, but the reply holds nothing of the event
replies = [call('POST', '/events/participation', tb, body={'eventId': solo.get('id'), 'status': status}, ok=204)[1] for status in ('SEEN', 'DISMISSED', 'SEEN')]
check(replies == [''] * 3, f'full event: SEEN and DISMISSED of a friend without a place are answered without a body: {replies}')
check(status_of(event_for(ta, solo.get('id')), b) == 'DISMISSED', 'full event: that answer is saved')
rejected_for(call('POST', '/events/join', tb, body={'eventId': solo.get('id')}, ok=400)[1], 'no group to join', 'join an event without a chat')
# MAYBE (client 3.1.2): an answer that counts nowhere as going. The creator is always going, so no maybe for them
for eid, kind in [(solo.get('id'), 'groupless'), (ev_s, 'group')]:
    rejected_for(call('POST', '/events/participation', ta, body={'eventId': eid, 'status': 'MAYBE'}, ok=400)[1],
                 'you are always going', f'creator says maybe to an own {kind} event')
# Full is full for a maybe too: the group event (alice + bob) and the groupless one (alice holds the place)
rejected_for(call('POST', '/events/participation', tc, body={'eventId': ev_s, 'status': 'MAYBE'}, ok=400)[1], 'Event is full', 'maybe on a full group event')
rejected_for(call('POST', '/events/participation', tb, body={'eventId': solo.get('id'), 'status': 'MAYBE'}, ok=400)[1], 'Event is full', 'maybe on a full groupless event')
# Room for two (alice holds one): carol's maybe takes no place and SEEN keeps it; bob takes the last place, carol's maybe stays
pair = (upsert_event(ta, {**ev_secret, 'title': 'Zu zweit', 'invitedUsers': [b, c], 'maxUsers': 2, 'createGroup': False}, 200)[1] or {}).get('id', '0' * 24)
check(status_of(call('POST', '/events/participation', tc, body={'eventId': pair, 'status': 'MAYBE'}, ok=200)[1], c) == 'MAYBE', 'maybe: stored')
check(status_of(call('POST', '/events/participation', tc, body={'eventId': pair, 'status': 'SEEN'}, ok=200)[1], c) == 'MAYBE', 'maybe: SEEN afterwards changes nothing')
call('POST', '/events/participation', tb, body={'eventId': pair, 'status': 'ACCEPTED'}, ok=200)
check(status_of(event_for(ta, pair), c) == 'MAYBE', 'maybe: stays when the event fills up')
check(hidden_from(tc, pair, 'Zu zweit') and event_for(tb, pair) is not None, 'full groupless event: the maybe loses it, the going user keeps it')
for status in ('ACCEPTED', 'MAYBE'):
    rejected_for(call('POST', '/events/participation', tc, body={'eventId': pair, 'status': status}, ok=400)[1], 'Event is full', f'maybe user sets {status} on the now full event')
# A going user may still step back to maybe, which frees the place; then carol goes, says no, and maybe again
check(status_of(call('POST', '/events/participation', tb, body={'eventId': pair, 'status': 'MAYBE'}, ok=200)[1], b) == 'MAYBE', 'maybe: a going user steps back on a full event')
for status in ('ACCEPTED', 'DISMISSED', 'MAYBE'):
    check(status_of(call('POST', '/events/participation', tc, body={'eventId': pair, 'status': status}, ok=200)[1], c) == status, f'maybe: carol switches to {status}')
check(status_of(event_for(tb, pair), b) == 'MAYBE', 'a place is free again: bob stepped back and still has it')
# A group event with room: a maybe does not get into the chat; joining (or an admin add) turns it into ACCEPTED, a member can not say maybe
roomy = upsert_event(ta, {**ev_secret, 'title': 'Mit Platz', 'invitedUsers': [b, c], 'maxUsers': 5, 'createGroup': True}, 200)[1] or {}
roomy_id, roomy_chat = roomy.get('id', '0' * 24), roomy.get('chatId')
for tok in (tb, tc):
    call('POST', '/events/participation', tok, body={'eventId': roomy_id, 'status': 'MAYBE'}, ok=200)
check(b not in members_of(roomy_chat) and c not in members_of(roomy_chat), 'maybe: nobody got into the event chat')
call('POST', '/events/join', tc, body={'eventId': roomy_id}, ok=200)
add_member(ta, roomy_chat, b, 200)
roomy_now = event_for(ta, roomy_id)
check(status_of(roomy_now, c) == 'ACCEPTED' and status_of(roomy_now, b) == 'ACCEPTED', f'maybe: join and admin add both turn it into ACCEPTED: {roomy_now}')
rejected_for(call('POST', '/events/participation', tc, body={'eventId': roomy_id, 'status': 'MAYBE'}, ok=400)[1],
             'leave the group chat first', 'member says maybe to the event he is in')
# A full public event is hidden from everyone without a place, and comes back by itself when one gets free
pub_body = {**ev_secret, 'title': 'Fondue für drei', 'visibility': 'PUBLIC', 'invitedUsers': [c], 'maxUsers': 3, 'createGroup': True}
pub = upsert_event(ta, pub_body, 200)[1] or {}
pub_id, pub_chat = pub.get('id', '0' * 24), pub.get('chatId')
# An own friend of alice, who ended the friendship with dave further up
p, tp = make_user('pubfreund')
befriend(a, ta, p, tp)
outside = [(tc, 'an invited friend'), (tp, 'a friend'), (tf, 'a stranger')]
call('POST', '/events/participation', tc, body={'eventId': pub_id, 'status': 'MAYBE'}, ok=200)
call('POST', '/events/join', tb, body={'eventId': pub_id}, ok=200)
check(all(event_for(tok, pub_id) is not None for tok, _ in outside), 'public event with a place left: everyone gets it')
te_pub = make_user('pubgast')[1]
ws_b, ws_c, ws_p, ws_f = WS(tb), WS(tc), WS(tp), WS(tf)
time.sleep(.4)
call('POST', '/events/join', te_pub, body={'eventId': pub_id}, ok=200)
time.sleep(.6)
check(got_event(ws_b, pub_id) and only_removed(ws_c, pub_id) and only_removed(ws_p, pub_id) and not changes_of(ws_f, pub_id),
      'the last place is taken: live, the member gets the event, invited friend and friend only its removal, the stranger nothing')
clear(ws_b, ws_c, ws_p, ws_f)
for tok, who in outside:
    check(hidden_from(tok, pub_id, 'Fondue'), f'full public event: hidden from {who}')
check(all(event_for(tok, pub_id) is not None for tok in (ta, tb, te_pub)), 'full public event: the creator and both members keep it, the stranger among them too')
add_member(tb, pub_chat, b, 200, action='REMOVE_USER')
time.sleep(.6)
check(got_event(ws_b, pub_id) and got_event(ws_c, pub_id) and got_event(ws_p, pub_id) and not changes_of(ws_f, pub_id),
      'a member left: live, the event is back for everyone but the stranger')
check(not any(m.get('newEntry') for ws in (ws_b, ws_c, ws_p) for m in changes_of(ws, pub_id)), 'a member left: the event comes back silently, not as a new one')
clear(ws_b, ws_c, ws_p)
check(all(event_for(tok, pub_id) is not None for tok, _ in outside) and event_for(tb, pub_id) is not None, 'a member left: the event is back for everyone')
check(status_of(event_for(tc, pub_id), c) == 'MAYBE', 'a member left: the stored maybe is still there')
add_member(ta, pub_chat, p, 200)
time.sleep(.6)
check(only_removed(ws_b, pub_id) and only_removed(ws_c, pub_id) and got_event(ws_p, pub_id), 'an admin add takes the last place: live, only the new member keeps the event')
clear(ws_b, ws_c, ws_p)
check(hidden_from(tb, pub_id, 'Fondue') and event_for(tp, pub_id) is not None, 'an admin add takes the last place: hidden again, also from the one who left')
upsert_event(ta, {**pub_body, 'eventId': pub_id, 'maxUsers': 4}, 200)
time.sleep(.6)
check(got_event(ws_b, pub_id) and got_event(ws_c, pub_id), 'the creator raises the limit: live, the event is back')
clear(ws_b, ws_c, ws_p)
# Taken off the invite list of an invite-only event: the removal, not the new content
upsert_event(ta, {**pub_body, 'eventId': pub_id, 'maxUsers': 4, 'visibility': 'INVITED_FRIENDS_ONLY', 'invitedUsers': [p]}, 200)
time.sleep(.6)
check(only_removed(ws_b, pub_id) and only_removed(ws_c, pub_id) and got_event(ws_p, pub_id), 'an edit takes the event away from friend and invitee: live, only its removal')
upsert_event(ta, {**pub_body, 'eventId': pub_id, 'maxUsers': 4}, 200)
clear(ws_b, ws_c, ws_p)
check(all(event_for(tok, pub_id) is not None for tok in (tb, tc, tf)), 'the creator raises the limit: back for everyone')
upsert_event(ta, {**pub_body, 'eventId': pub_id, 'maxUsers': 2}, 200)
check(hidden_from(tf, pub_id, 'Fondue') and all(event_for(tok, pub_id) is not None for tok in (ta, tp, te_pub)), 'the limit drops below the members: hidden, everyone who is in keeps it')
# A member without an answer entry (joined before participations existed) still counts as in
mongo(f"db.events.updateOne({{_id: ObjectId('{pub_id}')}}, {{$pull: {{participations: {{userId: ObjectId('{p}')}}}}}})")
check(event_for(tp, pub_id) is not None, 'full event: a chat member without an answer keeps it')
# The creator leaves the chat of a full event: his place in it is free
upsert_event(ta, {**pub_body, 'eventId': pub_id, 'maxUsers': 3}, 200)
clear(ws_b, ws_c, ws_p)
add_member(ta, pub_chat, a, 200, action='REMOVE_USER')
time.sleep(.6)
check(got_event(ws_b, pub_id) and got_event(ws_c, pub_id) and event_for(tf, pub_id) is not None, 'the creator leaves the chat: a place is free, the event is back')
clear(ws_b, ws_c, ws_p)
call('DELETE', '/events/delete', ta, params={'eventid': pub_id, 'deletegroup': 'true', 'deleteevent': 'true'}, ok=200)
time.sleep(.6)
check(all(only_removed(ws, pub_id) for ws in (ws_b, ws_c, ws_p)), 'deleted event: live, only its removal without any content, also for a member')
for ws in (ws_b, ws_c, ws_p, ws_f):
    ws.close()
call('POST', '/users/removefriend/{id}', ta, vars={'id': p}, ok=200)
# Sign-up deadline (client 3.1.2): before the start, null or not sent = none. Once passed only the creator and
# the going users keep the event (every visibility); join, ACCEPTED and MAYBE are closed, stepping out stays
dl_body = {**ev_secret, 'title': 'Anmeldeschluss', 'invitedUsers': [b, c, d], 'maxUsers': None, 'createGroup': True}
dl_body['signupDeadline'] = dl_body['startDate'] - HOUR
rejected_for(upsert_event(ta, {**dl_body, 'signupDeadline': dl_body['startDate']}, 400)[1], 'must be before the start', 'deadline: at the start')
dl = upsert_event(ta, dl_body, 200)[1] or {}
dl_id, dl_chat = dl.get('id', '0' * 24), dl.get('chatId')
check(dl.get('signupDeadline') == dl_body['signupDeadline'], f'deadline: stored and returned: {dl.get("signupDeadline")}')
rejected_for(upsert_event(ta, {**dl_body, 'eventId': dl_id, 'startDate': dl_body['signupDeadline']}, 400)[1],
             'must be before the start', 'deadline: start moved onto the deadline')
check((upsert_event(ta, {**{k: v for k, v in dl_body.items() if k != 'signupDeadline'}, 'eventId': dl_id}, 200)[1] or {}).get('signupDeadline') is None,
      'deadline: not sent = none (old apps are cut off)')
call('POST', '/events/join', tb, body={'eventId': dl_id}, ok=200)  # bob is going, carol and dave have not answered
ws_dl_b, ws_dl_d = WS(tb), WS(td)
time.sleep(.4)
# A deadline in the past is allowed: it closes sign-up at once. Dave could see the event before this edit, so he hears that it is gone
dl_past = int(time.time() * 1000) - MIN
upsert_event(ta, {**dl_body, 'eventId': dl_id, 'signupDeadline': dl_past}, 200)
time.sleep(.6)
check(only_removed(ws_dl_d, dl_id) and got_event(ws_dl_b, dl_id), 'deadline moved into the past: dave only gets the removal, the going user the event')
ws_dl_b.messages.clear()
ws_dl_d.messages.clear()
upsert_event(ta, {**dl_body, 'eventId': dl_id, 'signupDeadline': dl_past, 'description': 'Anmeldung geschlossen', 'membersCanAdd': True}, 200)
time.sleep(.6)
check(got_event(ws_dl_b, dl_id) and only_removed(ws_dl_d, dl_id), 'deadline passed: an edit reaches the going user, the invitee without access only gets the removal')
# Nobody can join any more, so a member can not invite either (frank is bob's friend)
ws_f = WS(tf)
time.sleep(.4)
add_member(tb, dl_chat, f, 400, why='Sign-up is closed')
time.sleep(.6)
check(f not in (event_for(ta, dl_id) or {'invitedUsers': [f]}).get('invitedUsers', []) and not changes_of(ws_f, dl_id), 'invite after the deadline: not on the invite list, frank hears nothing')
ws_f.close()
ws_dl_b.close()
ws_dl_d.close()
check(event_for(tc, dl_id) is None and event_for(td, dl_id) is None, 'deadline passed: invitees who are not going no longer get the event')
code, synced = call('POST', '/events/sync', tc, body=[{'id': dl_id, 'timeStamp': '0'}], params={'page': 0, 'page_size': 400}, ok=200)
check(dl_id in (synced or {}).get('deletedEvents', []), 'deadline passed: sync removes it from the invitee')
check(event_for(tb, dl_id) is not None and event_for(ta, dl_id) is not None, 'deadline passed: the going user and the creator keep it')
for status in ('ACCEPTED', 'MAYBE'):
    rejected_for(call('POST', '/events/participation', tc, body={'eventId': dl_id, 'status': status}, ok=400)[1], 'Sign-up is closed', f'deadline passed: {status}')
rejected_for(call('POST', '/events/join', tc, body={'eventId': dl_id}, ok=400)[1], 'Sign-up is closed', 'deadline passed: join')
check(call('POST', '/events/participation', tc, body={'eventId': dl_id, 'status': 'DISMISSED'}, ok=204)[1] == '', 'deadline passed: stepping out stays, without the event in the reply')
check(status_of(event_for(ta, dl_id), c) == 'DISMISSED', 'deadline passed: that answer is saved')
add_member(ta, dl_chat, c, 200)
check(status_of(event_for(tc, dl_id), c) == 'ACCEPTED', 'deadline passed: an admin add still works, carol is going and has the event again')
upsert_event(ta, {**dl_body, 'eventId': dl_id}, 200)  # moved later again
check(event_for(td, dl_id) is not None, 'deadline moved later: open again for the invitees')
# Resolution by the scheduler, checked at the end: the going users keep their places, then the maybes earliest first until full
res_at = int(time.time() * 1000) + 30_000
res_solo = (upsert_event(ta, {**dl_body, 'title': 'Auflösung ohne Gruppe', 'createGroup': False, 'maxUsers': 3, 'signupDeadline': res_at}, 200)[1] or {}).get('id', '0' * 24)
res_grp = upsert_event(ta, {**dl_body, 'title': 'Auflösung mit Gruppe', 'createGroup': True, 'signupDeadline': res_at}, 200)[1] or {}
res_grp_id, res_grp_chat = res_grp.get('id', '0' * 24), res_grp.get('chatId')
for tok, eid, status in [(tc, res_solo, 'MAYBE'), (tb, res_solo, 'MAYBE'), (td, res_solo, 'ACCEPTED'), (tb, res_grp_id, 'MAYBE'), (td, res_grp_id, 'SEEN')]:
    call('POST', '/events/participation', tok, body={'eventId': eid, 'status': status}, ok=200)
    time.sleep(.05)  # the maybes' order is their answer time
ws_res_b, ws_res_c = WS(tb), WS(tc)
# Sign-up reminder one day before the deadline, checked at the end: due about 20 s from now
rem_at = int(time.time() * 1000) + DAY + 20_000
rem = upsert_event(ta, {**dl_body, 'title': 'Erinnerung Anmeldeschluss', 'signupDeadline': rem_at}, 200)[1] or {}
rem_id = rem.get('id', '0' * 24)
call('POST', '/events/participation', tc, body={'eventId': rem_id, 'status': 'MAYBE'}, ok=200)  # carol maybe, bob no answer
call('POST', '/events/join', td, body={'eventId': rem_id}, ok=200)  # dave going
# Full (alice + dave): bob and carol have nothing to decide any more, so no reminder for them
rem_full = (upsert_event(ta, {**dl_body, 'title': 'Erinnerung voll', 'maxUsers': 2, 'signupDeadline': rem_at}, 200)[1] or {}).get('id', '0' * 24)
call('POST', '/events/participation', tc, body={'eventId': rem_full, 'status': 'MAYBE'}, ok=200)
call('POST', '/events/join', td, body={'eventId': rem_full}, ok=200)
rem_short = (upsert_event(ta, {**dl_body, 'title': 'Anmeldeschluss bald', 'signupDeadline': int(time.time() * 1000) + DAY - HOUR}, 200)[1] or {}).get('id', '0' * 24)


def reminder_handled(eid):
    return mongo(f"var e = db.events.findOne({{_id: ObjectId('{eid}')}}); print(e && e.signupReminderSentFor ? 1 : 0)").strip() == '1'


check(reminder_handled(rem_short) and not reminder_handled(rem_id), 'sign-up reminder: a deadline set less than a day ahead is marked done at once, one further ahead stays open')
ws_rem = {u: WS(tok) for u, tok in ((a, ta), (b, tb), (c, tc), (d, td))}
# Unknown and malformed ids, bad values
for label, (method, path, kw, ok) in {
    'join an unknown event': ('POST', '/events/join', {'body': {'eventId': '0' * 24}}, 404),
    'join a malformed id': ('POST', '/events/join', {'body': {'eventId': 'nope'}}, 400),
    'answer an unknown event': ('POST', '/events/participation', {'body': {'eventId': '0' * 24, 'status': 'ACCEPTED'}}, 404),
    'answer a malformed id': ('POST', '/events/participation', {'body': {'eventId': 'nope', 'status': 'ACCEPTED'}}, 400),
    'answer with an unknown status': ('POST', '/events/participation', {'body': {'eventId': ev_s, 'status': 'OWNER'}}, 400),
    'delete an unknown event': ('DELETE', '/events/delete', {'params': {'eventid': '0' * 24, 'deleteevent': 'true'}}, 404),
    'delete a malformed id': ('DELETE', '/events/delete', {'params': {'eventid': 'nope', 'deleteevent': 'true'}}, 400),
}.items():
    call(method, path, tb, ok=ok, **kw)
rejected_for(upsert_event(tb, {**ev_secret, 'eventId': '0' * 24}, 404)[1], 'Existing event not found', 'edit an unknown event')
rejected_for(upsert_event(tb, {**ev_secret, 'eventId': 'nope'}, 400)[1], 'Invalid event id', 'edit a malformed event id')
for why, bad in [('Invalid max users', {'maxUsers': 0}), ('Invalid max users', {'maxUsers': 1001}), ('Invalid event title', {'title': ''}),
                 ('Invalid event title', {'title': 'x' * 1000}), ('Pick at most 5 reminders', {'reminderMinutes': [5, 10, 15, 20, 25, 30]}),
                 ('Pick at most 5 reminders', {'reminderMinutes': [3]}), ('Pick at most 5 reminders', {'reminderMinutes': [-5]})]:
    rejected_for(upsert_event(tb, {**ev_secret, 'createGroup': False, **bad}, 400)[1], why, f'event {bad}'[:80])
code, x = upsert_event(tb, {**ev_secret, 'createGroup': False, 'invitedUsers': ['nope']}, 400)
check(not any(e2.get('title') == secret_title and e2.get('creatorId') == b for e2 in (call('POST', '/events/sync', tb, body=[], params={'page': 0, 'page_size': 400}, ok=200)[1] or {}).get('updatedEvents', [])),
      'a rejected event leaves nothing behind')
# The token decides who creates: a creatorId in the body is ignored
code, spoofed = upsert_event(tf, {**event_b, 'title': 'Fremdes Fest', 'createGroup': False, 'creatorId': a, 'updatedBy': a}, (200, 400))
if code == 200:
    check(spoofed.get('creatorId') == f and spoofed.get('updatedBy') in (f, None), f'a creatorId in the body is ignored: {spoofed}')
    call('DELETE', '/events/delete', tf, params={'eventid': spoofed.get('id'), 'deleteevent': 'true'}, ok=200)
# A friends-only event is gone for a friend the moment the friendship ends
call('POST', '/users/addfriend/{id}', te, vars={'id': d}, ok=200)
call('POST', '/users/addfriend/{id}', td, vars={'id': e}, ok=200)
ev_fr = (upsert_event(td, {**event_b, 'title': 'Unter Freunden', 'visibility': 'FRIENDS_ONLY', 'createGroup': True}, 200)[1] or {}).get('id', '0' * 24)
check(event_for(te, ev_fr) is not None, 'FRIENDS_ONLY: a friend of the creator sees it')
call('POST', '/users/removefriend/{id}', te, vars={'id': d}, ok=200)
code, synced = call('POST', '/events/sync', te, body=[{'id': ev_fr, 'timeStamp': '0'}], params={'page': 0, 'page_size': 400}, ok=200)
check(ev_fr in (synced or {}).get('deletedEvents', []) and 'Unter Freunden' not in json.dumps(synced), 'unfriended: the event is listed as gone for the old friend')
rejected_for(call('POST', '/events/join', te, body={'eventId': ev_fr}, ok=400)[1], 'You can not access this event', 'old friend joins after the unfriend')
for eid, tok in ((ev_s, ta), (solo.get('id'), ta), (ev_fr, td)):
    call('DELETE', '/events/delete', tok, params={'eventid': eid, 'deletegroup': 'true', 'deleteevent': 'true'}, ok=200)

# ─── Events without an end date: over 8 hours after the start (docs/done/open-end-event-plan.md) ──
print('\n== Events without an end date')
TIMER_OVER = "The group's delete timer is already over"
u_olga, t_olga = make_user('olga')
u_otto, t_otto = make_user('otto')
u_omar, t_omar = make_user('omar')
for uid, tok in ((u_otto, t_otto), (u_omar, t_omar)):
    befriend(u_olga, t_olga, uid, tok)
oe_now = int(time.time() * 1000)


def open_event(title, started_ago, ok=200, **changed):
    """olga's event that started [started_ago] ms ago, without an end date and a group unless changed."""
    return upsert_event(t_olga, {**event_a, 'eventId': None, 'title': title, 'startDate': oe_now - started_ago, 'closeDate': None, 'invitedUsers': [], 'visibility': 'FRIENDS_ONLY',
                                 'maxUsers': None, 'groupDeleteDelay': 'ONE_DAY', 'createGroup': False, 'reminderMinutes': [], 'signupDeadline': None, **changed}, ok)[1] or {}


def oe_alerts(ws, eid):
    return [m.get('changes') for m in ws.messages if m.get('_class') == 'eventupdatealert' and m.get('eventId') == eid]


def sync_says_gone(tok, eid):
    code, synced = call('POST', '/events/sync', tok, body=[{'id': eid, 'timeStamp': '0'}], params={'page': 0, 'page_size': 400}, ok=200)
    return eid in (synced or {}).get('deletedEvents', []) and event_for(tok, eid) is None


# The sync: until 8 hours after the start, with an end date only until then
for title, ago, close, there in [('eben gestartet', MIN, None, True), ('kurz vor 8 Stunden', 8 * HOUR - 5 * MIN, None, True), ('nach 8 Stunden', 8 * HOUR + 5 * MIN, None, False),
                                 ('laeuft noch', 12 * HOUR, oe_now + HOUR, True), ('Ende vorbei', 3 * HOUR, oe_now - MIN, False)]:
    eid = open_event(f'Offen {title}', ago, closeDate=close).get('id', NO_CHAT)
    check((event_for(t_otto, eid) is not None) == there and sync_says_gone(t_otto, eid) != there, f'open end: "{title}" is {"still synced" if there else "gone"}')

# Deleted: before the start it is a cancellation, after it cleanup without an alert, and the recap counts it
ws_otto, ws_omar = WS(t_otto), WS(t_omar)
time.sleep(.4)
planned = open_event('Offen geplant', -3 * HOUR).get('id', NO_CHAT)
running = open_event('Offen laeuft', 3 * HOUR).get('id', NO_CHAT)
for eid in (planned, running):
    call('POST', '/events/participation', t_otto, body={'eventId': eid, 'status': 'ACCEPTED'}, ok=200)
clear(ws_otto, ws_omar)
open_event('Offen laeuft', 2 * HOUR, eventId=running)
time.sleep(.6)
check(oe_alerts(ws_otto, running) == [['START']], f'open end: moved after its start, the going user is alerted: {oe_alerts(ws_otto, running)}')
clear(ws_otto, ws_omar)
counted = (recap_of(t_otto).get('events') or {}).get('eventsJoinedAllTime')
for eid in (planned, running):
    call('DELETE', '/events/delete', t_olga, params={'eventid': eid, 'deleteevent': 'true'}, ok=200)
time.sleep(.6)
check(oe_alerts(ws_otto, planned) == [['CANCELLED']], f'open end: deleted before its start is cancelled: {oe_alerts(ws_otto, planned)}')
check(not oe_alerts(ws_otto, running) and only_removed(ws_otto, running), f'open end: deleted after its start, only the removal and no alert: {oe_alerts(ws_otto, running)}')
left = (recap_of(t_otto).get('events') or {}).get('eventsJoinedAllTime')
check(counted == 1 and left == 1, f'open end: deleted after its start it still counts in the recap: {counted} -> {left}')

# Leaving the chat after the start: the accept and the place stay, so the event stays full for the others
full = open_event('Offen voll', 3 * HOUR, maxUsers=2, createGroup=True)
full_id, full_chat = full.get('id', NO_CHAT), full.get('chatId') or NO_CHAT
call('POST', '/events/join', t_otto, body={'eventId': full_id}, ok=200)
check(event_for(t_omar, full_id) is None, 'open end: full after its start, a friend without a place does not get it')
clear(ws_otto, ws_omar)
call('POST', '/chats/changemembers', t_otto, body={'action': 'REMOVE_USER', 'chatId': full_chat, 'userId': u_otto}, ok=200)
time.sleep(.6)
check(stored_event(full_id)['participations'].get(u_otto) == 'ACCEPTED', f'open end: leaving the chat after the start keeps the accept: {stored_event(full_id)}')
check(not got_event(ws_omar, full_id) and event_for(t_omar, full_id) is None, 'open end: his place stays taken, a friend without one still does not get the event')
rejected_for(call('POST', '/events/join', t_omar, body={'eventId': full_id}, ok=400)[1], 'Event is full', 'open end: join on the place of someone who left after the start')
rejected_for(call('POST', '/events/participation', t_omar, body={'eventId': full_id, 'status': 'ACCEPTED'}, ok=400)[1], 'Event is full', 'open end: accept on the place of someone who left after the start')
call('POST', '/events/participation', t_otto, body={'eventId': full_id, 'status': 'ACCEPTED'}, ok=200)  # he holds his place
check(event_for(t_otto, full_id) is not None, 'open end: who left after the start keeps the event')
call('POST', '/events/join', t_otto, body={'eventId': full_id}, ok=200)
check(sorted(m.get('userId') for m in group_of(t_olga, full_chat).get('members', [])) == sorted([u_olga, u_otto]), 'open end: who left after the start can join again on the own place')
for ws in (ws_otto, ws_omar):
    ws.close()

# A group whose delete timer is already over is refused, and nothing is saved
for label, changed in [('a new event', {}), ('a new event with an end date', {'startDate': oe_now - 5 * HOUR, 'closeDate': oe_now - 2 * HOUR})]:
    rejected_for(open_event('Offen zu spaet', 2 * HOUR, 400, groupDeleteDelay='ONE_HOUR', createGroup=True, **changed), TIMER_OVER, f'group timer over: {label}')
check(mongo("print(db.events.countDocuments({title: 'Offen zu spaet'}) + db.chats.countDocuments({name: 'Offen zu spaet'}))").strip() == '0', 'group timer over: no event and no chat left behind')
kept_ev = open_event('Offen getrennt', -3 * HOUR, createGroup=True, groupDeleteDelay='ONE_HOUR')
kept_id, kept_chat = kept_ev.get('id', NO_CHAT), kept_ev.get('chatId') or NO_CHAT
call('DELETE', '/events/delete', t_olga, params={'eventid': kept_id, 'deletegroup': 'false', 'deleteevent': 'false'}, ok=200)
rejected_for(open_event('Offen umbenannt', 2 * HOUR, 400, eventId=kept_id, createGroup=True, groupDeleteDelay='ONE_HOUR'), TIMER_OVER, 'group timer over: reconnect the old chat')
kept_now = event_for(t_olga, kept_id) or {}
check((kept_now.get('title'), kept_now.get('startDate'), kept_now.get('chatId')) == ('Offen getrennt', oe_now + 3 * HOUR, None)
      and [m.get('userId') for m in group_of(t_olga, kept_chat).get('members', [])] == [u_olga],
      f'group timer over: the event and the old chat are unchanged: {kept_now}')
check(open_event('Offen umbenannt', 2 * HOUR, eventId=kept_id, createGroup=True, groupDeleteDelay='NEVER').get('chatId') == kept_chat, 'group without a timer: reconnected after the start')

# By the schedulers, checked at the end: the group goes with its timer and the event stays, a deadline set after the start is resolved
oe_timed = open_event('Offen Timer', 30 * MIN, createGroup=True, groupDeleteDelay='ONE_HOUR')
oe_timed_id, oe_timed_chat = oe_timed.get('id', NO_CHAT), oe_timed.get('chatId') or NO_CHAT
call('POST', '/events/join', t_otto, body={'eventId': oe_timed_id}, ok=200)
mongo(f"db.events.updateOne({{_id: ObjectId('{oe_timed_id}')}}, {{$set: {{startDate: {mongo_instant(oe_now - 2 * HOUR)}}}}})")
mongo(f"db.chats.updateOne({{_id: ObjectId('{oe_timed_chat}')}}, {{$set: {{expiresAt: {mongo_instant(oe_now - HOUR)}}}}})")
oe_closed = open_event('Offen Anmeldeschluss', 2 * HOUR).get('id', NO_CHAT)
call('POST', '/events/participation', t_otto, body={'eventId': oe_closed, 'status': 'MAYBE'}, ok=200)
open_event('Offen Anmeldeschluss', 2 * HOUR, eventId=oe_closed, signupDeadline=oe_now - 3 * HOUR)

# ─── Live locations: only friends it is shared with, only the fields shared ──
print('\n== Location privacy')
LOCATION_FRAMES = ('friendlocationchange', 'friendlocationssnapshot', 'snailtrailpointadded')


def location_text(ws):
    return json.dumps([m for m in ws.messages if m.get('_class') in LOCATION_FRAMES])


def live_of(ws, owner):
    return [m.get('friend', {}) for m in ws.messages if m.get('_class') == 'friendlocationchange' and m.get('friend', {}).get('userId') == owner]


def share(tok, friend, on, speed=True, trail=True, ok=200):
    return call('POST', '/users/sharelocation', tok, body={'friendId': friend, 'share': on, 'shareSpeedHeading': speed, 'shareSnailTrail': trail}, ok=ok)


# alice shares with bob only (set up above); carol is her friend without it, dave and frank are no friends of hers
spies = {u: WS(t) for u, t in ((b, tb), (c, tc), (d, td), (f, tf))}
time.sleep(.8)
check(a in location_text(spies[b]), 'connect: the snapshot holds alice for bob, who she shares with')
check(all(a not in location_text(spies[u]) for u in (c, d, f)), 'connect: no snapshot entry of alice for anyone she does not share with')
for w in spies.values():
    w.messages.clear()
ws_a = WS(ta)
time.sleep(.4)
ws_a.send({'_class': 'locationupdate', 'lat': 47.271828, 'long': 9.314159, 'speed': 7.5, 'heading': 90.0, 'altitude': 400.0, 'batteryLevel': 50})
time.sleep(.8)
check(any(x.get('speed') == 7.5 for x in live_of(spies[b], a)), 'live: bob gets alice\'s position with speed')
check(all('47.271828' not in location_text(spies[u]) and a not in location_text(spies[u]) for u in (c, d, f)), 'live: nobody else gets alice\'s position')
# Speed and heading off for bob: the position still comes, without them
share(ta, b, True, speed=False, trail=False)
spies[b].messages.clear()
ws_a.send({'_class': 'locationupdate', 'lat': 47.2719, 'long': 9.3142, 'speed': 8.5, 'heading': 91.0, 'altitude': 401.0, 'batteryLevel': 49})
time.sleep(.8)
got = live_of(spies[b], a)
check(bool(got) and all(x.get('speed') is None and x.get('heading') is None for x in got) and '8.5' not in location_text(spies[b]),
      f'speed and heading not shared: bob gets the position without them: {got}')
# Sharing off: nothing more, and the next connect holds no entry of alice
share(ta, b, False, speed=False, trail=False)
spies[b].messages.clear()
ws_a.send({'_class': 'locationupdate', 'lat': 47.272, 'long': 9.3143, 'speed': 1.0, 'heading': 1.0, 'altitude': 402.0, 'batteryLevel': 48})
time.sleep(.8)
check(not live_of(spies[b], a) and '47.272' not in location_text(spies[b]), 'sharing off: bob gets nothing more')
spies[b].close()
spies[b] = WS(tb)
time.sleep(.8)
check(a not in location_text(spies[b]), 'sharing off: bob\'s next snapshot holds no entry of alice')
share(ta, b, True)
# Sharing only goes to accepted friends: no share with a stranger, nobody, oneself or after an unfriend
for tok, target, label in [(tf, a, 'a stranger'), (tf, '0' * 24, 'nobody'), (tf, f, 'oneself'), (td, e, 'an old friend')]:
    share(tok, target, True, ok=404)
    call('POST', '/users/setwakepermission', tok, body={'friendId': target, 'allowWake': True}, ok=404)
share(tf, 'nope', True, ok=400)
for w in spies.values():
    w.messages.clear()
ws_a.messages.clear()
spies[f].send({'_class': 'locationupdate', 'lat': 47.333333, 'long': 9.444444, 'speed': 2.0, 'heading': 2.0, 'altitude': 403.0, 'batteryLevel': 47})
time.sleep(.8)
check(f not in location_text(ws_a) and '47.333333' not in location_text(ws_a), 'a stranger who tried to share: alice gets nothing of him')
# Frames that are no location are dropped, a forged owner id changes nothing
spies[f].send({'_class': 'locationupdate', 'lat': 999, 'long': 9.4, 'userId': a})
spies[f].send({'_class': 'friendlocationchange', 'friend': {'userId': a, 'coordinates': {'lat': 1.0, 'long': 1.0}}})
time.sleep(.8)
check('999' not in location_text(spies[b]) and '"lat": 1.0' not in location_text(spies[b]), 'forged location frames reach nobody')
code, row = 0, mongo(f"var l=db.users_locations.find({{userId: ObjectId('{a}')}}).sort({{_id: -1}}).limit(1).toArray()[0]; print(l ? JSON.stringify(l.location) : '')")
check('47.272' in row, f'a forged frame never becomes alice\'s position: {row}')
for w in list(spies.values()) + [ws_a]:
    w.close()

# ─── Profile data: only the owner changes it, only the right people read it ───
print('\n== Profile privacy')
call('POST', '/users/settings', td, body={'theme': 'geheim-dave-thema'}, ok=200)
dave_secret = {'email': 'dave2@test.local', 'settings': 'geheim-dave-thema'}
dave_private = {**dave_secret, 'phone': '+49 151 2222222', 'birth date': '1995-12-24', 'status': 'Neu da'}
spies = {u: WS(t) for u, t in ((c, tc), (f, tf))}
time.sleep(.4)
call('POST', '/users/changeprofile', td, body={'userId': d, 'newDescription': None, 'newStatus': 'Neu da', 'newEmail': None, 'newBirthDate': None,
                                               'newNickName': None, 'newPhoneNumber': '+49 151 2222222'}, ok=200)
time.sleep(.6)


def seen_of_dave(tok, ws=None):
    """Everything a user can get about dave: sync (fresh and with his id), lookup, search and the socket."""
    parts = [call('POST', '/users/sync', tok, body=[], ok=200)[1], call('POST', '/users/sync', tok, body=[{'id': d, 'timeStamp': '0'}], ok=200)[1],
             call('POST', '/users/lookup', tok, body={'userIds': [d]}, ok=200)[1], call('GET', '/users/availableusers', tok, params={'searchterm': 'dav'}, ok=200)[1]]
    return json.dumps(parts) + (json.dumps(ws.messages) if ws else '')


for who, tok, ws, hidden in [('friend carol', tc, spies[c], dave_secret), ('stranger frank', tf, spies[f], dave_private), ('old friend erin', te, None, dave_private)]:
    text = seen_of_dave(tok, ws)
    leaked = [k for k, v in hidden.items() if v in text]
    check(not leaked, f'{who} never gets dave\'s {", ".join(hidden)}: leaked {leaked}')
for w in spies.values():
    w.close()
# Another user's profile: a friend may only write the description and his own nickname, a stranger nothing
ALICE_FIELDS = "var u=db.users.findOne({_id: ObjectId('%s')}); print(JSON.stringify([u.email, u.userStatus, u.birthDate, u.phoneNumber, u.userDescription]))" % a
alice_before = mongo(ALICE_FIELDS)
profile = lambda uid, **x: {'userId': uid, 'newDescription': None, 'newStatus': None, 'newEmail': None, 'newBirthDate': None, 'newNickName': None,
                            'newPhoneNumber': None, **x}
call('POST', '/users/changeprofile', tb, body=profile(a, newStatus='gehackt', newEmail='evil@test.local', newBirthDate='2000-01-01', newPhoneNumber='+1 555 0000'), ok=200)
check(mongo(ALICE_FIELDS) == alice_before, f'a friend can not change alice\'s status, email, birth date or phone: {mongo(ALICE_FIELDS)}')
rejected_for(call('POST', '/users/changeprofile', tf, body=profile(a, newDescription='gehackt'), ok=400)[1], 'You are not friends', 'stranger writes alice\'s description')
rejected_for(call('POST', '/users/changeprofile', td, body=profile(a, newNickName='Opfer'), ok=400)[1], 'You are not friends', 'old friend sets a nickname')
call('POST', '/users/changeprofile', tf, body=profile('0' * 24, newDescription='x'), ok=404)
call('POST', '/users/changeprofile', tf, body=profile('nope', newDescription='x'), ok=400)
call('POST', '/users/changeprofile', tf, body=profile('x' * 30, newDescription='x'), ok=400)
check(mongo(ALICE_FIELDS) == alice_before, 'after every attack: alice\'s profile is unchanged')
# A nickname is only for the one who set it
call('POST', '/users/changeprofile', tb, body=profile(a, newNickName='Geheimname'), ok=200)
check('Geheimname' not in json.dumps(call('POST', '/users/sync', tc, body=[], ok=200)[1]) and 'Geheimname' not in json.dumps(call('POST', '/users/sync', ta, body=[], ok=200)[1]),
      'bob\'s nickname for alice reaches neither carol nor alice')
check('Geheimname' in json.dumps(call('POST', '/users/sync', tb, body=[], ok=200)[1]), 'bob sees his own nickname for alice')
call('POST', '/users/changeprofile', tb, body=profile(a, newNickName=''), ok=200)
# Another account's email, in any spelling, is never taken over
for mail in ('bob@test.local', 'BOB@Test.Local', ' bob@test.local '):
    call('POST', '/users/changeprofile', tf, body=profile(f, newEmail=mail), ok=(400, 409))
check(mongo("print(db.users.countDocuments({email: /^\\s*bob@test\\.local\\s*$/i}))") == '1', 'bob\'s email stays his alone')
check(mongo(f"print(db.users.findOne({{_id: ObjectId('{f}')}}).email)") == 'frank@test.local', 'frank keeps his own email')

# ─── Answers of user and chat changes: the changed row, exactly as the next sync would send it ──
# Own users: nele, piet and quin. The app stores the answer instead of running a sync.
print('\n== Changed rows as answers')
u_nele, t_nele = make_user('nele')
u_piet, t_piet = make_user('piet')
u_quin, t_quin = make_user('quin')


def same_row(tok, row, uid, kind, label):
    """row: the fresh sync row of uid, of this kind (_class), and nothing the next sync would send again."""
    row = row if isinstance(row, dict) else {}
    check(row.get('_class') == kind and row.get('id') == uid and row == sync_row(tok, uid), f'{label}: the answer is the {kind} row of the sync: {str(row)[:200]}')
    again = call('POST', '/users/sync', tok, body=[{'id': uid, 'timeStamp': str(row.get('updatedAt', 0))}], ok=200)[1]
    check(uid not in [r.get('id') for r in again.get('updatedUsers', [])], f'{label}: the next sync does not send the row again')


def same_chat(tok, row, cid, label):
    check(isinstance(row, dict) and row.get('id') == cid and row == chat_row(tok, cid), f'{label}: the answer is the chat of the sync: {str(row)[:200]}')


def user_answer(method_route, tok, uid, kind, label, **kw):
    row = call('POST', method_route, tok, ok=200, **kw)[1]
    same_row(tok, row, uid, kind, label)
    return row if isinstance(row, dict) else {}


def user_changes(ws, uid):
    return [m for m in frames(ws, 'userchange') if (m.get('user') or {}).get('id') == uid]


picture = lambda field='profilepic', extra=(): dict(zip(('data', 'ctype'), multipart([*extra, (field, PNG, 'p.png', 'image/png')])))

# The own row
row = user_answer('/users/changeusername', t_nele, u_nele, 'self', 'username', text='nelly')
check(row.get('username') == 'nelly', f'username: the new name is in the answer: {row.get("username")}')
pic_before = row.get('profilePicUpdatedAt') or 0
row = user_answer('/users/setprofilepic', t_nele, u_nele, 'self', 'own picture', **picture())
check(row.get('profilePicUpdatedAt', 0) > pic_before, 'own picture: new profilePicUpdatedAt')
for on in (False, True, True):
    row = user_answer('/users/setwakeglobal', t_nele, u_nele, 'self', f'wake master switch {on}', body={'enabled': on})
    check(row.get('allowWakeGlobal') is on, f'wake master switch {on}: in the answer, also when nothing changed')
row = user_answer('/users/settings', t_nele, u_nele, 'self', 'settings', body={'theme': 'nele-thema'})
check((row.get('settings') or {}).get('theme') == 'nele-thema', f'settings: the new theme is in the answer: {str(row.get("settings"))[:120]}')
user_answer('/users/settings', t_nele, u_nele, 'self', 'settings without a change', body={})
row = user_answer('/users/changeprofile', t_nele, u_nele, 'self', 'own profile', body=profile(u_nele, newStatus='Am See', newPhoneNumber='+43 664 3333333'))
check((row.get('userStatus'), row.get('phoneNumber')) == ('Am See', '+43 664 3333333'), f'own profile: the new values are in the answer: {str(row)[:200]}')
row = user_answer('/users/changeprofile', t_nele, u_nele, 'self', 'own profile without a change', body=profile(u_nele))
check(row.get('phoneNumber') == '+43 664 3333333', 'own profile: a missing phone number leaves it as it is')
row = user_answer('/users/changeprofile', t_nele, u_nele, 'self', 'phone number cleared', body=profile(u_nele, newPhoneNumber=''))
check(row.get('phoneNumber') is None, f'own profile: an empty phone number clears it: {row.get("phoneNumber")}')

# The other user's row: request, accept, and a request between friends
row = user_answer('/users/addfriend/{id}', t_nele, u_piet, 'simple', 'friend request', vars={'id': u_piet})
check((row.get('friendShipStatus'), row.get('requesterId')) == ('PENDING', u_nele), f'friend request: pending, sent by the caller: {str(row)[:200]}')
user_answer('/users/addfriend/{id}', t_nele, u_piet, 'simple', 'friend request again', vars={'id': u_piet})
user_answer('/users/addfriend/{id}', t_piet, u_nele, 'friend', 'friend request accepted', vars={'id': u_nele})
user_answer('/users/addfriend/{id}', t_piet, u_nele, 'friend', 'friend request between friends', vars={'id': u_nele})
befriend(u_nele, t_nele, u_quin, t_quin)
row = user_answer('/users/changeprofile', t_nele, u_piet, 'friend', 'nickname and description of a friend', body=profile(u_piet, newNickName='Pit', newDescription='Segelt'))
check((row.get('nickName'), row.get('userDescription')) == ('Pit', 'Segelt'), f'friend\'s profile: the new values are in the answer: {str(row)[:200]}')
for on in (True, True, False):
    row = user_answer('/users/setwakepermission', t_nele, u_piet, 'friend', f'wake permission {on}', body={'friendId': u_piet, 'allowWake': on})
    check(row.get('allowWake') is on, f'wake permission {on}: in the answer')

# Private settings only reach the own devices; a friend only hears of who may see the picture and the tags
ws_nele, ws_nele2, ws_piet = WS(t_nele), WS(t_nele), WS(t_piet)


def newer_row(tok, uid, since):
    """uid's row in a sync of a client that has the row from `since`, None when it gets nothing."""
    body = call('POST', '/users/sync', tok, body=[{'id': uid, 'timeStamp': str(since)}], ok=200)[1]
    return next((r for r in body.get('updatedUsers', []) if r.get('id') == uid), None)


def settings_reach(body, label, own=True, friends=False):
    """Changes nele's settings and checks who hears of it, by socket and by the next sync."""
    own_before, friend_before = sync_row(t_nele, u_nele)['updatedAt'], sync_row(t_piet, u_nele)['updatedAt']
    time.sleep(.3)
    for w in (ws_nele, ws_nele2, ws_piet):
        w.messages.clear()
    answer = user_answer('/users/settings', t_nele, u_nele, 'self', f'settings {label}', body=body)
    time.sleep(.6)
    for w in (ws_nele, ws_nele2):
        got = [m['user'].get('updatedAt') for m in user_changes(w, u_nele)]
        check(got == ([answer.get('updatedAt')] if own else []), f'settings {label}: own device, socket: {got}')
    got = [m['user'].get('_class') for m in user_changes(ws_piet, u_nele)]
    check(got == (['friend'] if friends else []), f'settings {label}: friend, socket: {got}')
    check((answer.get('updatedAt', 0) > own_before) is own and (newer_row(t_nele, u_nele, own_before) is not None) is own, f'settings {label}: own devices, sync')
    check((newer_row(t_piet, u_nele, friend_before) is not None) is friends and (sync_row(t_piet, u_nele)['updatedAt'] > friend_before) is friends, f'settings {label}: friend, sync')
    return answer


# make_user copied bob's settings: start from known values
call('POST', '/users/settings', t_nele, body={'mapSightingPush': False, 'developerSettings': False, 'notificationAreas': [], 'quickReactions': [], 'tagVisibility': {},
                                              'profilePicVisibility': 'FRIENDS_AND_GROUPS'}, ok=200)
for body, label in (({'theme': 'nur-fuer-mich'}, 'theme'), ({'quickReactions': ['👍']}, 'quick reactions'), ({'notificationAreas': [area('nele-1', box(47.0, 9.0))]}, 'notification area'),
                    ({'mapSightingPush': True, 'developerSettings': True}, 'two private ones')):
    settings_reach(body, label)
settings_reach({'theme': 'nur-fuer-mich', 'mapSightingPush': True}, 'without a change', own=False)
settings_reach({'profilePicVisibility': 'PUBLIC'}, 'picture visibility', friends=True)
settings_reach({'tagVisibility': {'sport': 'FRIENDS'}}, 'tag visibility', friends=True)
settings_reach({'theme': 'wieder-hell', 'profilePicVisibility': 'FRIENDS_AND_GROUPS'}, 'private and visible in one request', friends=True)
settings_reach({'theme': 'und-dunkel', 'profilePicVisibility': 'FRIENDS_AND_GROUPS'}, 'visible one sent unchanged')

# What the user has already seen: every device sends its whole block, the server adds it up and nothing goes back
def seen_after(body, label, expected, own=True):
    got = (settings_reach({'seen': body}, f'seen: {label}', own=own).get('settings') or {}).get('seen')
    check(got == expected, f'seen: {label}: {got}')


mongo(f"db.users.updateOne({{_id: ObjectId('{u_nele}')}}, {{$unset: {{'settings.seen': ''}}}})")  # an account from before the block
nothing_seen = {'onboardingSeen': False, 'tourTags': [], 'privacySetupVersion': None, 'changelogVersion': None, 'feedbackTabs': {}, 'lastContributePopupShown': 0, 'lastDismissedAnnouncementId': 0}
seen_after({}, 'an empty block', nothing_seen, own=False)
seen_after({**nothing_seen, 'tourTags': None, 'feedbackTabs': None}, 'a block with nothing in it', nothing_seen, own=False)
first_seen = {'onboardingSeen': True, 'tourTags': ['chat', 'about_me'], 'privacySetupVersion': '3.1.0', 'changelogVersion': '3.9.1', 'feedbackTabs': {'REQUESTS': NOW - 1000, 'BUGS': NOW - 2000},
              'lastContributePopupShown': NOW - 3000, 'lastDismissedAnnouncementId': 2}
seen_after(first_seen, 'the first block', first_seen)
seen_after(first_seen, 'the same block again', first_seen, own=False)
seen_after(nothing_seen, 'a new device with an empty block', first_seen, own=False)
seen_after({'onboardingSeen': False, 'tourTags': ['chat'], 'privacySetupVersion': '3.0.9', 'changelogVersion': '3.9', 'feedbackTabs': {'REQUESTS': NOW - 5000},
            'lastContributePopupShown': NOW - 9000, 'lastDismissedAnnouncementId': 1}, 'a device that knows less', first_seen, own=False)
seen_after({'privacySetupVersion': '3.1'}, 'the same version written shorter', first_seen, own=False)
more_seen = {**first_seen, 'tourTags': ['chat', 'about_me', 'map'], 'changelogVersion': '3.10.0', 'feedbackTabs': {'REQUESTS': NOW - 1000, 'BUGS': NOW - 1500, 'GAMES': NOW - 1}}
seen_after({'tourTags': ['map', 'chat', 'map'], 'changelogVersion': '3.10.0', 'feedbackTabs': {'BUGS': NOW - 1500, 'GAMES': NOW - 1}}, 'another device adds its part, 3.10.0 is above 3.9.1', more_seen)
seen_after({'changelogVersion': '3.9.9'}, '3.9.9 is below 3.10.0', more_seen, own=False)
more_seen = {**more_seen, 'lastContributePopupShown': NOW - 2000, 'lastDismissedAnnouncementId': 6}
seen_after({'lastContributePopupShown': NOW - 2000, 'lastDismissedAnnouncementId': 6}, 'popup and announcement inside the block', more_seen)
row = settings_reach({'theme': 'mit-seen'}, 'theme after the seen block')
check(row['settings']['seen'] == more_seen, 'seen: a request without the block leaves it alone')
check('"seen"' not in json.dumps([sync_row(t_piet, u_nele), lookup(t_piet, [u_nele])]), 'seen: never in another user\'s row')
row = settings_reach({'seen': {'feedbackTabs': {'IMPLEMENTED': NOW + 30 * DAY}, 'lastContributePopupShown': NOW + 30 * DAY}}, 'seen: times in the future')
future_times = [row['settings']['seen']['feedbackTabs'].get('IMPLEMENTED', 0), row['settings']['seen']['lastContributePopupShown']]
check(all(abs(t - time.time() * 1000) < 10_000 for t in future_times), f'seen: times in the future are stored as the server\'s time: {future_times}')
row = sync_row(te, e)
check(row['settings']['seen'] == {**nothing_seen, 'lastContributePopupShown': row['createdAt']}, f'seen: a new account starts with its registration time for the contribute popup, rest empty: {row["settings"]["seen"]}')
# Devices at the same moment: a user is saved as a whole, none may undo the other
at_once(*[lambda i=i: call('POST', '/users/settings', t_nele, body={'seen': {'tourTags': [f'gleichzeitig_{i}']}}, ok=200) for i in range(8)],
        lambda: call('POST', '/users/settings', t_nele, body={'language': 'it'}, ok=200), lambda: call('POST', '/users/settings', t_nele, body={'mapStyle': 'zugleich'}, ok=200))
own_settings = sync_row(t_nele, u_nele)['settings']
check({f'gleichzeitig_{i}' for i in range(8)} | set(more_seen['tourTags']) == set(own_settings['seen']['tourTags']) and own_settings['language'] == 'it' and own_settings['mapStyle'] == 'zugleich',
      f'settings: ten changes at the same moment, none is lost: {own_settings["seen"]["tourTags"]}, {own_settings["language"]}, {own_settings["mapStyle"]}')
row = user_answer('/users/changeprofile', t_nele, u_nele, 'self', 'own profile after a private setting', body=profile(u_nele, newStatus='Zurück'))
check((newer_row(t_piet, u_nele, row.get('updatedAt', 0) - 1) or {}).get('userStatus') == 'Zurück', 'own profile after a private setting: the friend still gets it')
for w in (ws_nele, ws_nele2, ws_piet):
    w.close()

# Location sharing: the own row only when its locationShared flips (first friend on, last friend off)
for friend, on, speed, own in [(u_piet, True, True, True), (u_piet, True, False, False), (u_piet, True, False, False), (u_quin, True, True, False),
                               (u_piet, False, False, False), (u_quin, False, False, True)]:
    label = f'share location {"piet" if friend == u_piet else "quin"} on={on} speed={speed}'
    body = share(t_nele, friend, on, speed=speed, trail=False)[1]
    rows = {r.get('id'): r for r in body.get('updatedUsers', [])} if isinstance(body, dict) else {}
    check(set(rows) == ({friend, u_nele} if own else {friend}) and body.get('deletedUsers') == [], f'{label}: rows in the answer: {list(rows)}')
    same_row(t_nele, rows.get(friend), friend, 'friend', label)
    check(rows.get(friend, {}).get('shareLocation') is on, f'{label}: shareLocation in the answer')
    if own:
        check(rows.get(u_nele) == sync_row(t_nele, u_nele) and rows.get(u_nele, {}).get('locationShared') is on, f'{label}: the own row with the new locationShared')

# Decline: the id without a shared chat, the simple row with one; the push to both sides says the same
ws_piet, ws_quin = WS(t_piet), WS(t_quin)
time.sleep(.4)
call('POST', '/users/addfriend/{id}', t_piet, vars={'id': u_quin}, ok=200)
settle()
for w in (ws_piet, ws_quin):
    w.messages.clear()
for label in ('decline', 'decline again (no row left)'):
    body = call('POST', '/users/denyfriend/{id}', t_quin, vars={'id': u_piet}, ok=200)[1]
    check(body == {'updatedUsers': [], 'deletedUsers': [u_piet]}, f'{label} without a shared chat: the id in deletedUsers: {str(body)[:200]}')
settle()
for w, other, who in ((ws_piet, u_quin, 'piet'), (ws_quin, u_piet, 'quin')):
    check([m.get('deleted') for m in user_changes(w, other)] == [True], f'decline without a shared chat: {who} gets one userchange, deleted')
chat_answers = create_chat(t_nele, 'Antworten', [u_piet, u_quin]).get('id', NO_CHAT)
call('POST', '/users/addfriend/{id}', t_piet, vars={'id': u_quin}, ok=200)
pending = sync_row(t_piet, u_quin) or {}
settle()
for w in (ws_piet, ws_quin):
    w.messages.clear()
body = call('POST', '/users/denyfriend/{id}', t_quin, vars={'id': u_piet}, ok=200)[1]
check(body.get('deletedUsers') == [] and len(body.get('updatedUsers', [])) == 1, f'decline with a shared chat: the row in updatedUsers: {str(body)[:200]}')
same_row(t_quin, (body.get('updatedUsers') or [None])[0], u_piet, 'simple', 'decline with a shared chat')
settle()
for w, tok, other, who in ((ws_piet, t_piet, u_quin, 'piet'), (ws_quin, t_quin, u_piet, 'quin')):
    got = user_changes(w, other)
    check(len(got) == 1 and got[0].get('deleted') is False and got[0].get('user') == sync_row(tok, other) and got[0]['user'].get('friendShipStatus') is None,
          f'decline with a shared chat: {who} gets the simple row, not deleted: {str(got)[:200]}')
body = call('POST', '/users/sync', t_piet, body=[{'id': u_quin, 'timeStamp': str(pending.get('updatedAt', 0))}], ok=200)[1]
check([r.get('friendShipStatus') for r in body.get('updatedUsers', []) if r.get('id') == u_quin] == [None], 'declined while offline: the next sync replaces the pending row')

# Unfriend: the DIRECT chat stays, so both keep the simple row; a device that was offline learns it too
befriend(u_piet, t_piet, u_quin, t_quin)
as_friend = sync_row(t_quin, u_piet) or {}
settle()
for w in (ws_piet, ws_quin):
    w.messages.clear()
body = call('POST', '/users/removefriend/{id}', t_piet, vars={'id': u_quin}, ok=200)[1]
check(body.get('deletedUsers') == [] and len(body.get('updatedUsers', [])) == 1, f'unfriend: the row in updatedUsers: {str(body)[:200]}')
same_row(t_piet, (body.get('updatedUsers') or [None])[0], u_quin, 'simple', 'unfriend')
settle()
for w, tok, other, who in ((ws_piet, t_piet, u_quin, 'piet'), (ws_quin, t_quin, u_piet, 'quin')):
    got = user_changes(w, other)
    check(bool(got) and all(m.get('deleted') is False for m in got) and got[-1].get('user') == sync_row(tok, other), f'unfriend: {who} gets the simple row, not deleted: {str(got)[:200]}')
body = call('POST', '/users/sync', t_quin, body=[{'id': u_piet, 'timeStamp': str(as_friend.get('updatedAt', 0))}], ok=200)[1]
check([r.get('_class') for r in body.get('updatedUsers', []) if r.get('id') == u_piet] == ['simple'], 'unfriended while offline: the next sync replaces the friend row')
for w in (ws_piet, ws_quin):
    w.close()

# Chats: picture and settings answer with the chat, member changes like /chats/sync
before = chat_row(t_nele, chat_answers) or {}
row = call('POST', '/chats/setprofilepic', t_nele, ok=200, **picture(extra=[('chatid', chat_answers, None, None)]))[1]
same_chat(t_nele, row, chat_answers, 'chat picture')
check(isinstance(row, dict) and (row.get('profilePicUpdatedAt') or 0) > (before.get('profilePicUpdatedAt') or 0), 'chat picture: new profilePicUpdatedAt')
for label, fields, key, want in [('name', {'name': 'Antworten zwei'}, 'name', 'Antworten zwei'), ('mute', {'muted': True}, 'ownMuted', True),
                                 ('mute again', {'muted': True}, 'ownMuted', True), ('nothing', {}, 'name', 'Antworten zwei')]:
    row = call('POST', '/chats/settings', t_nele, body={'chatId': chat_answers, **fields}, ok=200)[1]
    same_chat(t_nele, row, chat_answers, f'chat settings, {label}')
    check(isinstance(row, dict) and row.get(key) == want, f'chat settings, {label}: {key} in the answer')


def member_change(tok, action, uid, cid, kind, label):
    """kind: the only list of the answer that holds something, and that is this chat."""
    body = call('POST', '/chats/changemembers', tok, body={'action': action, 'userId': uid, 'chatId': cid}, ok=200)[1]
    body = body if isinstance(body, dict) else {}
    ids = {k: [x.get('id') if isinstance(x, dict) else x for x in v] for k, v in body.items()}
    check(ids == {'updatedChats': [], 'leftChats': [], 'deletedChats': [], kind: [cid]}, f'{label}: the chat in {kind}: {ids}')
    if kind == 'updatedChats':
        same_chat(tok, (body.get(kind) or [None])[0], cid, label)


member_change(t_nele, 'MAKE_ADMIN', u_piet, chat_answers, 'updatedChats', 'make admin')
member_change(t_nele, 'REMOVE_ADMIN', u_piet, chat_answers, 'updatedChats', 'remove admin')
member_change(t_nele, 'REMOVE_USER', u_piet, chat_answers, 'updatedChats', 'remove a member')
member_change(t_nele, 'ADD_USER', u_piet, chat_answers, 'updatedChats', 'add a member')
member_change(t_quin, 'REMOVE_USER', u_quin, chat_answers, 'leftChats', 'leave')
member_change(t_piet, 'REMOVE_USER', u_piet, chat_answers, 'leftChats', 'leave as the second last')
member_change(t_nele, 'REMOVE_USER', u_nele, chat_answers, 'deletedChats', 'leave as the last member')
# A member of an event chat only invites: the chat is unchanged and still the answer
befriend(u_piet, t_piet, u_quin, t_quin)
answer_event = upsert_event(t_nele, {**event_p, 'title': 'Antworten Lauf'}, 200)[1] or {}
call('POST', '/events/join', t_piet, body={'eventId': answer_event.get('id')}, ok=200)
event_chat = answer_event.get('chatId') or NO_CHAT
before = chat_row(t_piet, event_chat)
member_change(t_piet, 'ADD_USER', u_quin, event_chat, 'updatedChats', 'invite to the event of the chat')
check(before is not None and chat_row(t_piet, event_chat) == before, 'invite to the event of the chat: the chat is unchanged')
call('DELETE', '/events/delete', t_nele, params={'eventid': answer_event.get('id'), 'deletegroup': 'true', 'deleteevent': 'true'}, ok=200)

# ─── Refusal matrix: every refusal of the message and chat routes, with its status and reason ──
# One call per rule in MessageController, MessageService, PollMapper, ChatController and ChatService:
# the call must be refused for exactly that reason, and a refused call changes nothing.
um, tm = make_user('mia')
un, tn = make_user('noa')
uq, tq = make_user('ole')
befriend(um, tm, un, tn)
befriend(um, tm, uq, tq)
MN = direct_chat_id(um, un)
G3 = create_chat(tm, 'Matrix', [un, uq]).get('id', NO_CHAT)
cmid = lambda: str(uuid.uuid4())


def text_body(cid, content='Hallo', **fields):
    return {'messageId': None, 'chatId': cid, 'msgType': 'TEXT', 'content': content, 'answerId': None, 'clientMessageId': cmid(), **fields}


def deny(why, method, route, tok, label, ok=400, **kw):
    """A refusal for one reason: the status and the reason, in the body or (see Hidden) in the log."""
    code, body = call(method, route, tok, ok=ok, **kw)
    rejected_for(body, why, label)
    return body


def version_of(mid):
    return mongo(f"print(Number(db.messages.findOne({{_id: ObjectId('{mid}')}}).version))").strip()


# Send text: ids, client message id, content
deny('Invalid chat ID', 'POST', '/messages/send/text', tm, 'send: chat id not an id', body=text_body('nope'))
deny('Invalid message ID', 'POST', '/messages/send/text', tm, 'send: message id not an id', body=text_body(MN, messageId='nope'))
deny('Invalid answer ID', 'POST', '/messages/send/text', tm, 'send: answer id not an id', body=text_body(MN, answerId='nope'))
deny('Invalid client message ID', 'POST', '/messages/send/text', tm, 'send: client message id with a space', body=text_body(MN, clientMessageId='not valid!'))
deny('Invalid client message ID', 'POST', '/messages/send/text', tm, 'send: client message id too short', body=text_body(MN, clientMessageId='abc'))
deny('Client message ID too long', 'POST', '/messages/send/text', tm, 'send: client message id too long', body=text_body(MN, clientMessageId='a' * 37))
deny('Content must not be blank', 'POST', '/messages/send/text', tm, 'send: blank text', body=text_body(MN, content='   '))
deny('Content too long', 'POST', '/messages/send/text', tm, 'send: text over 10000 characters', body=text_body(MN, content='x' * 10_001))
deny('Chat ID too long', 'POST', '/messages/send/text', tm, 'send: chat id too long', body=text_body('a' * 25))
first = send_to(tm, MN, 'Erste') or {}
deny('Answered message not found', 'POST', '/messages/send/text', tm, 'send: answer to an unknown message', ok=404, body=text_body(MN, answerId='0' * 24))
other = send_to(tm, G3, 'In der Gruppe') or {}
deny('Answered message not found', 'POST', '/messages/send/text', tm, 'send: answer to a message of another chat', ok=404, body=text_body(MN, answerId=other.get('messageId')))
ok_answer = call('POST', '/messages/send/text', tm, body=text_body(MN, 'Antwort', answerId=first.get('messageId')), ok=200)[1] or {}
check(ok_answer.get('answerId') == first.get('messageId'), 'send: an answer to a visible message of the same chat is kept')
# The same client message id twice: one message (a retried send)
same = cmid()
r1 = call('POST', '/messages/send/text', tm, body=text_body(MN, 'Einmal', clientMessageId=same), ok=200)[1] or {}
r2 = call('POST', '/messages/send/text', tm, body=text_body(MN, 'Zweimal', clientMessageId=same), ok=200)[1] or {}
check(r1.get('messageId') and r1.get('messageId') == r2.get('messageId') and r2.get('content') == 'Einmal', 'send: a repeated client message id answers the first message, nothing new')
# Edit through the send route (messageId set): only the sender, only text
edited = call('POST', '/messages/send/text', tm, body=text_body(MN, 'Erste (neu)', messageId=first.get('messageId')), ok=200)[1] or {}
check(edited.get('messageId') == first.get('messageId') and edited.get('content') == 'Erste (neu)' and edited.get('edited') is True, 'send with a message id edits that message')
deny('Only the sender can edit a message', 'POST', '/messages/send/text', tn, 'send with a message id of the partner', body=text_body(MN, 'Fremd', messageId=first.get('messageId')))

# Image and audio
mp = multipart([('image', b'this is no picture', 'x.png', 'image/png'), json_part('request', {'messageId': None, 'chatId': MN, 'msgType': 'IMAGE', 'content': '', 'answerId': None, 'clientMessageId': cmid()})])
code, body = call('POST', '/messages/send/image', tm, data=mp[0], ctype=mp[1], ok=400)
check('image' in str(body).lower(), f'image: bytes that are no image are refused: {str(body)[:120]}')
mp = multipart([json_part('request', {'messageId': None, 'chatId': MN, 'msgType': 'IMAGE', 'content': '', 'answerId': None, 'clientMessageId': cmid()})])
deny("Missing request part 'image'", 'POST', '/messages/send/image', tm, 'image: no image part', data=mp[0], ctype=mp[1])
mp = multipart([('image', PNG, 'p.png', 'image/png'), json_part('request', {'messageId': None, 'chatId': MN, 'msgType': 'IMAGE', 'content': 'x' * 10_001, 'answerId': None, 'clientMessageId': cmid()})])
deny('Content too long', 'POST', '/messages/send/image', tm, 'image: caption over 10000 characters', data=mp[0], ctype=mp[1])
mp = multipart([('audio', b'', 'a.m4a', 'audio/mp4'), json_part('request', {'messageId': None, 'chatId': MN, 'msgType': 'AUDIO', 'answerId': None, 'clientMessageId': cmid()})])
code, body = call('POST', '/messages/send/audio', tm, data=mp[0], ctype=mp[1], ok=400)
check('audio' in str(body).lower(), f'audio: an empty file is refused: {str(body)[:120]}')
mp = multipart([json_part('request', {'messageId': None, 'chatId': MN, 'msgType': 'AUDIO', 'answerId': None, 'clientMessageId': cmid()})])
deny("Missing request part 'audio'", 'POST', '/messages/send/audio', tm, 'audio: no audio part', data=mp[0], ctype=mp[1])
img = image_to(tm, MN) or {}
deny('You can not access not image messages on this endpoint', 'GET', '/messages/images/{id}', tm, 'image route with a text message', vars={'id': first.get('messageId')})
deny('You can not access not audio messages on this endpoint', 'GET', '/messages/audios/{id}', tm, 'audio route with an image message', vars={'id': img.get('messageId')})
deny('Invalid message ID', 'GET', '/messages/images/{id}', tm, 'image route with a bad id', vars={'id': 'nope'})
deny('Invalid message ID', 'GET', '/messages/audios/{id}', tm, 'audio route with a bad id', vars={'id': 'nope'})
call('GET', '/messages/images/{id}', tm, vars={'id': '0' * 24}, ok=404)


# Polls: every rule of a new poll
def mpoll(**over):
    base = {'title': 'Matrix', 'description': None, 'maxAnswers': None, 'customAnswersEnabled': False, 'maxAllowedCustomAnswers': None,
            'visibility': 'PUBLIC', 'closeDate': None, 'voteOptions': [{'text': 'A'}, {'text': 'B'}], 'allowDeleteOptions': False,
            'showCheckboxes': True, 'visibleToAll': True}
    return {**base, **over}


def send_poll(tok, cid, p, ok=200):
    return call('POST', '/messages/send/poll', tok, body={'chatId': cid, 'msgType': 'POLL', 'answerId': None, 'poll': p, 'clientMessageId': cmid()}, ok=ok)[1]


def nested(levels):
    p = mpoll(voteOptions=[{'text': 'Ende'}])
    for _ in range(levels):
        p = mpoll(voteOptions=[{'text': 'Weiter', 'subPoll': p}])
    return p


for why, p, label in [
    ('Invalid poll title', mpoll(title='   '), 'blank title'),
    ('Invalid poll title', mpoll(title='t' * 201), 'title over 200'),
    ('Invalid poll description', mpoll(description='d' * 501), 'description over 500'),
    ('Poll can have at most 20 vote options', mpoll(voteOptions=[{'text': f'O{i}'} for i in range(21)]), '21 options'),
    ('Poll must have at least 1 vote option unless custom answers are enabled', mpoll(voteOptions=[]), 'no options'),
    ('Invalid maxAnswers', mpoll(maxAnswers=0), 'maxAnswers 0'),
    ('Invalid maxAnswers', mpoll(maxAnswers=21, customAnswersEnabled=True), 'maxAnswers 21'),
    ("maxAnswers can't exceed the number of vote options", mpoll(maxAnswers=3), 'maxAnswers above the option count'),
    ('maxAllowedCustomAnswers set but custom answers disabled', mpoll(maxAllowedCustomAnswers=2), 'custom answer limit without custom answers'),
    ('Invalid maxAllowedCustomAnswers', mpoll(customAnswersEnabled=True, maxAllowedCustomAnswers=0), 'custom answer limit 0'),
    ('Invalid maxAllowedCustomAnswers', mpoll(customAnswersEnabled=True, maxAllowedCustomAnswers=21), 'custom answer limit 21'),
    ('Pollvote option text in wrong format', mpoll(voteOptions=[{'text': '  '}]), 'blank option'),
    ('Pollvote option text in wrong format', mpoll(voteOptions=[{'text': 'o' * 251}]), 'option over 250'),
    ('maxAnswers is not allowed on a list poll', mpoll(showCheckboxes=False, maxAnswers=1), 'list poll with maxAnswers'),
    ('maxVoters is not allowed on a list poll', mpoll(showCheckboxes=False, voteOptions=[{'text': 'A', 'maxVoters': 2}]), 'list poll with maxVoters'),
    ('Sub polls are not allowed on a list poll', mpoll(showCheckboxes=False, voteOptions=[{'text': 'A', 'subPoll': mpoll()}]), 'list poll with a sub poll'),
    ('Sub polls are nested too deep', nested(5), 'six poll levels'),
    ('Poll has too many options in total', mpoll(voteOptions=[{'text': f'O{i}', 'subPoll': mpoll(voteOptions=[{'text': 'x'}, {'text': 'y'}, {'text': 'z'}])} for i in range(20)]), '80 options in the tree'),
    ('Poll closedate is in the past', mpoll(closeDate=NOW - DAY), 'close date in the past'),
]:
    code, body = call('POST', '/messages/send/poll', tm, body={'chatId': G3, 'msgType': 'POLL', 'answerId': None, 'poll': p, 'clientMessageId': cmid()}, ok=400)
    rejected_for(body, why, f'new poll: {label}')
check(isinstance(send_poll(tm, G3, nested(4)), dict), 'new poll: five levels are allowed')
call('POST', '/messages/send/poll', tm, body={'chatId': G3, 'msgType': 'POLL', 'answerId': None, 'poll': mpoll(visibility='NOPE'), 'clientMessageId': cmid()}, ok=400)


def opt_ids(msg):
    return {o['text']: o['id'] for o in find_all(msg or {}, lambda x: isinstance(x, dict) and 'id' in x and isinstance(x.get('text'), str))}


def vote(tok, mid, opt=None, text=None, selected=True, ok=200, **extra):
    return call('POST', '/messages/pollvote', tok, body={'messageId': mid, 'id': opt, 'text': text, 'maxAllowedAnswers': None, 'selected': selected, **extra}, ok=ok)[1]


# Votes
p_plain = send_poll(tm, G3, mpoll(maxAnswers=1, voteOptions=[{'text': 'A', 'maxVoters': 1}, {'text': 'B'}, {'text': 'C', 'subPoll': mpoll(title='Sub', voteOptions=[{'text': 'C1'}])}])) or {}
pp, po = p_plain.get('messageId', NO_CHAT), opt_ids(p_plain)
rejected_for(vote(tn, first.get('messageId'), po.get('A'), ok=400), 'This is not a poll message', 'vote on a text message')
rejected_for(vote(tn, pp, None, None, ok=400), 'Poll text invalid', 'vote: new option without text')
rejected_for(vote(tn, pp, None, '   ', ok=400), 'Poll text invalid', 'vote: new option with blank text')
rejected_for(vote(tn, pp, None, 'Neu', ok=400), 'Custom answers are not allowed for this poll', 'vote: new option where custom answers are off')
rejected_for(vote(tn, pp, None, 'Neu', ok=404, parentOptionId='0' * 24), 'Parent vote option not found', 'vote: new option under an unknown parent')
rejected_for(vote(tn, pp, None, 'Neu', ok=400, parentOptionId=po.get('B')), 'This option has no sub poll', 'vote: new option under an option without a sub poll')
rejected_for(vote(tn, pp, po.get('C1'), ok=400), 'Pick the parent option first', 'vote in a sub poll before its parent option')
before = version_of(pp)
vote(tn, pp, po.get('B'))
v_b = version_of(pp)
vote(tn, pp, po.get('B'))
check(version_of(pp) == v_b, 'vote: the same vote twice changes nothing (no new version)')
code, body = call('POST', '/messages/pollvote', tn, body={'messageId': pp, 'id': '0' * 24, 'text': None, 'maxAllowedAnswers': None, 'selected': True}, ok=404)
rejected_for(body, 'Vote option not found', 'vote: an unknown option id')
check(version_of(pp) == v_b, 'vote: an unknown option id changes nothing (the oldest vote stays)')
p_open = send_poll(tm, G3, mpoll(customAnswersEnabled=True, maxAnswers=1)) or {}
vote(tn, p_open.get('messageId'), opt_ids(p_open).get('A'))
v_open = version_of(p_open.get('messageId'))
code, body = call('POST', '/messages/pollvote', tn, body={'messageId': p_open.get('messageId'), 'id': '0' * 24, 'text': None, 'maxAllowedAnswers': None, 'selected': True}, ok=404)
check(version_of(p_open.get('messageId')) == v_open, 'vote: an unknown option id on a poll with custom answers changes nothing either')
vote(tn, pp, po.get('A'))
vote(tq, pp, po.get('B'))
rejected_for(vote(tq, pp, po.get('A'), ok=400), 'This entry is full', 'vote: an option at its maxVoters')
noa_votes = mongo(f"var p = db.messages.findOne({{_id: ObjectId('{pp}')}}).poll; print(p.voteOptions.filter(o => (o.voters || []).some(v => v.userId.toString() === '{un}')).map(o => o.text).join(','))").strip()
check(noa_votes == 'A', f'vote: maxAnswers 1 keeps only the newest vote: {noa_votes}')
p_custom = send_poll(tm, G3, mpoll(customAnswersEnabled=True, maxAllowedCustomAnswers=1, allowDeleteOptions=True)) or {}
pc = p_custom.get('messageId', NO_CHAT)
vote(tn, pc, None, 'Eigene')
rejected_for(vote(tn, pc, None, 'Noch eine', ok=400), 'You already made the max amount of custom answers allowed', 'vote: more custom answers than allowed')
p_many = send_poll(tm, G3, mpoll(customAnswersEnabled=True, voteOptions=[{'text': f'O{i}'} for i in range(20)])) or {}
pm_ = p_many.get('messageId', NO_CHAT)
for i in range(30):
    vote(tq if i % 2 else tn, pm_, None, f'Mehr {i}')
rejected_for(vote(tn, pm_, None, 'Zu viel', ok=400), 'This poll has reached the maximum number of options', 'vote: the 51st option')
p_list = send_poll(tm, G3, mpoll(showCheckboxes=False, customAnswersEnabled=True)) or {}
rejected_for(vote(tn, p_list.get('messageId'), opt_ids(p_list).get('A'), ok=400), 'This poll does not accept votes', 'vote on a list poll')
p_closing = send_poll(tm, G3, mpoll(closeDate=int(time.time() * 1000) + 2500, allowDeleteOptions=True)) or {}
pcl, pcl_o = p_closing.get('messageId', NO_CHAT), opt_ids(p_closing)
vote(tn, pcl, pcl_o.get('A'))
v_closing = version_of(pcl)
time.sleep(3)
rejected_for(vote(tn, pcl, pcl_o.get('B'), ok=400), 'Poll is closed', 'vote on a closed poll')
rejected_for(vote(tn, pcl, pcl_o.get('A'), selected=False, ok=400), 'Poll is closed', 'unvote on a closed poll')
vote(tn, pcl, pcl_o.get('A'))
check(version_of(pcl) == v_closing, 'vote: a resent vote that already counted is a 200 no-op after the close too (offline resend)')

# Delete a poll option
po_c = opt_ids(call('POST', '/messages/pollvote', tq, body={'messageId': pc, 'id': None, 'text': 'Von Ole', 'maxAllowedAnswers': None, 'selected': True}, ok=200)[1])
rejected_for(call('POST', '/messages/polloption/delete', tn, body={'messageId': first.get('messageId'), 'optionId': '0' * 24}, ok=400)[1], 'This is not a poll message', 'option delete on a text message')
rejected_for(call('POST', '/messages/polloption/delete', tn, body={'messageId': pc, 'optionId': '0' * 24}, ok=404)[1], 'Vote option not found', 'option delete: unknown option')
rejected_for(call('POST', '/messages/polloption/delete', tn, body={'messageId': pp, 'optionId': po.get('A')}, ok=400)[1], 'Deleting options is not allowed for this poll', 'option delete where deleting is off')
rejected_for(call('POST', '/messages/polloption/delete', tn, body={'messageId': pc, 'optionId': po_c.get('Von Ole')}, ok=400)[1], 'You can only delete options you created', 'option delete of another member\'s option')
rejected_for(call('POST', '/messages/polloption/delete', tm, body={'messageId': p_closing.get('messageId'), 'optionId': opt_ids(p_closing).get('A')}, ok=400)[1], 'Poll is closed', 'option delete on a closed poll')
deny('Invalid option ID', 'POST', '/messages/polloption/delete', tm, 'option delete: option id not an id', body={'messageId': pc, 'optionId': 'nope'})
call('POST', '/messages/polloption/delete', tm, body={'messageId': pc, 'optionId': po_c.get('Von Ole')}, ok=200)  # the poll creator may delete any option
texts = mongo(f"print(db.messages.findOne({{_id: ObjectId('{pc}')}}).poll.voteOptions.map(o => o.text).join('|'))").strip()
check('Von Ole' not in texts.split('|') and 'Eigene' in texts.split('|'), f'option delete: the poll creator removed another member\'s option: {texts}')


# Edit a poll
def edit_poll(tok, mid, p, deleted=(), ok=200):
    return call('POST', '/messages/edit/poll', tok, body={'messageId': mid, 'poll': p, 'deletedOptionIds': list(deleted)}, ok=ok)[1]


ids_pc = opt_ids(p_custom)
keep = [{'text': 'A', 'id': ids_pc.get('A')}, {'text': 'B', 'id': ids_pc.get('B')}]
rejected_for(edit_poll(tn, pc, mpoll(customAnswersEnabled=True, voteOptions=keep), ok=400), 'Only the poll creator can edit a poll', 'poll edit by another member')
rejected_for(edit_poll(tm, first.get('messageId'), mpoll(), ok=400), 'This is not a poll message', 'poll edit of a text message')
rejected_for(edit_poll(tm, pc, mpoll(customAnswersEnabled=True, voteOptions=keep, closeDate=NOW - DAY), ok=400), 'Poll closedate is in the past', 'poll edit: close date in the past')
p_private = send_poll(tm, G3, mpoll(visibility='PRIVATE')) or {}
ids_pr = opt_ids(p_private)
rejected_for(edit_poll(tm, p_private.get('messageId'), mpoll(visibility='PUBLIC', voteOptions=[{'text': 'A', 'id': ids_pr.get('A')}]), ok=400), 'Poll visibility can only get stricter', 'poll edit: looser visibility')
rejected_for(edit_poll(tm, pc, mpoll(customAnswersEnabled=True, showCheckboxes=False, voteOptions=keep), ok=400), 'Poll checkboxes can not be changed', 'poll edit: checkboxes changed')
rejected_for(edit_poll(tm, pc, mpoll(customAnswersEnabled=True, voteOptions=[keep[0], keep[0]]), ok=400), 'Duplicate vote option id', 'poll edit: an option twice')
rejected_for(edit_poll(tm, pc, mpoll(customAnswersEnabled=True, voteOptions=[{'text': 'X', 'id': '0' * 24}]), ok=400), 'Unknown vote option id', 'poll edit: unknown option id')
rejected_for(edit_poll(tm, pc, mpoll(customAnswersEnabled=True, voteOptions=keep), deleted=[ids_pc.get('A')], ok=400), 'Vote option is both kept and deleted', 'poll edit: an option kept and deleted')
rejected_for(edit_poll(tm, pc, mpoll(customAnswersEnabled=True, voteOptions=keep + [{'text': f'N{i}'} for i in range(50)]), ok=400), 'Poll can have at most 50 vote options', 'poll edit: over 50 options')
deny('Invalid message ID', 'POST', '/messages/edit/poll', tm, 'poll edit: message id not an id', body={'messageId': 'nope', 'poll': mpoll(), 'deletedOptionIds': []})

# Edit, react, delete: wrong message kinds and wrong users
audio = audio_to(tm, MN) or {}
sysmsg = mongo(f"print(db.messages.findOne({{chatId: ObjectId('{MN}'), msgType: 'SYSTEM'}})._id.toString())").strip()
deny('Content must not be blank', 'POST', '/messages/edit', tm, 'edit: blank text', body={'messageId': first.get('messageId'), 'newContent': '  '})
deny('Content too long', 'POST', '/messages/edit', tm, 'edit: text over 10000', body={'messageId': first.get('messageId'), 'newContent': 'x' * 10_001})
deny('Invalid message ID', 'POST', '/messages/edit', tm, 'edit: message id not an id', body={'messageId': 'nope', 'newContent': 'x'})
deny('You can not edit a POLL message', 'POST', '/messages/edit', tm, 'edit a poll', body={'messageId': pp, 'newContent': 'x'})
if audio:
    deny('You can not edit a AUDIO message', 'POST', '/messages/edit', tm, 'edit a voice message', body={'messageId': audio.get('messageId'), 'newContent': 'x'})
deny('You can not edit a SYSTEM message', 'POST', '/messages/edit', tm, 'edit a system message', body={'messageId': sysmsg, 'newContent': 'x'})
# The route decides the type: a client that says SYSTEM still sends text, never a system message
code, fake = call('POST', '/messages/send/text', tm, body=text_body(MN, 'Ich bin das System', msgType='SYSTEM'), ok=(200, 400))
check(code == 400 or (isinstance(fake, dict) and fake.get('msgType') == 'TEXT'), f'send: msgType SYSTEM from a client never makes a system message: {code} {str(fake)[:80]}')
check(mongo(f"print(db.messages.countDocuments({{chatId: ObjectId('{MN}'), msgType: 'SYSTEM', senderId: ObjectId('{um}')}}))").strip() == '0', 'send: no system message carries a user as sender')
deny('Only the sender can edit a message', 'POST', '/messages/edit', tn, 'edit the partner\'s message', body={'messageId': first.get('messageId'), 'newContent': 'x'})
deny('Reaction content must not be blank', 'POST', '/messages/react', tn, 'react: blank', body={'messageId': first.get('messageId'), 'content': '', 'add': True})
deny('Reaction content too long', 'POST', '/messages/react', tn, 'react: over 10 characters', body={'messageId': first.get('messageId'), 'content': 'x' * 11, 'add': True})
deny('Cannot react to a system message', 'POST', '/messages/react', tn, 'react to a system message', body={'messageId': sysmsg, 'content': '👍', 'add': True})
deny('Invalid message ID', 'POST', '/messages/react', tn, 'react: message id not an id', body={'messageId': 'nope', 'content': '👍', 'add': True})
on = call('POST', '/messages/react', tn, body={'messageId': first.get('messageId'), 'content': '👍', 'add': True}, ok=200)[1] or {}
off = call('POST', '/messages/react', tn, body={'messageId': first.get('messageId'), 'content': '👍', 'add': False}, ok=200)[1] or {}
check(len(on.get('reactions', [])) == 1 and off.get('reactions') == [] and off.get('version', 0) > on.get('version', 0), 'react: add then remove, with a new version')
deny('Cannot delete a system message', 'DELETE', '/messages/delete', tm, 'delete a system message', params={'messageid': sysmsg})
deny('Only the sender can delete a message', 'DELETE', '/messages/delete', tn, 'delete the partner\'s message', params={'messageid': first.get('messageId')})
deny('Invalid message ID', 'DELETE', '/messages/delete', tn, 'delete: message id not an id', params={'messageid': 'nope'})
gone = call('DELETE', '/messages/delete', tm, params={'messageid': first.get('messageId')}, ok=200)[1] or {}
deny('You can not edit a deleted message', 'POST', '/messages/edit', tm, 'edit a deleted message', body={'messageId': first.get('messageId'), 'newContent': 'x'})
deny('Cannot react to deleted message', 'POST', '/messages/react', tn, 'react to a deleted message', body={'messageId': first.get('messageId'), 'content': '👍', 'add': True})
again = call('DELETE', '/messages/delete', tm, params={'messageid': first.get('messageId')}, ok=200)[1] or {}
check(again.get('version') == gone.get('version') and again.get('deleted') is True, 'delete twice: the same tombstone, no new version')
call('DELETE', '/messages/delete', tm, params={'messageid': pp}, ok=200)
code, body = call('POST', '/messages/pollvote', tn, body={'messageId': pp, 'id': po.get('B'), 'text': None, 'maxAllowedAnswers': None, 'selected': True}, ok=400)
check('poll' in str(body).lower(), f'vote on a deleted poll is refused: {str(body)[:100]}')

# Sync, read, backfill parameters
deny('Invalid since version', 'GET', '/messages/sync', tm, 'sync: negative cursor', params={'since': -1, 'page_size': 10})
deny('Invalid page size', 'GET', '/messages/sync', tm, 'sync: page size 0', params={'since': 0, 'page_size': 0})
deny('Invalid page size', 'GET', '/messages/sync', tm, 'sync: page size 1001', params={'since': 0, 'page_size': 1001})
call('GET', '/messages/sync', tm, params={'since': 0, 'page_size': 1000}, ok=200)
deny("Invalid value for parameter 'since'", 'GET', '/messages/sync', tm, 'sync: cursor not a number', params={'since': 'abc'})
deny('Invalid chat ID', 'POST', '/messages/setread', tm, 'setread: chat id not an id', params={'chatid': 'nope', 'timestamp': int(time.time() * 1000)})
deny('Invalid timestamp', 'POST', '/messages/setread', tm, 'setread: timestamp 0', params={'chatid': MN, 'timestamp': 0})
deny('Invalid timestamp', 'POST', '/messages/setread', tm, 'setread: timestamp in the future', params={'chatid': MN, 'timestamp': int(time.time() * 1000) + 5 * MIN})
deny("Missing request parameter 'timestamp'", 'POST', '/messages/setread', tm, 'setread: no timestamp', params={'chatid': MN})
deny('limit must be between 1 and 200', 'GET', '/chats/{id}/messages', tm, 'backfill: limit 0', vars={'id': MN}, params={'limit': 0})
deny('Invalid beforeVersion', 'GET', '/chats/{id}/messages', tm, 'backfill: negative beforeVersion', vars={'id': MN}, params={'beforeVersion': -1})
deny('Invalid chat ID', 'GET', '/chats/{id}/messages', tm, 'backfill: chat id not an id', vars={'id': 'nope'})

# Chat routes
mp = multipart([('name', 'X', None, None), ('memberlist', f'{un},nope', None, None), ('description', '', None, None), ('profilepic', PNG, 'g.png', 'image/png'), ('membersCanAdd', 'false', None, None)])
deny('Invalid member ID: nope', 'POST', '/chats/create', tm, 'create: a member id that is no id', data=mp[0], ctype=mp[1])
mp = multipart([('name', 'X', None, None), ('memberlist', un, None, None), ('description', '', None, None), ('profilepic', PNG, 'g.png', 'image/png'), ('membersCanAdd', 'false', None, None)])
deny('A group must have at least 3 members', 'POST', '/chats/create', tm, 'create: only two members', data=mp[0], ctype=mp[1])
mp = multipart([('name', 'X', None, None), ('memberlist', f'{un},{un}', None, None), ('description', '', None, None), ('profilepic', PNG, 'g.png', 'image/png'), ('membersCanAdd', 'false', None, None)])
deny('A group must have at least 3 members', 'POST', '/chats/create', tm, 'create: the same member twice is one member', data=mp[0], ctype=mp[1])
mp = multipart([('name', 'Matrix2', None, None), ('memberlist', f'{un},{uq}', None, None), ('description', '', None, None), ('profilepic', b'no picture', 'g.png', 'image/png'), ('membersCanAdd', 'false', None, None)])
code, body = call('POST', '/chats/create', tm, data=mp[0], ctype=mp[1], ok=400)
check(re.search(r'(?i)pic|image', str(body)) is not None, f'create: a picture that is no picture is refused: {str(body)[:100]}')
check(mongo("print(db.chats.countDocuments({name: 'Matrix2'}))").strip() == '0', 'create: a refused picture left no chat behind')
mp = multipart([('name', 'Matrix2', None, None), ('memberlist', f'{un},{uq}', None, None), ('description', '', None, None), ('profilepic', PNG, 'g.png', 'image/png'), ('membersCanAdd', 'maybe', None, None)])
deny("Invalid value for parameter 'membersCanAdd'", 'POST', '/chats/create', tm, 'create: membersCanAdd not a boolean', data=mp[0], ctype=mp[1])
for why, label, form in (
    ('Invalid chat ID', 'parent id not an id', fork_form('nope', 'Matrix3', [un, uq])),
    ('Invalid chat ID', 'empty parent id is no normal create', fork_form('', 'Matrix3', [un, uq])),
    ('Invalid member ID: nope', 'a member id that is no id', fork_form(G3, 'Matrix3', [un, 'nope'])),
    ('A group must have at least 3 members', 'only two members', fork_form(G3, 'Matrix3', [un])),
    ('A group must have at least 3 members', 'the forker in the list is no third member', fork_form(G3, 'Matrix3', [um, un])),
    ('Group name invalid', 'brackets in the name', fork_form(G3, 'Matrix3 (Fork)', [un, uq])),
    ('Description invalid', 'description too long', fork_form(G3, 'Matrix3', [un, uq], description='x' * 5000)),
    ("Invalid value for parameter 'membersCanAdd'", 'membersCanAdd not a boolean', fork_form(G3, 'Matrix3', [un, uq], membersCanAdd='maybe')),
):
    deny(why, 'POST', '/chats/create', tm, f'fork: {label}', **form)
mp = multipart([('chatid', G3, None, None), ('profilepic', b'no picture', 'g.png', 'image/png')])
code, body = call('POST', '/chats/setprofilepic', tm, data=mp[0], ctype=mp[1], ok=400)
check(re.search(r'(?i)pic|image', str(body)) is not None, f'set picture: a picture that is no picture is refused: {str(body)[:100]}')
mp = multipart([('chatid', 'nope', None, None), ('profilepic', PNG, 'g.png', 'image/png')])
deny('Invalid chat ID', 'POST', '/chats/setprofilepic', tm, 'set picture: chat id not an id', data=mp[0], ctype=mp[1])
deny('Invalid chat ID', 'GET', '/chats/profilepic/{id}', tm, 'picture: chat id not an id', vars={'id': 'nope'})
deny('Invalid chat ID', 'POST', '/chats/settings', tm, 'settings: chat id not an id', body={'chatId': 'nope'})
deny('Invalid chat ID', 'DELETE', '/chats/delete', tm, 'delete: chat id not an id', params={'chatid': 'nope'})
deny('Invalid user ID', 'POST', '/chats/changemembers', tm, 'changemembers: user id not an id', body={'action': 'ADD_USER', 'chatId': G3, 'userId': 'nope'})
deny('Invalid chat ID', 'POST', '/chats/changemembers', tm, 'changemembers: chat id not an id', body={'action': 'ADD_USER', 'chatId': 'nope', 'userId': un})
call('POST', '/chats/changemembers', tm, body={'action': 'FLY_AWAY', 'chatId': G3, 'userId': un}, ok=400)


# ─── Refusal matrix: users, friends, sessions, auth ────────────────────────────────────────
def reg(**over):
    fields = {'username': 'rexi', 'password': PASSWORD, 'email': 'rexi@test.local', 'birthDate': '2000-01-01', 'phoneNumber': None, 'language': None, **over}
    pic = fields.pop('profilepic', PNG)
    parts = [(k, v, None, None) for k, v in fields.items() if v is not None] + [('profilepic', pic, 'p.png', 'image/png')]
    return dict(zip(('data', 'ctype'), multipart(parts)))


for why, over, label in [('Username must not contain "admin"', {'username': 'myadmin'}, 'admin in the name'),
                         ('Username invalid', {'username': 'ab'}, 'name too short'),
                         ('Username invalid', {'username': '_rexi'}, 'name starts with a sign'),
                         ('Password invalid', {'password': 'kurz'}, 'weak password'),
                         ('Email invalid', {'email': 'keine-mail'}, 'bad email'),
                         ('Birthdate invalid', {'birthDate': '2000-13-40'}, 'impossible birth date'),
                         ('Birthdate invalid', {'birthDate': '01.01.2000'}, 'birth date in another format'),
                         ('Phone number invalid', {'phoneNumber': 'ruf mich an'}, 'bad phone number'),
                         ('Language invalid', {'language': 'x' * 41}, 'language over 40'),
                         ('A user with this username already exists', {'username': 'bob'}, 'taken name'),
                         ('A user with this email already exists', {'email': 'mia@test.local'}, 'taken email')]:
    code, body = call('POST', '/auth/register', ok=(400, 409), **reg(**over))
    rejected_for(body, why, f'register: {label}')
code, body = call('POST', '/auth/register', ok=400, **reg(profilepic=b'kein Bild'))
check(re.search(r'(?i)pic|image', str(body)) is not None, f'register: a picture that is no picture: {str(body)[:100]}')
call('POST', '/auth/register', ok=400, **dict(zip(('data', 'ctype'), multipart([('username', 'rexi', None, None)]))))
check(mongo("print(db.users.countDocuments({username: 'rexi'}))").strip() == '0', 'register: no refused registration left a user behind')

deny('Password must not be blank', 'POST', '/auth/login', None, 'login: blank password', body={'username': 'bob', 'password': '  ', 'deviceName': 'x', 'deviceType': 'ANDROID'})
deny('Username too long', 'POST', '/auth/login', None, 'login: name over 500', body={'username': 'b' * 501, 'password': PASSWORD, 'deviceName': 'x', 'deviceType': 'ANDROID'})
deny('Device name too long', 'POST', '/auth/login', None, 'login: device name over 200', body={'username': 'bob', 'password': PASSWORD, 'deviceName': 'd' * 201, 'deviceType': 'ANDROID'})
call('POST', '/auth/login', body={'username': 'bob', 'password': PASSWORD, 'deviceName': 'x', 'deviceType': 'TOASTER'}, ok=400)
deny('Invalid credentials', 'POST', '/auth/login', None, 'login: wrong password', ok=401, body={'username': 'bob', 'password': 'Falsch1234!', 'deviceName': 'x', 'deviceType': 'ANDROID'})
deny('Invalid credentials', 'POST', '/auth/login', None, 'login: unknown user, same answer as a wrong password', ok=401, body={'username': 'gibtsnicht', 'password': 'Falsch1234!', 'deviceName': 'x', 'deviceType': 'ANDROID'})
# The email works in place of the username, in any case and also unverified
login_body = lambda name, password=PASSWORD: {'username': name, 'password': password, 'deviceName': 'Mail-Login', 'deviceType': 'ANDROID'}
for value, label in (('null', 'unverified'), ('{epochSeconds: NumberLong(1000), nanosecondsOfSecond: NumberInt(0)}', 'verified')):
    mongo(f"db.users.updateOne({{username: 'noa'}}, {{$set: {{emailVerifiedAt: {value}}}}})")
    for mail in ('noa@test.local', ' NOA@Test.Local '):
        code, body = call('POST', '/auth/login', body=login_body(mail), ok=200)
        check(isinstance(body, dict) and jwt_claims(body['accessToken'])['sub'] == un, f'login by email ({label}, "{mail}"): noa\'s own account')
wrong_password = deny('Invalid credentials', 'POST', '/auth/login', None, 'login by email: wrong password', ok=401, body=login_body('noa@test.local', 'Falsch1234!'))
unknown_email = deny('Invalid credentials', 'POST', '/auth/login', None, 'login by email: unknown address', ok=401, body=login_body('gibtsnicht@test.local'))
without_time = lambda b: {k: v for k, v in b.items() if k != 'timestamp'} if isinstance(b, dict) else b
check(without_time(wrong_password) == without_time(unknown_email), f'login by email: an unknown address answers like a wrong password: {wrong_password} / {unknown_email}')
deny('Invalid credentials', 'POST', '/auth/login', None, 'login by email: only the part before the @', ok=401, body=login_body('noa@'))
code, body = call('POST', '/auth/refresh', body={'refreshToken': '  ', 'deviceName': 'x', 'deviceType': 'ANDROID'}, ok=400)
check(re.search(r'(?i)refresh token|token must not be blank', str(body)) is not None, f'refresh: blank token: {str(body)[:100]}')
deny('isAndroid required with a notification token', 'POST', '/auth/logout', None, 'logout: notification token without platform', body={'notificationToken': 'ab' * 32})
BAD_APNS_TOKENS = (('too short', 'a' * 63), ('too long', 'a' * 401), ('not hex', 'xy' * 32))
for label, token in BAD_APNS_TOKENS:
    deny('Invalid notification token', 'POST', '/auth/logout', None, f'logout: APNs token {label}', body={'notificationToken': token, 'isAndroid': False})
call('POST', '/auth/logout', body={'allDevices': False}, ok=200)  # nothing to end: a logout always completes
for route in ('/auth/send_reset_email', '/auth/send_delete_email'):
    deny('Invalid email', 'POST', route, None, f'{route}: bad email', params={'email': 'keine-mail'})
    unknown = call('POST', route, params={'email': 'niemand@test.local'}, ok=200)
    # A mail went out a moment ago (the test server can't send one, so its log row is written here): still the same answer
    kind = 'PASSWORD_RESET_EMAIL_SENT' if 'reset' in route else 'ACCOUNT_DELETION_EMAIL_SENT'
    mongo(f"db.server_user_logs.insertOne({{userId: ObjectId('{un}'), logType: '{kind}', timestamp: {{epochSeconds: NumberLong({int(time.time())}), nanosecondsOfSecond: 0}}}})")
    check(call('POST', route, params={'email': 'noa@test.local'}, ok=200) == unknown, f'{route}: the answer does not tell whether the account exists')
deny('Invalid token', 'POST', '/auth/confirm_reset_password', None, 'reset: blank token', params={'token': ' ', 'newPassword': 'NeuesPass1234!'})
deny('Password does not meet requirements', 'POST', '/auth/confirm_reset_password', None, 'reset: weak password', params={'token': 'abc', 'newPassword': 'kurz'})
code, body = call('POST', '/auth/confirm_reset_password', params={'token': 'abc.def.ghi', 'newPassword': 'NeuesPass1234!'}, ok=200)
check(str(body).strip().lower() == 'false', f'reset: a token that is no reset token changes nothing: {body}')
now_s = int(time.time())
for kind, label in (('accountdeletionconfirm', 'a deletion token'), ('access_token', 'an access token')):
    wrong = sign({'sub': un, 'type': kind, 'email': 'noa@test.local', 'iat': now_s, 'exp': now_s + 600, 'pw': pw_mark(un)})
    code, body = call('POST', '/auth/confirm_reset_password', params={'token': wrong, 'newPassword': 'NeuesPass1234!'}, ok=200)
    check(str(body).strip().lower() == 'false', f'reset: {label} is no reset token: {body}')
stale = sign({'sub': un, 'type': 'passwordreset', 'email': 'noa@test.local', 'iat': now_s - 7200, 'exp': now_s - 3600, 'pw': pw_mark(un)})
code, body = call('POST', '/auth/confirm_reset_password', params={'token': stale, 'newPassword': 'NeuesPass1234!'}, ok=200)
check(str(body).strip().lower() == 'false', f'reset: an expired reset token changes nothing: {body}')
# erin: registered through the API. make_user and the seed users copy one document, so they share one password hash
check(pw_mark(e) != pw_mark(un), 'reset: the two accounts have different password hashes')
for extra, label in (({}, 'without'), ({'pw': pw_mark(e)}, "with another user's")):
    marked = sign({'sub': un, 'type': 'passwordreset', 'email': 'noa@test.local', 'iat': now_s, 'exp': now_s + 600, **extra})
    code, body = call('POST', '/auth/confirm_reset_password', params={'token': marked, 'newPassword': 'NeuesPass1234!'}, ok=200)
    check(str(body).strip().lower() == 'false', f'reset: a reset token {label} password fingerprint changes nothing: {body}')
foreign = sign({'sub': um, 'type': 'passwordreset', 'email': 'noa@test.local', 'iat': now_s, 'exp': now_s + 600, 'pw': pw_mark(un)})
code, body = call('POST', '/auth/confirm_reset_password', params={'token': foreign, 'newPassword': 'NeuesPass1234!'}, ok=200)
check(str(body).strip().lower() == 'false', f'reset: a token whose user and email do not belong together changes nothing: {body}')
check(request('POST', '/auth/login', body={'username': 'noa', 'password': PASSWORD, 'deviceName': 'x', 'deviceType': 'ANDROID'})[0] == 200, 'reset: noa still logs in with her old password')
for page in ('/auth/reset_password', '/auth/verify_email', '/auth/delete_account'):
    call('GET', page, params={'token': ' '}, ok=(200, 400))
deny('Invalid session id', 'DELETE', '/sessions/{sessionId}', tn, 'end session: id not an id', vars={'sessionId': 'nope'})
deny('Session not found', 'DELETE', '/sessions/{sessionId}', tn, 'end session: unknown session', ok=404, vars={'sessionId': '0' * 24})

# Users and friends
for label, token in BAD_APNS_TOKENS:
    deny('Invalid notification token', 'POST', '/users/setnotificationtoken', tn, f'push token: APNs token {label}', body={'token': token, 'isAndroid': False})
for length in (120, 160, 400):  # longer than an iPhone's 64: simulators send 120 and 160
    token = 'ef' * (length // 2)
    with_token = lambda: mongo(f"print(db.users_refresh_tokens.countDocuments({{userId: ObjectId('{un}'), pushToken: '{token}', pushProvider: 'APNS'}}))").strip()
    call('POST', '/users/setnotificationtoken', tn, body={'token': token, 'isAndroid': False}, ok=200)
    check(with_token() == '1', f'push token: an APNs token of {length} characters is stored')
    call('POST', '/auth/logout', tn, body={'notificationToken': token, 'isAndroid': False}, ok=200)
    check(with_token() == '0', f'logout: an APNs token of {length} characters is removed')
deny('Token must not be blank', 'POST', '/users/setnotificationtoken', tn, 'push token: blank', body={'token': ' ', 'isAndroid': True})
no_device = sign({'sub': un, 'type': 'access_token', 'jti': str(uuid.uuid4()), 'iat': int(time.time()), 'exp': int(time.time()) + 600})
deny('Session not found', 'POST', '/users/setnotificationtoken', no_device, 'push token: access token without a device', ok=404, body={'token': 'fcm-no-device', 'isAndroid': True})
check(mongo("print(db.users_refresh_tokens.countDocuments({pushToken: 'fcm-no-device'}))").strip() == '0', 'push token: nothing stored for an access token without a device')
for route in ('/users/addfriend/{id}', '/users/denyfriend/{id}', '/users/removefriend/{id}'):
    deny('Invalid user ID', 'POST', route, tn, f'{route}: id not an id', vars={'id': 'nope'})
deny('Invalid user ID', 'GET', '/users/profilepic/{id}', tn, 'profile picture: id not an id', vars={'id': 'nope'})
deny('Users cannot send friend requests to themselves', 'POST', '/users/addfriend/{id}', tn, 'friend request to oneself', vars={'id': un})
deny('User not found', 'POST', '/users/addfriend/{id}', tn, 'friend request to nobody', ok=404, vars={'id': '0' * 24})
check(mongo(f"print(db.users_friendships.countDocuments({{$or: [{{userId1: ObjectId('{'0' * 24}')}}, {{userId2: ObjectId('{'0' * 24}')}}]}}))").strip() == '0', 'friend request to nobody: no row was stored')
deny('Already friends', 'POST', '/users/denyfriend/{id}', tn, 'deny an accepted friend', ok=409, vars={'id': um})
call('POST', '/users/addfriend/{id}', tn, vars={'id': uq}, ok=200)  # noa -> ole pending
for route, body, what in [('/users/sharelocation', {'friendId': uq, 'share': True, 'shareSpeedHeading': False, 'shareSnailTrail': False}, 'location sharing'),
                          ('/users/setwakepermission', {'friendId': uq, 'allowWake': True}, 'wake permission')]:
    deny(f'Cannot change {what} - friendship status is PENDING', 'POST', route, tn, f'{what} with a pending request', body=body)
    deny('Friendship not found', 'POST', route, tn, f'{what} without a friendship', ok=404, body={**body, 'friendId': '0' * 24})
    deny('Invalid friend ID', 'POST', route, tn, f'{what}: friend id not an id', body={**body, 'friendId': 'nope'})
deny('Search term too long', 'GET', '/users/availableusers', tn, 'search: term over 50', params={'searchterm': 's' * 51})
deny('Too many tag filters', 'GET', '/users/availableusers', tn, 'search: too many tag filters', params={'tagids': ','.join(f't{i}' for i in range(40))})
deny('New username is invalid: ab', 'POST', '/users/changeusername', tn, 'new name too short', text='ab')
deny('Username must not contain "admin"', 'POST', '/users/changeusername', tn, 'new name with admin', text='Badmin')
deny('already exists', 'POST', '/users/changeusername', tn, 'new name of another user', ok=409, text='mia')


def profile(tok, uid, **fields):
    return {'userId': uid, 'newDescription': None, 'newStatus': None, 'newEmail': None, 'newBirthDate': None, 'newNickName': None, 'newPhoneNumber': None, **fields}


deny('Status too long', 'POST', '/users/changeprofile', tn, 'own status over 200', body=profile(tn, un, newStatus='s' * 201))
deny('New email is invalid', 'POST', '/users/changeprofile', tn, 'own email invalid', body=profile(tn, un, newEmail='keine-mail'))
deny('A user with this email already exists', 'POST', '/users/changeprofile', tn, 'own email taken', ok=409, body=profile(tn, un, newEmail='mia@test.local'))
deny('A user with this email already exists', 'POST', '/users/changeprofile', tn, 'own email taken in other case', ok=409, body=profile(tn, un, newEmail='MIA@Test.Local'))
deny('New birthdate is invalid', 'POST', '/users/changeprofile', tn, 'own birth date invalid', body=profile(tn, un, newBirthDate='gestern'))
deny('New phone number is invalid', 'POST', '/users/changeprofile', tn, 'own phone invalid', body=profile(tn, un, newPhoneNumber='ruf an'))
deny('Description too long', 'POST', '/users/changeprofile', tn, 'description of a friend over 200', body=profile(tn, um, newDescription='d' * 201))
deny('You are not friends with this user', 'POST', '/users/changeprofile', tn, 'nickname for a non-friend', body=profile(tn, uq, newNickName='Olli'))
check(mongo(f"print(db.users.findOne({{_id: ObjectId('{un}')}}).email)").strip() == 'noa@test.local', 'refused profile changes left the email alone')
deny('Too many pinned chats', 'POST', '/users/settings', tn, 'settings: 201 pins', body={'pinnedChats': [{'chatId': MN, 'pinTimePoint': NOW}] * 201})
deny('Too many quick reactions', 'POST', '/users/settings', tn, 'settings: 201 quick reactions', body={'quickReactions': [str(i) for i in range(201)]})
deny('Invalid quick reaction', 'POST', '/users/settings', tn, 'settings: quick reaction over 10', body={'quickReactions': ['x' * 11]})
deny('Invalid quick reaction', 'POST', '/users/settings', tn, 'settings: empty quick reaction', body={'quickReactions': ['']})
deny('Duplicate quick reaction', 'POST', '/users/settings', tn, 'settings: the same quick reaction twice', body={'quickReactions': ['👍', '👍']})
deny('Too many navigation bar items', 'POST', '/users/settings', tn, 'settings: 21 navigation bar items', body={'navigationBar': [{'id': f'S{i}', 'visible': True} for i in range(21)]})
deny('Invalid navigation bar item', 'POST', '/users/settings', tn, 'settings: navigation bar id over 40', body={'navigationBar': [{'id': 'x' * 41, 'visible': True}]})
deny('Invalid navigation bar item', 'POST', '/users/settings', tn, 'settings: blank navigation bar id', body={'navigationBar': [{'id': ' ', 'visible': True}]})
deny('Duplicate navigation bar item', 'POST', '/users/settings', tn, 'settings: the same screen twice', body={'navigationBar': [{'id': 'MAP', 'visible': True}, {'id': 'MAP', 'visible': False}]})
call('POST', '/users/settings', tn, body={'navigationBar': [{'id': 'MAP'}]}, ok=400)  # visible is required
call('POST', '/users/settings', tn, body={'tagVisibility': {'NO_SUCH_GROUP': 'PUBLIC'}}, ok=400)
ring = [(47 + 0.1 * (i % 2 + 1) * ((i // 2) % 2 * 2 - 1), 9 + 0.001 * i) for i in range(101)]
for why, areas_, label in [
    ('Too many notification areas', [area(f'z{i}', box(47.0, 9.0)) for i in range(11)], '11 areas'),
    ('Duplicate notification area ID', [area('z', box(47.0, 9.0)), area('z', box(48.0, 9.0))], 'the same id twice'),
    ('Invalid notification area ID', [area('', box(47.0, 9.0))], 'empty id'),
    ('Invalid notification area ID', [area('x' * 37, box(47.0, 9.0))], 'id over 36'),
    ('Notification area name too long', [area('z', box(47.0, 9.0), name='n' * 41)], 'name over 40'),
    ('Notification area needs 3 to 100 points', [area('z', box(47.0, 9.0)[:2])], '2 points'),
    ('Notification area needs 3 to 100 points', [area('z', ring)], '101 points'),
    ('Invalid notification area point', [area('z', [(91.0, 9.0), (47.0, 9.1), (47.1, 9.0)])], 'lat over 90'),
    ('Invalid notification area point', [area('z', [(47.0, 181.0), (47.0, 9.1), (47.1, 9.0)])], 'long over 180'),
    ('Notification area has no area', [area('z', [(47.0, 9.0), (47.1, 9.1), (47.2, 9.2)])], 'points on a line'),
]:
    deny(why, 'POST', '/users/settings', tn, f'settings: notification areas, {label}', body={'notificationAreas': areas_})
deny('Unreadable request body', 'POST', '/users/settings', tn, 'settings: unknown area feature', body={'notificationAreas': [area('z', box(47.0, 9.0), features=['NOPE'])]})
deny('Unreadable request body', 'POST', '/users/settings', tn, 'settings: unknown publicEventPush', body={'publicEventPush': 'SOMETIMES'})
deny('Unreadable request body', 'POST', '/users/settings', tn, 'settings: area without polygon', body={'notificationAreas': [{'id': 'z'}]})
for label, areas_ in [('null point', [{**area('z', box(47.0, 9.0)), 'polygon': [None, {'lat': 47.0, 'long': 9.1}, {'lat': 47.1, 'long': 9.0}]}]),
                      ('null area', [None]), ('null feature', [{**area('z', box(47.0, 9.0)), 'features': [None]}])]:
    deny('Unreadable request body', 'POST', '/users/settings', tn, f'settings: notification areas, {label}', body={'notificationAreas': areas_})
check(mongo(f"var u = db.users.findOne({{_id: ObjectId('{un}')}}); print((u.settings.notificationAreas || []).length)").strip() == '0',
      'refused area lists left the stored areas alone')
noa_settings = lambda: mongo(f"var s = db.users.findOne({{_id: ObjectId('{un}')}}).settings; print(JSON.stringify([s.theme, s.seen]))").strip()
mongo(f"db.users.updateOne({{_id: ObjectId('{un}')}}, {{$unset: {{'settings.seen': ''}}}})")
call('POST', '/users/settings', tn, body={'seen': {'tourTags': [f'{i:060}' for i in range(200)], 'changelogVersion': '999999.0.0.1', 'feedbackTabs': {f'{"Tab_-" * 7}{i:05}': 0 for i in range(20)}}}, ok=200)
noa_before = noa_settings()
for why, bad_seen, label in [
    ('Too many tour tags', {'tourTags': ['one more']}, 'tag 201'), ('Too many feedback tabs', {'feedbackTabs': {'ONE_MORE': 1}}, 'tab 21'),
    ('Invalid tour tag', {'tourTags': [' ']}, 'blank tag'), ('Invalid tour tag', {'tourTags': ['x' * 61]}, 'tag of 61'),
    *[('Invalid app version', {field: version}, f'{field} "{version}"') for field in ('privacySetupVersion', 'changelogVersion')
      for version in ('unknown', '', '3.1.2-beta', '3..1', '1.2.3.4.5', '9999999', '-3.1')],
    *[('Invalid feedback tab', {'feedbackTabs': {tab: 1}}, f'tab "{tab[:8]}"') for tab in ('', 'A.B', '$set', 'Ä', 'x' * 41)],
    ('Invalid feedback tab time', {'feedbackTabs': {'BUGS': -1}}, 'negative time'),
    ('Invalid contribute popup time', {'lastContributePopupShown': -1}, 'negative popup time'), ('Invalid announcement number', {'lastDismissedAnnouncementId': -1}, 'negative announcement number'),
    ('Unreadable request body', {'tourTags': [None]}, 'null tag'), ('Unreadable request body', {'feedbackTabs': {'BUGS': None}}, 'null time'),
    ('Unreadable request body', {'feedbackTabs': {'BUGS': 'gestern'}}, 'time as text'), ('Unreadable request body', 'alles', 'text instead of the block'),
]:
    deny(why, 'POST', '/users/settings', tn, f'settings: seen, {label}', body={'theme': 'nicht-speichern', 'seen': bad_seen})
check(noa_settings() == noa_before and 'nicht-speichern' not in noa_before, 'a refused seen block changes nothing, also not the rest of the request')
deny('Invalid recap year', 'GET', '/recap', tn, 'recap: year before the first', params={'year': 1999})
deny('Invalid recap year', 'GET', '/recap', tn, 'recap: a future year', params={'year': 3000})
deny('Invalid chat ID', 'POST', '/wake/send', tn, 'wake: chat id not an id', body={'chatId': 'nope', 'reason': 'x'})


# ─── Refusal matrix: chat extensions, feedback, events, map, tags ──────────────────────────
def ext_body(**over):
    return {'extensionId': None, 'chatId': G3, 'type': 'SHARED_TEXT', 'title': 'Liste', 'settings': {'_class': 'none'}, **over}


deny('Invalid extension ID', 'POST', '/chatextensions/upsert', tm, 'extension: id not an id', body=ext_body(extensionId='nope'))
deny('Invalid chat ID', 'POST', '/chatextensions/upsert', tm, 'extension: chat not an id', body=ext_body(chatId='nope'))
deny('None settings do not fit a SPLIT extension', 'POST', '/chatextensions/upsert', tm, 'extension: settings of another type', body=ext_body(type='SPLIT'))
deny('Invalid settings: currency: must be an ISO 4217 code', 'POST', '/chatextensions/upsert', tm, 'extension: bad currency', body=ext_body(type='SPLIT', settings={'_class': 'split', 'currency': 'eur'}))
deny('Invalid settings', 'POST', '/chatextensions/upsert', tm, 'extension: transport mode over 30', body=ext_body(type='ROUTE_PLANNER', settings={'_class': 'route', 'transportMode': 't' * 31}))
for settings_ in ({'birthdayUserId': 'nope', 'currency': 'EUR'}, {'birthdayUserId': '0' * 24, 'currency': 'eur'}):
    deny('Invalid settings', 'POST', '/chatextensions/upsert', tm, f'extension: gift list {settings_}', body=ext_body(type='GIFT_LIST', settings={'_class': 'gift_list', **settings_}))
call('POST', '/chatextensions/upsert', tm, body=ext_body(type='NOPE'), ok=400)
check((call('POST', '/chatextensions/upsert', tm, body=ext_body(chatId=MN), ok=200)[1] or {}).get('chatId') == MN,
      'extension in a DIRECT chat (docs/done/CHAT_EXTENSIONS_PLAN.md)')
refused('CHAT_NOT_FOUND', 'POST', '/chatextensions/upsert', tm, 'extension of a random chat id', body=ext_body(chatId='0' * 24))
xs = call('POST', '/chatextensions/upsert', tm, body=ext_body(), ok=200)[1] or {}
xid = xs.get('id', NO_CHAT)
deny('Chat and type of an extension can not be changed', 'POST', '/chatextensions/upsert', tm, 'extension: type changed', body=ext_body(extensionId=xid, type='QUOTES'))
deny('Chat and type of an extension can not be changed', 'POST', '/chatextensions/upsert', tm, 'extension: moved to another chat', body=ext_body(extensionId=xid, chatId=MN))
deny('Extension not found', 'POST', '/chatextensions/upsert', tm, 'extension: unknown id', ok=404, body=ext_body(extensionId='0' * 24))
quote = {'_class': 'quote', 'text': 'Zitat', 'saidByUserId': None, 'saidByName': 'Opa', 'saidAt': None, 'context': None}
text_item = {'_class': 'shared_text', 'text': 'Brot', 'writers': []}
deny('A QUOTES item does not fit a SHARED_TEXT extension', 'POST', '/chatextensions/items/upsert', tn, 'item of another type', body={'extensionId': xid, 'itemId': None, 'data': quote})
call('POST', '/chatextensions/items/upsert', tn, body={'extensionId': xid, 'itemId': None, 'data': text_item}, ok=200)
deny('This extension can hold at most 1 items', 'POST', '/chatextensions/items/upsert', tn, 'a second shared text', ok=409, body={'extensionId': xid, 'itemId': None, 'data': text_item})
deny('Invalid item ID', 'POST', '/chatextensions/items/upsert', tn, 'item: id not an id', body={'extensionId': xid, 'itemId': 'nope', 'data': text_item})
deny('Invalid extension ID', 'POST', '/chatextensions/items/upsert', tn, 'item: extension id not an id', body={'extensionId': 'nope', 'itemId': None, 'data': text_item})
deny('Item not found', 'POST', '/chatextensions/items/upsert', tn, 'item: unknown id', ok=404, body={'extensionId': xid, 'itemId': '0' * 24, 'data': text_item})
deny('Extension not found', 'POST', '/chatextensions/items/upsert', tn, 'item of an unknown extension', ok=404, body={'extensionId': '0' * 24, 'itemId': None, 'data': text_item})
call('POST', '/chatextensions/items/upsert', tn, body={'extensionId': xid, 'itemId': None, 'data': {'_class': 'nope'}}, ok=400)
deny('Invalid extension ID', 'DELETE', '/chatextensions/items/delete', tn, 'item delete: extension id not an id', params={'extensionid': 'nope', 'itemid': '0' * 24})
deny('Invalid item ID', 'DELETE', '/chatextensions/items/delete', tn, 'item delete: item id not an id', params={'extensionid': xid, 'itemid': 'nope'})
deny("Missing request parameter 'itemid'", 'DELETE', '/chatextensions/items/delete', tn, 'item delete: no item id', params={'extensionid': xid})
deny('Invalid extension ID', 'DELETE', '/chatextensions/delete', tm, 'extension delete: id not an id', params={'extensionid': 'nope'})
deny('Invalid page number', 'POST', '/chatextensions/sync', tn, 'extension sync: page -1', params={'page': -1}, body=[])
deny('Invalid page size', 'POST', '/chatextensions/sync', tn, 'extension sync: page size 0', params={'page_size': 0}, body=[])
deny('Too many sync entries', 'POST', '/chatextensions/sync', tn, 'extension sync: 10001 entries', body=[{'id': '0' * 24, 'timeStamp': '0'}] * 10_001)

# Feedback
fb_ok = {'type': 'FEATURE', 'title': 'Matrix-Idee', 'description': 'Text', 'tags': ['UI'], 'location': None, 'appVersion': None, 'platform': None}
for why, over, label in [('Title must be 3 to 100 characters', {'title': 'ab'}, 'title too short'),  # Bean validation answers first where it has a rule
                         ('Title must be 3 to 100 characters', {'title': 't' * 101}, 'title over 100'),
                         ('Description must be at most 2000 characters', {'description': 'd' * 2001}, 'description over 2000'),
                         ('Pick 1 to 3', {'tags': []}, 'no tag'),
                         ('Pick 1 to 3 distinct tags', {'tags': ['UI', 'UI']}, 'the same tag twice'),
                         ('Pick 1 to 3', {'tags': ['UI', 'CHAT', 'MAP', 'OTHER']}, 'four tags'),
                         ('Location too long', {'location': 'l' * 2001}, 'location too long'),
                         ('App version too long', {'appVersion': 'v' * 2001}, 'app version too long'),
                         ('Platform too long', {'platform': 'p' * 2001}, 'platform too long')]:
    code, body = call('POST', '/feedback/create', tn, body={**fb_ok, **over}, ok=400)
    rejected_for(body, why, f'feedback: {label}')
call('POST', '/feedback/create', tn, body={**fb_ok, 'tags': ['NO_SUCH_TAG']}, ok=400)
deny('Invalid page number', 'POST', '/feedback/sync', tn, 'feedback sync: page -1', params={'page': -1}, body=[])
deny('Invalid page size', 'POST', '/feedback/sync', tn, 'feedback sync: page size 0', params={'page_size': 0}, body=[])
deny('Invalid entry ID', 'GET', '/feedback/details', tn, 'feedback details: id not an id', params={'entryid': 'nope'})
deny('Feedback entry not found', 'GET', '/feedback/details', tn, 'feedback details: unknown entry', ok=404, params={'entryid': '0' * 24})
deny('Invalid entry ID', 'POST', '/feedback/vote', tn, 'feedback vote: id not an id', body={'entryId': 'nope', 'vote': 'UP'})
deny('Invalid entry ID', 'POST', '/feedback/comment', tn, 'feedback comment: id not an id', body={'entryId': 'nope', 'text': 'x'})
deny('Feedback entry not found', 'POST', '/feedback/comment', tn, 'comment on an unknown entry', ok=404, body={'entryId': '0' * 24, 'text': 'x'})
code, body = call('POST', '/feedback/comment', tn, body={'entryId': fe, 'text': 'c' * 1001}, ok=400)
check('omment' in str(body), f'feedback comment over 1000: {str(body)[:100]}')
deny('Invalid entry ID', 'POST', '/feedback/edit', tn, 'feedback edit: id not an id', body={**fb_ok, 'entryId': 'nope'})
deny("Seeded entries can't be edited", 'POST', '/feedback/edit', ta, 'edit a seeded entry, even as admin', ok=403, body={**fb_ok, 'entryId': seeded[0] if seeded else '0' * 24})
deny('Invalid comment ID', 'POST', '/feedback/editcomment', tn, 'comment edit: id not an id', body={'commentId': 'nope', 'text': 'x'})
deny('Comment not found', 'POST', '/feedback/editcomment', tn, 'comment edit: unknown comment', ok=404, body={'commentId': '0' * 24, 'text': 'x'})
deny('Invalid entry ID', 'DELETE', '/feedback/delete', tn, 'feedback delete: id not an id', params={'entryid': 'nope'})
deny('Invalid comment ID', 'DELETE', '/feedback/deletecomment', tn, 'comment delete: id not an id', params={'commentid': 'nope'})

# Events
ev_ok = {**event_a, 'eventId': None, 'invitedUsers': [], 'visibility': 'FRIENDS_ONLY', 'createGroup': False, 'reminderMinutes': [], 'startDate': NOW + 3 * DAY, 'closeDate': None}


def ev_upsert(tok, body, ok, pic=None):
    parts = [json_part('request', body)] + ([('profilepic', pic, 'e.png', 'image/png')] if pic is not None else [])
    return call('POST', '/events/upsert', tok, ok=ok, **dict(zip(('data', 'ctype'), multipart(parts))))[1]


rejected_for(ev_upsert(tm, {**ev_ok, 'reminderMinutes': [3]}, 400), 'Pick at most 5 reminders', 'event: reminder not in 5 minute steps')
rejected_for(ev_upsert(tm, {**ev_ok, 'reminderMinutes': [5, 10, 15, 20, 25, 30]}, 400), 'Pick at most 5 reminders', 'event: six reminders')
rejected_for(ev_upsert(tm, {**ev_ok, 'reminderMinutes': [15 * 24 * 60]}, 400), 'Pick at most 5 reminders', 'event: reminder 15 days ahead')
rejected_for(ev_upsert(tm, {**ev_ok, 'eventId': 'nope'}, 400), 'Invalid event id', 'event: id not an id')
# A picture only matters with a group; a broken one refuses the whole event, nothing half made stays
check(re.search(r'(?i)pic|image', str(ev_upsert(tm, {**ev_ok, 'title': 'Bildtest', 'createGroup': True}, 400, pic=b'kein Bild'))) is not None, 'event: a picture that is no picture')
check(mongo("print(db.events.countDocuments({title: 'Bildtest'}) + '|' + db.chats.countDocuments({name: 'Bildtest'}))").strip() == '0|0', 'event: the refused event left no event and no chat behind')
no_group = (ev_upsert(tm, ev_ok, 200) or {}).get('id', NO_CHAT)
deny('This event has no group to join', 'POST', '/events/join', tn, 'join an event without a group', body={'eventId': no_group})
deny('Event not found', 'POST', '/events/join', tn, 'join an unknown event', ok=404, body={'eventId': '0' * 24})
with_group = (ev_upsert(tm, {**ev_ok, 'createGroup': True}, 200) or {}).get('id', NO_CHAT)
call('POST', '/events/join', tn, body={'eventId': with_group}, ok=200)
deny('You joined this event, leave the group chat first', 'POST', '/events/participation', tn, 'dismiss an event whose group one is in', body={'eventId': with_group, 'status': 'DISMISSED'})
deny('You joined this event, leave the group chat first', 'POST', '/events/participation', tn, 'say maybe to an event whose group one is in', body={'eventId': with_group, 'status': 'MAYBE'})
deny('You created this event, you are always going', 'POST', '/events/participation', tm, 'creator says maybe to an own event', body={'eventId': with_group, 'status': 'MAYBE'})
full_solo = (ev_upsert(tm, {**ev_ok, 'maxUsers': 1}, 200) or {}).get('id', NO_CHAT)
deny('Event is full', 'POST', '/events/participation', tn, 'accept a full groupless event', body={'eventId': full_solo, 'status': 'ACCEPTED'})
deny('Event is full', 'POST', '/events/participation', tn, 'say maybe to a full event', body={'eventId': full_solo, 'status': 'MAYBE'})
# With a group the app joins. An accept alone must not bring a full event (place, time) to someone without a place
full_group = (ev_upsert(tm, {**ev_ok, 'maxUsers': 1, 'createGroup': True}, 200) or {}).get('id', NO_CHAT)
deny('Event is full', 'POST', '/events/participation', tn, 'accept a full event with a group', body={'eventId': full_group, 'status': 'ACCEPTED'})
check(event_for(tn, full_group) is None and un not in stored_event(full_group)['participations'], 'a refused accept is not saved and does not bring the full event')
rejected_for(ev_upsert(tm, {**ev_ok, 'signupDeadline': ev_ok['startDate']}, 400), 'Sign-up deadline must be before the start', 'event: sign-up deadline at the start')
closed = (ev_upsert(tm, {**ev_ok, 'createGroup': True, 'signupDeadline': NOW - HOUR}, 200) or {}).get('id', NO_CHAT)
for status in ('ACCEPTED', 'MAYBE'):
    deny('Sign-up is closed', 'POST', '/events/participation', tn, f'{status} after the sign-up deadline', body={'eventId': closed, 'status': status})
deny('Sign-up is closed', 'POST', '/events/join', tn, 'join after the sign-up deadline', body={'eventId': closed})
# A member invites a friend who could not join any more
u_nils, t_nils = make_user('nils')
befriend(un, tn, u_nils, t_nils)
for why, over in [('Event is full', {'maxUsers': 2}), ('Sign-up is closed', {'signupDeadline': NOW - HOUR})]:
    body = {**ev_ok, 'createGroup': True, 'membersCanAdd': True}
    inv = ev_upsert(tm, body, 200) or {}
    call('POST', '/events/join', tn, body={'eventId': inv.get('id', NO_CHAT)}, ok=200)
    ev_upsert(tm, {**body, **over, 'eventId': inv.get('id')}, 200)
    deny(why, 'POST', '/chats/changemembers', tn, f'member invites a friend: {why}', body={'action': 'ADD_USER', 'chatId': inv.get('chatId'), 'userId': u_nils})
deny('Event not found', 'POST', '/events/participation', tn, 'participation in an unknown event', ok=404, body={'eventId': '0' * 24, 'status': 'ACCEPTED'})
deny('Invalid page number', 'POST', '/events/sync', tn, 'event sync: page -1', params={'page': -1}, body=[])
deny('Invalid page size', 'POST', '/events/sync', tn, 'event sync: page size 0', params={'page_size': 0}, body=[])

# Map and tags
deny('Invalid since version', 'GET', '/map/sync', tn, 'map sync: negative cursor', params={'since': -1})
deny('Invalid page size', 'GET', '/map/sync', tn, 'map sync: page size 0', params={'page_size': 0})
deny('Invalid page size', 'GET', '/map/sync', tn, 'map sync: page size 1001', params={'page_size': 1001})
check(request('POST', '/map/sync', tn, body=[], params={'page': 0, 'page_size': 400})[0] == 405, 'map sync of apps up to 3.1.1 (POST): 405')
spot_ok = {'entryId': None, 'name': 'Ort', 'description': '', 'coordinates': {'lat': 47.5, 'long': 9.8}, 'locationData': [{'_class': 'food_greek'}]}
deny('Map entry not found', 'POST', '/map/upsert', tn, 'map save: unknown entry', ok=404, body={**spot_ok, 'entryId': '0' * 24})
deny('Map entry not found', 'POST', '/map/upsert', tn, 'map save: deleted entry', ok=404, body={**spot_ok, 'entryId': deleted_spot})
deny('Invalid entry ID', 'DELETE', '/map/delete', tn, 'map delete: id not an id', params={'entryid': 'nope'})
deny('Map entry not found', 'DELETE', '/map/delete', tn, 'map delete: unknown entry', ok=404, params={'entryid': '0' * 24})
deny('Invalid since version', 'GET', '/tags/sync', tn, 'tag sync: negative cursor', params={'since': -1})
deny('Invalid page size', 'GET', '/tags/sync', tn, 'tag sync: page size 0', params={'page_size': 0})
deny('Invalid user ID', 'GET', '/tags/user/{id}', tn, 'tags of a user: id not an id', vars={'id': 'nope'})


# ─── Schneaggguess: regions, games, the daily, scores and boards (photos from fake_mapillary.py) ──
SG = '/games/schneaggguess'
DAY_MS = 86_400_000
ug1, tg1 = make_user('gia')
ug2, tg2 = make_user('gus')
ug3, tg3 = make_user('gil')
ug4, tg4 = make_user('gerd')  # nobody's friend
befriend(ug1, tg1, ug2, tg2)
listed = []
for _ in range(90):  # the pools fill in the background after startup
    code, text = request('GET', f'{SG}/regions', tg1)
    listed = [r.get('id') for r in (json.loads(text).get('regions') or [])] if code == 200 else []
    if {'AT-8', 'AT-8-803'} <= set(listed):
        break
    time.sleep(2)
code, regions = call('GET', f'{SG}/regions', tg1, ok=200)
check({'AT-8', 'AT-8-803'} <= set(listed), f'schneaggguess: pools filled from the fake Mapillary ({len(listed)} regions listed)')
version = regions.get('version') if isinstance(regions, dict) else None
code, same = call('GET', f'{SG}/regions', tg1, params={'version': version}, ok=200)
check(isinstance(same, dict) and same.get('regions') is None and same.get('version') == version, 'schneaggguess: an unchanged region list is left out')

code, game = call('POST', f'{SG}/start', tg1, body={'regionId': 'AT-8-803'}, ok=200)
photos = game.get('photos', []) if isinstance(game, dict) else []
check(len(photos) == 5 and all(p.get('url', '').startswith('https://fake-mapillary.invalid/') and p.get('urlExpiresAt', 0) > NOW for p in photos),
      'schneaggguess: a region game has 5 photos with URLs')
check(all(p.get('mapillaryUrl') == f"https://www.mapillary.com/app/?pKey={p.get('imageId')}" for p in photos), 'schneaggguess: photo page links')

code, daily = call('POST', f'{SG}/daily/start', tg1, ok=200)
daily = daily if isinstance(daily, dict) else {}
day = daily.get('day', 0)
check(daily.get('regionId') == 'AT-8' and len(daily.get('photos', [])) == 5 and daily.get('guesses') == [] and daily.get('scoreSubmitted') is False,
      'schneaggguess: the daily starts with 5 Vorarlberg photos')
code, daily2 = call('POST', f'{SG}/daily/start', tg2, ok=200)
check(isinstance(daily2, dict) and [p.get('imageId') for p in daily2.get('photos', [])] == [p.get('imageId') for p in daily.get('photos', [])],
      'schneaggguess: everyone plays the same daily')


def sgg_guess(tok, rnd, points=4000, ok=200, **fields):
    body = {'day': day, 'round': rnd, 'lat': 47.4, 'long': 9.7, 'points': points, 'timeMillis': 9000, **fields}
    return call('POST', f'{SG}/daily/guess', tok, body=body, ok=ok)[1]


sgg_guess(tg2, 1, 3000)
call('POST', f'{SG}/daily/start', tg4, ok=200)
sgg_guess(tg4, 1, 3500)
for rnd in range(1, 6):
    sgg_guess(tg1, rnd)
check(isinstance(sgg_guess(tg1, 5), dict), 'schneaggguess: the same guess again answers 200')
code, pins = call('GET', f'{SG}/daily/guesses', tg1, params={'day': day, 'round': 1}, ok=200)
check(isinstance(pins, list) and [(p.get('userId'), p.get('points')) for p in pins] == [(ug2, 3000), (ug4, 3500)],
      'schneaggguess pins: everyone who guessed that round, friends first, without the own guess')
code, pins = call('GET', f'{SG}/daily/guesses', tg1, params={'day': day, 'round': 2}, ok=200)
check(pins == [], 'schneaggguess pins: nobody else guessed round 2')


def sgg_score(tok, value=20_000, ok=200, game='SCHNEAGGGUESS', difficulty='MEDIUM', **fields):
    body = {'gameId': game, 'difficulty': difficulty, 'score': value, 'timeMillis': 45_000, **fields}
    return call('POST', '/games/upsert', tok, body=body, ok=ok)[1]


sgg_score(tg1, dailyDay=day)
code, resumed = call('POST', f'{SG}/daily/start', tg1, ok=200)
check(isinstance(resumed, dict) and resumed.get('scoreSubmitted') is True and len(resumed.get('guesses', [])) == 5, 'schneaggguess: a finished daily resumes as submitted')
sgg_score(tg2, 15_000, regionId='AT-8-803')
sgg_score(tg1, 12_000, regionId='AT-8-803')
code, ranking = call('GET', f'{SG}/daily/ranking', tg2, params={'day': day}, ok=200)
check(isinstance(ranking, dict) and [(e.get('userId'), e.get('score')) for e in ranking.get('entries', [])] == [(ug1, 20_000)], 'schneaggguess: daily ranking')
code, ranking = call('GET', f'{SG}/daily/ranking', tg2, ok=200)
check(isinstance(ranking, dict) and ranking.get('day') == day, 'schneaggguess: the daily ranking defaults to today')
for region, expected in (('AT-8-803', [(ug2, 15_000), (ug1, 12_000)]), ('AT-8', [(ug1, 20_000)])):
    code, x = call('GET', '/games/highscores', tg1, params={'gameid': 'SCHNEAGGGUESS', 'regionId': region}, ok=200)
    check(isinstance(x, dict) and [(e.get('userId'), e.get('score')) for e in x.get('entries', [])] == expected, f'schneaggguess: {region} board (a daily counts for AT-8)')
code, overview = call('GET', f'{SG}/overview', tg1, ok=200)
ov = {o.get('regionId'): o for o in overview} if isinstance(overview, list) else {}
check(ov.get('AT-8-803', {}).get('myBestScore') == 12_000 and ov.get('AT-8-803', {}).get('topUserId') == ug2 and ov.get('AT-8', {}).get('myBestScore') == 20_000,
      'schneaggguess: overview with my best and the leader')
check([(ov.get(r, {}).get('myRank'), ov.get(r, {}).get('playerCount')) for r in ('AT-8-803', 'AT-8')] == [(2, 2), (1, 1)],
      'schneaggguess: overview with my place and the player count')

# Live games are written by the server only (games/live, tested in live_test.py)
deny('Results of SCHNEAGG_IO are recorded by the server', 'POST', '/games/upsert', tg1, 'live game: no score from a client',
     body={'gameId': 'SCHNEAGG_IO', 'score': 1, 'timeMillis': 0})
deny('Results of SCHNEAGG_IO are recorded by the server', 'POST', '/games/upsertbatch', tg1, 'live game: no batch from a client',
     body={'gameId': 'SCHNEAGG_IO', 'scores': [{'userId': ug1, 'score': 1}]})

# Refusals. The start limit (429, SCHNEAGGGUESS_START) can't be reached here: run.sh starts this server with rate limits off.
deny('Unknown region', 'POST', f'{SG}/start', tg1, 'schneaggguess start: unknown region', ok=404, body={'regionId': 'AT-9'})
deny('Region id must not be blank', 'POST', f'{SG}/start', tg1, 'schneaggguess start: blank region', body={'regionId': ' '})
deny('Region id is too long', 'POST', f'{SG}/start', tg1, 'schneaggguess start: region id too long', body={'regionId': 'r' * 41})
gone = next((r for r in listed if r not in ('AT-8', 'AT-8-803')), None)
if gone:
    mongo(f"db.games_schneaggguess_photos.updateMany({{regionId: '{gone}'}}, [{{$set: {{imageId: {{$concat: ['gone', '$imageId']}}}}}}, {{$unset: ['url', 'urlExpiresAt']}}])")
    # call() counts every 5XX as a failure, so this intended 503 goes through request()
    log_offset = os.path.getsize(LOG)
    code, text = request('POST', f'{SG}/start', tg1, body={'regionId': gone})
    check(code == 503 and not text and "Photos can't be loaded right now" in str(Hidden(log_offset)), f'schneaggguess start: Mapillary has none of the photos any more: 503 ({code})')
check(gone is not None, 'schneaggguess: a third listed region for the 503 case')
deny('The day is over', 'POST', f'{SG}/daily/guess', tg2, 'schneaggguess guess: a past day', ok=409, body={'day': day - DAY_MS, 'round': 2, 'lat': 47.4, 'long': 9.7, 'points': 1, 'timeMillis': 1})
deny('No daily started for that day', 'POST', f'{SG}/daily/guess', tg3, 'schneaggguess guess: no daily started', ok=404,
     body={'day': day, 'round': 1, 'lat': 47.4, 'long': 9.7, 'points': 1, 'timeMillis': 1})
rejected_for(sgg_guess(tg2, 1, 3001, ok=409), 'Round 1 is already guessed', 'schneaggguess guess: another guess for a guessed round')
rejected_for(sgg_guess(tg2, 3, ok=409), 'Guess round 2 first', 'schneaggguess guess: a round skipped')
# "Guess the rounds in order" (409) only answers a race of two requests of the same player; SchneaggguessDailyGuessMongoTest covers it
for why, fields in (('Round must be 1 to 5', {'round': 0}), ('Round must be 1 to 5', {'round': 6}), ('Latitude must be -90 to 90', {'lat': 90.5}),
                    ('Longitude must be -180 to 180', {'long': -180.5}), ('Points must be 0 to 5000', {'points': 5001}), ('Time must not be negative', {'timeMillis': -1})):
    rejected_for(sgg_guess(tg2, 2, ok=400, **fields), why, f'schneaggguess guess: {fields}')
deny('Guess this round first', 'GET', f'{SG}/daily/guesses', tg2, 'schneaggguess pins: before the own guess', ok=403, params={'day': day, 'round': 2})
deny('Round must be 1 to 5', 'GET', f'{SG}/daily/guesses', tg1, 'schneaggguess pins: round 6', params={'day': day, 'round': 6})
for why, fields, label in (('SCHNEAGGGUESS needs either regionId or dailyDay', {}, 'neither region nor daily'),
                           ('SCHNEAGGGUESS needs either regionId or dailyDay', {'regionId': 'AT-8', 'dailyDay': day}, 'region and daily'),
                           ('Unknown region: AT-9', {'regionId': 'AT-9'}, 'unknown region'),
                           ('Region id is too long', {'regionId': 'r' * 41}, 'region id too long'),
                           ('No daily for that day', {'dailyDay': day + DAY_MS}, 'a day without a daily'),
                           ('SCHNEAGGGUESS has no difficulty', {'regionId': 'AT-8', 'difficulty': 'HIGH'}, 'a difficulty'),
                           ('SCHNEAGGGUESS scores cannot exceed 25000', {'regionId': 'AT-8', 'value': 25_001}, 'more than 25000 points'),
                           ('regionId and dailyDay are only for SCHNEAGGGUESS', {'game': 'TETRIS', 'regionId': 'AT-8'}, 'region on another game'),
                           ('regionId and dailyDay are only for SCHNEAGGGUESS', {'game': 'TETRIS', 'dailyDay': day}, 'daily on another game')):
    rejected_for(sgg_score(tg3, ok=400, **fields), why, f'schneaggguess score: {label}')
rejected_for(sgg_score(tg1, dailyDay=day, ok=409), 'The daily score of that day is already submitted', 'schneaggguess score: a second daily score')
check(isinstance(sgg_score(tg3, 1, game='TETRIS', regionId=None, dailyDay=None), dict), 'schneaggguess score: explicit nulls on another game are fine')
for why, params, label in (('regionId is only for SCHNEAGGGUESS', {'gameid': 'TETRIS', 'regionId': 'AT-8'}, 'region on another game'),
                           ('Unknown region: AT-9', {'gameid': 'SCHNEAGGGUESS', 'regionId': 'AT-9'}, 'unknown region'),
                           ('Region id is too long', {'gameid': 'SCHNEAGGGUESS', 'regionId': 'r' * 41}, 'region id too long')):
    deny(why, 'GET', '/games/highscores', tg1, f'schneaggguess board: {label}', params=params)


# ─── Refusal matrix: games, announcements and the admin panel ───────────────────────────────
def score(tok, game, value, millis=60_000, difficulty='MEDIUM', ok=400):
    return call('POST', '/games/upsert', tok, body={'gameId': game, 'difficulty': difficulty, 'score': value, 'timeMillis': millis}, ok=ok)[1]


rejected_for(score(tn, 'UNDERCOVER', 0), 'UNDERCOVER only accepts a positive number of wins', 'game: zero wins')
rejected_for(score(tn, 'WORDLE', 4), 'WORDLE scores cannot be below 5', 'game: score below the minimum')
rejected_for(score(tn, 'WORDLE', 31), 'WORDLE scores cannot exceed 30', 'game: score above the maximum')
rejected_for(score(tn, 'SCHNEAGG_RODEO', 5000, millis=10_000), 'SCHNEAGG_RODEO scores cannot exceed 50 points per second of run time', 'game: faster than possible')
rejected_for(score(tn, 'HONEYCOMB', 0, millis=4_999), 'HONEYCOMB times cannot be below 5000 ms', 'game: time below the minimum')
call('POST', '/games/upsert', tn, body={'gameId': 'PONG', 'difficulty': 'MEDIUM', 'score': 1, 'timeMillis': 1}, ok=400)
call('POST', '/games/upsert', tn, body={'gameId': 'TETRIS', 'difficulty': 'IMPOSSIBLE', 'score': 1, 'timeMillis': 1}, ok=400)
batch = lambda game, scores, ok=400: call('POST', '/games/upsertbatch', tn, body={'gameId': game, 'difficulty': 'MEDIUM', 'scores': scores}, ok=ok)[1]
rejected_for(batch('TETRIS', [{'userId': un, 'score': 5, 'timeMillis': 0}]), 'Batch submission is not allowed for TETRIS', 'batch: a ranked game')
rejected_for(batch('YATZI', [{'userId': 'nope', 'score': 5, 'timeMillis': 0}]), 'Invalid user id: nope', 'batch: user id not an id')
rejected_for(batch('YATZI', [{'userId': un, 'score': 5, 'timeMillis': 0}] * 2), 'Each player may only appear once per batch', 'batch: a player twice')
rejected_for(batch('YATZI', [{'userId': un, 'score': 5, 'timeMillis': 0}, {'userId': uq, 'score': 5, 'timeMillis': 0}], ok=403),
             'Scores can only be submitted for yourself and your friends', 'batch: a score for a non-friend')
rejected_for(batch('YATZI', [{'userId': un, 'score': 1001, 'timeMillis': 0}]), 'YATZI scores cannot exceed 1000', 'batch: a score above the maximum')
check(mongo(f"print(db.games_scores.countDocuments({{userId: ObjectId('{uq}')}}))").strip() in ('0', ''), 'batch: a refused batch saved nothing for anyone')

ann = {'german': {'title': 'T', 'body': 'B'}, 'austrian': None, 'english': None}
code, body = call('POST', '/announcements/admin/create', ta, body={'id': 5, **ann, 'expiresAt': NOW + DAY}, ok=400)
rejected_for(body, 'A new announcement must not carry an id', 'announcement: create with an id')
for label, exp in (('in the past', NOW - DAY), ('more than 365 days ahead', NOW + 400 * DAY)):
    code, body = call('POST', '/announcements/admin/create', ta, body={'id': None, **ann, 'expiresAt': exp}, ok=400)
    rejected_for(body, 'Expiry must be in the future and at most 365 days ahead', f'announcement: expiry {label}')
for why, platforms, label in (('Pick at least one platform', [], 'no platform'), ('Invalid platform', ['ANDROID', 'WEB'], 'platform WEB'), ('Invalid platform', [None], 'a null platform')):
    code, body = call('POST', '/announcements/admin/create', ta, body={'id': None, **ann, 'expiresAt': NOW + DAY, 'platforms': platforms}, ok=400)
    rejected_for(body, why, f'announcement: {label}')
call('POST', '/announcements/admin/create', ta, body={'id': None, **ann, 'expiresAt': NOW + DAY, 'platforms': ['TOASTER']}, ok=400)
call('POST', '/announcements/admin/create', tn, body={'id': None, **ann, 'expiresAt': NOW + DAY}, ok=(403, 404))

# Admin panel: ids, pages, sort keys and enum strings are checked before anything runs
adm = lambda why, method, route, label, ok=400, **kw: deny(why, method, route, ta, f'admin {label}', ok=ok, **kw)
adm('Invalid page number', 'GET', '/chefdev/api/map/changelog', 'map changelog: page -1', params={'page': -1})
adm('Invalid page size', 'GET', '/chefdev/api/map/changelog', 'map changelog: page size 0', params={'pageSize': 0})
adm('Invalid editedBy id', 'GET', '/chefdev/api/map/changelog', 'map changelog: editor not an id', params={'editedBy': 'nope'})
adm('Invalid change id', 'POST', '/chefdev/api/map/changelog/{versionId}/revert', 'map revert: id not an id', vars={'versionId': 'nope'})
adm('Change not found', 'POST', '/chefdev/api/map/changelog/{versionId}/revert', 'map revert: unknown change', ok=404, vars={'versionId': '0' * 24})
adm('Invalid user id', 'POST', '/chefdev/api/map/revert-user', 'revert user: id not an id', body={'userId': 'nope', 'fromMillis': 0, 'toMillis': 1})
adm('fromMillis must be before toMillis', 'POST', '/chefdev/api/map/revert-user', 'revert user: range backwards', body={'userId': un, 'fromMillis': 2, 'toMillis': 1})
adm('Timestamp must not be in the future', 'POST', '/chefdev/api/map/restore-to-timestamp', 'restore: future time', body={'timestampMillis': int(time.time() * 1000) + DAY})
don = {'name': 'Matrix', 'amountCents': 100, 'donatedAt': NOW - DAY, 'message': None}
# Bean validation answers first where the request class has a rule, the service check is the second line
for why, over in [('Name must not be blank', {'name': ' '}), ('Name too long', {'name': 'n' * 101}), ('Invalid donation amount', {'amountCents': 0}),
                  ('Invalid donation amount', {'amountCents': 1_000_000_001}), ('Message too long', {'message': 'm' * 501}),
                  ('Donation date is too far in the future', {'donatedAt': NOW + 3 * DAY})]:
    code, body = call('POST', '/chefdev/api/donations', ta, body={**don, **over}, ok=400)
    rejected_for(body, why, f'admin donation: {list(over)[0]}')
adm('Invalid donation id', 'PUT', '/chefdev/api/donations/{id}', 'donation update: id not an id', vars={'id': 'nope'}, body=don)
adm('Donation not found', 'PUT', '/chefdev/api/donations/{id}', 'donation update: unknown', ok=404, vars={'id': '0' * 24}, body=don)
adm('Invalid donation id', 'DELETE', '/chefdev/api/donations/{id}', 'donation delete: id not an id', vars={'id': 'nope'})
adm('Donation not found', 'DELETE', '/chefdev/api/donations/{id}', 'donation delete: unknown', ok=404, vars={'id': '0' * 24})
faq_ok = {'question': 'Frage?', 'answer': 'Antwort.'}
for why, over in [('Invalid sort order', {'sortOrder': -1}), ('Invalid sort order', {'sortOrder': 10_001}),
                  ('Invalid FAQ question', {'german': {**faq_ok, 'question': ' '}}), ('Question too long', {'german': {**faq_ok, 'question': 'q' * 301}}),
                  ('Invalid FAQ answer', {'german': {**faq_ok, 'answer': ' '}}), ('Answer too long', {'german': {**faq_ok, 'answer': 'a' * 5001}})]:
    code, body = call('POST', '/chefdev/api/faq', ta, body={'category': 'GENERAL', 'sortOrder': 1, 'german': faq_ok, 'austrian': None, 'english': None, **over}, ok=400)
    rejected_for(body, why, f'admin faq: {list(over)[0]}')
call('POST', '/chefdev/api/faq', ta, body={'category': 'NOPE', 'sortOrder': 1, 'german': faq_ok, 'austrian': None, 'english': None}, ok=400)
adm('Invalid FAQ entry id', 'PUT', '/chefdev/api/faq/{id}', 'faq update: id not an id', vars={'id': 'nope'}, body={'category': 'GENERAL', 'sortOrder': 1, 'german': faq_ok, 'austrian': None, 'english': None})
adm('FAQ entry not found', 'PUT', '/chefdev/api/faq/{id}', 'faq update: unknown', ok=404, vars={'id': '0' * 24}, body={'category': 'GENERAL', 'sortOrder': 1, 'german': faq_ok, 'austrian': None, 'english': None})
adm('Invalid FAQ entry id', 'DELETE', '/chefdev/api/faq/{id}', 'faq delete: id not an id', vars={'id': 'nope'})
adm('FAQ entry not found', 'DELETE', '/chefdev/api/faq/{id}', 'faq delete: unknown', ok=404, vars={'id': '0' * 24})
adm('Invalid page number', 'GET', '/chefdev/api/logs', 'logs: page -1', params={'page': -1})
adm('Invalid page size', 'GET', '/chefdev/api/logs', 'logs: page size 0', params={'pageSize': 0})
adm('Unknown log type: NOPE', 'GET', '/chefdev/api/logs', 'logs: unknown type', params={'logType': 'NOPE'})
adm('Unknown sort: NOPE', 'GET', '/chefdev/api/logs', 'logs: unknown sort', params={'sort': 'NOPE'})
for route in ('/chefdev/api/monitoring/overview', '/chefdev/api/monitoring/endpoints', '/chefdev/api/monitoring/metrics', '/chefdev/api/monitoring/errors', '/chefdev/api/monitoring/logs'):
    adm('Unknown range: NOPE', 'GET', route, f'{route}: unknown range', params={'range': 'NOPE'})
adm('Unknown level: NOPE', 'GET', '/chefdev/api/monitoring/errors', 'monitoring errors: unknown level', params={'levels': 'WARN,NOPE'})
adm('Unknown kind: NOPE', 'GET', '/chefdev/api/monitoring/logs', 'monitoring logs: unknown kind', params={'kind': 'NOPE'})
adm('Invalid page number', 'GET', '/chefdev/api/monitoring/logs', 'monitoring logs: page -1', params={'page': -1})
adm('Invalid page size', 'GET', '/chefdev/api/monitoring/logs', 'monitoring logs: page size 0', params={'pageSize': 0})
adm('Invalid request id', 'GET', '/chefdev/api/monitoring/trace/{requestId}', 'trace: id over 64', vars={'requestId': 'r' * 65})
adm('Invalid page number', 'GET', '/chefdev/api/scores', 'scores: page -1', params={'page': -1})
adm('Invalid page size', 'GET', '/chefdev/api/scores', 'scores: page size 0', params={'pageSize': 0})
adm('Unknown game: NOPE', 'GET', '/chefdev/api/scores', 'scores: unknown game', params={'game': 'NOPE'})
adm('Unknown difficulty: NOPE', 'GET', '/chefdev/api/scores', 'scores: unknown difficulty', params={'difficulty': 'NOPE'})
adm('Invalid user id', 'GET', '/chefdev/api/scores', 'scores: user not an id', params={'userId': 'nope'})
adm('Unknown sort: NOPE', 'GET', '/chefdev/api/scores', 'scores: unknown sort', params={'sort': 'NOPE'})
adm('Invalid score id', 'PUT', '/chefdev/api/scores/{id}', 'score update: id not an id', vars={'id': 'nope'}, body={'score': 1, 'timeMillis': 1})
adm('Score not found', 'PUT', '/chefdev/api/scores/{id}', 'score update: unknown', ok=404, vars={'id': '0' * 24}, body={'score': 1, 'timeMillis': 1})
adm('Time must not be negative', 'PUT', '/chefdev/api/scores/{id}', 'score update: negative time', vars={'id': '0' * 24}, body={'score': 1, 'timeMillis': -1})
adm('Invalid score id', 'DELETE', '/chefdev/api/scores/{id}', 'score delete: id not an id', vars={'id': 'nope'})
adm('Score not found', 'DELETE', '/chefdev/api/scores/{id}', 'score delete: unknown', ok=404, vars={'id': '0' * 24})
adm('Invalid user id', 'POST', '/chefdev/api/users/{id}/logout', 'force logout: id not an id', vars={'id': 'nope'})


# ─── Every id/timestamp sync: the same rules for unknown ids, old and new timestamps, duplicates ──
# A sync answers what the client must change: rows newer than the client's timestamp, and among
# the ids the client sent, those it must drop. Checked on every such route with one account:
# nothing newer than "now + 1 year" exists, every row comes back for timestamp 0, an unknown id
# is dropped, only sent ids are ever dropped, duplicates change nothing, and a page past the end is empty.
ID_SYNCS = [('/users/sync', 'updatedUsers', 'deletedUsers', False), ('/chats/sync', 'updatedChats', 'deletedChats', False),
            ('/events/sync', 'updatedEvents', 'deletedEvents', True), ('/feedback/sync', 'updatedEntries', 'deletedEntries', True),
            ('/chatextensions/sync', 'updatedExtensions', 'deletedExtensions', True)]
FUTURE = str(int(time.time() * 1000) + 365 * DAY)
for route, upd, dele, paged in ID_SYNCS:
    params = {'page': 0, 'page_size': 1000} if paged else None
    sync = lambda entries, extra=None: (call('POST', route, tn, body=entries, ok=200, **({'params': {**params, **(extra or {})}} if paged else {}))[1] or {})
    full = sync([])
    ids = [r.get('id') for r in full.get(upd, []) if isinstance(r, dict) and r.get('id')]
    check(len(ids) == len(set(ids)), f'{route}: every row once in a full sync ({len(ids)} rows)')
    newest = sync([{'id': i, 'timeStamp': FUTURE} for i in ids])
    check(not newest.get(upd) and not newest.get(dele), f'{route}: a client that holds everything newer gets nothing: {len(newest.get(upd, []))} updated, {newest.get(dele)}')
    oldest = sync([{'id': i, 'timeStamp': '0'} for i in ids])
    check({r.get('id') for r in oldest.get(upd, [])} >= set(ids), f'{route}: timestamp 0 brings every row back')
    unknown = ['0' * 24, '1' * 24]
    gone = sync([{'id': i, 'timeStamp': '0'} for i in unknown] + [{'id': i, 'timeStamp': FUTURE} for i in ids])
    check(set(gone.get(dele, [])) == set(unknown), f'{route}: exactly the unknown ids are dropped, never one the client did not send: {gone.get(dele)}')
    twice = sync([{'id': i, 'timeStamp': '0'} for i in ids] * 2)
    check(sorted(r.get('id') for r in twice.get(upd, [])) == sorted(r.get('id') for r in oldest.get(upd, [])), f'{route}: a duplicated id changes nothing')
    if paged:
        past = sync([], {'page': 1000, 'page_size': 1000})
        check(not past.get(upd) and past.get('moreEntries') is False, f'{route}: a page past the end is empty and says so')


# ─── Message sync invariants (plan 2, "Sync and backfill") ──────────────────────────────────
# Whatever the page size, the stream from cursor 0 hands out the same rows; inside it versions only
# grow, every row lies in (since, newVersion], a page with moreMessages ends exactly at its last row,
# and a cursor at the head stays there with nothing in between.
def stream(tok, page_size, since=0):
    rows, pages = [], []
    for _ in range(20000):
        code, body = call('GET', '/messages/sync', tok, params={'since': since, 'page_size': page_size}, ok=200)
        body = body if isinstance(body, dict) else {}
        page = body.get('updatedMessages', [])
        pages.append((since, body.get('newVersion'), body.get('moreMessages'), [m.get('version') for m in page]))
        rows += page
        if not body.get('moreMessages'):
            return rows, pages, body.get('newVersion', since)
        since = body.get('newVersion', since)
    return rows, pages, since


by_size = {}
visible = len(stream(ta, 1000)[0])
for size in (400, 1000, 7) + ((1,) if visible <= 3000 else ()):
    rows, pages, head = stream(ta, size)
    latest = {}
    for m in rows:
        if m.get('version', -1) >= latest.get(m.get('messageId'), {}).get('version', -1):
            latest[m.get('messageId')] = m
    by_size[size] = ({k: v.get('version') for k, v in latest.items()}, head)
    versions = [v for _, _, _, vs in pages for v in vs]
    check(versions == sorted(versions) and len(versions) == len(set(versions)), f'sync page size {size}: oldest version first, every version once over the whole stream')
    check(all(all(since < v <= (nv or 0) for v in vs) for since, nv, _, vs in pages), f'sync page size {size}: every row lies between the cursor and newVersion')
    check(all(vs and nv == vs[-1] and len(vs) == size for _, nv, more, vs in pages if more), f'sync page size {size}: a full page ends its newVersion at its last row')
    check(all(nv >= since for since, nv, _, _ in pages), f'sync page size {size}: the cursor never moves back')
    check(all(isinstance(m.get('chatId'), str) for m in rows), f'sync page size {size}: every row carries its chatId')
    check(all(m.get('content') in ('', None) for m in rows if m.get('deleted')), f'sync page size {size}: tombstones carry no content')
heads = {h for _, h in by_size.values()}
check(len({json.dumps(r, sort_keys=True) for r, _ in by_size.values()}) == 1,
      f'sync: page sizes {list(by_size)} hand out the same rows at the same versions: {[len(r) for r, _ in by_size.values()]}')
_, head = by_size[400]
code, body = call('GET', '/messages/sync', ta, params={'since': head, 'page_size': 400}, ok=200)
check(isinstance(body, dict) and body.get('updatedMessages') == [] and body.get('moreMessages') is False and body.get('newVersion') == head,
      f'sync at the head: nothing, no more, the cursor stays: {str(body)[:120]}')
code, body = call('GET', '/messages/sync', ta, params={'since': 10 ** 15, 'page_size': 400}, ok=200)
check(isinstance(body, dict) and body.get('updatedMessages') == [] and body.get('moreMessages') is False, f'sync from a cursor ahead of the server: nothing, no error: {str(body)[:120]}')
# A change after the head arrives once, in the next sync, at its new version
fresh = send_text(ta, AB, 'Nach dem Kopf')
rows, pages, head2 = stream(ta, 400, since=head)
check(isinstance(fresh, dict) and [m.get('messageId') for m in rows] == [fresh.get('messageId')] and head2 >= fresh.get('version'),
      f'sync after the head: exactly the new message, the cursor moves to its version: {[m.get("messageId") for m in rows]}')


# ─── Retries at the same moment: one clientMessageId is one message, one media file ─────────
# A client that resends before the first answer arrives sends the same clientMessageId twice at
# once. The unique index decides; every attempt answers the same message and no loser leaves a
# row, a version or a media file behind.
def race(label, send, n=8):
    results, start = [None] * n, threading.Barrier(n)

    def one(i):
        start.wait()
        results[i] = send()
    threads = [threading.Thread(target=one, args=(i,)) for i in range(n)]
    [t.start() for t in threads]
    [t.join() for t in threads]
    ids = {r.get('messageId') if isinstance(r, dict) else None for r in results}
    check(len(ids) == 1 and None not in ids, f'{label}: {n} sends at once with one clientMessageId answer one message: {ids}')
    return next(iter(ids))


def media_counts():
    """How many pictures, voice recordings and files lie on the server's disk."""
    return tuple(len(server_files(folder).split()) for folder in ('/app/images_messages', '/app/audio_messages', FILES_DIR))


files_before = media_counts()
for label, kind in (('text', 'TEXT'), ('image', 'IMAGE'), ('voice', 'AUDIO'), ('file', 'FILE')):
    key = cmid()
    req = {'messageId': None, 'chatId': MN, 'msgType': kind, 'content': 'Gleichzeitig', 'answerId': None, 'clientMessageId': key}
    if kind == 'TEXT':
        send = lambda: call('POST', '/messages/send/text', tm, body=req, ok=200)[1]
    elif kind == 'IMAGE':
        send = lambda: call('POST', '/messages/send/image', tm, ok=200, **dict(zip(('data', 'ctype'), multipart([('image', PNG, 'p.png', 'image/png'), json_part('request', req)]))))[1]
    elif kind == 'FILE':
        send = lambda: send_file(tm, MN, cid=key)
    else:
        send = lambda: call('POST', '/messages/send/audio', tm, ok=200, **dict(zip(('data', 'ctype'), multipart([('audio', M4A, 'v.m4a', 'audio/mp4'), json_part('request', req)]))))[1]
    mid = race(f'race {label}', send)
    check(mongo(f"print(db.messages.countDocuments({{senderId: ObjectId('{um}'), clientMessageId: '{key}'}}))").strip() == '1', f'race {label}: one row')
files_after = media_counts()
check(files_after == tuple(n + 1 for n in files_before), f'race: one image, one voice recording and one file, nothing of a losing attempt: {files_before} -> {files_after}')
# 250 MB of uploads per account in 24 hours, pictures, voice and files together. The refusal for a full disk
# (507 UPLOAD_STORAGE_FULL) is only in UploadLimitServiceTest: the disk of this computer can't be filled up here.
def uploads_of(uid):
    """Number of counted uploads and their bytes."""
    return mongo(f"var u = db.messages_uploads.find({{userId: ObjectId('{uid}')}}).toArray(); print(u.length + ' ' + u.reduce((sum, x) => sum + Number(x.bytes), 0))").strip()


mongo(f"db.messages_uploads.deleteMany({{userId: ObjectId('{um}')}})")
kept_key, LIMIT = cmid(), 250 * MB
kept_file = (send_file(tm, MN, b'x' * 1000, cid=kept_key) or {}).get('messageId')
send_file(tm, MN, b'', ok=400)
check(uploads_of(um) == '1 1000', f'daily limit: a sent file counts, a refused one does not: {uploads_of(um)}')
call('DELETE', '/messages/delete', tm, params={'messageid': kept_file}, ok=200)
check(uploads_of(um) == '1 1000', f'daily limit: a deleted file still counts: {uploads_of(um)}')
mongo(f"db.messages_uploads.insertOne({{userId: ObjectId('{um}'), bytes: NumberLong('{LIMIT - 3000}'), sentAt: {{epochSeconds: NumberLong('{int(time.time()) - 23 * 3600}'), nanosecondsOfSecond: 0}}}})")
send_file(tm, MN, b'x' * 2000)
rejected_for(send_file(tm, MN, b'x', ok=509), 'UPLOAD_DAILY_LIMIT', 'daily limit: one byte over 250 MB')
rejected_for(image_to(tm, MN, ok=509), 'UPLOAD_DAILY_LIMIT', 'daily limit: pictures count too')
rejected_for(audio_to(tm, MN, ok=509), 'UPLOAD_DAILY_LIMIT', 'daily limit: voice messages count too')
call('POST', '/messages/send/text', tm, body=text_body(MN, 'Text geht immer'), ok=200)
check((send_file(tm, MN, b'x' * 1000, cid=kept_key) or {}).get('messageId') == kept_file, 'daily limit: a repeated send of a stored file is answered, not refused')
send_file(tn, MN, b'x')
time.sleep(3)  # the request log is written once per second
levels = mongo("print(JSON.stringify(db.server_logs.distinct('level', {status: 509})))").strip()
check(levels == '["WARN"]', f'daily limit: a refused upload is no server error in the request log: {levels}')
check(uploads_of(um) == f'3 {LIMIT}', f'daily limit: refused uploads are not counted: {uploads_of(um)}')
mongo(f"db.messages_uploads.updateOne({{userId: ObjectId('{um}'), bytes: NumberLong('{LIMIT - 3000}')}}, {{$set: {{'sentAt.epochSeconds': NumberLong('{int(time.time()) - 24 * 3600 - 5}')}}}})")
send_file(tm, MN, b'x')
# A chat that is gone takes its files along
file_chat = create_chat(tm, 'Mit Datei', [un, uq]).get('id', NO_CHAT)
chat_file = (send_file(tm, file_chat) or {}).get('messageId', '0' * 24)
check(chat_file in server_files(FILES_DIR), 'file in a group: stored')
call('DELETE', '/chats/delete', tm, params={'chatid': file_chat}, ok=200)
settle()
check(chat_file not in server_files(FILES_DIR), 'file in a group: deleted with the group')


# ─── Friendship at the same moment: both send, or one user accepts from two devices ─────────
# The end state must be the one of the same calls one after the other: friends, one row, one
# DIRECT chat with both members, one "friends now" system message, and no call fails.
def add_now(tok, other):
    return lambda: call('POST', '/users/addfriend/{id}', tok, vars={'id': other}, ok=200)[0]


def friends_once(label, x, y):
    cid = direct_chat_id(x, y)
    rows = mongo(f"print(db.users_friendships.countDocuments({{userId1: ObjectId('{min(x, y)}'), userId2: ObjectId('{max(x, y)}')}}))").strip()
    check(row_status(x, y) == 'ACCEPTED' and rows == '1', f'{label}: friends, one row: {row_status(x, y)}, {rows} rows')
    members = mongo(f"print(db.chats_members.countDocuments({{chatId: ObjectId('{cid}')}}))").strip() if cid != NO_CHAT else '0'
    check(cid != NO_CHAT and members == '2', f'{label}: one DIRECT chat with both members: {cid}, {members} members')
    notes = mongo(f"print(db.messages.countDocuments({{chatId: ObjectId('{cid}'), 'systemEvent.eventType': 'FRIENDSHIP_ACCEPTED'}}))").strip() if cid != NO_CHAT else '0'
    check(notes == '1', f'{label}: one "friends now" system message: {notes}')


for i in range(4):
    x, tx = make_user(f'racex{i}')
    y, ty = make_user(f'racey{i}')
    codes = at_once(add_now(tx, y), add_now(ty, x))
    check(codes == [200, 200], f'race {i}: both send a request at once, both answer 200: {codes}')
    friends_once(f'race {i}: both sent at once', x, y)
for i in range(4):
    x, tx = make_user(f'racea{i}')
    y, ty = make_user(f'raceb{i}')
    y2 = login(f'raceb{i}', f'raceb{i} tablet - androidId: raceb{i}2', 'ANDROID')['accessToken']
    call('POST', '/users/addfriend/{id}', tx, vars={'id': y}, ok=200)
    codes = at_once(add_now(ty, x), add_now(y2, x))
    check(codes == [200, 200], f'race {i}: one user accepts from two devices at once, both answer 200: {codes}')
    friends_once(f'race {i}: accepted twice at once', x, y)


# ─── Group member changes at the same moment ─────────────────────────────────────────────────
# The rules of one change after the other must hold when two land at once: a group keeps an
# admin (the longest member takes over from the last one), a group left by everybody is deleted,
# and the last admin can not be demoted.
def fresh_group(prefix, n):
    users = [make_user(f'{prefix}{k}') for k in range(n)]
    owner, towner = users[0]
    for u, t in users[1:]:
        befriend(owner, towner, u, t)
    mp = multipart([('name', f'{prefix}grp', None, None), ('memberlist', ','.join(u for u, _ in users[1:]), None, None), ('description', '', None, None),
                    ('profilepic', PNG, 'g.png', 'image/png'), ('membersCanAdd', 'false', None, None)])
    code, g = call('POST', '/chats/create', towner, data=mp[0], ctype=mp[1], ok=200)
    return (g or {}).get('id'), users


def member_rows(cid):
    out = mongo(f"print(JSON.stringify(db.chats_members.find({{chatId: ObjectId('{cid}')}}, {{userId: 1, role: 1, _id: 0}}).toArray().map(m => [m.userId.toString(), m.role])))")
    return json.loads(out.strip().splitlines()[-1] or '[]')


def change(tok, action, uid, cid, ok=200):
    return lambda: call('POST', '/chats/changemembers', tok, body={'action': action, 'userId': uid, 'chatId': cid}, ok=ok)[0]


for i in range(4):
    cid, ((ux, tx), (uy, ty), _, _) = fresh_group(f'gl{i}x', 4)
    change(tx, 'MAKE_ADMIN', uy, cid)()
    codes = at_once(change(tx, 'REMOVE_USER', ux, cid), change(ty, 'REMOVE_USER', uy, cid))
    rows = member_rows(cid)
    check(codes == [200, 200] and len(rows) == 2 and any(role == 'ADMIN' for _, role in rows),
          f'race {i}: both admins leave at once, the group keeps an admin: {codes} {rows}')
for i in range(4):
    cid, ((ux, tx), (uy, ty), (uz, tz)) = fresh_group(f'ge{i}x', 3)
    change(tz, 'REMOVE_USER', uz, cid)()
    codes = at_once(change(tx, 'REMOVE_USER', ux, cid), change(ty, 'REMOVE_USER', uy, cid))
    state = mongo(f"var c = db.chats.findOne({{_id: ObjectId('{cid}')}}); print(c ? String(c.deleted) : 'gone')").strip().splitlines()[-1]
    check(codes == [200, 200] and member_rows(cid) == [] and state in ('true', 'gone'),
          f'race {i}: the last two members leave at once, the group is deleted: {codes} members {member_rows(cid)}, deleted {state}')
for i in range(4):
    cid, ((ux, tx), (uy, ty), _) = fresh_group(f'gd{i}x', 3)
    change(tx, 'MAKE_ADMIN', uy, cid)()
    # One after the other: the first demote wins, the second comes from somebody no longer admin
    codes = at_once(change(tx, 'REMOVE_ADMIN', uy, cid, ok=(200, 403)), change(ty, 'REMOVE_ADMIN', ux, cid, ok=(200, 403)))
    rows = member_rows(cid)
    check(sorted(codes) == [200, 403] and sum(role == 'ADMIN' for _, role in rows) == 1,
          f'race {i}: two admins demote each other at once, one wins (the other is no admin any more) and one admin stays: {codes} {rows}')


# Event joins at the same moment: the cap holds, and a join from two devices is one join
def join_now(tok, eid, ok=200):
    return lambda: call('POST', '/events/join', tok, body={'eventId': eid}, ok=ok)[0]


def capped_event(prefix, max_users):
    users = [make_user(f'{prefix}{k}') for k in range(3)]
    (o, to), rest = users[0], users[1:]
    for u, t in rest:
        befriend(o, to, u, t)
    body = {'eventId': None, 'categoryId': 'sport', 'title': f'{prefix} Lauf', 'description': 'Schnell sein', 'location': None, 'startDate': NOW + 4 * DAY,
            'closeDate': None, 'invitedUsers': [], 'visibility': 'FRIENDS_ONLY', 'maxUsers': max_users, 'entryFeeCents': 0, 'groupDeleteDelay': 'ONE_DAY',
            'createGroup': True, 'reminderMinutes': [], 'membersCanAdd': False}
    code, ev = upsert_event(to, body, 200)
    return (ev or {}).get('id'), (ev or {}).get('chatId'), rest


for i in range(4):
    eid, cid, ((u1, t1), (u2, t2)) = capped_event(f'ej{i}x', 2)
    codes = at_once(join_now(t1, eid, ok=(200, 400)), join_now(t2, eid, ok=(200, 400)))
    check(sorted(codes) == [200, 400] and len(member_rows(cid)) == 2, f'race {i}: two joins for the last place at once, one gets it: {codes} {member_rows(cid)}')
for i in range(4):
    eid, cid, ((u1, t1), _) = capped_event(f'ek{i}x', 3)
    t1b = login(f'ek{i}x1', f'ek{i}x1 tablet - androidId: ek{i}x1b', 'ANDROID')['accessToken']
    codes = at_once(join_now(t1, eid), join_now(t1b, eid))
    notes = mongo(f"print(db.messages.countDocuments({{chatId: ObjectId('{cid}'), 'systemEvent.eventType': 'GROUP_MEMBER_JOINED_EVENT'}}))").strip()
    check(codes == [200, 200] and len(member_rows(cid)) == 2 and notes == '1',
          f'race {i}: one user joins from two devices at once, one join: {codes}, {len(member_rows(cid))} members, {notes} join messages')


# ─── Every route with wrong values: null, missing, wrong type, too big, invalid ids ──────────
# Replays the first successful call of every route with one value changed at a time. The rules
# come from the Kotlin sources, not from what the server does today:
# - a field without `?` and without a default must be refused with 400 when it is null or missing,
# - a required @RequestParam must be refused with 400 when it is missing,
# - a value of the wrong JSON shape (list or object for a single value, a single value for a list,
#   text for a number, a number out of range, an unknown enum value) must be refused with 400,
# - every other change may be accepted or refused, but never with a 5XX (and no ERROR log line).
# Routes that end sessions or change passwords are left out: they would end the test's own access.
FUZZ_SKIP = {('POST', '/auth/logout'), ('POST', '/users/changepassword'), ('POST', '/auth/confirm_reset_password'),
             ('POST', '/auth/confirm_delete_account'), ('DELETE', '/sessions/{}'), ('POST', '/chefdev/api/users/{}/logout'),
             ('POST', '/chefdev/api/server/update'), ('DELETE', '/chefdev/api/server/update')}
MISSING = object()


def strip_comments(s):
    s = re.sub(r'/\*.*?\*/', '', s, flags=re.S)
    return re.sub(r'(?m)(^|[ \t])//[^\n]*', r'\1', s)


def close_paren(s, i):
    """Index after the ')' that closes the '(' just before s[i]."""
    depth, quote = 1, None
    while i < len(s) and depth:
        c = s[i]
        if quote:
            if c == '\\':
                i += 1
            elif c == quote:
                quote = None
        elif c == '"':
            quote = c
        elif c == '(':
            depth += 1
        elif c == ')':
            depth -= 1
        i += 1
    return i


def split_top(s):
    parts, depth, cur, quote = [], 0, '', None
    for c in s:
        if quote:
            cur += c
            if c == quote:
                quote = None
            continue
        if c == '"':
            quote = c
        elif c in '(<[{':
            depth += 1
        elif c in ')>]}':
            depth -= 1
        if c == ',' and depth == 0:
            parts.append(cur)
            cur = ''
        else:
            cur += c
    if cur.strip():
        parts.append(cur)
    return parts


def kotlin_sources():
    for dirpath, _, files in os.walk(SRC):
        for f in files:
            if f.endswith('.kt'):
                yield strip_comments(open(os.path.join(dirpath, f), encoding='utf-8').read())


def data_classes():
    """data class name -> {field: {'type', 'nullable', 'default'}}"""
    out = {}
    for s in kotlin_sources():
        for m in re.finditer(r'\bdata class (\w+)\s*(?:<[^>]*>)?\s*\(', s):
            body = s[m.end():close_paren(s, m.end()) - 1]
            fields = {}
            for p in split_top(body):
                mm = re.search(r'\b(?:val|var)\s+`?(\w+)`?\s*:\s*(.+?)\s*(=\s*.+)?$', p.strip(), re.S)
                if mm:
                    t = re.sub(r'\s+', '', mm.group(2))
                    fields[mm.group(1)] = {'type': t, 'nullable': t.endswith('?'), 'default': mm.group(3) is not None}
            out.setdefault(m.group(1), fields)
    return out


def route_params():
    """(method, route) -> {'body': class or None, 'parts': {name: class}, 'params': {name: {'type', 'required'}}}"""
    out = {}
    for s in kotlin_sources():
        if not re.search(r'^@(Rest)?Controller', s, re.M):
            continue
        m = re.search(r'^@RequestMapping\(\s*(?:value\s*=\s*)?"([^"]*)"', s, re.M)
        prefix = m.group(1) if m else ''
        for mm in re.finditer(r'@(Get|Post|Put|Delete|Patch)Mapping(?:\(([^)]*)\))?', s):
            args = (mm.group(2) or '').strip()
            pm = re.match(r'(?:value\s*=\s*|path\s*=\s*)?"([^"]*)"', args)
            key = (mm.group(1).upper(), norm(prefix + (pm.group(1) if pm else '')))
            f = s.find('fun ', mm.end())
            o = s.find('(', f)
            sig = s[o + 1:close_paren(s, o + 1) - 1]
            info = {'body': None, 'parts': {}, 'params': {}}
            for p in split_top(sig):
                p = ' '.join(p.split())
                tm = re.search(r'(\w+)\s*:\s*([\w.<>?, ]+?)\s*(=.*)?$', p)
                if not tm:
                    continue
                typ = tm.group(2).replace(' ', '')
                base = re.sub(r'^(List|Set)<(.+)>\??$', r'\2', typ).split('.')[-1].rstrip('?')
                if '@RequestBody' in p:
                    info['body'] = (base, typ.startswith(('List<', 'Set<')))
                elif '@RequestPart' in p:
                    n = re.search(r'@RequestPart\(\s*(?:value\s*=\s*|name\s*=\s*)?"(\w+)"', p)
                    info['parts'][n.group(1) if n else tm.group(1)] = base
                elif '@RequestParam' in p:
                    n = re.search(r'@RequestParam\(\s*(?:value\s*=\s*|name\s*=\s*)?"(\w+)"', p)
                    required = not ('required = false' in p or 'required=false' in p or 'defaultValue' in p or typ.endswith('?'))
                    info['params'][n.group(1) if n else tm.group(1)] = {'type': typ.rstrip('?'), 'required': required}
            out.setdefault(key, info)
    return out


DATA_CLASSES, ROUTE_PARAMS, ENUMS = data_classes(), route_params(), all_enums()


def kind_of(t):
    base = (t or '').rstrip('?')
    if base in ('String', 'Char'):
        return 'str'
    if base in ('Int', 'Long', 'Short', 'Byte'):
        return 'int'
    if base in ('Double', 'Float'):
        return 'float'
    if base == 'Boolean':
        return 'bool'
    if re.match(r'^(List|Set|Collection|MutableList|Array|MutableSet)<', base):
        return 'list'
    if base.startswith('Map<'):
        return 'map'
    if base.split('.')[-1] in ENUMS:
        return 'enum'
    return 'obj' if base else None


def is_id(v):
    return isinstance(v, str) and re.fullmatch(r'[0-9a-f]{24}', v) is not None


def value_mutations(value, kind):
    """(label, new value, strict): strict = the Kotlin type says the server must answer 400."""
    k = kind or {str: 'str', bool: 'bool', int: 'int', float: 'float', list: 'list', dict: 'obj'}.get(type(value))
    known = kind is not None
    out = [('null', None, False), ('missing', MISSING, False)]
    if k == 'str':
        out += [('list', [], known), ('object', {}, known), ('empty', '', False), ('blank', '   ', False),
                ('huge', 'x' * 100_000, False), ('nul char', 'a\u0000b', False), ('emoji', '\U0001F600' * 40, False), ('number', 12345, False)]
        if is_id(value):
            out += [('bad id', 'nope', False), ('zero id', '0' * 24, False), ('non-hex id', 'g' * 24, False), ('long id', 'a' * 25, False)]
    elif k in ('int', 'float'):
        out += [('text', 'abc', known), ('list', [], known), ('object', {}, known), ('negative', -1, False), ('zero', 0, False),
                ('bool', True, False), ('fraction', 1.5, False), ('huge', 10 ** 15, False)]
        if k == 'int':
            out += [('overflow', 2 ** 64, known), ('min long', -(2 ** 63), False)]
    elif k == 'bool':
        out += [('text', 'yes', known), ('list', [], known), ('object', {}, known), ('number 2', 2, False)]
    elif k == 'enum':
        out += [('unknown', 'NOPE_NOT_THERE', known), ('empty', '', False), ('lower case', str(value).lower(), False),
                ('list', [], known), ('object', {}, known)]
    elif k == 'list':
        out += [('object', {}, known), ('text', 'x', known), ('number', 5, known), ('empty', [], False), ('null element', [None], False)]
        if isinstance(value, list) and value:
            out += [('1000 copies', [value[0]] * 1000, False)]
            if is_id(value[0]):
                out += [('bad id element', ['nope'], False), ('zero id element', ['0' * 24], False)]
    elif k in ('obj', 'map'):
        out += [('list', [], known), ('text', 'x', known), ('number', 5, known), ('empty object', {}, False)]
    return out


def body_mutations(body, cls):
    """(label, new body, expected 400) for every field of a JSON object body."""
    fields = DATA_CLASSES.get(cls or '', {})
    if not isinstance(body, dict):
        return []
    out = [('unknown field', {**body, 'zzUnknownField': 1}, False)]
    for key in sorted(set(body) | set(fields)):
        info = fields.get(key)
        kind = kind_of(info['type']) if info else None
        required = bool(info) and not info['nullable'] and not info['default']
        for label, value, strict in value_mutations(body.get(key), kind):
            if value is MISSING:
                new = {k: v for k, v in body.items() if k != key}
                strict = required
            else:
                new = {**body, key: value}
                strict = strict or (value is None and required)
            if new == body:
                continue
            out.append((f'{key}={label}', new, strict))
        # One level down: fields of a nested object, no rule (its class is not looked up)
        if isinstance(body.get(key), dict):
            for sub, sv in body[key].items():
                for label, value, _ in value_mutations(sv, None)[:6]:
                    inner = {k: v for k, v in body[key].items() if k != sub} if value is MISSING else {**body[key], sub: value}
                    out.append((f'{key}.{sub}={label}', {**body, key: inner}, False))
    return out


TOKENS_FOR = {}


def fuzz_token(tok):
    """A fresh access token of the template's user (its own session may have ended since)."""
    if not tok:
        return None
    try:
        sub = jwt_claims(tok)['sub']
    except Exception:
        return tok
    if sub not in TOKENS_FOR:
        alive = mongo(f"print(db.users.countDocuments({{_id: ObjectId('{sub}')}}))").strip() == '1'
        now = int(time.time())
        TOKENS_FOR[sub] = sign({'sub': sub, 'type': 'access_token', 'jti': str(uuid.uuid4()), 'iat': now, 'exp': now + 7200}) if alive else None
    return TOKENS_FOR[sub]


def fuzz_send(method, route, tok, vars_, kw):
    path = route
    for k, v in (vars_ or {}).items():
        path = path.replace('{' + k + '}', urllib.parse.quote(str(v), safe=''))
    try:
        return request(method, path, tok, **kw)
    except Exception as ex:
        return 0, str(ex)


def fuzz_cases(key, t):
    """(label, vars, kw, expected 400) for one recorded call."""
    info = ROUTE_PARAMS.get(key, {'body': None, 'parts': {}, 'params': {}})
    kw, vars_ = t['kw'], t['vars']
    cases = []
    # Path variables
    for name, value in vars_.items():
        for label, new in [('bad', 'nope'), ('zero id', '0' * 24), ('non-hex', 'g' * 24), ('long', 'a' * 300), ('negative', '-1'), ('unicode', 'ä€😀')]:
            cases.append((f'path {name}={label}', {**vars_, name: new}, kw, False))
    # Query parameters
    params = kw.get('params') or {}
    declared = info['params']
    # A required parameter that is not in the query string comes as a form part (multipart): see below
    in_query = set(params) | ({n for n, p in declared.items() if p['required'] and p['type'] != 'MultipartFile'} if 'data' not in kw else set())
    for name in sorted(in_query):
        p = declared.get(name, {'type': None, 'required': False})
        kind = kind_of(p['type'])
        base = {k: v for k, v in params.items() if k != name}
        cases.append((f'param {name} missing', vars_, {**kw, 'params': base}, p['required']))
        for label, new, strict in [('empty', '', False), ('text', 'abc', kind in ('int', 'float', 'bool')), ('negative', '-1', False),
                                   ('huge number', '9' * 30, kind == 'int'), ('long', 'x' * 5000, False), ('zero id', '0' * 24, False),
                                   ('unknown enum', 'NOPE_NOT_THERE', kind == 'enum')]:
            cases.append((f'param {name}={label}', vars_, {**kw, 'params': {**base, name: new}}, strict))
    # JSON body
    body = kw.get('body')
    cls, is_list = info['body'] or (None, False)
    if body is not None:
        for label, new in [('no body', MISSING), ('empty object', {}), ('list', []), ('text', 'x'), ('number', 5), ('null', None)]:
            if new is MISSING:
                nk = {k: v for k, v in kw.items() if k != 'body'}
            elif new is None:
                nk = {**{k: v for k, v in kw.items() if k != 'body'}, 'data': b'null', 'ctype': 'application/json'}
            else:
                nk = {**kw, 'body': new}
            strict = label in ('no body', 'null', 'text', 'number') or (label == 'list' and not is_list) or (label == 'empty object' and is_list)
            if label == 'empty object' and not is_list:
                strict = any(not f['nullable'] and not f['default'] for f in DATA_CLASSES.get(cls or '', {}).values())
            cases.append((f'body={label}', vars_, nk, strict))
        if isinstance(body, dict):
            for label, new, strict in body_mutations(body, cls):
                cases.append((label, vars_, {**kw, 'body': new}, strict))
        elif isinstance(body, list) and body and isinstance(body[0], dict):
            for label, new, strict in body_mutations(body[0], cls):
                cases.append((f'[0].{label}', vars_, {**kw, 'body': [new] + body[1:]}, strict))
            cases.append(('5000 entries', vars_, {**kw, 'body': body[:1] * 5000}, False))
    # Text body
    if kw.get('text') is not None:
        for label, new in [('empty', ''), ('blank', '   '), ('huge', 'x' * 100_000), ('nul char', 'a\u0000b'), ('emoji', '\U0001F600' * 40), ('json', '{"a":1}')]:
            cases.append((f'text={label}', vars_, {**kw, 'text': new}, False))
    # Multipart: drop a part, empty a part, change the JSON part field by field
    parts = getattr(kw.get('data'), 'parts', None)
    if parts:
        for i, (name, value, filename, ctype) in enumerate(parts):
            rest = parts[:i] + parts[i + 1:]
            for label, new_parts in [('missing', rest), ('empty', rest[:i] + [(name, b'', filename, ctype)] + rest[i:]),
                                     ('wrong type', rest[:i] + [(name, b'not what you think', filename, 'text/plain' if filename else ctype)] + rest[i:])]:
                data, ct = multipart(new_parts)
                cases.append((f'part {name} {label}', vars_, {**kw, 'data': data, 'ctype': ct}, False))
            if ctype == 'application/json':
                try:
                    obj = json.loads(value)
                except Exception:
                    obj = None
                for label, new, strict in body_mutations(obj, info['parts'].get(name)):
                    data, ct = multipart(rest[:i] + [json_part(name, new)] + rest[i:])
                    cases.append((f'part {name}.{label}', vars_, {**kw, 'data': data, 'ctype': ct}, strict))
    return cases


print('\n== Wrong values on every route')
fuzz_started, fuzz_total, fuzz_routes, FUZZ_CODES = time.time(), 0, 0, {}
order = sorted(TEMPLATES, key=lambda k: (k[0] == 'DELETE', k[1].startswith('/chefdev'), k[1], k[0]))
for key in order:
    if key in FUZZ_SKIP:
        continue
    t = TEMPLATES[key]
    tok = fuzz_token(t['token'])
    if t['token'] and tok is None:
        print(f'skip {key}: its user is gone')
        continue
    problems, codes = [], {}
    for label, vars_, kw, strict in fuzz_cases(key, t):
        kw = {k: v for k, v in kw.items() if k in ('body', 'params', 'data', 'ctype', 'text')}
        code, text = fuzz_send(key[0], t['route'], tok, vars_, kw)
        fuzz_total += 1
        codes[code] = codes.get(code, 0) + 1
        FUZZ_CODES[code] = FUZZ_CODES.get(code, 0) + 1
        if code >= 500 or code == 0:
            problems.append(f'{label} -> {code} {text[:120]}')
        elif strict and code not in (400, 415):
            problems.append(f'{label} -> {code}, expected 400 (Kotlin type): {text[:100]}')
    fuzz_routes += 1
    for p in problems[:12]:
        failures.append(f'wrong value {key[0]} {key[1]}: {p}')
        print(f'FAIL wrong value {key[0]} {key[1]}: {p}')
    if len(problems) > 12:
        failures.append(f'wrong value {key[0]} {key[1]}: {len(problems) - 12} more')
        print(f'FAIL wrong value {key[0]} {key[1]}: {len(problems) - 12} more')
    if not problems:
        print(f'ok   wrong values {key[0]} {key[1]}: ' + ', '.join(f'{c}x{n}' for c, n in sorted(codes.items())))
never_ok = sorted(source_routes() - set(TEMPLATES))
print(f'{fuzz_total} wrong-value calls on {fuzz_routes} routes in {time.time() - fuzz_started:.0f} s: ' + ', '.join(f'{c}x{n}' for c, n in sorted(FUZZ_CODES.items())))
check(fuzz_total > 3000 and FUZZ_CODES.get(401, 0) < fuzz_total / 20, f'wrong values: the calls reached the routes (not stopped at the token check): {FUZZ_CODES.get(401, 0)} of {fuzz_total} got 401')
check(not never_ok, f'every route answered 2XX at least once, so its wrong values start from a working call: {never_ok}')

# Inbound socket frames (the client may send locationupdate and messageack): broken, wrong typed,
# out of range, server-only types, oversized and binary frames. None may break the server, store
# a location outside the valid range or cost a socket that stays usable for valid frames.
print('\n== Wrong socket frames')
SF = login('testaccount', 'fuzz socket - androidId: fz', 'ANDROID')
wsf = WS(SF['accessToken'])
time.sleep(.3)
loc = {'_class': 'locationupdate', 'lat': 47.25, 'long': 9.6, 'speed': 1.0, 'heading': 1.0, 'altitude': 1.0, 'batteryLevel': 50}
bad_frames = [b'', b'not json', b'{', b'[]', b'null', b'42', b'"text"', b'{}', b'{"_class": null}', json.dumps({'_class': 'nope'}).encode(),
              json.dumps({'_class': 'messagechange', 'message': {}}).encode(), json.dumps({'_class': 'chatchange', 'chat': {}, 'deleted': True}).encode(),
              json.dumps({'_class': 'friendlocationchange', 'friend': {'userId': b}}).encode()]
for key in [k for k in loc if k != '_class']:
    for v in (None, 'abc', [], {}, True, 10 ** 30, -(10 ** 30), 1e308):
        bad_frames.append(json.dumps({**loc, key: v}).encode())
    bad_frames.append(json.dumps({k: v for k, v in loc.items() if k != key}).encode())
for lat, lng in ((90.5, 9.6), (-90.5, 9.6), (47.25, 180.5), (47.25, -180.5)):
    bad_frames.append(json.dumps({**loc, 'lat': lat, 'long': lng}).encode())
bad_frames += [json.dumps({**loc, 'batteryLevel': v}).encode() for v in (-1, 101, 1000)]
bad_frames += [json.dumps({**loc, 'speed': v}).encode() for v in (-1, 10 ** 6)]
bad_frames += [b'{"_class": "locationupdate", "lat": NaN, "long": 9.6}', b'{"_class": "locationupdate", "lat": Infinity, "long": 9.6}']
for v in (None, '', 'nope', '0' * 24, 'x' * 2_000, [], {}, 5):
    bad_frames.append(json.dumps({'_class': 'messageack', 'messageId': v}).encode())
bad_frames.append(json.dumps({'_class': 'messageack'}).encode())
# Frames that break the protocol come last, each on its own socket: the server may close a socket
# for them (too big, not UTF-8, binary), but must stay up for everyone else
breaking = [(json.dumps({**loc, 'pad': 'x' * 200_000}).encode(), 1), (json.dumps({'_class': 'messageack', 'messageId': 'x' * 10_000}).encode(), 1), (b'\xff\xfe not utf-8', 1), (b'\x00\x01\x02', 2)]
closed_by = []
for f in bad_frames:
    try:
        wsf.send_raw(f)
    except OSError:
        pass
    time.sleep(.02)
    if wsf.closed:
        closed_by.append(f[:60])
        wsf = WS(SF['accessToken'])
        time.sleep(.2)
check(not closed_by, f'wrong socket frames: JSON with wrong values never costs the socket: {closed_by[:3]}')
for f, opcode in breaking:
    wb = WS(SF['accessToken'])
    time.sleep(.2)
    try:
        wb.send_raw(f, opcode=opcode)
    except OSError:
        pass
    time.sleep(.5)
    wb.close()
time.sleep(1)
out_of_range = mongo(f"""print(db.users_locations.countDocuments({{userId: ObjectId('{a}'), $or: [
    {{'location.lat': {{$not: {{$gte: -90, $lte: 90}}}}}}, {{'location.long': {{$not: {{$gte: -180, $lte: 180}}}}}},
    {{batteryLevel: {{$gt: 100}}}}, {{batteryLevel: {{$lt: 0}}}}, {{speed: {{$lt: 0}}}}, {{heading: {{$gt: 360}}}}, {{heading: {{$lt: 0}}}}]}}))""").strip()
check(out_of_range == '0', f'wrong socket frames: no location outside the valid range was stored: {out_of_range}')
check(request('GET', '/public/test')[0] == 200, 'wrong socket frames: the server still answers')
ws_ok = WS(SF['accessToken'])
time.sleep(.3)
ws_ok.send({**loc, 'lat': 47.2601, 'long': 9.6001})
time.sleep(1)
stored_after = mongo(f"print(JSON.stringify(db.users_locations.find({{userId: ObjectId('{a}')}}).sort({{_id: -1}}).limit(1).toArray()))")
check('47.2601' in stored_after, f'wrong socket frames: a new socket still delivers a valid location: {stored_after[:160]}')
print(f'{len(bad_frames) + 1} wrong socket frames sent, first socket closed by the server: {wsf.closed}')
wsf.close()
ws_ok.close()


# ─── Every route: no token, a broken token, a forged token, admin routes as a normal user ──
PROTECTED = {'announcements', 'chatextensions', 'chats', 'events', 'feedback', 'games', 'map', 'messages', 'recap', 'sessions', 'tags', 'users', 'wake'}


def first_segment(path):
    return path.split('/')[1] if path.count('/') else path


routes_all = sorted(source_routes())
protected_routes = [(m, r) for m, r in routes_all if first_segment(r) in PROTECTED or r.startswith('/chefdev/api')]
check(len(protected_routes) > 80, f'route list read from the sources: {len(protected_routes)} protected routes')
bad_tokens = {'none': None, 'garbage': 'abc.def.ghi', 'forged signature': forged_token(), 'alg none': unsigned_token(),
              'refresh token as access token': (A2 or A).get('refreshToken')}
for label, tok in bad_tokens.items():
    leaked = []
    for method, route in protected_routes:
        path = route.replace('{}', '0' * 24)
        code, text = request(method, path, tok, body={} if method in ('POST', 'PUT') else None)
        if code not in (401, 403):
            leaked.append(f'{method} {route} -> {code}')
    check(not leaked, f'{label}: every protected route refuses the call (401/403): {leaked[:6]}')
admin_routes = [(m, r) for m, r in protected_routes if r.startswith('/chefdev/api')]
leaked = []
for method, route in admin_routes:
    code, text = request(method, route.replace('{}', '0' * 24), tb, body={} if method in ('POST', 'PUT') else None)
    # 400 only for a body that can not be read at all (checked before the admin check): nothing ran
    if code != 404 and not (code == 400 and method in ('POST', 'PUT')):
        leaked.append(f'{method} {route} -> {code}')
check(len(admin_routes) > 30 and not leaked, f'a normal user gets 404 on every admin route ({len(admin_routes)}), never a result: {leaked}')

# ─── Checks ───────────────────────────────────────────────────────────────────
print('\n== Event reminder')
for _ in range(150):
    sent = mongo(f"print(db.events.findOne({{_id: ObjectId('{ev_c}')}}).sentReminders.length)") if ev_c else '0'
    if sent.strip() not in ('', '0'):
        break
    time.sleep(1)
if sent.strip() in ('', '0'):
    failures.append('event reminder was not sent by the scheduler within 150 s')
    print('FAIL event reminder was not sent by the scheduler within 150 s')
else:
    print(f'ok   event reminder sent ({sent.strip()} entry)')
time.sleep(1.5)
print('\n== Sign-up deadline resolution')


def resolved(eid):
    return mongo(f"var e = db.events.findOne({{_id: ObjectId('{eid}')}}); print(e && e.signupResolvedFor ? 1 : 0)").strip() == '1'


def alert_kinds(ws, eid):
    return [m.get('changes') for m in ws.messages if m.get('_class') == 'eventupdatealert' and m.get('eventId') == eid]


for _ in range(150):
    if resolved(res_solo) and resolved(res_grp_id):
        break
    time.sleep(1)
check(resolved(res_solo) and resolved(res_grp_id), 'sign-up resolution ran for both events within 150 s')
time.sleep(1)
solo_now, grp_now = event_for(ta, res_solo), event_for(ta, res_grp_id)
check([status_of(solo_now, u) for u in (d, c, b)] == ['ACCEPTED', 'ACCEPTED', 'DISMISSED'],
      f'resolution without a group: the going user first, then the earliest maybe, the other one dismissed: {(solo_now or {}).get("participations")}')
check(status_of(grp_now, b) == 'ACCEPTED' and b in members_of(res_grp_chat), 'resolution with a group: the maybe is going and in the chat')
check(status_of(grp_now, c) == 'DISMISSED' and status_of(grp_now, d) == 'DISMISSED', 'resolution: invitees without an answer or with SEEN are dismissed')
check(alert_kinds(ws_res_c, res_solo) == [['SIGNED_UP']] and alert_kinds(ws_res_b, res_solo) == [['NOT_SIGNED_UP']] and alert_kinds(ws_res_b, res_grp_id) == [['SIGNED_UP']],
      f'resolution alerts: carol {alert_kinds(ws_res_c, res_solo)}, bob {alert_kinds(ws_res_b, res_solo)} / {alert_kinds(ws_res_b, res_grp_id)}')
check((changes_of(ws_res_b, res_solo) or [{}])[-1].get('deleted') is True and (changes_of(ws_res_c, res_solo) or [{}])[-1].get('deleted') is False,
      'resolution: live, the dismissed maybe is told the event is gone, the signed up one gets it')
check(event_for(tb, res_solo) is None and event_for(tc, res_solo) is not None, 'resolution: the dismissed maybe loses the event, the signed up one keeps it')
ws_res_b.close()
ws_res_c.close()
print('\n== Sign-up reminder')


def reminders(u, eid):
    return [(m.get('leadMinutes'), m.get('signupDeadline')) for m in ws_rem[u].messages if m.get('_class') == 'eventreminder' and m.get('eventId') == eid]


for _ in range(150):
    if reminder_handled(rem_id) and reminder_handled(rem_full):
        break
    time.sleep(1)
check(reminder_handled(rem_id) and reminder_handled(rem_full), 'sign-up reminder: sent by the scheduler within 150 s')
time.sleep(1)
check(reminders(b, rem_id) == [(1440, rem_at)] and reminders(c, rem_id) == [(1440, rem_at)],
      f'sign-up reminder: once to the maybe and to the invitee without an answer, with the deadline: bob {reminders(b, rem_id)}, carol {reminders(c, rem_id)}')
check(not reminders(a, rem_id) and not reminders(d, rem_id), 'sign-up reminder: not to the creator or the going user')
check(not any(reminders(u, rem_short) for u in ws_rem), 'sign-up reminder: none for a deadline set less than a day ahead')
check(not any(reminders(u, rem_full) for u in ws_rem), 'sign-up reminder: none for a full event')
for w in ws_rem.values():
    w.close()
print('\n== Event chat timer')
for _ in range(90):
    if stored_event(timed)['deleted']:
        break
    time.sleep(1)
timed_left = stored_event(timed)
check(timed_left == {'deleted': True, 'chatId': None, 'participations': {rita: 'ACCEPTED'}}
      and mongo(f"print(db.chats.findOne({{_id: ObjectId('{timed_chat}')}}).deleted)") == 'true', f'the chat timer soft-deletes the ended event with its chat: {timed_left}')
# Her access token may have expired by now (15 min)
t_rita = login('rita', 'rita phone - androidId: rita1', 'ANDROID')['accessToken']
check((recap_of(t_rita).get('events') or {}).get('eventsCreatedThisYear') == 2, 'recap: an event the chat timer deleted still counts')
print('\n== Events without an end date: schedulers')
for _ in range(150):
    if stored_event(oe_timed_id)['chatId'] is None and resolved(oe_closed):
        break
    time.sleep(1)
oe_left = stored_event(oe_timed_id)
check(oe_left == {'deleted': False, 'chatId': None, 'participations': {u_olga: 'ACCEPTED', u_otto: 'ACCEPTED'}}
      and mongo(f"print(db.chats.findOne({{_id: ObjectId('{oe_timed_chat}')}}).deleted)") == 'true', f'open end: the 1 hour timer deletes the chat, the event stays: {oe_left}')
t_otto = login('otto', 'otto phone - androidId: otto1', 'ANDROID')['accessToken']
t_olga = login('olga', 'olga phone - androidId: olga1', 'ANDROID')['accessToken']
check((event_for(t_otto, oe_timed_id) or {'chatId': '-'}).get('chatId') is None, 'open end: without its chat the event is still synced')
check(resolved(oe_closed) and stored_event(oe_closed)['participations'].get(u_otto) == 'ACCEPTED', f'open end: a deadline set after the start is resolved: {stored_event(oe_closed)}')
print('\n== Name fields replaced by user ids')


def name_keys(obj):
    if isinstance(obj, dict):
        return {k for k in obj if k in NAME_KEYS} | {x for v in obj.values() for x in name_keys(v)}
    if isinstance(obj, list):
        return {x for v in obj for x in name_keys(v)}
    return set()


leaks = set()
for route, text in bodies:
    if route.split()[1].startswith('/chefdev'):  # the admin panel is not in-app data
        continue
    try:
        leaks |= {(route, k) for k in name_keys(json.loads(text))}
    except Exception:
        pass
leaks |= {('socket ' + str(m.get('_class')), k) for m in socket_frames for k in name_keys(m)}
for route, key in sorted(leaks):
    failures.append(f'name field {key} in {route}')
    print(f'FAIL name field {key} in {route}')
print(f'{len(bodies)} bodies and {len(socket_frames)} socket frames scanned, {len(leaks)} name fields')
print('\n== Coverage')
missing = sorted(source_routes() - called)
for m, r in missing:
    failures.append(f'route never called: {m} {r}')
    print(f'FAIL route never called: {m} {r}')
print(f'{len(called)} routes called, {len(missing)} missing')

print('\n== Server log')
log = open(LOG, errors='ignore').read().splitlines()
errors = []
for i, line in enumerate(log):
    if re.search(r'\bERROR\b', line):
        tag = re.search(r'\[([a-z0-9_]+)\]', line)
        if tag and tag.group(1) in ALLOWED_ERROR_TAGS:
            continue
        errors.append(re.sub(r'\x1b\[[0-9;]*m', '', line)[:240])
for line in errors:
    failures.append('server ERROR: ' + line)
    print('FAIL ' + line)
print(f'{len(errors)} unexpected ERROR lines')

print('\n== Fields no document fills (information)')
print(mongo("""
const skip = new Set(['admin','config','local']);
for (const name of db.getCollectionNames().sort()) {
  const docs = db.getCollection(name).find().limit(500).toArray();
  if (!docs.length) { print(name + ': (empty)'); continue; }
  const seen = {}, filled = {};
  const walk = (o, p) => {
    for (const [k, v] of Object.entries(o)) {
      const key = p ? p + '.' + k : k;
      if (key === '_id' || key === '_class') continue;
      seen[key] = true;
      const empty = v === null || v === undefined || (Array.isArray(v) && v.length === 0) || (typeof v === 'object' && !Array.isArray(v) && !(v instanceof Date) && !(v instanceof ObjectId) && Object.keys(v).length === 0);
      if (!empty) filled[key] = true;
      if (v && typeof v === 'object' && !Array.isArray(v) && !(v instanceof ObjectId) && !(v instanceof Date) && p.split('.').length < 2) walk(v, key);
    }
  };
  docs.forEach(d => walk(d, ''));
  const never = Object.keys(seen).filter(k => !filled[k]);
  print(name + ' (' + docs.length + '): ' + (never.length ? never.join(', ') : 'all filled'));
}
"""))

print(f'\nRESULT {"FAIL" if failures else "PASS"}: {len(failures)} problems')
sys.exit(1 if failures else 0)
