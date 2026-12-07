"""
Migration test for ChatBasedMigration (docs/E2E_ROADMAP_SERVER_PLAN.md, section 3.2), started by
migration_test.sh. Standard library only. The expected result is computed here from the OLD
documents by the OLD rules, never by reading what the migration wrote.

  seed  PORT MONGO MEDIA PASSWORD VOLUME OUT   the old server runs: data through the old API, raw
                                               edge cases, a generated volume; writes the expectation
  prep  MONGO MEDIA OUT                        instead of seed: a restored copy of real data (DUMP=);
                                               mails and push tokens removed, writes the expectation
  snap  MONGO MEDIA OUT                        the migrated state with generated ids normalised
  same  A B LABEL [SECTION...]                 two snapshots are equal (SECTION, e.g. files.audio_messages: not compared)
  check PORT MONGO MEDIA PASSWORD EXPECTED     the migrated data against the expectation, then the
                                               new API on it
"""
import hashlib, json, os, random, subprocess, sys, time, urllib.error, urllib.parse, urllib.request, uuid

failures = []


def check(ok, label):
    print(('ok   ' if ok else 'FAIL ') + label[:400])
    if not ok:
        failures.append(label)


def finish():
    print(f'\nRESULT {"PASS" if not failures else "FAIL"}: {len(failures)} problems')
    sys.exit(1 if failures else 0)


# ─── HTTP and Mongo ───────────────────────────────────────────────────────────

def request(port, method, path, token=None, body=None, params=None, data=None, ctype=None):
    url = f'http://127.0.0.1:{port}{path}' + ('?' + urllib.parse.urlencode(params) if params else '')
    headers = {'Authorization': 'Bearer ' + token} if token else {}
    if body is not None:
        data, ctype = json.dumps(body).encode(), 'application/json'
    if ctype:
        headers['Content-Type'] = ctype
    req = urllib.request.Request(url, method=method, data=data, headers=headers)
    try:
        with urllib.request.urlopen(req, timeout=60) as r:
            raw = r.read()
            return r.status, raw
    except urllib.error.HTTPError as e:
        return e.code, e.read()
    except Exception as e:
        return 0, str(e).encode()


def multipart(parts):
    boundary = '----migtest' + uuid.uuid4().hex
    out = b''
    for name, value, filename, ctype in parts:
        out += f'--{boundary}\r\nContent-Disposition: form-data; name="{name}"'.encode()
        if filename:
            out += f'; filename="{filename}"'.encode()
        out += b'\r\n'
        if ctype:
            out += f'Content-Type: {ctype}\r\n'.encode()
        out += b'\r\n' + (value if isinstance(value, bytes) else str(value).encode()) + b'\r\n'
    return out + f'--{boundary}--\r\n'.encode(), f'multipart/form-data; boundary={boundary}'


def json_part(name, obj):
    return (name, json.dumps(obj), 'request.json', 'application/json')


class Api:
    def __init__(self, port):
        self.port = port

    def call(self, method, path, tok=None, ok=200, raw=False, **kw):
        code, data = request(self.port, method, path, tok, **kw)
        expected = ok if isinstance(ok, (tuple, list, set)) else (ok,)
        if code not in expected:
            raise SystemExit(f'FAIL {method} {path} -> {code} {data[:300]!r}')
        if raw:
            return data
        try:
            return json.loads(data)
        except Exception:
            return data.decode(errors='replace')

    def try_call(self, method, path, tok=None, **kw):
        code, data = request(self.port, method, path, tok, **kw)
        try:
            return code, json.loads(data)
        except Exception:
            return code, data


def mongo(container, js):
    o = subprocess.run(['docker', 'exec', container, 'mongosh', '--quiet', 'db', '--eval', js], capture_output=True, text=True)
    if o.returncode != 0:
        raise SystemExit(f'mongosh failed: {o.stderr[-800:]}')
    return o.stdout


def mongo_json(container, js_expr):
    """Runs JS that ends in an expression; returns it parsed. Ids must be turned into strings in JS."""
    out = mongo(container, f'print("@@" + JSON.stringify((() => {{ {js_expr} }})()));')
    line = next((l for l in out.splitlines() if l.startswith('@@')), None)
    if line is None:
        raise SystemExit(f'no JSON from mongo: {out[-800:]}')
    return json.loads(line[2:])


def png(seed):
    """A 16x16 RGB PNG whose pixels depend on seed."""
    import struct, zlib

    def chunk(kind, body):
        return struct.pack('>I', len(body)) + kind + body + struct.pack('>I', zlib.crc32(kind + body) & 0xffffffff)
    rows = b''.join(b'\x00' + bytes((seed * 31 + x * 7 + y * 13) % 256 for x in range(48)) for y in range(16))
    return b'\x89PNG\r\n\x1a\n' + chunk(b'IHDR', struct.pack('>IIBBBBB', 16, 16, 8, 2, 0, 0, 0)) + chunk(b'IDAT', zlib.compress(rows)) + chunk(b'IEND', b'')


M4A = b'\x00\x00\x00\x20ftypM4A \x00\x00\x00\x00M4A mp42isom\x00\x00\x00\x00' + os.urandom(2048)
NOW = int(time.time() * 1000)
DAY = 86_400_000


def jwt_sub(token):
    import base64
    part = token.split('.')[1]
    return json.loads(base64.urlsafe_b64decode(part + '=' * (-len(part) % 4)))['sub']


# ─── seed: the old server is running ──────────────────────────────────────────

