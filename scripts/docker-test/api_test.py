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

Firebase and APNs are not configured, so pushes are attempted, never delivered. Mail sending
fails the same way and only logs a WARN.
"""
import base64, json, os, re, socket, struct, subprocess, sys, threading, time, urllib.error, urllib.parse, urllib.request, uuid, zlib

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
    try:
        with urllib.request.urlopen(req, timeout=20) as r:
            return r.status, ('' if stream else r.read().decode(errors='replace'))
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode(errors='replace')
    except Exception as e:
        return 0, f'{type(e).__name__}: {e}'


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
    out += f'--{boundary}--\r\n'.encode()
    return out, 'multipart/form-data; boundary=' + boundary


def json_part(name, obj):
    return (name, json.dumps(obj), None, 'application/json')


def norm(route):
    return re.sub(r'\{[^}]*\}', '{}', route.rstrip('/') or '/')


called, failures = set(), []
# Every JSON body and socket frame, scanned at the end for name fields that were replaced by user ids
bodies, socket_frames = [], []
NAME_KEYS = {'memberName', 'actorName', 'userName', 'invitedUserNames', 'creatorName', 'authorName', 'updatedByName', 'requestingUserName'}


def call(method, route, token=None, ok=None, vars=None, **kw):
    """Calls a route, records it for the coverage check and fails on 5XX or an unexpected status."""
    path = route
    for k, v in (vars or {}).items():
        path = path.replace('{' + k + '}', urllib.parse.quote(str(v), safe=''))
    code, text = request(method, path, token, **kw)
    called.add((method, norm(route)))
    expected = ok if isinstance(ok, (list, tuple, set)) else ((ok,) if ok is not None else None)
    bad = code >= 500 or code == 0 or (expected is not None and code not in expected)
    label = f'{method} {path}'[:110]
    if bad:
        failures.append(f'{label} -> {code} {text[:200]}')
        print(f'FAIL {label} -> {code} {text[:200]}')
    else:
        print(f'ok   {label} -> {code}')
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
        threading.Thread(target=s.drain, daemon=True).start()

    def drain(s):
        buf = b''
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
                    payload, buf = buf[i:i + n], buf[i + n:]
                    if op == 1:
                        try:
                            s.messages.append(json.loads(payload))
                            socket_frames.append(s.messages[-1])
                        except Exception:
                            pass
        except Exception:
            pass

    def send(s, obj):
        d = json.dumps(obj).encode()
        m = os.urandom(4)
        h = bytes([0x81]) + (bytes([0x80 | len(d)]) if len(d) < 126 else bytes([0x80 | 126]) + struct.pack('>H', len(d))) + m
        s.s.sendall(h + bytes(c ^ m[i % 4] for i, c in enumerate(d)))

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

# Public pages and endpoints
call('GET', '/public/test', ok=200)
call('GET', '/public/faq', ok=200)
call('GET', '/public/donations', ok=200)
call('GET', '/stats.html', ok=200)
call('GET', '/faq.html', ok=200)
call('GET', '/donations.html', ok=200)
call('GET', '/chefdev.html', ok=200)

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

# Friendships: alice-bob, alice-carol, bob-carol, alice-dave, bob-frank accepted; erin -> alice pending; carol -> dave denied
for x, y, tx, ty in [(a, b, ta, tb), (a, c, ta, tc), (b, c, tb, tc), (a, d, ta, td), (b, f, tb, tf)]:
    call('POST', '/users/addfriend/{id}', tx, vars={'id': y}, ok=200)
    call('POST', '/users/addfriend/{id}', ty, vars={'id': x}, ok=200)
call('POST', '/users/addfriend/{id}', te, vars={'id': a}, ok=200)
call('POST', '/users/addfriend/{id}', tc, vars={'id': d}, ok=200)
call('POST', '/users/denyfriend/{id}', td, vars={'id': c}, ok=200)

# Every personal setting
settings = {
    'mdFormat': True, 'highlightTodaysMessageTimestamp': True, 'theme': 'dark', 'language': 'de',
    'mergeMapLocations': True, 'mergeMapUsers': True, 'sortMapUsersByPinned': True, 'mapSightingPush': True,
    'mapStyle': 'satellite', 'pinnedChats': [{'chatId': b, 'group': False, 'pinTimePoint': NOW}],
    'quickReactions': ['👍', '😂', '❤️', 'nice'], 'resetQuickReactions': False, 'developerSettings': True,
    'lastContributePopupShown': NOW, 'lastDismissedAnnouncementId': 1, 'profilePicVisibility': 'FRIENDS_AND_GROUPS',
    'tagVisibility': {'sport': 'PUBLIC'}, 'tagEventPush': True,
}
for t in (ta, tb, tc, td):
    call('POST', '/users/settings', t, body=settings, ok=200)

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
call('POST', '/users/setwakeglobal', tb, body={'enabled': True}, ok=200)
call('POST', '/users/setwakepermission', tb, body={'friendId': a, 'allowWake': True}, ok=200)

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
           'maxUsers': 10, 'entryFeeCents': 1250, 'groupDeleteDelay': 'ONE_DAY', 'createGroup': True, 'reminderMinutes': [60, 1440], 'membersCanAdd': False}
code, ev = call('POST', '/events/upsert', ta, ok=200, **dict(zip(('data', 'ctype'), multipart([json_part('request', event_a), ('profilepic', PNG, 'event.png', 'image/png')]))))
ev_a, group = ev.get('id'), ev.get('groupId')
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
ev_r, group_r = ev.get('id'), ev.get('groupId')
call('POST', '/events/join', tb, body={'eventId': ev_r}, ok=200)
call('DELETE', '/events/delete', ta, params={'eventid': ev_r, 'deletegroup': 'false', 'deleteevent': 'false'}, ok=200)
code, synced = call('POST', '/events/sync', ta, body=[], params={'page': 0, 'page_size': 400}, ok=200)
detached = next((e for e in (synced or {}).get('updatedEvents', []) if e.get('id') == ev_r), {})
check(detached.get('groupId') is None and detached.get('previousGroupId') == group_r, f'detached event remembers its kept chat: {detached}')
# Out of the chat's reach for now, so b can say no - reconnecting the chat makes its members going again
call('POST', '/events/participation', tb, body={'eventId': ev_r, 'status': 'DISMISSED'}, ok=200)
code, ev = call('POST', '/events/upsert', ta, ok=200, **dict(zip(('data', 'ctype'), multipart([json_part('request', {**event_r, 'eventId': ev_r})]))))
check(ev.get('groupId') == group_r and ev.get('previousGroupId') is None, f'createGroup reconnects the detached chat: {ev}')
b_status = next((p.get('status') for p in ev.get('participations', []) if p.get('userId') == b), None)
check(b_status == 'ACCEPTED', f'reconnected chat member counts as going again: {b_status}')

# ─── Groups ───────────────────────────────────────────────────────────────────
mp = multipart([('name', 'Testgruppe', None, None), ('memberlist', f'{b},{c}', None, None), ('description', 'Alles zum Testen', None, None),
                ('profilepic', PNG, 'group.png', 'image/png'), ('membersCanAdd', 'false', None, None)])
code, g2 = call('POST', '/groups/create', ta, data=mp[0], ctype=mp[1], ok=200)
group2 = g2.get('id') if isinstance(g2, dict) else None
check(isinstance(g2, dict) and g2.get('membersCanAdd') is False, f'group create: membersCanAdd in the response: {g2}')
# membersCanAdd is a required part (hard cut)
mp = multipart([('name', 'Ohne Schalter', None, None), ('memberlist', f'{b},{c}', None, None), ('description', '', None, None),
                ('profilepic', PNG, 'group.png', 'image/png')])
code, body = call('POST', '/groups/create', ta, data=mp[0], ctype=mp[1], ok=400)
check('membersCanAdd' in str(body), f'group create without membersCanAdd: rejected for the missing part: {str(body)[:160]}')
# Only the event's creator and people who join are in its group chat, so messages, extensions and
# member changes go to the created group (alice, bob, carol)
group = group2 or group
group2 = group
call('POST', '/groups/sync', ta, body=[], ok=200)
call('POST', '/groups/setprofilepic', ta, ok=200, **dict(zip(('data', 'ctype'), multipart([('groupid', group, None, None), ('profilepic', PNG, 'g.png', 'image/png')]))))
call('GET', '/groups/profilepic/{id}', ta, vars={'id': group}, ok=200)
call('POST', '/groups/settings', ta, body={'groupId': group, 'name': 'Kicker', 'description': 'Neue Beschreibung', 'expiresAt': NOW + 30 * DAY,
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
    out = mongo(f"""const f = db.friendships.findOne({{$or: [{{userId1: ObjectId('{c}'), userId2: ObjectId('{d}')}}, {{userId1: ObjectId('{d}'), userId2: ObjectId('{c}')}}]}});