def seed(port, mc, media, password, volume, out_path):
    api = Api(port)
    # testaccount (debug seed) is alice; the others are copies of it with the same password
    for name in ['bob', 'carol', 'dave', 'erin', 'frank', 'gina', 'hank']:
        mongo(mc, f"var u=db.users.findOne({{username:'testaccount'}}); u._id=new ObjectId(); u.username='{name}'; u.email='{name}@test.local'; u.role='USER'; db.users.insertOne(u)")

    def login(name):
        b = api.call('POST', '/auth/login', body={'username': name, 'password': password, 'deviceName': f'{name} phone - androidId: {name}', 'deviceType': 'ANDROID'})
        return jwt_sub(b['accessToken']), b['accessToken']

    (a, ta), (b, tb), (c, tc), (d, td), (e, te), (f, tf), (g, tg), (h, th) = (login(n) for n in ['testaccount', 'bob', 'carol', 'dave', 'erin', 'frank', 'gina', 'hank'])

    # Friendships through the old API: accepted, pending, declined
    for x, tx, y, ty in [(a, ta, b, tb), (a, ta, c, tc), (b, tb, c, tc), (a, ta, d, td), (b, tb, f, tf), (a, ta, g, tg), (c, tc, f, tf)]:
        api.call('POST', f'/users/addfriend/{y}', tx)
        api.call('POST', f'/users/addfriend/{x}', ty)
    api.call('POST', f'/users/addfriend/{a}', te)                       # erin -> alice: PENDING, no messages
    api.call('POST', f'/users/addfriend/{d}', tc)
    api.call('POST', f'/users/denyfriend/{c}', td)                      # carol -> dave: DECLINED

    def text(tok, receiver, content, group=False, answer=None):
        return api.call('POST', '/messages/send/text', tok, body={'messageId': None, 'receiverId': receiver, 'groupMessage': group, 'msgType': 'TEXT',
                                                                  'content': content, 'answerId': answer, 'clientMessageId': str(uuid.uuid4())})['messageId']

    def image(tok, receiver, group=False):
        mp = multipart([('image', png(random.randint(1, 200)), 'p.png', 'image/png'), json_part('request', {'messageId': None, 'receiverId': receiver, 'groupMessage': group,
                        'msgType': 'IMAGE', 'content': 'Bild', 'answerId': None, 'clientMessageId': str(uuid.uuid4())})])
        return api.call('POST', '/messages/send/image', tok, data=mp[0], ctype=mp[1])['messageId']

    def audio(tok, receiver, group=False):
        mp = multipart([('audio', M4A, 'v.m4a', 'audio/mp4'), json_part('request', {'messageId': None, 'receiverId': receiver, 'groupMessage': group,
                        'msgType': 'AUDIO', 'answerId': None, 'clientMessageId': str(uuid.uuid4())})])
        return api.call('POST', '/messages/send/audio', tok, data=mp[0], ctype=mp[1])['messageId']

    def group(tok, name, members):
        mp = multipart([('name', name, None, None), ('memberlist', ','.join(members), None, None), ('description', 'Alt', None, None),
                        ('profilepic', png(3), 'g.png', 'image/png'), ('membersCanAdd', 'false', None, None)])
        return api.call('POST', '/groups/create', tok, data=mp[0], ctype=mp[1])['id']

    def members(tok, action, uid, gid):
        api.call('POST', '/groups/changemembers', tok, body={'action': action, 'groupMemberId': uid, 'groupId': gid})

    g1 = group(ta, 'Alte Gruppe', [b, c])
    g2 = group(ta, 'Zweite Gruppe', [b, d])
    members(ta, 'MAKE_ADMIN', b, g2)
    g3 = group(tb, 'Bald weg', [c, f])

    m1 = text(ta, b, 'Hallo Bob')
    text(tb, a, 'Antwort', answer=m1)
    text(ta, c, 'Hallo Carol')
    text(td, a, 'Hallo Alice')
    text(tf, b, 'Hallo Bob von Frank')
    text(ta, g, 'Hallo Gina')                                           # gina's account goes below
    text(tg, a, 'Tschüss')
    img_dm = image(ta, b)
    img_g = image(tb, g1, group=True)
    au_dm = audio(tc, a)
    au_g = audio(ta, g1, group=True)
    for i in range(5):
        text([ta, tb, tc][i % 3], g1, f'Gruppe {i}', group=True)
    text(td, g2, 'In der zweiten', group=True)
    text(tc, g3, 'Bald weg', group=True)
    poll = api.call('POST', '/messages/send/poll', ta, body={'receiverId': g1, 'groupMessage': True, 'msgType': 'POLL', 'answerId': None, 'clientMessageId': str(uuid.uuid4()),
                    'poll': {'title': 'Pizza?', 'description': '', 'maxAnswers': 1, 'customAnswersEnabled': False, 'maxAllowedCustomAnswers': None,
                             'visibility': 'PUBLIC', 'closeDate': None, 'allowDeleteOptions': False, 'showCheckboxes': True, 'visibleToAll': True,
                             'voteOptions': [{'text': 'Ja', 'maxVoters': None}, {'text': 'Nein', 'maxVoters': None}]}})
    edited = text(tb, a, 'Vor dem Bearbeiten')
    api.call('POST', '/messages/edit', tb, body={'messageId': edited, 'newContent': 'Bearbeitet'})
    gone = text(ta, b, 'Wird gelöscht')
    api.call('DELETE', '/messages/delete', ta, params={'messageid': gone})
    api.call('POST', '/messages/react', tb, body={'messageId': m1, 'content': '👍'})
    api.call('POST', '/messages/setread', tb, params={'userid': a, 'group': 'false', 'timestamp': NOW})
    # Group extensions through the old API: created, renamed, an item, one deleted (soft); the chat
    # extension migration renames them (ownerId -> chatId) and their GROUP_EXTENSION_* system messages
    def extension(tok, gid, etype, title, ext_id=None):
        return api.call('POST', '/groupextensions/upsert', tok, body={'extensionId': ext_id, 'ownerType': 'GROUP', 'ownerId': gid, 'type': etype,
                                                                      'title': title, 'settings': {'_class': 'none'}})['id']
    x_quotes = extension(ta, g1, 'QUOTES', 'Zitate')
    extension(ta, g1, 'QUOTES', 'Zitate der Woche', ext_id=x_quotes)
    api.call('POST', '/groupextensions/items/upsert', tb, body={'extensionId': x_quotes, 'itemId': None, 'data': {
        '_class': 'quote', 'text': 'Des goht scho', 'saidByUserId': b, 'saidByName': None, 'saidAt': None, 'context': None}})
    x_gone = extension(tb, g1, 'SHARED_TEXT', 'Liste')
    api.call('DELETE', '/groupextensions/delete', tb, params={'extensionid': x_gone})
    # group 3 is left by everybody: the old server deletes it
    for tok, uid in ((tc, c), (tf, f), (tb, b)):
        members(tok, 'REMOVE_USER', uid, g3)
    # g2: dave leaves (gets no new rows)
    members(td, 'REMOVE_USER', d, g2)
    # Event with its own group, and one without
    ev1 = api.call('POST', '/events/upsert', ta, **dict(zip(('data', 'ctype'), multipart([json_part('request', {
        'eventId': None, 'categoryId': 'sport', 'title': 'Kicken', 'description': 'Ball', 'location': None, 'startDate': NOW + 2 * DAY, 'closeDate': None,
        'invitedUsers': [b], 'visibility': 'INVITED_FRIENDS_ONLY', 'maxUsers': None, 'entryFeeCents': 0, 'groupDeleteDelay': 'NEVER', 'createGroup': True,
        'reminderMinutes': [], 'membersCanAdd': False})]))))
    api.call('POST', '/events/join', tb, body={'eventId': ev1['id']})
    text(tb, ev1['groupId'], 'Bin dabei', group=True)
    ev2 = api.call('POST', '/events/upsert', ta, **dict(zip(('data', 'ctype'), multipart([json_part('request', {
        'eventId': None, 'categoryId': 'food', 'title': 'Pizza', 'description': 'Ohne Gruppe', 'location': None, 'startDate': NOW + 3 * DAY, 'closeDate': None,
        'invitedUsers': [], 'visibility': 'PUBLIC', 'maxUsers': None, 'entryFeeCents': 0, 'groupDeleteDelay': 'NEVER', 'createGroup': False,
        'reminderMinutes': [], 'membersCanAdd': True})]))))

    # ─── Raw edge cases (shapes the old code left behind, or that only old data has) ───
    raw_out = mongo(mc, f"""
const O = (x) => ObjectId(x);
const at = (ms) => ({{epochSeconds: NumberLong(Math.floor(ms / 1000)), nanosecondsOfSecond: NumberInt((ms % 1000) * 1000000)}});
const tpl = db.messages.findOne({{_id: O('{m1}')}});
// Number(): a Long plus a number would be glued together as text
let ver = Number(db.counters.findOne({{_id: 'messages'}}).seq);
const msg = (fields) => {{ ver++; return Object.assign({{}}, tpl, {{_id: new ObjectId(), clientMessageId: null, readers: [], reactions: [], answerId: null, version: NumberLong(ver)}}, fields); }};
const old = Date.now() - 400 * {DAY};
const ghost = new ObjectId();          // a user that never existed / was deleted long ago
const lost = new ObjectId();           // a group that does not exist
const g4 = new ObjectId();             // a deleted group whose member rows stayed
const gtpl = db.groups.findOne({{_id: O('{g1}')}});
db.groups.insertOne(Object.assign({{}}, gtpl, {{_id: g4, name: 'Geloescht', deleted: true}}));
const mtpl = db.groupmembers.findOne({{groupId: O('{g1}')}});
db.groupmembers.insertMany([
  Object.assign({{}}, mtpl, {{_id: new ObjectId(), groupId: g4, userid: O('{a}'), admin: true}}),
  Object.assign({{}}, mtpl, {{_id: new ObjectId(), groupId: g4, userid: O('{c}'), admin: false}}),
]);
// a member row from before the admin flag existed: becomes MEMBER
const noAdmin = Object.assign({{}}, mtpl, {{_id: new ObjectId(), userid: O('{h}')}}); delete noAdmin.admin;
db.groupmembers.insertOne(noAdmin);
const t = Date.now() - 3 * {DAY};
const orphanImg = new ObjectId();
db.messages.insertMany([
  msg({{senderId: O('{a}'), receiverId: O('{a}'), groupMessage: false, content: 'an mich selbst', sendDate: at(t), lastChanged: at(t)}}),
  msg({{senderId: O('{a}'), receiverId: ghost, groupMessage: false, content: 'an niemand', sendDate: at(t), lastChanged: at(t)}}),
  msg({{senderId: O('{a}'), receiverId: lost, groupMessage: true, content: 'in keine Gruppe', sendDate: at(t), lastChanged: at(t)}}),
  msg({{senderId: O('{c}'), receiverId: g4, groupMessage: true, content: 'in der geloeschten', sendDate: at(t), lastChanged: at(t)}}),
  msg({{_id: orphanImg, senderId: O('{c}'), receiverId: g4, groupMessage: true, msgType: 'IMAGE', content: '', sendDate: at(t), lastChanged: at(t)}}),
  // a SYSTEM message with a sender (group and direct)
  msg({{senderId: O('{a}'), receiverId: O('{g1}'), groupMessage: true, msgType: 'SYSTEM', content: '', systemEvent: {{eventType: 'GROUP_NAME_CHANGED', actorId: O('{a}'), targets: [], text: 'Alte Gruppe'}}, sendDate: at(t), lastChanged: at(t)}}),
  msg({{senderId: O('{b}'), receiverId: O('{a}'), groupMessage: false, msgType: 'SYSTEM', content: '', systemEvent: {{eventType: 'FRIENDSHIP_ACCEPTED', actorId: O('{b}'), targets: []}}, sendDate: at(t), lastChanged: at(t)}}),
  // the same sendDate twice: ties go by _id
  msg({{senderId: O('{a}'), receiverId: O('{b}'), groupMessage: false, content: 'gleichzeitig 1', sendDate: at(t + 5), lastChanged: at(t + 5)}}),
  msg({{senderId: O('{b}'), receiverId: O('{a}'), groupMessage: false, content: 'gleichzeitig 2', sendDate: at(t + 5), lastChanged: at(t + 5)}}),
  // P1: a year old, reacted to last: the highest version, but the oldest by age
  msg({{senderId: O('{c}'), receiverId: O('{a}'), groupMessage: false, content: 'uralt', sendDate: at(old), lastChanged: at(Date.now()), reactions: [{{userId: O('{a}'), content: '❤️', reactedAt: at(Date.now())}}]}}),
  // a pair that only ever wrote: dave and erin have no friendship row
  msg({{senderId: O('{d}'), receiverId: O('{e}'), groupMessage: false, content: 'ohne Freundschaft', sendDate: at(t), lastChanged: at(t)}}),
  // without the groupMessage flag at all
  (() => {{ const x = msg({{senderId: O('{a}'), receiverId: O('{b}'), content: 'ohne Flag', sendDate: at(t), lastChanged: at(t)}}); delete x.groupMessage; return x; }})(),
]);
db.counters.updateOne({{_id: 'messages'}}, {{$max: {{seq: NumberLong(ver)}}}});
// A version above the counter (a restore mixed up): the counter must end above it anyway
db.messages.insertOne(msg({{senderId: O('{b}'), receiverId: O('{c}'), groupMessage: false, content: 'ueber dem Zaehler', sendDate: at(t), lastChanged: at(t), version: NumberLong(ver + 1000)}}));
// BLOCKED pair, an unordered ACCEPTED row, an ACCEPTED row with a user that is gone
const lo = (x, y) => (x.toHexString() < y.toHexString() ? [x, y] : [y, x]);
const fr = db.friendships.findOne({{status: 'ACCEPTED'}});
const row = (u1, u2, status) => Object.assign({{}}, fr, {{_id: new ObjectId(), userId1: u1, userId2: u2, requesterId: u1, status: status}});
const [bl1, bl2] = lo(O('{b}'), O('{h}'));
const [hc1, hc2] = lo(O('{h}'), O('{c}'));
const [ag1, ag2] = lo(O('{a}'), ghost);
db.friendships.insertMany([row(bl1, bl2, 'BLOCKED'), row(hc2, hc1, 'ACCEPTED'), row(ag1, ag2, 'ACCEPTED')]);
// alice muted bob (old place of the mute)
const ab = db.friendships.findOne({{userId1: lo(O('{a}'), O('{b}'))[0], userId2: lo(O('{a}'), O('{b}'))[1]}});
db.friendship_settings.updateOne({{friendshipId: ab._id, userId: O('{a}')}}, {{$set: {{muted: true}}}}, {{upsert: true}});
// gina deletes her account the old way: her row, her friendships and her sent messages go
db.users.deleteOne({{_id: O('{g}')}});
db.friendships.deleteMany({{status: 'ACCEPTED', $or: [{{userId1: O('{g}')}}, {{userId2: O('{g}')}}]}});
db.messages.deleteMany({{senderId: O('{g}')}});
// Pins in the old shape: partner id / group id with the group flag
const pin = (id, grp, ts) => ({{chatId: id, group: grp, pinTimePoint: NumberLong(ts)}});
db.users.updateOne({{_id: O('{a}')}}, {{$set: {{'settings.pinnedChats': [
  pin('{b}', false, 1), pin('{g1}', true, 2), pin(g4.toHexString(), true, 3), pin('{g3}', true, 4), pin('{a}', false, 5),
  pin('kaputt', false, 6), pin('{b}', false, 7), pin('{e}', false, 8), pin('{d}', false, 9)]}}}});
db.users.updateOne({{_id: O('{c}')}}, {{$set: {{'settings.pinnedChats': [pin('{g2}', true, 1), pin('{a}', false, 2)]}}}});
// an event whose chat was detached: previousGroupId
db.events.updateOne({{_id: O('{ev2["id"]}')}}, {{$set: {{previousGroupId: O('{g1}')}}}});
print('raw ok ' + orphanImg.toHexString());
""")
    orphan_img = next(l.split()[-1] for l in raw_out.splitlines() if l.startswith('raw ok '))

    # Media: the orphan image file in its old name, and an old name next to a new one (a manual restore)
    with open(os.path.join(media, 'images_messages', f'group_image_{orphan_img}_message.png'), 'wb') as fh:
        fh.write(png(9))
    with open(os.path.join(media, 'images_messages', f'{img_dm}.png'), 'wb') as fh:
        fh.write(b'NEW-NAME-WINS' + png(5))

    # ─── Volume: generated old documents, production size or larger ───
    if volume > 0:
        mongo(mc, f"""
const N = {volume};
const at = (ms) => ({{epochSeconds: NumberLong(Math.floor(ms / 1000)), nanosecondsOfSecond: NumberInt((ms % 1000) * 1000000)}});
const utpl = db.users.findOne({{username: 'bob'}});
const users = [];
for (let i = 0; i < 300; i++) users.push(Object.assign({{}}, utpl, {{_id: new ObjectId(), username: 'vol' + i, email: 'vol' + i + '@test.local'}}));
db.users.insertMany(users);
const ids = users.map(u => u._id);
const fr = db.friendships.findOne({{status: 'ACCEPTED'}});
const pairs = [];
const seen = new Set();
while (pairs.length < 600) {{
  let x = ids[Math.floor(Math.random() * ids.length)], y = ids[Math.floor(Math.random() * ids.length)];
  if (x.equals(y)) continue;
  if (x.toHexString() > y.toHexString()) [x, y] = [y, x];
  const k = x.toHexString() + y.toHexString();
  if (seen.has(k)) continue;
  seen.add(k); pairs.push([x, y]);
}}
db.friendships.insertMany(pairs.slice(0, 500).map(([x, y]) => Object.assign({{}}, fr, {{_id: new ObjectId(), userId1: x, userId2: y, requesterId: x, status: 'ACCEPTED'}})));
const gtpl = db.groups.findOne({{deleted: false}});
const mtpl = db.groupmembers.findOne();
const groups = [];
for (let i = 0; i < 40; i++) {{
  const gid = new ObjectId();
  const mem = [];
  while (mem.length < 8) {{ const u = ids[Math.floor(Math.random() * ids.length)]; if (!mem.some(m => m.equals(u))) mem.push(u); }}
  groups.push([gid, mem]);
  db.groups.insertOne(Object.assign({{}}, gtpl, {{_id: gid, name: 'Volumen ' + i, deleted: i % 10 === 9}}));
  db.groupmembers.insertMany(mem.map((u, k) => Object.assign({{}}, mtpl, {{_id: new ObjectId(), groupId: gid, userid: u, admin: k === 0, color: k}})));
}}
const tpl = db.messages.findOne({{msgType: 'TEXT', groupMessage: false}});
let ver = Number(db.counters.findOne({{_id: 'messages'}}).seq);
const perm = Array.from({{length: N}}, (_, i) => i);
for (let i = N - 1; i > 0; i--) {{ const j = Math.floor(Math.random() * (i + 1)); [perm[i], perm[j]] = [perm[j], perm[i]]; }}
const start = Date.now() - 730 * {DAY};
let batch = [];
for (let i = 0; i < N; i++) {{
  const r = Math.random();
  let s, rcv, grp;
  if (r < 0.7) {{ const [x, y] = pairs[Math.floor(Math.random() * pairs.length)]; [s, rcv] = Math.random() < 0.5 ? [x, y] : [y, x]; grp = false; }}
  else {{ const [gid, mem] = groups[Math.floor(Math.random() * groups.length)]; s = mem[Math.floor(Math.random() * mem.length)]; rcv = gid; grp = true; }}
  const sent = start + Math.floor(Math.random() * 730) * {DAY} + (i % 7 === 0 ? 0 : Math.floor(Math.random() * {DAY}));
  batch.push(Object.assign({{}}, tpl, {{_id: new ObjectId(), senderId: s, receiverId: rcv, groupMessage: grp, content: 'v' + i, clientMessageId: null,
    sendDate: at(sent), lastChanged: at(sent), version: NumberLong(ver + 1 + perm[i]), readers: [], reactions: [], deleted: i % 50 === 0, answerId: null}}));
  if (i % 50 === 0) batch[batch.length - 1].content = '';
  if (batch.length === 10000) {{ db.messages.insertMany(batch, {{ordered: false}}); batch = []; }}
}}
if (batch.length) db.messages.insertMany(batch, {{ordered: false}});
db.counters.updateOne({{_id: 'messages'}}, {{$max: {{seq: NumberLong(ver + N)}}}});
print('volume ok');
""")

    # ─── The expectation, by the old rules, from the old documents ───
    old = read_old(mc)
    files = {d: sorted(os.listdir(os.path.join(media, d))) for d in ('images_messages', 'audio_messages')}
    expected = expectation(old, files)
    expected['accounts'] = {'alice': a, 'bob': b, 'carol': c, 'dave': d, 'erin': e, 'frank': f, 'hank': h}
    expected['ids'] = {'g1': g1, 'g2': g2, 'g3': g3, 'ev1': ev1['id'], 'ev1_group': ev1['groupId'], 'ev2': ev2['id'], 'img_dm': img_dm, 'img_g': img_g,
                       'au_dm': au_dm, 'au_g': au_g, 'poll': poll['messageId'], 'orphan_img': orphan_img, 'x_quotes': x_quotes, 'x_gone': x_gone}
    with open(out_path, 'w') as fh:
        json.dump(expected, fh)
    print(f'seeded: {len(old["messages"])} messages, {len(old["users"])} users, {len(old["groups"])} groups, {expected["orphans"]} orphans expected')


def read_old(mc):
    return mongo_json(mc, """
const s = (x) => x == null ? null : (x.toHexString ? x.toHexString() : String(x));
const es = (d) => d ? [Number(d.epochSeconds), Number(d.nanosecondsOfSecond)] : null;
return {
  users: db.users.find({}, {_id: 1}).toArray().map(u => s(u._id)),
  groups: db.groups.find({}, {_id: 1, deleted: 1}).toArray().map(x => [s(x._id), x.deleted === true]),
  members: db.groupmembers.find().toArray().map(m => [s(m.groupId), s(m.userid), m.admin === true]),
  friendships: db.friendships.find().toArray().map(f => [s(f._id), s(f.userId1), s(f.userId2), f.status]),
  mutes: db.friendship_settings.find({muted: true}).toArray().map(x => [s(x.friendshipId), s(x.userId)]),
  messages: db.messages.find({}, {senderId: 1, receiverId: 1, groupMessage: 1, msgType: 1, sendDate: 1, deleted: 1}).toArray()
    .map(m => [s(m._id), s(m.senderId), s(m.receiverId), m.groupMessage === undefined ? null : m.groupMessage, m.msgType, es(m.sendDate), m.deleted === true]),
  pins: db.users.find({'settings.pinnedChats.0': {$exists: true}}, {'settings.pinnedChats': 1}).toArray()
    .map(u => [s(u._id), u.settings.pinnedChats.map(p => [p.chatId, 'group' in p ? p.group : 'missing', Number(p.pinTimePoint)])]),
  events: db.events.find().toArray().map(e => [s(e._id), s(e.groupId), s(e.previousGroupId)]),
  counter: Number((db.counters.findOne({_id: 'messages'}) || {seq: 0}).seq),
  extensions: db.getCollectionNames().includes('group_extensions')
    ? db.group_extensions.find().toArray().map(x => [s(x._id), s(x.ownerId), x.deleted === true]) : [],
  extension_codes: db.messages.find({'systemEvent.eventType': {$in: ['GROUP_EXTENSION_CREATED', 'GROUP_EXTENSION_RENAMED', 'GROUP_EXTENSION_DELETED']}}, {_id: 1})
    .toArray().map(m => s(m._id)),
};""")