print(JSON.stringify({{date: f.updatedAt instanceof Date, keys: Object.keys(f.updatedAt).sort(), sec: Number(f.updatedAt.epochSeconds), nanos: Number(f.updatedAt.nanosecondsOfSecond)}}))""")
    try:
        return json.loads(out.splitlines()[-1])
    except Exception:
        return {'unreadable': out[:200]}


row_before = carol_dave_row()
ws_c = WS(tc)
time.sleep(.4)
ws_c.messages.clear()
call('POST', '/groups/changemembers', ta, body={'action': 'ADD_USER', 'groupMemberId': d, 'groupId': group2}, ok=200)
check(isinstance(pic_on_socket(ws_c, d), int), 'shared group joined: userchange carries the timestamp')
call('GET', '/users/profilepic/{id}', tc, vars={'id': d}, ok=200)
check(isinstance(pic_on_sync_row(tc, d), int), 'shared group: timestamp on the sync row')
check(isinstance(looked_up(lookup(tc, [d]), d).get('profilePicUpdatedAt'), int), 'lookup: shared group shows the picture')
for action, member in [('MAKE_ADMIN', b), ('REMOVE_ADMIN', b), ('MAKE_ADMIN', b), ('REMOVE_USER', d)]:
    call('POST', '/groups/changemembers', ta, body={'action': action, 'groupMemberId': member, 'groupId': group2}, ok=200)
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
    code, synced = call('POST', '/groups/sync', tok, body=[], ok=200)
    return next((g for g in (synced or {}).get('updatedGroups', []) if g.get('id') == gid), {}) if isinstance(synced, dict) else {}


def members_of(gid):
    return {m.get('userid'): m.get('admin') for m in group_of(ta, gid).get('members', [])}


def rejected_for(body, why, label):
    """A rejection must fail for the intended reason, not for some other validation on the way."""
    check(why in str(body), f'{label}: rejected because "{why}": {str(body)[:160]}')


def add_member(tok, gid, uid, ok, why=None, action='ADD_USER'):
    code, body = call('POST', '/groups/changemembers', tok, body={'action': action, 'groupMemberId': uid, 'groupId': gid}, ok=ok)
    if why:
        rejected_for(body, why, f'{action} {uid[-4:]} in {gid[-4:]}')


def group_settings(tok, gid, ok, why=None, **fields):
    code, body = call('POST', '/groups/settings', tok, body={'groupId': gid, **fields}, ok=ok)
    if why:
        rejected_for(body, why, f'settings {sorted(fields)}')


def system_messages(gid, event_type, actor=None):
    actor_q = f", 'systemEvent.actorId': ObjectId('{actor}')" if actor else ''
    out = mongo(f"print(db.messages.countDocuments({{receiverId: ObjectId('{gid}'), 'systemEvent.eventType': '{event_type}'{actor_q}}}))")
    try:
        return int(out.strip().splitlines()[-1])
    except Exception:
        return -1


mp = multipart([('name', 'Rechte', None, None), ('memberlist', f'{b},{c}', None, None), ('description', 'Wer darf was', None, None),
                ('profilepic', PNG, 'rights.png', 'image/png'), ('membersCanAdd', 'false', None, None)])
code, gr = call('POST', '/groups/create', ta, data=mp[0], ctype=mp[1], ok=200)
g_rights = gr.get('id') if isinstance(gr, dict) else None

# Flag off: a member adds nobody, not even a friend
add_member(tb, g_rights, f, 400, why='You are not an admin')
check(f not in members_of(g_rights), 'flag off: a member can not add, frank stays out')

# Name and description: every member. Timer and flag: admins only, sending one rejects the whole request
group_settings(tb, g_rights, 200, name='Rechte2', description='von bob')
g = group_of(ta, g_rights)
check(g.get('name') == 'Rechte2' and g.get('description') == 'von bob', f'member renames and describes: {g.get("name")}, {g.get("description")}')
check(system_messages(g_rights, 'GROUP_NAME_CHANGED', b) == 1 and system_messages(g_rights, 'GROUP_DESCRIPTION_CHANGED', b) == 1,
      'member rename and description: one system message each, actor bob')
for bad in ({'name': 'Gekapert', 'membersCanAdd': True}, {'expiresAt': NOW + DAY}, {'clearExpiresAt': True}, {'membersCanAdd': False}):
    group_settings(tb, g_rights, 400, why='You are not an admin', **bad)
g = group_of(ta, g_rights)
check(g.get('name') == 'Rechte2' and g.get('membersCanAdd') is False and g.get('expiresAt') is None,
      f'member sending admin settings: rejected, nothing changed: {g.get("name")}, {g.get("membersCanAdd")}, {g.get("expiresAt")}')
for tok in (te, tf):  # not in the group
    group_settings(tok, g_rights, 400, why='You are not a member of this group', name='Fremd')
group_settings(ta, 'nope', 400, why='Invalid group ID', name='Fremd')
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
add_member(tb, g_rights, d, 400, why='You can only add your friends')   # dave is not bob's friend
add_member(te, g_rights, f, 400, why='You are not a member of this group')   # erin is not in the group
add_member(tb, g_rights, f, 200)   # frank is bob's friend
add_member(tb, g_rights, f, 400, why='User is already in this group')
add_member(tf, g_rights, e, 400, why='You can only add your friends')   # frank and erin are not friends
check(system_messages(g_rights, 'GROUP_MEMBER_ADDED', b) == 1, 'member add: GROUP_MEMBER_ADDED with bob as actor')
for action, member in [('REMOVE_USER', c), ('MAKE_ADMIN', f), ('MAKE_ADMIN', b), ('REMOVE_ADMIN', a)]:
    add_member(tb, g_rights, member, 400, why='You are not an admin', action=action)
code, body = call('DELETE', '/groups/delete', tb, params={'groupid': g_rights}, ok=400)
rejected_for(body, 'You are not an admin', 'member deletes the group')
m = members_of(g_rights)
check(m == {a: True, b: False, c: False, f: False}, f'member add: only frank came in; remove, admin rights and delete stay admin-only: {m}')
add_member(ta, g_rights, d, 200)   # admins unchanged
call('DELETE', '/groups/delete', ta, params={'groupid': g_rights}, ok=200)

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
ev_p, group_p = ev.get('id'), ev.get('groupId')
check(group_of(ta, group_p).get('membersCanAdd') is True, 'event create: membersCanAdd lands on its group')
call('POST', '/events/join', tb, body={'eventId': ev_p}, ok=200)        # bob: the creator's friend
code, body = call('POST', '/events/join', tf, body={'eventId': ev_p}, ok=400)  # frank: neither the creator's friend nor invited
rejected_for(body, 'You can not access this event', 'stranger joins a FRIENDS_ONLY event')
check(event_for(tf, ev_p) is None, 'FRIENDS_ONLY event: not visible to a stranger before the invite')
ws_f = WS(tf)
time.sleep(.4)
add_member(tb, group_p, d, 400, why='You can only add your friends')    # dave is not bob's friend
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
# Full now (alice, bob, frank = maxUsers 3): an admin can not go over the cap, an invite still works
add_member(ta, group_p, c, 400, why='Event is full')
check(c not in members_of(group_p), 'admin add in a full event group: rejected')
add_member(tb, group_p, c, 200)
ce = event_for(tc, ev_p)
check(ce is not None and c in ce.get('invitedUsers', []) and c not in members_of(group_p), 'invite into a full event: only on the invite list')
# Only the creator sets it, with the event; a member's event edit is rejected and changes nothing
code, body = upsert_event(tb, {**event_p, 'eventId': ev_p, 'membersCanAdd': False}, 400)
rejected_for(body, 'you are not the creator', 'member edits the event')
check(group_of(ta, group_p).get('membersCanAdd') is True, 'member can not change the flag through the event')
upsert_event(ta, {**event_p, 'eventId': ev_p, 'membersCanAdd': False}, 200)
check(group_of(ta, group_p).get('membersCanAdd') is False, 'creator turns the flag off with the event')
add_member(tb, group_p, c, 400, why='You are not an admin')    # flag off: members invite nobody
call('DELETE', '/events/delete', ta, params={'eventid': ev_p, 'deletegroup': 'true', 'deleteevent': 'true'}, ok=200)

# ─── Messages ─────────────────────────────────────────────────────────────────

def text_message(tok, receiver, content, group_msg=False, answer=None):
    code, m = call('POST', '/messages/send/text', tok, body={'messageId': None, 'receiverId': receiver, 'groupMessage': group_msg, 'msgType': 'TEXT',
                                                            'content': content, 'answerId': answer, 'clientMessageId': str(uuid.uuid4())}, ok=200)
    return m.get('messageId') if isinstance(m, dict) else None


m1 = text_message(ta, b, '**Hallo** _Bob_, `code` und @Annotations')
m2 = text_message(tb, a, 'Antwort', answer=m1)
m3 = text_message(ta, group, 'Hallo Gruppe', group_msg=True)
mp = multipart([('image', PNG, 'photo.png', 'image/png'), json_part('request', {'messageId': None, 'receiverId': b, 'groupMessage': False, 'msgType': 'IMAGE',
                                                                               'content': 'Bildtext', 'answerId': m2, 'clientMessageId': str(uuid.uuid4())})])
code, im = call('POST', '/messages/send/image', ta, data=mp[0], ctype=mp[1], ok=200)
mp = multipart([('audio', M4A, 'voice.m4a', 'audio/mp4'), json_part('request', {'messageId': None, 'receiverId': group, 'groupMessage': True, 'msgType': 'AUDIO',
                                                                               'answerId': m3, 'clientMessageId': str(uuid.uuid4())})])
code, au = call('POST', '/messages/send/audio', ta, data=mp[0], ctype=mp[1], ok=200)
call('GET', '/messages/images/{id}', tb, vars={'id': im.get('messageId') if isinstance(im, dict) else '0' * 24}, ok=200)
call('GET', '/messages/audios/{id}', tb, vars={'id': au.get('messageId') if isinstance(au, dict) else '0' * 24}, ok=200)
check(isinstance(im, dict) and im.get('mediaExpired') is False, f"new image message: mediaExpired false: {str(im)[:120]}")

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
    mp = multipart([('image', data, filename, ctype), json_part('request', {'messageId': None, 'receiverId': receiver, 'groupMessage': group_msg, 'msgType': 'IMAGE',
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
send_image(ta, b, b'\x89PNG\r\n\x1a\n' + b'\x00' * (6 * MB), 'huge.png', 'image/png', ok=413, why='File too large')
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
mp = multipart([('audio', M4A, 'old.m4a', 'audio/mp4'), json_part('request', {'messageId': None, 'receiverId': group, 'groupMessage': True, 'msgType': 'AUDIO',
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
call('POST', '/messages/react', tb, body={'messageId': old_img, 'content': '👍'}, ok=200)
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
    code, pm = call('POST', '/messages/send/poll', ta, body={'receiverId': group, 'groupMessage': True, 'msgType': 'POLL', 'answerId': None,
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
call('POST', '/messages/react', tb, body={'messageId': m1, 'content': '👍'}, ok=200)
call('POST', '/messages/react', tc, body={'messageId': m3, 'content': 'super'}, ok=200)
call('POST', '/messages/setread', tb, params={'userid': a, 'group': 'false', 'timestamp': int(time.time() * 1000)}, ok=200)
call('POST', '/messages/setread', tb, params={'userid': group, 'group': 'true', 'timestamp': int(time.time() * 1000)}, ok=200)
call('GET', '/messages/sync', ta, params={'since': 0, 'page_size': 400}, ok=200)
call('POST', '/wake/send', ta, body={'targetId': b, 'isGroup': False, 'reason': 'Aufstehen!'})
call('POST', '/wake/send', ta, body={'targetId': group, 'isGroup': True, 'reason': 'Alle aufstehen'})

# ─── Map: one entry per location type, every attribute filled ────────────────
map_ids = []
for i, data in enumerate(location_datas()):
    code, me = call('POST', '/map/upsert', tb, body={'entryId': None, 'name': f'Ort {data["_class"]}', 'description': f'Test für {data["_class"]}',
                                                     'coordinates': {'lat': 47.40 + i * 0.001, 'long': 9.70 + i * 0.001}, 'locationData': [data]}, ok=200)
    if isinstance(me, dict):
        map_ids.append(me['id'])
code, me = call('POST', '/map/upsert', tc, body={'entryId': map_ids[0], 'name': 'Ort geändert', 'description': 'von Carol bearbeitet',
                                                 'coordinates': {'lat': 47.41, 'long': 9.71}, 'locationData': [location_datas()[0], location_datas()[-1]]}, ok=200)
call('POST', '/map/sync', ta, body=[], params={'page': 0, 'page_size': 400}, ok=200)

# ─── Group extensions ─────────────────────────────────────────────────────────
ext = {}
for etype, settings_ in [('SHARED_TEXT', {'_class': 'none'}), ('SPLIT', {'_class': 'split', 'currency': 'EUR'}),
                         ('QUOTES', {'_class': 'none'}), ('ROUTE_PLANNER', {'_class': 'route', 'transportMode': 'car', 'startDate': NOW + DAY})]:
    code, x = call('POST', '/groupextensions/upsert', ta, body={'extensionId': None, 'ownerType': 'GROUP', 'ownerId': group, 'type': etype,
                                                               'title': etype.title(), 'settings': settings_}, ok=200)
    ext[etype] = x.get('id') if isinstance(x, dict) else None
call('POST', '/groupextensions/upsert', ta, body={'extensionId': ext['QUOTES'], 'ownerType': 'GROUP', 'ownerId': group, 'type': 'QUOTES',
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
    code, x = call('POST', '/groupextensions/items/upsert', tb, body={'extensionId': ext_id, 'itemId': None, 'data': data}, ok=200)
    item_ids += [(ext_id, i['id']) for i in (x.get('items', []) if isinstance(x, dict) else [])]
    if ext_id == ext['ROUTE_PLANNER'] and isinstance(x, dict):
        route_points = [i['id'] for i in x.get('items', []) if i.get('data', {}).get('_class') == 'route_point']

# Route planner phase 2: unnamed drive-through, transfer, alternative path with its own point
def route_item(tok, data, ok=200):
    code, x = call('POST', '/groupextensions/items/upsert', tok, body={'extensionId': ext['ROUTE_PLANNER'], 'itemId': None, 'data': data}, ok=ok)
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
call('POST', '/groupextensions/items/upsert', tc, body={'extensionId': ext['SHARED_TEXT'], 'itemId': item_ids[0][1] if item_ids else None,
                                                       'data': {'_class': 'shared_text', 'text': 'Einkaufsliste: Brot, Käse, Bier', 'writers': []}}, ok=200)
quote_items = [i for x, i in item_ids if x == ext['QUOTES']]
call('DELETE', '/groupextensions/items/delete', ta, params={'extensionid': ext['QUOTES'], 'itemid': quote_items[-1] if quote_items else '0' * 24}, ok=200)
call('POST', '/groupextensions/sync', ta, body=[], params={'page': 0, 'page_size': 100}, ok=200)

# ─── Feedback ─────────────────────────────────────────────────────────────────
code, fs = call('POST', '/feedback/sync', ta, body=[], params={'page': 0, 'page_size': 400}, ok=200)
seeded_rows = [x for x in (fs.get('updatedEntries', []) if isinstance(fs, dict) else []) if x.get('isSeeded')]
seeded = [x['id'] for x in seeded_rows]
check(all(isinstance(x.get('seedKey'), str) and x['seedKey'] for x in seeded_rows), 'seeded feedback entries carry their seedKey')
code, fe = call('POST', '/feedback/create', tb, body={'type': 'FEATURE', 'title': 'Dunkler Kartenmodus', 'description': 'Die Karte auch dunkel',
                                                      'tags': ['MAP', 'UI'], 'location': 'Karte', 'premium': True, 'appVersion': '3.0.19', 'platform': 'iOS'}, ok=200)
code, fb = call('POST', '/feedback/create', tc, body={'type': 'BUG', 'title': 'Chat lädt nicht', 'description': 'Nach dem Start leer',
                                                      'tags': ['CHAT', 'PERFORMANCE'], 'location': None, 'premium': False, 'appVersion': '3.0.18', 'platform': 'Desktop'}, ok=200)
check(isinstance(fe, dict) and 'seedKey' in fe and fe['seedKey'] is None, 'user-created feedback entry has seedKey null')
code, fn = call('POST', '/feedback/create', td, body={'type': 'FEATURE', 'title': 'Ohne Beschreibung', 'description': '   ', 'tags': ['UI']}, ok=200)
check(isinstance(fn, dict) and fn.get('description') == '', 'feedback entry without description: blank stored and sent back as ""')
code, fn2 = call('POST', '/feedback/create', td, body={'type': 'BUG', 'title': 'Auch ohne', 'tags': ['CHAT']}, ok=200)
check(isinstance(fn2, dict) and fn2.get('description') == '', 'feedback entry with missing description sent back as ""')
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

# ─── Announcements ────────────────────────────────────────────────────────────
texts = {lang: {'title': f'Neu ({lang})', 'body': f'Text ({lang})'} for lang in ('german', 'austrian', 'english', 'italian')}
code, an = call('POST', '/announcements/admin/create', ta, body={'id': None, **texts, 'expiresAt': NOW + 7 * DAY}, ok=200)
an_id = an.get('id') if isinstance(an, dict) else 1
call('POST', '/announcements/admin/update', ta, body={'id': an_id, **texts, 'german': {'title': 'Neu (geändert)', 'body': 'Mehr Text'}, 'expiresAt': NOW + 8 * DAY}, ok=200)
code, listed = call('GET', '/announcements/admin/list', ta, ok=200)
check(isinstance(listed, list) and any(x.get('creatorId') == a for x in listed), 'admin announcement list carries the creator id')
code, latest = call('GET', '/announcements/latest', tb, ok=200)
shown = (latest or {}).get('announcement') if isinstance(latest, dict) else None
check(shown is None or shown.get('creatorId', 'missing') is None, 'latest announcement hides the creator')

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
call('GET', '/recap', ta)
call('GET', '/recap', ta, params={'year': 2026})

# ─── Tags ──────────────────────────────────────────────────────────────────
# Catalog sync and create, own tags, privacy on every way to them, the tag filter of the
# friend search, event tags, the tag push, the EventType migration and the admin cleanup.
print('\n== Tags')


def catalog(tok, since=0, page_size=500):
    """Every entry of /tags/sync from `since`, following moreEntries: (updated, deleted, newVersion, pages)."""
    updated, deleted, version, pages = [], [], since, 0
    while pages < 50:
        code, body = call('GET', '/tags/sync', tok, params={'since': version, 'page_size': page_size}, ok=200)
        if not isinstance(body, dict):
            break
        updated += body.get('updatedEntries', [])
        deleted += body.get('deletedEntries', [])
        version = body.get('newVersion', version)
        pages += 1
        if not body.get('moreEntries'):
            break
    return updated, deleted, version, pages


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
check(len(cats) == 20 and len(seed_tags) == 133 and pages == 4 and not tombstones,
      f'catalog first sync: 20 groups and 133 tags in 4 pages of 50, no tombstones: {len(cats)}, {len(seed_tags)}, {pages}, {len(tombstones)}')
check({x['id'] for x in cats if x['group'].get('forProfile') is False} == {'party', 'meetup', 'trip'}, 'catalog: party, meetup and trip are event-only')
FIXED_GROUPS = {'relationship', 'looking-for', 'gender'}
PROFILE_GROUPS = [x['id'] for x in cats if x['group'].get('forProfile')]
vis_all = lambda v: {g: v for g in PROFILE_GROUPS}
check(all(x['group'].get('forEvents') is (x['id'] not in FIXED_GROUPS) for x in cats) and all(by_id[h].get('group') is None for h in seed_tags),
      'catalog: the flags sit on categories only')
check(by_id.get('football', {}).get('nameDe') == 'Fußball' and by_id['football'].get('nameIt') == 'Calcio' and by_id['football'].get('nameDeAt') is None,
      f'catalog: seed names, Austrian empty: {by_id.get("football")}')
check(by_id.get('beer', {}).get('parentId') == 'food' and by_id.get('horse-riding', {}).get('parentId') == 'animals', 'catalog: migration tags exist')
check(mongo(f"print(db.tags.countDocuments({{createdBy: ObjectId('{a}')}}))") == '153', 'catalog seed: createdBy is the testaccount (no admin at startup)')
check(mongo("print(typeof db.tags.findOne({_id: 'football'})._id)") == 'string', 'catalog: slug id stored as a string')
code, body = call('GET', '/tags/sync', tb, params={'since': v0}, ok=200)
check(isinstance(body, dict) and body.get('updatedEntries') == [] and body.get('newVersion') == v0 and body.get('moreEntries') is False,
      f'catalog sync at the newest version: nothing new: {str(body)[:120]}')
code, body = call('GET', '/tags/sync', tb, params={'since': v0 + 1000}, ok=200)
check(isinstance(body, dict) and len(body.get('updatedEntries', [])) == 153 and body.get('newVersion') == v0,
      'catalog sync ahead of the server (database reset): full resync')
call('GET', '/tags/sync', tb, params={'since': -1}, ok=400)
call('GET', '/tags/sync', tb, params={'page_size': 0}, ok=400)
call('GET', '/tags/sync', ok=(401, 403))

# Create: an ObjectId-hex id, the broadcast, the delta, an existing name, every rejection, the daily limit
ws_b = WS(tb)
time.sleep(.4)
ws_b.messages.clear()
code, created = call('POST', '/tags/create', tc, body={'parentId': 'motor', 'nameEn': '  Supermoto ', 'nameDe': 'Supermoto',
                                                          'nameIt': 'Supermotard', 'nameDeAt': 'Supermoto'}, ok=200)
sm = created.get('id', 'none') if isinstance(created, dict) else 'none'
check(re.fullmatch(r'[0-9a-f]{24}', sm) is not None and created.get('nameEn') == 'Supermoto' and created.get('parentId') == 'motor'
      and created.get('group') is None and created.get('nameDeAt') == 'Supermoto', f'create tag: ObjectId-hex id, trimmed names: {created}')
check(mongo(f"print(typeof db.tags.findOne({{_id: '{sm}'}})._id)") == 'string', 'created tag: hex id stored as a string, not an ObjectId')
time.sleep(.6)
changes = [m for m in ws_b.messages if m.get('_class') == 'tagcatalogchange']
check(bool(changes) and changes[-1].get('newVersion', 0) > v0, f'create tag: tagcatalogchange to every session: {changes}')
new, _, v1, _ = catalog(tb, since=v0)
check([x['id'] for x in new] == [sm] and v1 > v0, f'catalog delta: only the new tag: {[x["id"] for x in new]}')
code, again = call('POST', '/tags/create', td, body={'parentId': 'other', 'nameEn': 'SUPERMOTO'}, ok=200)
check(isinstance(again, dict) and again.get('id') == sm, 'create with an existing name (other case): the existing tag comes back')
code, again = call('POST', '/tags/create', td, body={'parentId': 'sport', 'nameEn': 'Soccer', 'nameDe': 'fußball'}, ok=200)
check(isinstance(again, dict) and again.get('id') == 'football', 'create with the German name of a tag: that tag comes back')
NOT_HERE = "Tags can't be created here"
for body, why in [({'parentId': 'party', 'nameEn': 'Rave'}, NOT_HERE), ({'parentId': 'football', 'nameEn': 'Futsal'}, NOT_HERE),
                  ({'parentId': 'nope', 'nameEn': 'Nix'}, NOT_HERE), ({'parentId': 'gender', 'nameEn': 'Divers'}, NOT_HERE),
                  ({'parentId': 'relationship', 'nameEn': 'Offen'}, NOT_HERE), ({'parentId': 'looking-for', 'nameEn': 'Babysitter'}, NOT_HERE),
                  ({'parentId': 'single', 'nameEn': 'Frisch getrennt'}, NOT_HERE), ({'parentId': 'other', 'nameEn': '   '}, 'Name required'),
                  ({'parentId': 'other', 'nameEn': 'x' * 41}, 'Name too long'), ({'parentId': 'other', 'nameEn': 'Zwei\nZeilen'}, 'Name must be one line'),
                  ({'parentId': 'other', 'nameEn': 'Yodeling', 'nameDeAt': 'Jodla'}, 'Austrian name needs a German name')]:
    code, rejected = call('POST', '/tags/create', td, body=body, ok=400)
    rejected_for(rejected, why, 'create tag')
by_frank = []
for i in range(20):
    code, x = call('POST', '/tags/create', tf, body={'parentId': 'other', 'nameEn': f'Testtag {i}'}, ok=200)
    by_frank.append(x.get('id') if isinstance(x, dict) else None)
code, rejected = call('POST', '/tags/create', tf, body={'parentId': 'other', 'nameEn': 'Testtag 20'}, ok=429)
rejected_for(rejected, 'Too many new tags today', 'create tag: the 21st of the day')
code, x = call('POST', '/tags/create', tf, body={'parentId': 'other', 'nameEn': 'testtag 3'}, ok=200)
check(isinstance(x, dict) and x.get('id') == by_frank[3], 'over the daily limit an existing name still comes back')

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
check(own.get('tags') == stored and isinstance(own.get('settings', {}).get('tagVisibility'), dict) and own.get('settings', {}).get('tagEventPush') is True,
      f'own row: tags and both tag settings: {str(own)[:200]}')
def group_of(tag_id):
    entry = by_id.get(tag_id)
    while entry and entry.get('parentId'):
        entry = by_id.get(entry['parentId'])
    return entry


# Only tags of normal groups with levels (fixed groups allow one tag / no level)
choice = [t for t in seed_tags if (group_of(t) or {}).get('group', {}).get('kind') == 'NORMAL'] + by_frank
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
code, tag_group = call('POST', '/groups/create', tb, data=mp[0], ctype=mp[1], ok=200)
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
      'defaultVisibility': 'PUBLIC', 'forProfile': True, 'forEvents': False}, f'catalog: gender group rules: {by_id.get("gender")}')
check(by_id.get('relationship', {}).get('group', {}).get('defaultVisibility') == 'FRIENDS'
      and by_id.get('looking-for', {}).get('group', {}).get('selection') == 'MANY'
      and by_id.get('languages', {}).get('group', {}).get('levels') is True and by_id.get('languages', {}).get('parentId') is None
      and {x['id'] for x in entries if x.get('parentId') == 'gender'} == {'male', 'female'}
      and by_id.get('looking-for', {}).get('nameDe') == 'Ich suche', 'catalog: relationship, looking for, languages and gender seeded with their rules')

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
    ([lf('sports-partner', ['party'])], 400, 'Invalid linked tag'),
    ([lf('sports-partner', ['nope'])], 409, 'Catalog outdated'),
    ([{'tagId': 'relationship'}], 409, 'Catalog outdated'),
    ([{'tagId': 'party', 'level': 'PRO'}], 409, 'Catalog outdated'),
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

# Visibility per group: relationship FRIENDS, the rest PUBLIC by default
visible_c = set(carol + ['sports-partner', 'female', 'english'])
check(set(ids_of(popup_tags(tf, c))) == visible_c and set(ids_of(popup_tags(te, c))) == visible_c,
      'group defaults: a co-member and a stranger see everything but the relationship')
check(set(sync_tags(ta, c)) == visible_c | {'in-relationship'}, 'a friend also sees the relationship (sync row)')
rel_a = tag_of(popup_tags(ta, c), 'in-relationship')
check(isinstance(rel_a, dict) and rel_a.get('partnerId') is None and rel_a.get('note') == 'seit 2020',
      f'one-sided link: the friend sees the status, never the partner id: {rel_a}')
check(set(ids_of(next((u for u in found_by_tag(te, []) if u.get('id') == c), {}).get('tags'))) == visible_c, 'search result: same view as the popup')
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

# Friend search: AND across groups, OR inside one, looking-for entries, hidden groups, expiry (frank's pool)
set_tags(te, saved[e] + [{'tagId': 'skiing', 'level': 'BEGINNER'}, lf('new-friends', ['female'])])
ids = [u.get('id') for u in found_by_tag(tf, ['skiing', 'female'])]
check(c in ids and e not in ids, f'AND: one looking-for entry covers both groups; a skier with an unrelated entry does not match: {ids}')
ids = [u.get('id') for u in found_by_tag(tf, ['skiing', 'snowboarding'])]
check(c in ids and e in ids, f'OR inside one group: own skiing or a linked one: {ids}')
ids = [u.get('id') for u in found_by_tag(tf, ['winter-sports', 'sports-partner'])]
check(c in ids and e not in ids, f'a group filter and a looking-for filter: the entry with a linked winter sport: {ids}')
ids = [u.get('id') for u in found_by_tag(tf, ['new-friends'])]
check(e in ids and c not in ids, f'filter on a looking-for entry itself: {ids}')
set_tags(te, saved[e] + [{'tagId': 'skiing', 'level': 'BEGINNER'}, lf('new-friends', ['female']), {'tagId': 'female'}])
ids = [u.get('id') for u in found_by_tag(tf, ['skiing', 'female'])]
check(c in ids and e in ids, f'AND by the own profile: a skier who is female: {ids}')
check(c not in [u.get('id') for u in found_by_tag(tf, ['female'], term='zzz')], 'tag filter with a username term that matches nobody')
check(c in [u.get('id') for u in found_by_tag(tf, ['english'])], 'search by a language')
call('POST', '/users/settings', tc, body={'tagVisibility': {'languages': 'FRIENDS', 'gender': 'FRIENDS'}}, ok=200)
check(c not in [u.get('id') for u in found_by_tag(tf, ['english'])], 'a group hidden from the requester never matches')
check(c in [u.get('id') for u in found_by_tag(tf, ['female'])], 'a hidden gender is still found through her looking-for entry (what she looks for)')
expire(c, 'sports-partner')
check(c not in [u.get('id') for u in found_by_tag(tf, ['skiing', 'female'])], 'an expired looking-for entry never matches')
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

# Event type and event tags
ev_h = {'eventId': None, 'categoryId': 'motor', 'title': 'Ausfahrt', 'description': 'Kurven', 'location': None, 'startDate': NOW + 5 * DAY,
        'closeDate': None, 'invitedUsers': [], 'visibility': 'PUBLIC', 'maxUsers': None, 'entryFeeCents': 0, 'groupDeleteDelay': 'ONE_DAY',
        'createGroup': False, 'reminderMinutes': [], 'membersCanAdd': False, 'tagIds': ['motor'], 'targetLevels': ['PRO', 'ADVANCED', 'INTERESTED']}
for patch, status, why in [({'categoryId': 'beer'}, 400, 'Invalid event category'), ({'categoryId': 'nope'}, 400, 'Invalid event category'),
                           ({'tagIds': seed_tags[:11]}, 400, 'Too many event tags'), ({'tagIds': ['nope']}, 409, 'Catalog outdated'),
                           ({'tagIds': ['party']}, 409, 'Catalog outdated'), ({'categoryId': 'gender'}, 400, 'Invalid event category'),
                           ({'categoryId': 'looking-for'}, 400, 'Invalid event category'), ({'categoryId': 'relationship'}, 400, 'Invalid event category'),
                           ({'tagIds': ['female']}, 409, 'Catalog outdated'), ({'tagIds': ['sports-partner']}, 409, 'Catalog outdated'),
                           ({'tagIds': ['single']}, 409, 'Catalog outdated'), ({'tagIds': ['gender']}, 409, 'Catalog outdated'),
                           ({'categoryId': 'skiing'}, 400, 'Invalid event category')]:
    code, rejected = upsert_event(tf, {**ev_h, **patch, 'visibility': 'FRIENDS_ONLY'}, status)
    rejected_for(rejected, why, 'event tags')
bare = {k: v for k, v in ev_h.items() if k not in ('tagIds', 'targetLevels')}
code, ev_bare = upsert_event(tf, {**bare, 'visibility': 'FRIENDS_ONLY', 'title': 'Ohne Tags'}, 200)
check(isinstance(ev_bare, dict) and ev_bare.get('categoryId') == 'motor' and ev_bare.get('tagIds') == [] and len(ev_bare.get('targetLevels', [])) == 5
      and 'type' not in ev_bare, f'event without tags and levels: no tags, all five levels: {str(ev_bare)[:200]}')
code, ev_dup = upsert_event(tf, {**ev_h, 'visibility': 'FRIENDS_ONLY', 'title': 'Doppelt', 'tagIds': ['beer', 'beer'], 'targetLevels': ['PRO', 'PRO']}, 200)
check(isinstance(ev_dup, dict) and ev_dup.get('tagIds') == ['beer'] and ev_dup.get('targetLevels') == ['PRO'], 'event: duplicate tags and levels dropped')

# Tag push. Tags: motor, levels PRO / ADVANCED / INTERESTED, created by frank (friend: bob only).
# alice (ADVANCED, offline, FCM token): push. erin (supermoto INTERESTED, below motor, connected): socket.
# bob (PRO, frank's friend): only the normal event. carol (PRO): push off. dave (cars BEGINNER): level.
call('POST', '/users/settings', tc, body={'tagEventPush': False}, ok=200)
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
    return [m for m in ws.messages if m.get('_class') == 'tagevent' and (m.get('event') or {}).get('id') == event_id]


frames = tag_frames(ws_e, evp)
check(len(frames) == 1 and frames[0].get('tagId') == sm and frames[0]['event'].get('tagIds') == ['motor'],
      f'tag push: connected receiver gets one tagevent with the event, naming her tag below the tag: {str(frames)[:200]}')
check(not tag_frames(ws_b, evp) and any(m.get('_class') == 'eventchange' and (m.get('event') or {}).get('id') == evp for m in ws_b.messages),
      'tag push: the creator\'s friend only gets the normal event')
check(not tag_frames(ws_c, evp), 'tag push: setting off, nothing')
check(not tag_frames(ws_d, evp), 'tag push: level not targeted, nothing')
check(fcm_attempts() > fcm0, 'tag push: offline receiver with an FCM token, push attempted')
ws_e.messages.clear()
upsert_event(tf, {**ev_h, 'eventId': evp, 'title': 'Ausfahrt neu', 'tagIds': ['motor', 'motorcycling']}, 200)
code, ev_fo = upsert_event(tf, {**ev_h, 'visibility': 'FRIENDS_ONLY', 'title': 'Nur Freunde'}, 200)
time.sleep(1)
check(not [m for m in ws_e.messages if m.get('_class') == 'tagevent'], 'tag push: never on an edit, never for a FRIENDS_ONLY event')
lo, hi = sorted([e, f])
instant = '{epochSeconds: NumberLong(1), nanosecondsOfSecond: NumberInt(0)}'
mongo(f"db.friendships.insertOne({{userId1: ObjectId('{lo}'), userId2: ObjectId('{hi}'), requesterId: ObjectId('{e}'), status: 'BLOCKED', createdAt: {instant}, updatedAt: {instant}}})")
code, ev_blocked = upsert_event(tf, {**ev_h, 'title': 'Geblockt'}, 200)
time.sleep(1)
check(not [m for m in ws_e.messages if m.get('_class') == 'tagevent'], 'tag push: nothing over a blocked row')
mongo(f"db.friendships.deleteOne({{userId1: ObjectId('{lo}'), userId2: ObjectId('{hi}'), status: 'BLOCKED'}})")
call('POST', '/users/settings', tc, body={'tagEventPush': True}, ok=200)
for ws in (ws_c, ws_d, ws_e):
    ws.close()

# EventType migration: run.sh stores one ended event per old type (and an unknown one) before the server starts
print('\n== EventType migration')
OLD_TYPES = {'SPORT': ('sport', []), 'FOOD': ('food', []), 'BEER': ('food', ['beer']), 'DRIVING': ('motor', []),
             'HORSE_RIDING': ('animals', ['horse-riding']), 'PARTY': ('party', []), 'GAMING': ('games-tech', []), 'MOVIE': ('culture', ['movies']),
             'TRIP': ('trip', []), 'MEETUP': ('meetup', []), 'OUTDOOR': ('outdoor', []), 'WORK': ('work', []), 'OTHER': ('other', []),
             'ZEPPELIN': ('other', [])}
out = mongo("print(JSON.stringify(db.events.find({title: /^old-/}).toArray().map(x => ({t: x.title, c: x.categoryId, h: x.tagIds, l: x.targetLevels, "
            "type: x.type === undefined ? null : x.type, u: Number(x.updatedAt.epochSeconds)}))))")
try:
    migrated = {x['t'][4:]: x for x in json.loads(out.splitlines()[-1])}
except Exception:
    migrated = {}
check(sorted(migrated) == sorted(OLD_TYPES), f'migration: every seeded old event is there: {out[:200]}')
for old, (category, tags) in OLD_TYPES.items():
    x = migrated.get(old, {})
    check(x.get('c') == category and x.get('h') == tags and len(x.get('l') or []) == 5 and x.get('type') is None and x.get('u', 0) > 1000,
          f'migration {old}: category {category}, tags {tags}, all levels, type removed, updatedAt bumped: {x}')

# Admin cleanup: list, usage, create (category, sub-tag), translate, move, merge, delete
print('\n== Tag admin')
call('GET', '/chefdev/api/tags', tb, ok=404)
code, admin_list = call('GET', '/chefdev/api/tags', ta, ok=200)
check(isinstance(admin_list, list) and len(admin_list) == 153 + 21 and all('createdByUsername' in x and 'deleted' in x for x in admin_list),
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
code, x = admin_create({'id': 'rave', 'parentId': 'party', 'nameEn': 'Rave'}, 400)
rejected_for(x, 'Parent must be in a profile group', 'admin create')
code, x = upsert_event(tf, {**ev_h, 'categoryId': 'wellness', 'visibility': 'FRIENDS_ONLY'}, 400)
rejected_for(x, 'Invalid event category', 'event type of a tag-only category')
code, x = admin_create({'id': 'chopper', 'parentId': 'motorcycling', 'nameEn': 'Chopper', 'nameDe': 'Chopper'}, 200)
check(isinstance(x, dict) and x.get('parentId') == 'motorcycling' and x.get('group') is None, 'admin: sub-tag below a tag (split)')
admin_create({'id': 'chopper-custom', 'parentId': 'chopper', 'nameEn': 'Custom chopper'}, 200)
admin_create({'id': 'supermoto-racing', 'parentId': sm, 'nameEn': 'Supermoto racing'}, 200)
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
code, x = admin_put('gender', {**names_of('gender'), 'group': {**rules_of('gender'), 'defaultVisibility': 'FRIENDS_AND_GROUPS'}}, 200)
check(isinstance(x, dict) and x.get('group', {}).get('defaultVisibility') == 'FRIENDS_AND_GROUPS', 'admin: a fixed group keeps its default visibility editable')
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
                                    ('beer', 'likes', 409, 'Groups not compatible'), ('english', 'party', 400, 'profile group')]:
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
code, x = admin_move('motorcycling', 'chopper-custom', 400)
rejected_for(x, 'below itself', 'admin move')
code, x = admin_move('sport', 'motor', 400)
rejected_for(x, 'Categories can not be moved', 'admin move')
code, x = admin_move('beer', 'party', 400)
rejected_for(x, 'Parent must be in a profile group', 'admin move')
code, x = admin_move('chopper-custom', 'motorcycling', 200)
check(isinstance(x, dict) and x.get('parentId') == 'motorcycling', 'admin move: new parent')
admin_move('chopper-custom', 'chopper', 200)

# Merge supermoto into motorcycling. bob had both: one entry at the earlier place, the higher level,
# starred because one was, both notes in full (over 200). erin had supermoto only: replaced in place.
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
check({'id': sm, 'mergedIntoId': 'motorcycling'} in gone_entries and any(x['id'] == 'supermoto-racing' and x.get('parentId') == 'motorcycling' for x in delta),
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
delta, gone_entries, v5, _ = catalog(ta, since=v4)
check({'id': 'chopper', 'mergedIntoId': None} in gone_entries and any(x['id'] == 'chopper-custom' and x.get('parentId') == 'motorcycling' for x in delta),
      f'delete in the catalog delta: tombstone, sub-tag moved up: {gone_entries}')
code, x = admin_delete('motor', 409)
rejected_for(x, 'Category not empty', 'delete a category with tags')
code, ev_meet = upsert_event(tf, {**ev_h, 'categoryId': 'meetup', 'visibility': 'FRIENDS_ONLY', 'title': 'Treffen'}, 200)
code, x = admin_delete('meetup', 409)
rejected_for(x, 'Category not empty', 'delete a category an active event uses')
admin_delete('wellness', 200)
admin_delete('wellness', 404)
_, gone_entries, _, _ = catalog(ta, since=v5)
check({'id': 'wellness', 'mergedIntoId': None} in gone_entries, 'deleted category in the catalog delta')
first, first_gone, _, _ = catalog(tf)
check(not first_gone and sm not in [x['id'] for x in first] and 'wellness' not in [x['id'] for x in first], 'first sync after deletes: no tombstones, deleted entries gone')
ws_b.close()
for event in (ev_bare, ev_dup, ev_push, ev_fo, ev_blocked, ev_merge, ev_meet):
    if isinstance(event, dict) and event.get('id'):
        call('DELETE', '/events/delete', tf, params={'eventid': event['id'], 'deletegroup': 'false', 'deleteevent': 'true'}, ok=200)
call('DELETE', '/groups/delete', tb, params={'groupid': tag_group.get('id') if isinstance(tag_group, dict) else 'x'}, ok=200)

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
call('POST', '/auth/logout', A2['accessToken'], body={'refreshToken': A2['refreshToken'], 'notificationToken': 'cd' * 32, 'isAndroid': False, 'allDevices': False}, ok=200)
A3 = login('testaccount', 'Old tablet - androidId: a3', 'ANDROID')
other = [x['id'] for x in (call('GET', '/sessions', ta, ok=200)[1] or []) if isinstance(x, dict) and x.get('id') == jwt_claims(A3['accessToken']).get('sid')]
call('DELETE', '/sessions/{sessionId}', ta, vars={'sessionId': other[0] if other else '0' * 24}, ok=200)
call('POST', '/chefdev/api/users/{id}/logout', ta, vars={'id': e}, ok=200)
call('POST', '/users/changeusername', tc, text='caroline', ok=200)
call('POST', '/users/changepassword', td, body={'oldPassword': PASSWORD, 'newPassword': 'NewPass1234!'}, ok=200)
call('POST', '/auth/send_reset_email', params={'email': 'carol@test.local'}, ok=200)
call('POST', '/auth/send_delete_email', params={'email': 'carol@test.local'}, ok=200)
call('GET', '/auth/reset_password', params={'token': 'not-a-token'})
call('POST', '/auth/confirm_reset_password', params={'token': 'not-a-token', 'newPassword': 'NewPass1234!'})
call('GET', '/auth/verify_email', params={'token': 'not-a-token'})
call('GET', '/auth/delete_account', params={'token': 'not-a-token'})
call('POST', '/auth/confirm_delete_account', params={'confirmToken': 'not-a-token'})

# ─── Clean up through the API (the delete routes) ─────────────────────────────
call('DELETE', '/messages/delete', tb, params={'messageid': m2}, ok=200)
call('DELETE', '/groupextensions/delete', ta, params={'extensionid': ext['QUOTES']}, ok=200)
call('DELETE', '/map/delete', tb, params={'entryid': map_ids[-1]}, ok=200)
call('DELETE', '/feedback/delete', tc, params={'entryid': fb}, ok=200)
call('DELETE', '/announcements/admin/delete', ta, params={'id': an_id}, ok=200)
call('DELETE', '/chefdev/api/donations/{id}', ta, vars={'id': don}, ok=200)
call('DELETE', '/chefdev/api/faq/{id}', ta, vars={'id': faq}, ok=200)
call('DELETE', '/events/delete', ta, params={'eventid': ev_b, 'deletegroup': 'false', 'deleteevent': 'true'}, ok=200)
call('DELETE', '/groups/delete', ta, params={'groupid': group2}, ok=200)
keep_a, keep_d = own_tags(ta, a), own_tags(td, d)
set_tags(ta, keep_a + [{'tagId': 'married', 'partnerId': d}])
set_tags(td, keep_d + [{'tagId': 'married', 'partnerId': a}])
before_a, before_d = user_updated_at(a), user_updated_at(d)
time.sleep(1.1)
call('POST', '/users/removefriend/{id}', ta, vars={'id': d}, ok=200)
married_a = tag_of((sync_row(ta, a) or {}).get('tags'), 'married')
married_d = tag_of((sync_row(td, d) or {}).get('tags'), 'married')
check(isinstance(married_a, dict) and married_a.get('partnerId') is None and isinstance(married_d, dict) and married_d.get('partnerId') is None
      and user_updated_at(a) > before_a and user_updated_at(d) > before_d, f'unfriend: the partner link is gone on both sides, status kept: {married_a}, {married_d}')
set_tags(ta, keep_a + [{'tagId': 'married', 'partnerId': d}], 409, 'Partner must be a friend')
set_tags(ta, keep_a)
set_tags(td, keep_d)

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