# ─── prep: a restored copy of real data instead of the seed ───────────────────

def prep(mc, media, out_path):
    state = mongo_json(mc, """return {marker: db.migrations.countDocuments({_id: 'chat_based_v1'}), chats: db.chats.countDocuments(),
      users: db.users.countDocuments(), messages: db.messages.countDocuments(), groups: db.groups.countDocuments()};""")
    if state['marker'] or state['chats']:
        raise SystemExit(f'the copy is already migrated (marker or chats exist), take the dump before the update: {state}')
    if not state['users'] or not state['messages']:
        raise SystemExit(f'the copy looks empty (wrong database in the dump?): {state}')
    # Real people's data: the test server must not mail them or push to their devices. The username
    # "testaccount" is freed, so the test server creates its own with the known password.
    mongo(mc, """
db.users.updateMany({}, [{$set: {email: {$concat: [{$toString: '$_id'}, '@test.invalid']}}}]);
db.users.updateMany({username: 'testaccount'}, {$set: {username: 'testaccount-of-the-copy'}});
db.firebasetokens.drop(); db.apnstokens.drop();""")
    old = read_old(mc)
    names = dict(mongo_json(mc, "return db.users.find({}, {username: 1}).toArray().map(u => [u._id.toHexString(), u.username]);"))

    def pick(visible):
        # API users: the three biggest that still sync in reasonable time, three spread over the rest
        ranked = sorted((u for u in visible if u in names), key=lambda u: (-len(visible[u]), u))
        big = [u for u in ranked if len(visible[u]) <= 20_000][:3]
        rest = [u for u in ranked if u not in big and len(visible[u]) <= 20_000]
        return set(big + rest[::max(1, len(rest) // 3)][:3])
    files = {d: sorted(os.listdir(os.path.join(media, d))) for d in ('images_messages', 'audio_messages')}
    expected = expectation(old, files, pick)
    expected['api_users'] = {u: names[u] for u in expected['visible_sample']}
    with open(out_path, 'w') as fh:
        json.dump(expected, fh)
    print(f'copy: {len(old["messages"])} messages, {len(old["users"])} users, {len(old["groups"])} groups, '
          f'{expected["orphans"]} orphans expected, {sum(len(v) for v in files.values())} media files; API users: {len(expected["api_users"])}')


def pair_key(x, y):
    return f'{min(x, y)}:{max(x, y)}'


def expectation(old, files, pick=None):
    users = set(old['users'])
    live_groups = {g for g, deleted in old['groups'] if not deleted}
    all_groups = {g for g, _ in old['groups']}
    # DIRECT pairs: ACCEPTED and BLOCKED rows, and every pair that wrote; both users exist, not oneself
    pairs = set()
    for _, u1, u2, status in old['friendships']:
        if status in ('ACCEPTED', 'BLOCKED') and u1 != u2 and u1 in users and u2 in users:
            pairs.add(pair_key(u1, u2))
    chat_of, orphans = {}, set()
    for mid, sender, receiver, grp, mtype, sent, deleted in old['messages']:
        if grp is True:
            chat_of[mid] = receiver
            if receiver not in live_groups:
                orphans.add(mid)
        elif grp is False and sender != receiver and sender in users and receiver in users:
            pairs.add(pair_key(sender, receiver))
            chat_of[mid] = 'D:' + pair_key(sender, receiver)
        else:
            orphans.add(mid)
    survivors = [m for m in old['messages'] if m[0] not in orphans]
    # Like the Mongo sort: a missing sendDate comes first
    order = [m[0] for m in sorted(survivors, key=lambda m: ((1, *m[5]) if m[5] else (0, 0, 0), m[0]))]
    # Visible per user by the OLD rules: direct = sender or receiver, group = current member of a live group
    members_of = {}
    for gid, uid, admin in old['members']:
        members_of.setdefault(gid, set()).add(uid)
    visible = {}
    for mid, sender, receiver, grp, *_ in survivors:
        viewers = members_of.get(receiver, set()) if grp else {sender, receiver}
        for u in viewers:
            visible.setdefault(u, []).append(mid)
    friend_by_id = {fid: (u1, u2) for fid, u1, u2, _ in old['friendships']}
    mutes = sorted({f'{pair_key(*friend_by_id[fid])}|{uid}' for fid, uid in old['mutes'] if fid in friend_by_id})
    # Pins: partner -> its DIRECT chat, group -> itself if live and a member; others dropped; first of duplicates kept
    pins = {}

    def valid(cid):
        return isinstance(cid, str) and len(cid) == 24 and all(ch in '0123456789abcdefABCDEF' for ch in cid)

    def as_is(cid):
        # A pin without the group flag is already in the new shape and stays as it is
        return (cid.lower() if cid.lower() in all_groups else '?' + cid.lower()) if valid(cid) else None
    for uid, plist in old['pins']:
        if all(grp == 'missing' for _, grp, _ in plist):
            pins[uid] = [(as_is(cid), ts) for cid, grp, ts in plist]
            continue
        out = []
        for cid, grp, ts in plist:
            if grp == 'missing':
                key = as_is(cid)
                if key not in [k for k, _ in out]:
                    out.append((key, ts))
                continue
            if not valid(cid):
                continue
            cid = cid.lower()
            if grp is True:
                key = cid if cid in live_groups and uid in members_of.get(cid, set()) else None
            else:
                key = 'D:' + pair_key(uid, cid) if cid != uid and pair_key(uid, cid) in pairs else None
            if key and key not in [k for k, _ in out]:
                out.append((key, ts))
        pins[uid] = out
    old_name = __import__('re').compile(r'(?:group|user)_(?:image|audio)_([0-9a-f]{24})_message\.(\w+)')
    media = {}
    for d, names in files.items():
        out = set()
        for n in names:
            m = old_name.fullmatch(n)
            out.add(f'{m.group(1)}.{m.group(2)}' if m else n)
        media[d] = sorted(x for x in out if x.split('.')[0] not in orphans)
    return {
        'orphans': len(orphans),
        'orphan_ids': sorted(orphans) if len(orphans) < 5000 else [],
        'messages_before': len(old['messages']),
        'groups_before': len(old['groups']),
        'members_before': len(old['members']),
        'pairs': sorted(pairs),
        'chat_of': chat_of if len(chat_of) < 50_000 else {},
        'chat_hash': hashlib.sha1(json.dumps(sorted((k, v) for k, v in chat_of.items() if k not in orphans)).encode()).hexdigest(),
        'order_hash': hashlib.sha1(json.dumps(order).encode()).hexdigest(),
        'survivors': len(order),
        'visible_hash': {u: hashlib.sha1(json.dumps(sorted(v)).encode()).hexdigest() for u, v in visible.items()},
        # The users whose messages the API check syncs in full
        'visible_sample': {u: sorted(visible[u]) for u in (pick(visible) if pick else [u for u, v in visible.items() if len(v) < 3000])},
        'admins': sorted(f'{g}|{u}' for g, u, admin in old['members'] if admin),
        'mutes': mutes,
        'pins': {u: [[k, ts] for k, ts in p] for u, p in pins.items()},
        'events': {eid: [g, p] for eid, g, p in old['events']},
        'counter_before': old['counter'],
        'media': media,
        'all_groups': sorted(all_groups),
        'live_groups': sorted(live_groups),
        # Chat extension migration: every extension keeps its id with chatId = the old ownerId
        'extensions': {x: owner for x, owner, _ in old.get('extensions', [])},
        'extension_codes': sorted(m for m in old.get('extension_codes', []) if m not in orphans),
    }


# ─── snap: the migrated state, generated ids normalised ───────────────────────

SNAP_JS = """
const s = (x) => x == null ? null : (x.toHexString ? x.toHexString() : String(x));
const key = {};
db.chats.find().forEach(c => { key[s(c._id)] = c.type === 'DIRECT' ? 'D:' + c.pairKey : s(c._id); });
const k = (id) => id == null ? null : (key[s(id)] || ('?' + s(id)));
const idx = (c) => db.getCollection(c).getIndexes().map(i => i.name).sort();
const marker = db.migrations.findOne({_id: 'chat_based_v1'}) || {};
return {
  chats: db.chats.find().toArray().map(c => [k(c._id), c.type, c.deleted === true, c.historyVisibility, Number(c.membershipVersion), c._class, c.pairKey || null]).sort(),
  members: db.chatmembers.find().toArray().map(m => [k(m.chatId), s(m.userId), m.role, m.muted === true, Number(m.joinedAtVersion || 0), m._class]).sort(),
  messages: db.messages.find({}, {chatId: 1, senderId: 1, legacySenderId: 1, createdVersion: 1, version: 1, deleted: 1, receiverId: 1, groupMessage: 1}).toArray()
    .map(m => [s(m._id), k(m.chatId), s(m.senderId), s(m.legacySenderId), Number(m.createdVersion), Number(m.version), m.deleted === true]).sort(),
  counter: Number((db.counters.findOne({_id: 'messages'}) || {}).seq),
  pins: db.users.find({'settings.pinnedChats.0': {$exists: true}}).toArray().map(u => [s(u._id), u.settings.pinnedChats.map(p => [k(ObjectId.isValid(p.chatId) ? ObjectId(p.chatId) : null), Number(p.pinTimePoint), Object.keys(p).sort()])]).sort(),
  events: db.events.find().toArray().map(e => [s(e._id), k(e.chatId), k(e.previousChatId), 'groupId' in e, 'previousGroupId' in e]).sort(),
  marker: [marker.step, marker.done, marker.before ? Object.fromEntries(Object.entries(marker.before).map(([k, v]) => [k, Number(v)])) : null, Number(marker.orphans)],
  old_collections: ['groups', 'groupmembers', 'group_extensions'].filter(c => db.getCollectionNames().includes(c)),
  indexes: {chats: idx('chats'), chatmembers: idx('chatmembers'), messages: idx('messages'), chat_extensions: idx('chat_extensions')},
  extensions: db.chat_extensions.find().toArray().map(x => [s(x._id), k(x.chatId), 'ownerId' in x || 'ownerType' in x, x._class, x.deleted === true]).sort(),
  extension_codes: db.messages.find({'systemEvent.eventType': /EXTENSION_/}).toArray().map(m => [s(m._id), m.systemEvent.eventType, Number(m.version)]).sort(),
  extension_marker: (() => { const m = db.migrations.findOne({_id: 'chat_extensions_v1'}) || {}; return [m.done === true, Number(m.versionBase)]; })(),
  extension_logs: db.logs.countDocuments({logType: /^GROUP_EXTENSION_/}),
};"""


def snapshot(mc, media):
    snap = mongo_json(mc, SNAP_JS)
    snap['files'] = {d: sorted(os.listdir(os.path.join(media, d))) for d in ('images_messages', 'audio_messages')}
    return snap


def snap(mc, media, out_path):
    with open(out_path, 'w') as fh:
        json.dump(snapshot(mc, media), fh)


def same(path_a, path_b, label, ignore=()):
    with open(path_a) as fa, open(path_b) as fb:
        x, y = json.load(fa), json.load(fb)
    for path in ignore:
        *parents, last = path.split('.')
        for snap_ in (x, y):
            for p in parents:
                snap_ = snap_.get(p, {})
            snap_.pop(last, None)
    for section in sorted(set(x) | set(y)):
        if x.get(section) != y.get(section):
            xa, ya = x.get(section), y.get(section)
            diff = ''
            if isinstance(xa, list) and isinstance(ya, list):
                sa, sb = {json.dumps(i) for i in xa}, {json.dumps(i) for i in ya}
                diff = f' only first: {list(sa - sb)[:3]} only second: {list(sb - sa)[:3]}'
            check(False, f'{label}: {section} differs{diff or f": {str(xa)[:200]} vs {str(ya)[:200]}"}')
        else:
            check(True, f'{label}: {section} equal')
    finish()


# ─── check: the migrated data against the expectation, then the new API on it ─

def check_all(port, mc, media, password, exp_path):
    with open(exp_path) as fh:
        exp = json.load(fh)
    s = snapshot(mc, media)
    # seed: the hand-made data with its named cases; prep (a copy of real data): only the general checks
    seeded = 'ids' in exp
    acc, ids = exp.get('accounts', {}), exp.get('ids', {})

    # Marker and counts
    marker_step, done, before, orphans = s['marker']
    check(done is True and marker_step == 12, f'marker: done after all 12 steps: {s["marker"][:2]}')
    check(orphans == exp['orphans'], f'orphans: the marker counts exactly the expected ones: {orphans} vs {exp["orphans"]}')
    check(before == {'groups': exp['groups_before'], 'groupMembers': exp['members_before'], 'messages': exp['messages_before']},
          f'marker: counts before = the old collections: {before}')
    check(len(s['messages']) == exp['messages_before'] - exp['orphans'], f'messages after = before - orphans: {len(s["messages"])}')
    check(s['old_collections'] == [], f'groups, groupmembers and group_extensions are gone (renamed): {s["old_collections"]}')

    # Chat extension migration (docs/CHAT_EXTENSIONS_PLAN.md)
    ext_done, version_base = s['extension_marker']
    check(ext_done is True, f'chat extension marker: done: {s["extension_marker"]}')
    got_ext = {x: chat for x, chat, _, _, _ in s['extensions']}
    check(got_ext == exp['extensions'], f'chat extensions: every old extension kept its id, chatId = the old ownerId: {len(got_ext)} vs {len(exp["extensions"])}')
    check(not any(stale or cls != 'chatextension' for _, _, stale, cls, _ in s['extensions']),
          'chat extensions: no ownerId / ownerType left, type alias chatextension')
    codes = s['extension_codes']
    top_created = max([m[4] for m in s['messages']] + [0])
    check(sorted(m for m, _, _ in codes) == exp['extension_codes'] and all(code.startswith('CHAT_EXTENSION_') for _, code, _ in codes),
          f'chat extensions: every GROUP_EXTENSION_* system message is now CHAT_EXTENSION_*: {len(codes)} vs {len(exp["extension_codes"])}')
    check(sorted(v for _, _, v in codes) == list(range(version_base + 1, version_base + 1 + len(codes))) and version_base >= top_created
          and s['counter'] >= version_base + len(codes), f'chat extensions: renamed system messages got new versions above every other row, counter past them')
    check(s['extension_logs'] == 0, f'chat extensions: no GROUP_EXTENSION_* log rows left: {s["extension_logs"]}')
    if seeded:
        check(ids['x_quotes'] in got_ext and ids['x_gone'] in got_ext and len(codes) >= 3, f'chat extensions: the seeded ones are there with their system messages ({len(codes)})')

    # Chats: every group keeps its id, one DIRECT chat per expected pair, nothing else
    groups = sorted(c[0] for c in s['chats'] if c[1] == 'GROUP')
    directs = sorted(c[0][2:] for c in s['chats'] if c[1] == 'DIRECT')
    check(groups == exp['all_groups'], f'every group is a GROUP chat with the same id: {len(groups)} vs {len(exp["all_groups"])}')
    check(directs == exp['pairs'], f'DIRECT chats = ACCEPTED/BLOCKED pairs + pairs that wrote, both users alive: {len(directs)} vs {len(exp["pairs"])}; '
          f'missing {sorted(set(exp["pairs"]) - set(directs))[:3]} extra {sorted(set(directs) - set(exp["pairs"]))[:3]}')
    deleted_groups = sorted(c[0] for c in s['chats'] if c[1] == 'GROUP' and c[2])
    check(deleted_groups == sorted(set(exp['all_groups']) - set(exp['live_groups'])), 'deleted groups stay deleted chats')
    check(all(c[5] == 'chat' and c[3] == ('SINCE_JOIN' if c[1] == 'GROUP' else 'FULL') for c in s['chats']),
          'every migrated chat: GROUP SINCE_JOIN (whoever is added later sees only from the join, user 2026-12-05), DIRECT FULL, _class chat')
    check(all(c[6] is None for c in s['chats'] if c[1] == 'GROUP'), 'GROUP chats have no pairKey')

    # Members
    by_chat = {}
    for chat, uid, role, muted, jav, cls in s['members']:
        by_chat.setdefault(chat, []).append((uid, role, muted))
    check(all(len(by_chat.get('D:' + p, [])) == 2 for p in exp['pairs']), 'every DIRECT chat has exactly its two users')
    check(all(sorted(u for u, _, _ in by_chat.get('D:' + p, [])) == sorted(p.split(':')) for p in exp['pairs']), 'DIRECT members are the pair')
    admins = sorted(f'{chat}|{uid}' for chat, uid, role, *_ in s['members'] if role == 'ADMIN')
    check(admins == exp['admins'], f'ADMIN exactly where admin was true (false and missing -> MEMBER): {len(admins)} vs {len(exp["admins"])}')
    group_member_rows = sum(1 for m in s['members'] if not m[0].startswith('D:'))
    check(group_member_rows == exp['members_before'], f'every group member row kept: {group_member_rows}')
    mutes = sorted(f'{chat[2:]}|{uid}' for chat, uid, role, muted, *_ in s['members'] if muted)
    check(mutes == exp['mutes'], f'the mute moved from the friendship setting to the DIRECT member: {mutes} vs {exp["mutes"]}')
    check(all(m[5] == 'chatmember' for m in s['members']), 'member rows: _class chatmember')
    check(all(m[4] == 0 for m in s['members']), 'every migrated member: joinedAtVersion 0, so today\'s members keep the whole history')

    # Messages: chat, createdVersion by age, counter, SYSTEM senders
    chat_of = {m[0]: m[1] for m in s['messages']}
    got_hash = hashlib.sha1(json.dumps(sorted(chat_of.items())).encode()).hexdigest()
    check(got_hash == exp['chat_hash'], 'every message is in the chat the old fields named (group id, or the DIRECT chat of sender and receiver)')
    if exp['chat_of']:
        wrong = [mid for mid, c in chat_of.items() if exp['chat_of'].get(mid) != c]
        check(not wrong, f'chat per message: {wrong[:3]}')
    if exp['orphan_ids']:
        check(not (set(exp['orphan_ids']) & set(chat_of)), 'no orphan survived')
    by_created = [m[0] for m in sorted(s['messages'], key=lambda m: m[4])]
    created = sorted(m[4] for m in s['messages'])
    check(created == list(range(1, len(created) + 1)), f'createdVersion is 1..N without gaps or doubles: {created[:3]}..{created[-3:]}')
    check(hashlib.sha1(json.dumps(by_created).encode()).hexdigest() == exp['order_hash'], 'createdVersion follows sendDate, ties by _id (P1: a late reaction does not make a message young)')
    check(s['counter'] >= max([len(created)] + [m[5] for m in s['messages']]) and s['counter'] >= exp['counter_before'],
          f'message counter above every createdVersion and version: {s["counter"]}')
    system = [m for m in s['messages'] if m[3] is not None]
    check((system or not seeded) and all(m[2] is None for m in system), f'SYSTEM messages: senderId null, old sender in legacySenderId ({len(system)})')

    # Pins, events, media, indexes
    pins = {u: [[k, ts] for k, ts, _ in p] for u, p in s['pins']}
    for u, p in exp['pins'].items():
        check(pins.get(u, []) == p, f'pins of {u}: {pins.get(u)} vs {p}')
    check(all(keys == ['chatId', 'pinTimePoint'] for _, p in s['pins'] for _, _, keys in p), 'pins: no group flag left')
    events = {eid: [c, pc] for eid, c, pc, has_g, has_pg in s['events']}
    check(all(events.get(eid) == v for eid, v in exp['events'].items()), f'events: groupId -> chatId, previousGroupId -> previousChatId: {events} vs {exp["events"]}')
    check(not any(has_g or has_pg for *_, has_g, has_pg in s['events']), 'events: no old field names left')
    check(s['files'] == exp['media'], f'media: old names renamed, orphan files gone, the newer of two names kept: '
          f'{ {d: sorted(set(s["files"][d]) ^ set(exp["media"][d]))[:4] for d in exp["media"]} }')
    if seeded:
        with open(os.path.join(media, 'images_messages', f'{ids["img_dm"]}.png'), 'rb') as fh:
            check(fh.read().startswith(b'NEW-NAME-WINS'), 'media: with both names on disk, the new name is kept and the old one dropped')
    check('pairKey_unique_idx' in s['indexes']['chats'] and 'chatId_userId_idx' in s['indexes']['chatmembers']
          and 'chatId_createdVersion_idx' in s['indexes']['messages'] and 'receiverId_version_idx' not in s['indexes']['messages'],
          f'indexes of the new model, old message indexes gone: {s["indexes"]}')
    old_member_idx = [i for i in s['indexes']['chatmembers'] if 'userid' in i or 'groupId' in i]
    check(not old_member_idx, f'no old member index left: {old_member_idx}')

    # Visible messages per user: old rules (expectation) = new rules (membership of the migrated chats)
    members_of = {}
    for chat, uid, *_ in s['members']:
        members_of.setdefault(chat, set()).add(uid)
    live = {c[0] for c in s['chats'] if not c[2]}
    # The rule of the server (ChatAccess.canSee): FULL, or created after the member's join version
    full = {c[0] for c in s['chats'] if c[3] == 'FULL'}
    join_of = {(m[0], m[1]): m[4] for m in s['members']}
    visible = {}
    for mid, chat, _, _, created, *_ in s['messages']:
        if chat in live:
            for u in members_of.get(chat, ()):
                if chat in full or created > join_of[(chat, u)]:
                    visible.setdefault(u, []).append(mid)
    new_hash = {u: hashlib.sha1(json.dumps(sorted(v)).encode()).hexdigest() for u, v in visible.items()}
    differ = [u for u in set(new_hash) | set(exp['visible_hash']) if new_hash.get(u) != exp['visible_hash'].get(u)]
    check(not differ, f'every user sees exactly the messages they saw before, minus orphans ({len(exp["visible_hash"])} users): differ for {differ[:3]}')

    # ─── The new API on the migrated data ───
    api = Api(port)

    def login(name):
        b = api.call('POST', '/auth/login', body={'username': name, 'password': password, 'deviceName': f'{name} new - androidId: n{name}', 'deviceType': 'ANDROID'})
        return b['accessToken']

    if seeded:
        names = {'alice': 'testaccount', 'bob': 'bob', 'carol': 'carol', 'dave': 'dave', 'erin': 'erin', 'frank': 'frank', 'hank': 'hank'}
        uid_of = acc
    else:
        # Real users of the copy: they get the password of the test server's own testaccount
        uid_of = {f'user{i + 1}': u for i, u in enumerate(sorted(exp['api_users']))}
        names = {label: exp['api_users'][u] for label, u in uid_of.items()}
        mongo(mc, f"""const h = db.users.findOne({{username: 'testaccount'}}).hashedPassword;
db.users.updateMany({{_id: {{$in: {json.dumps(list(uid_of.values()))}.map(x => ObjectId(x))}}}}, {{$set: {{hashedPassword: h}}}});""")
    tokens = {k: login(v) for k, v in names.items()}
    if seeded:
        ext_sync = api.call('POST', '/chatextensions/sync', tokens['alice'], body=[], params={'page': 0, 'page_size': 100})
        xq = next((x for x in ext_sync['updatedExtensions'] if x['id'] == ids['x_quotes']), {})
        check(xq.get('chatId') == ids['g1'] and xq.get('title') == 'Zitate der Woche' and len(xq.get('items', [])) == 1 and 'ownerId' not in xq,
              f'/chatextensions/sync on migrated data: the old group extension with chatId: {str(xq)[:160]}')
        check(ids['x_gone'] not in {x['id'] for x in ext_sync['updatedExtensions']}, '/chatextensions/sync on migrated data: the deleted one stays out')
    top = max([m[4] for m in s['messages']] + [0])
    for who, tok in tokens.items():
        rows, since = {}, 0
        for _ in range(1000):
            body = api.call('GET', '/messages/sync', tok, params={'since': since, 'page_size': 1000})
            for m in body['updatedMessages']:
                rows[m['messageId']] = m
            since = body['newVersion']
            if not body['moreMessages']:
                break
        want = exp['visible_sample'].get(uid_of[who], [])
        check(sorted(rows) == want, f'{who}: /messages/sync from 0 hands out exactly the messages {who} saw before ({len(rows)} vs {len(want)}); '
              f'missing {sorted(set(want) - set(rows))[:2]} extra {sorted(set(rows) - set(want))[:2]}')
        chats = api.call('POST', '/chats/sync', tok, body=[])
        got_chats = {c['id'] for c in chats['updatedChats']}
        check(all(m['chatId'] in got_chats for m in rows.values()), f'{who}: /chats/sync has every chat of the synced messages ({len(got_chats)} chats)')
        initial = api.call('GET', '/messages/initial', tok)
        check(isinstance(initial.get('cursor'), int) and all(not m['deleted'] for m in initial['messages'])
              and {m['messageId'] for m in initial['messages']} <= set(rows), f'{who}: initial load answers, no tombstones, only own messages')
        check(all(m.get('senderId') is None for m in rows.values() if m.get('msgType') == 'SYSTEM'), f'{who}: SYSTEM messages without sender')
        # Backfill of the user's biggest chat: by age, every message that is not deleted
        sizes = {}
        for m in rows.values():
            sizes[m['chatId']] = sizes.get(m['chatId'], 0) + 1
        if sizes:
            biggest = max(sizes, key=lambda c: (sizes[c], c))
            seen, before_v = [], None
            for _ in range(1000):
                page = api.call('GET', f'/chats/{biggest}/messages', tok, params={'limit': 200} | ({'beforeVersion': before_v} if before_v else {}))
                if not page:
                    break
                seen += page
                before_v = page[-1]['createdVersion']
            versions = [m['createdVersion'] for m in seen]
            want_live = {mid for mid, m in rows.items() if m['chatId'] == biggest and not m['deleted']}
            check(versions == sorted(versions, reverse=True) and len(versions) == len(set(versions)) and {m['messageId'] for m in seen} == want_live,
                  f'{who}: backfill of the biggest chat, newest first, every message not deleted ({len(seen)} vs {len(want_live)})')
    if not seeded:
        # After every sync: a new message would be an extra row for the users synced later
        for who, tok in tokens.items():
            # Writing works in a migrated chat: the first chat that takes a message (a DIRECT chat
            # with an ex-friend refuses, so does an expired event group)
            answers = []
            for chat in api.call('POST', '/chats/sync', tok, body=[])['updatedChats']:
                code, sent = api.try_call('POST', '/messages/send/text', tok, body={'messageId': None, 'chatId': chat['id'], 'msgType': 'TEXT',
                                                                                    'content': 'Nach der Migration', 'answerId': None, 'clientMessageId': str(uuid.uuid4())})
                answers.append(code)
                if code == 200:
                    check(sent['createdVersion'] > top and sent['createdVersion'] == sent['version'],
                          f'{who}: send into a migrated {chat["type"]} chat: createdVersion above every migrated one ({sent["createdVersion"]} > {top})')
                    break
            check(not answers or answers[-1] == 200 and all(c in (200, 400, 403, 404) for c in answers), f'{who}: a send into one of the own chats works: {answers[:10]}')
        finish()

    alice = tokens['alice']
    g1 = ids['g1']
    page, before_v, seen = None, None, []
    for _ in range(100):
        params = {'limit': 50} | ({'beforeVersion': before_v} if before_v else {})
        page = api.call('GET', f'/chats/{g1}/messages', alice, params=params)
        if not page:
            break
        seen += page
        before_v = page[-1]['createdVersion']
    versions = [m['createdVersion'] for m in seen]
    check(versions == sorted(versions, reverse=True) and len(versions) == len(set(versions)), f'backfill of a migrated group: newest first by createdVersion ({len(versions)})')
    want_g1 = [mid for mid in exp['visible_sample'].get(acc['alice'], []) if chat_of.get(mid) == g1]
    want_live = {mid for mid in want_g1 if not next(m for m in s['messages'] if m[0] == mid)[6]}
    check({m['messageId'] for m in seen} == want_live, f'backfill: every non-deleted message of the group ({len(seen)} vs {len(want_live)})')

    bob = tokens['bob']
    for kind, mid, path in (('image', ids['img_dm'], 'images'), ('image', ids['img_g'], 'images'), ('voice', ids['au_g'], 'audios')):
        code, data = request(port, 'GET', f'/messages/{path}/{mid}', bob)
        check(code == 200 and len(data) > 0, f'migrated {kind} message {mid}: the file is found under its new name: {code}')
    code, data = request(port, 'GET', f'/messages/audios/{ids["au_dm"]}', tokens['alice'])
    check(code == 200 and data[:4] == M4A[:4], f'migrated DIRECT voice message plays: {code}')

    # The client knows a chat by its id: DIRECT keys of the expectation -> chat ids of alice's chat sync
    id_of = {}
    for c in api.call('POST', '/chats/sync', alice, body=[])['updatedChats']:
        id_of['D:' + pair_key(*[m['userId'] for m in c['members']]) if c['type'] == 'DIRECT' else c['id']] = c['id']
    ab_id = id_of.get('D:' + pair_key(acc['alice'], acc['bob']))
    for chat_id, label in ((ab_id, 'DIRECT'), (g1, 'GROUP')):
        sent = api.call('POST', '/messages/send/text', alice, body={'messageId': None, 'chatId': chat_id, 'msgType': 'TEXT', 'content': 'Nach der Migration',
                                                                     'answerId': None, 'clientMessageId': str(uuid.uuid4())})
        check(sent['createdVersion'] > top and sent['createdVersion'] == sent['version'], f'send into a migrated {label} chat: createdVersion above every migrated one ({sent["createdVersion"]} > {top})')
    code, _ = api.try_call('POST', '/messages/send/text', tokens['erin'], body={'messageId': None, 'chatId': g1, 'msgType': 'TEXT', 'content': 'x', 'answerId': None,
                                                                              'clientMessageId': str(uuid.uuid4())})
    check(code in (403, 404), f'erin (no member) can not write into a migrated group: {code}')
    pins = api.call('POST', '/users/sync', alice, body=[])
    self_row = next((u for u in pins['updatedUsers'] if u['id'] == acc['alice']), {})
    pinned = [p['chatId'] for p in (self_row.get('settings') or {}).get('pinnedChats', [])]
    want = [id_of.get(k) for k, _ in exp['pins'].get(acc['alice'], [])]
    check(pinned == want and len(want) == 3, f'alice\'s pins answer the migrated chat ids (partner, group, partner; the rest dropped): {pinned} vs {want}')

    # Added to a migrated group after the update: nothing from before the join, by no way (user 2026-12-05)
    dave = tokens['dave']
    before_join = {m['messageId'] for m in api.call('GET', f'/chats/{g1}/messages', alice, params={'limit': 200})}
    api.call('POST', '/chats/changemembers', alice, body={'action': 'ADD_USER', 'chatId': g1, 'userId': acc['dave']})
    shown = api.call('GET', f'/chats/{g1}/messages', dave, params={'limit': 200})
    check(before_join and not ({m['messageId'] for m in shown} & before_join) and all(m['msgType'] == 'SYSTEM' for m in shown),
          f'dave, added to a migrated group: the backfill shows nothing from before the join ({[m["msgType"] for m in shown]})')
    initial = api.call('GET', '/messages/initial', dave)
    check(not ({m['messageId'] for m in initial['messages']} & before_join), 'dave: the initial load shows nothing of the group from before the join')
    synced, since = set(), 0
    for _ in range(100):
        body = api.call('GET', '/messages/sync', dave, params={'since': since, 'page_size': 1000})
        synced |= {m['messageId'] for m in body['updatedMessages']}
        since = body['newVersion']
        if not body['moreMessages']:
            break
    check(not (synced & before_join), f'dave: /messages/sync from 0 hands out nothing of the group from before the join ({len(synced & before_join)})')
    for path, mid in (('images', ids['img_g']), ('audios', ids['au_g'])):
        code, _ = request(port, 'GET', f'/messages/{path}/{mid}', dave)
        check(code == 404, f'dave: a media file sent in the group before the join answers 404: {path} {code}')
    code, _ = api.try_call('POST', '/messages/send/text', dave, body={'messageId': None, 'chatId': g1, 'msgType': 'TEXT', 'content': 'x',
                                                                     'answerId': ids['img_g'], 'clientMessageId': str(uuid.uuid4())})
    check(code == 404, f'dave: an answer to a message from before the join answers 404: {code}')
    g1_row = next((c for c in api.call('POST', '/chats/sync', dave, body=[])['updatedChats'] if c['id'] == g1), {})
    check(g1_row.get('historyVisibility') == 'SINCE_JOIN', f'the migrated group says SINCE_JOIN: {g1_row.get("historyVisibility")}')
    check(g1_row.get('forkInfo', 'missing') is None, f'the migrated group is no fork: {g1_row.get("forkInfo", "missing")}')
    bob_sees = {m['messageId'] for m in api.call('GET', f'/chats/{g1}/messages', tokens['bob'], params={'limit': 200})}
    check(before_join <= bob_sees, 'bob, a member from before: still sees the whole history of the group')
    new = api.call('POST', '/messages/send/text', alice, body={'messageId': None, 'chatId': g1, 'msgType': 'TEXT', 'content': 'Hallo Dave',
                                                               'answerId': None, 'clientMessageId': str(uuid.uuid4())})
    shown = {m['messageId'] for m in api.call('GET', f'/chats/{g1}/messages', dave, params={'limit': 200})}
    check(new['messageId'] in shown, 'dave sees what is sent after the join')
    finish()


if __name__ == '__main__':
    mode = sys.argv[1]
    if mode == 'seed':
        seed(int(sys.argv[2]), sys.argv[3], sys.argv[4], sys.argv[5], int(sys.argv[6]), sys.argv[7])
    elif mode == 'snap':
        snap(sys.argv[2], sys.argv[3], sys.argv[4])
    elif mode == 'same':
        same(sys.argv[2], sys.argv[3], sys.argv[4], sys.argv[5:])
    elif mode == 'prep':
        prep(sys.argv[2], sys.argv[3], sys.argv[4])
    elif mode == 'check':
        check_all(int(sys.argv[2]), sys.argv[3], sys.argv[4], sys.argv[5], sys.argv[6])
    else:
        raise SystemExit(__doc__)
