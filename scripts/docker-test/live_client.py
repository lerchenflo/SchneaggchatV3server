#!/usr/bin/env python3
"""
Client for the live games socket (/gamews), standard library only. Used by live_test.py, and by hand
to fill a lobby with players:

  live_client.py --port 18090 --password PW --users night2,night3 --join LOBBY_ID      joins a lobby, gets ready, plays
  live_client.py --port 18090 --password PW --users night1,night2 --create [--mode DUEL] [--region AT-8]
                                                                  [--public] [--skill 0.8] [--wait 60]
  live_client.py ... --users night1,night2 --create --game TIC_TAC_TOE_LIVE      or FOUR_IN_A_ROW_LIVE, ODD_ONE_OUT_LIVE, BOOM_GRID_LIVE, TOWER_LIVE, WHO_WROTE_IT_LIVE, MAZE_LIVE, CHESS_LIVE, SALT_LIVE, YATZI_LIVE, UNDERCOVER_LIVE, SCHNEAGG_IO, JASS_LIVE, SCHNEAGGO_LIVE

With --create the first user makes the lobby (FRIENDS unless --public), prints its id, and starts the
match once everybody in it is ready; --wait gives people in the app that many seconds to join.
"""
import argparse, base64, json, math, os, random, socket, struct, sys, threading, time, urllib.error, urllib.request

PROTOCOL = 1
FAKE_GRID_DEGREES = 0.003  # fake_mapillary.py: the image id in its photo URLs is the position


class Http:
    def __init__(self, port):
        self.base = f'http://127.0.0.1:{port}'

    def call(self, method, path, token=None, body=None):
        headers = {'Content-Type': 'application/json', **({'Authorization': f'Bearer {token}'} if token else {})}
        data = None if body is None else json.dumps(body).encode()
        try:
            with urllib.request.urlopen(urllib.request.Request(self.base + path, data, headers, method=method), timeout=20) as answer:
                return answer.status, answer.read().decode()
        except urllib.error.HTTPError as error:
            return error.code, error.read().decode(errors='replace')

    def login(self, user, password):
        code, text = self.call('POST', '/auth/login', body={
            'username': user, 'password': password, 'deviceName': f'live test - androidId: {user}', 'deviceType': 'ANDROID'})
        if code != 200:
            raise SystemExit(f'login of {user} failed: {code} {text[:200]}')
        return json.loads(text)['accessToken']


def user_id(token):
    part = token.split('.')[1]
    return json.loads(base64.urlsafe_b64decode(part + '=' * (-len(part) % 4)))['sub']


class LiveSocket:
    """One connection. Every text frame the server sent is in [frames], in order."""

    def __init__(self, port, token, hello=True, path='/gamews', features=()):
        self.frames, self.close_code, self.closed = [], None, threading.Event()
        self.arrived_at, self.received_bytes = [], 0  # when every frame came
        self.news = threading.Condition()
        self.socket = socket.create_connection(('127.0.0.1', port), timeout=10)
        key = base64.b64encode(os.urandom(16)).decode()
        auth = f'Authorization: Bearer {token}\r\n' if token else ''
        self.socket.sendall(f'GET {path} HTTP/1.1\r\nHost: 127.0.0.1:{port}\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n'
                            f'Sec-WebSocket-Key: {key}\r\nSec-WebSocket-Version: 13\r\n{auth}\r\n'.encode())
        head = b''
        while b'\r\n\r\n' not in head:
            byte = self.socket.recv(1)
            if not byte:
                break
            head += byte
        self.status = int(head.split(b' ')[1]) if head else 0
        if self.status != 101:
            self.socket.close()
            self.closed.set()
            return
        self.socket.settimeout(None)
        threading.Thread(target=self._read, daemon=True).start()
        if hello:
            self.send(type='hello', protocol=PROTOCOL, **({'features': list(features)} if features else {}))

    def _exactly(self, count):
        data = b''
        while len(data) < count:
            chunk = self.socket.recv(count - len(data))
            if not chunk:
                raise ConnectionError
            data += chunk
        self.received_bytes += count
        return data

    def _read(self):
        text = b''
        try:
            while True:
                first, second = self._exactly(2)
                size = second & 127
                if size == 126:
                    size = struct.unpack('>H', self._exactly(2))[0]
                elif size == 127:
                    size = struct.unpack('>Q', self._exactly(8))[0]
                data, kind = self._exactly(size), first & 15
                if kind in (0, 1):
                    text += data
                    if first & 128:
                        with self.news:
                            self.arrived_at.append(time.time())
                            self.frames.append(json.loads(text))
                            self.news.notify_all()
                        text = b''
                elif kind == 9:
                    self.send_raw(data, opcode=10)
                elif kind == 8:
                    self.close_code = struct.unpack('>H', data[:2])[0] if len(data) >= 2 else None
                    return
        except (OSError, ValueError):
            pass
        finally:
            self.closed.set()
            with self.news:
                self.news.notify_all()

    def send(self, **frame):
        self.send_raw(json.dumps(frame).encode())

    def send_raw(self, data, opcode=1):
        mask = os.urandom(4)
        size = bytes([128 | len(data)]) if len(data) < 126 else bytes([128 | 126]) + struct.pack('>H', len(data)) if len(data) < 65536 \
            else bytes([128 | 127]) + struct.pack('>Q', len(data))
        repeated = (mask * (len(data) // 4 + 1))[:len(data)]
        try:
            self.socket.sendall(bytes([128 | opcode]) + size + mask + bytes(a ^ b for a, b in zip(data, repeated)))
        except OSError:
            pass  # the server closed; close_code says why

    def close(self):
        self.send_raw(struct.pack('>H', 1000), opcode=8)
        self.closed.wait(3)
        self.socket.close()

    def vanish(self):
        """The connection breaks without a close frame."""
        self.socket.shutdown(socket.SHUT_RDWR)
        self.socket.close()

    def wait(self, test, timeout=10, start=0):
        """The first frame from index [start] on for which test(frame) holds, None when none comes."""
        until = time.time() + timeout
        with self.news:
            index = start
            while True:
                while index < len(self.frames):
                    if test(self.frames[index]):
                        return self.frames[index]
                    index += 1
                left = until - time.time()
                if left <= 0 or self.closed.is_set():
                    return None
                self.news.wait(left)


class Player:
    def __init__(self, http, port, name, password):
        self.http, self.port, self.name = http, port, name
        self.token = http.login(name, password)
        self.id = user_id(self.token)
        self.socket = None

    def connect(self, features=()):
        self.socket = LiveSocket(self.port, self.token, features=features)
        if not self.wait_type('welcome'):
            raise SystemExit(f'{self.name}: no welcome (HTTP {self.socket.status}, closed with {self.socket.close_code})')
        return self

    def wait_type(self, kind, timeout=10, start=0, **fields):
        return self.socket.wait(lambda f: f['type'] == kind and all(f.get(k) == v for k, v in fields.items()), timeout, start)

    def wait_game(self, t, timeout=30, start=0, **fields):
        frame = self.socket.wait(lambda f: f['type'] == 'game' and f['payload']['t'] == t
                                 and all(f['payload'].get(k) == v for k, v in fields.items()), timeout, start)
        return frame and frame['payload']

    def games(self, t):
        return [f['payload'] for f in self.socket.frames if f['type'] == 'game' and f['payload']['t'] == t]

    def ask(self, timeout=5, **frame):
        """Sends a frame that must be refused; the error code, None when no error comes."""
        ref = f'r{random.randrange(10 ** 9)}'
        self.socket.send(**frame, ref=ref)
        error = self.wait_type('error', timeout, ref=ref)
        return error and error['code']

    def game(self, **payload):
        self.socket.send(type='game', payload=payload)

    def ask_game(self, **payload):
        return self.ask(type='game', payload=payload)

    def lobby(self):
        """The newest lobby state."""
        return next((f for f in reversed(self.socket.frames) if f['type'] == 'lobby'), None)

    def wait_lobby(self, test, timeout=10):
        """Waits until a lobby state passes the test; looks at the newest one first."""
        seen = len(self.socket.frames)
        newest = self.lobby()
        if newest and test(newest):
            return newest
        return self.socket.wait(lambda f: f['type'] == 'lobby' and test(f), timeout, start=seen)


def place_of(photo, skill):
    """A guess near the photo when it is from fake_mapillary.py, else somewhere in Vorarlberg."""
    image = photo['url'].rsplit('/', 1)[-1].split('.')[0]
    if 'fake-mapillary' in photo['url'] and image.isdigit():
        lat, long = (int(image[:-6]) - 100_000) * FAKE_GRID_DEGREES, (int(image[-6:]) - 200_000) * FAKE_GRID_DEGREES
        spread = (1 - skill) * 0.5
        return max(-90, min(90, random.gauss(lat, spread))), max(-180, min(180, random.gauss(long, spread)))
    return random.uniform(46.9, 47.55), random.uniform(9.6, 10.2)


def match_frames(player):
    """Waits for the start of a match; from which frame on to look for its events."""
    player.wait_lobby(lambda l: l['phase'] in ('STARTING', 'RUNNING'), 300)
    return len(player.socket.frames) - 1


def play_guess_match(player, skill, think=(0.5, 3), log=lambda text: None):
    """Guesses every round until the match ends; the matchEnd payload, None when it stopped."""
    seen, done = match_frames(player), 0
    while True:
        frame = player.socket.wait(lambda f: (f['type'] == 'game' and (f['payload']['t'] == 'matchEnd'
                                              or f['payload']['t'] == 'roundStart' and f['payload']['round'] > done))
                                   or (f['type'] == 'lobby' and f['phase'] == 'LOBBY' and done > 0), 150, seen)
        if frame is None or frame['type'] == 'lobby':
            return None
        payload = frame['payload']
        if payload['t'] == 'matchEnd':
            return payload
        done = payload['round']
        me = next((s for s in payload['standings'] if s['userId'] == player.id), None)
        if me and not me['eliminated']:
            time.sleep(max(0, payload['startsAt'] / 1000 - time.time()) + random.uniform(*think))
            lat, long = place_of(payload['photo'], skill)
            player.game(t='guess', round=done, lat=lat, long=long)
        end = player.wait_game('roundEnd', 150, round=done)
        if end and end['nextAt'] and me and not me['eliminated']:
            mine = next((g for g in end['guesses'] if g['userId'] == player.id), {})
            log(f"{player.name}: round {done}: {mine.get('points')} points, damage {mine.get('damage')}")
            time.sleep(random.uniform(*think))
            player.game(t='continue', round=done)


def has_line(cells, length):
    """True when [length] of the (row, column) cells are in one line."""
    return any(all((row + i * down, column + i * right) in cells for i in range(length))
               for row, column in cells for down, right in ((0, 1), (1, 0), (1, 1), (1, -1)))


def pick_move(board, seat):
    """Wins or blocks when one plain move is enough, else a random free place."""
    is_drop = 'columns' in board
    pieces = board['discs'] if is_drop else board['marks']
    taken = {(p['row'], p['column']): p['seat'] for p in pieces}
    if is_drop:
        landing = {c: board['rows'] - 1 - sum(1 for _, column in taken if column == c) for c in range(board['columns'])}
        free, length = [(row, column) for column, row in landing.items() if row >= 0], 4
    else:
        free, length = [(r, c) for r in range(board['size']) for c in range(board['size']) if (r, c) not in taken], board['winLength']
    if not free:
        return {'kind': 'POP_OUT', 'column': next(c for (r, c), owner in taken.items() if r == board['rows'] - 1 and owner == seat)}
    def completes(cell, who):
        return has_line({place for place, owner in taken.items() if owner == who} | {cell}, length)
    row, column = next((cell for who in (seat, 1 - seat) for cell in free if completes(cell, who)), random.choice(free))
    return {'kind': 'DROP', 'column': column} if is_drop else {'kind': 'PLACE', 'row': row, 'column': column}


def play_turn_match(player, think=(0.5, 3)):
    """Plays Tic Tac Toe or Four in a Row until the match ends; the matchEnd payload, None when it stopped."""
    seen, played = match_frames(player), 0
    while True:
        def next_event(frame):
            if frame['type'] == 'lobby':
                return frame['phase'] == 'LOBBY' and played > 0
            if frame['type'] != 'game':
                return False
            state = frame['payload']
            if state['t'] == 'matchEnd':
                return True
            mine = next((s['seat'] for s in state['seats'] if s['userId'] == player.id), None)
            return state['t'] == 'state' and state['currentSeat'] is not None and state['currentSeat'] == mine and state['turn'] > played
        frame = player.socket.wait(next_event, 150, seen)
        if frame is None or frame['type'] == 'lobby':
            return None
        state = frame['payload']
        if state['t'] == 'matchEnd':
            return state
        played = state['turn']
        time.sleep(random.uniform(*think))
        player.game(t='move', round=state['round'], turn=played, **pick_move(state['board'], state['currentSeat']))


def play_odd_match(player, react=lambda: random.uniform(.6, 1.6), line=0.0, mistakes=0.1):
    """
    Plays Odd One Out until the match ends; the matchEnd payload, None when it stopped. [react] gives the
    seconds until the tap, [line] is how long every tap is on its way, [mistakes] the share of wrong taps.
    """
    seen, played = match_frames(player), 0
    while True:
        frame = player.socket.wait(lambda f: (f['type'] == 'game' and (f['payload']['t'] == 'matchEnd'
                                              or f['payload']['t'] == 'roundStart' and f['payload']['round'] > played))
                                   or (f['type'] == 'lobby' and f['phase'] == 'LOBBY' and played > 0), 60, seen)
        if frame is None or frame['type'] == 'lobby':
            return None
        start = frame['payload']
        if start['t'] == 'matchEnd':
            return start
        played, grid, reaction = start['round'], start['grid'], react()
        index = grid['oddIndex'] if random.random() >= mistakes else random.randrange(grid['size'] ** 2)
        time.sleep(max(0, start['startsAt'] / 1000 + reaction + line - time.time()))
        player.game(t='tap', round=played, index=index, reactionMillis=int(reaction * 1000))


def boom_ring(tile):
    """0 is the outer ring of the 6x6 grid."""
    row, column = divmod(tile, 6)
    return min(row, 5 - row, column, 5 - column)


def play_boom_match(player):
    """Chooses random allowed moves and bombs, sometimes twice, until the match ends; the matchEnd payload, None when it stopped."""
    seen, played = match_frames(player), (0, 0)
    while True:
        frame = player.socket.wait(lambda f: f['type'] == 'game' and (f['payload']['t'] == 'matchEnd' or f['payload']['t'] == 'turnStart' and (f['payload']['round'], f['payload']['turn']) > played)
                                   or f['type'] == 'lobby' and f['phase'] == 'LOBBY' and played > (0, 0), 60, seen)
        if frame is None or frame['type'] == 'lobby':
            return None
        start = frame['payload']
        if start['t'] == 'matchEnd':
            return start
        played = start['round'], start['turn']
        me = next(p for p in start['players'] if p['userId'] == player.id)
        tiles = [tile for tile in range(36) if boom_ring(tile) >= start['rings']]
        moves = [t for t in tiles if abs(t // 6 - me['tile'] // 6) + abs(t % 6 - me['tile'] % 6) == 1] if me['isAlive'] else []
        time.sleep(max(0, start['startsAt'] / 1000 - time.time()) + random.uniform(.05, 1))
        for _ in range(random.randint(1, 2)):
            player.game(t='choose', round=played[0], turn=played[1], move=random.choice(moves + [None]), bomb=random.choice(tiles))


def play_tower_match(player, off=lambda: random.uniform(-14, 14), line=0.0):
    """
    Builds the tower with the others until the match ends; the matchEnd payload, None when it stopped. [off] is
    how many units beside the block below they let go, [line] how long every drop is on its way.
    """
    seen, top = match_frames(player), None
    while True:
        frame = player.socket.wait(lambda f: f['type'] == 'game' and f['payload']['t'] in ('towerStart', 'placed', 'bar', 'matchEnd')
                                   or f['type'] == 'lobby' and f['phase'] == 'LOBBY' and top, 60, seen)
        if frame is None or frame['type'] == 'lobby':
            return None
        seen = player.socket.frames.index(frame, seen) + 1
        payload = frame['payload']
        if payload['t'] == 'matchEnd':
            return payload
        if payload['t'] != 'bar':
            top = payload['blocks'][-1] if payload['t'] == 'towerStart' else payload['block']
            continue
        bar = payload['bar']
        if bar['userId'] != player.id:
            continue
        start, size = ('x', 'width') if bar['axis'] == 'X' else ('z', 'depth')
        position = min(max(top[start] + off(), 0), 300 - bar[size])
        slide = (300 - bar[size] - position if bar['fromEnd'] else position) / bar['speed'] * 1000
        time.sleep(max(0, (bar['startsAt'] + slide) / 1000 + line - time.time()))
        player.game(t='drop', turn=bar['turn'], slideMillis=int(slide))


def play_who_match(player, think=(.5, 3)):
    """Writes a text and assigns the others at random until the match ends; the matchEnd payload, None when it stopped."""
    seen, played = match_frames(player), 0
    while True:
        frame = player.socket.wait(lambda f: f['type'] == 'game' and (f['payload']['t'] == 'matchEnd' or f['payload']['t'] == 'writeStart' and f['payload']['round'] > played)
                                   or f['type'] == 'lobby' and f['phase'] == 'LOBBY' and played > 0, 400, seen)
        if frame is None or frame['type'] == 'lobby':
            return None
        if frame['payload']['t'] == 'matchEnd':
            return frame['payload']
        played = frame['payload']['round']
        time.sleep(max(0, frame['payload']['startsAt'] / 1000 - time.time()) + random.uniform(*think))
        player.game(t='write', round=played, text=f'I am somebody who likes the number {random.randint(1, 999)}')
        guess = player.socket.wait(lambda f: f['type'] == 'game' and f['payload']['t'] in ('guessStart', 'reveal') and f['payload']['round'] == played, 200, seen)
        if guess is None or guess['payload']['t'] == 'reveal':
            continue
        time.sleep(random.uniform(*think))
        texts = [t['id'] for t in guess['payload']['texts'] if t['id'] != guess['payload']['ownTextId']]
        others = [a for a in guess['payload']['authorIds'] if a != player.id]
        player.game(t='assign', round=played, guesses=dict(zip(texts, random.sample(others, len(others)))), isDone=True)


class Feet:
    """Walks from tile to tile like the app does, by itself, and reports where it is every 50 ms."""

    def __init__(self, player, columns):
        self.player, self.columns = player, columns
        self.x = self.y = self.put = 0
        self.free_at = float('inf')

    def place(self, put):
        self.x, self.y, self.put, self.free_at = put['x'], put['y'], put['number'], put['at'] / 1000

    def tile(self):
        return round(self.y) * self.columns + round(self.x) % self.columns

    def step(self, tile, seconds_per_tile):
        """To the middle of a neighbour, also through a tunnel."""
        row, column = divmod(tile, self.columns)
        if abs(column - self.x) > self.columns / 2:
            column += self.columns if column < self.x else -self.columns
        from_x, from_y = self.x, self.y
        began, seconds = time.time(), math.hypot(column - from_x, row - from_y) * seconds_per_tile
        while seconds:
            time.sleep(.05)
            part = min(1, (time.time() - began) / seconds)
            x = from_x + (column - from_x) * part
            self.x, self.y = (x + .5) % self.columns - .5, from_y + (row - from_y) * part
            self.player.game(t='move', x=round(self.x, 2), y=round(self.y, 2), put=self.put)
            if part == 1:
                break


def play_maze_match(player):
    """Walks at random in every round until the match ends; the matchEnd payload, None when it stopped."""
    read, feet, own, scared_until = match_frames(player), Feet(player, 19), None, 0
    until = time.time() + 900

    def look():
        nonlocal read, own, scared_until
        frames = player.socket.frames
        while read < len(frames):
            frame = frames[read]
            read += 1
            if frame['type'] == 'lobby' and frame['phase'] == 'LOBBY' and own:
                return {'t': 'stopped'}
            p = frame['payload'] if frame['type'] == 'game' else {'t': None}
            if p['t'] in ('roundStart', 'snapshot'):
                own = next(a for a in p['actors'] if a['userId'] == player.id)
                look.maze, feet.free_at = ''.join(p['maze']), float('inf')
            elif p['t'] == 'put':
                feet.place(p)
            elif p['t'] == 'power':
                scared_until = p['until'] / 1000
            elif p['t'] == 'roundEnd' or p['t'] == 'caught' and p['id'] == own['id']:
                feet.free_at = float('inf')
            elif p['t'] == 'matchEnd':
                return p
        return None

    while time.time() < until:
        end = look()
        if end:
            return end if end['t'] == 'matchEnd' else None
        if time.time() < feet.free_at:
            time.sleep(.05)
            continue
        row, column = divmod(feet.tile(), 19)
        ways = [r * 19 + c % 19 for r, c in ((row - 1, column), (row + 1, column), (row, column - 1), (row, column + 1))]
        is_open = lambda tile: look.maze[tile] not in '#=' or look.maze[tile] == '=' and not own['isRunner'] and tile < feet.tile()
        feet.step(random.choice([tile for tile in ways if is_open(tile)]), .19 if own['isRunner'] else .32 if time.time() < scared_until else .2)
    return None


def play_chess_match(player, think=(.5, 3), max_moves=None):
    """Plays random legal moves until the match ends, resigns a game after [max_moves] own ones; the matchEnd payload, None when it stopped."""
    seen, played, moves = match_frames(player), 0, {}
    while True:
        def is_next(f):
            if f['type'] != 'game':
                return f['type'] == 'lobby' and f['phase'] == 'LOBBY' and played > 0
            p = f['payload']
            return p['t'] == 'matchEnd' or p['t'] == 'state' and p['turn'] > played and p['currentSeat'] is not None and p['seats'][p['currentSeat']]['userId'] == player.id
        frame = player.socket.wait(is_next, 1900, seen)
        if frame is None or frame['type'] == 'lobby':
            return None
        state = frame['payload']
        if state['t'] == 'matchEnd':
            return state
        played = state['turn']
        time.sleep(random.uniform(*think))
        moves[state['round']] = moves.get(state['round'], 0) + 1
        if max_moves and moves[state['round']] > max_moves:
            player.game(t='resign', round=state['round'])
            continue
        move = random.choice(state['moves'])
        more = {'promoteTo': random.choice(('QUEEN', 'ROOK', 'BISHOP', 'KNIGHT'))} if move['promotes'] else {}
        player.game(t='move', round=state['round'], turn=played, **{'from': move['from'], 'to': move['to']}, **more)


class SaltEyes:
    """What one player of "Salz!" knows from the frames: the farm, who is where, the own tasks."""
    COLUMNS = 27

    def __init__(self, player, seen):
        self.player, self.read, self.feet = player, seen, Feet(player, self.COLUMNS)
        self.phase, self.places, self.end, self.start, self.voted = None, {}, None, None, False
        self.tasks, self.partners, self.alive, self.is_out, self.salt_at, self.starts_at = [], [], [], False, None, 0

    def look(self):
        """Reads the new frames."""
        frames = self.player.socket.frames
        while self.read < len(frames):
            frame = frames[self.read]
            self.read += 1
            if frame['type'] == 'game':
                self.take(frame['payload'])

    def take(self, p):
        kind = p['t']
        if kind in ('start', 'snapshot'):
            self.start, self.phase, self.starts_at = p, p.get('phase', 'PLAY'), p['startsAt']
            self.me = next(x['id'] for x in p['players'] if x['userId'] == self.player.id)
            self.places = {x['id']: (x['x'], x['y']) for x in p['players'] if x['x'] is not None}
            self.tasks = [t['station'] for t in p['tasks'] if not t['isDone']]
            self.partners, self.alive, self.salt_at = p['partnerIds'], [x['id'] for x in p['players']], p['saltAt']
        if kind == 'back':
            self.phase, self.starts_at, self.salt_at, self.voted = 'PLAY', p['startsAt'], p['saltAt'], False
            self.places = {x['id']: (x['x'], x['y']) for x in p['players']}
        for snail in p.get('snails', ()):
            self.places[snail['id']] = (snail['x'], snail['y'])
        if kind == 'put':
            self.feet.place(p)
        elif kind == 'gone':
            for i in p['ids']:
                self.places.pop(i, None)
        elif kind == 'taskDone':
            self.tasks.remove(p['station'])
        elif kind == 'salted' and p['id'] == self.me or kind == 'voteEnd' and p['outId'] == self.me:
            self.is_out = True
        elif kind == 'saltAt':
            self.salt_at = p['at']
        elif kind == 'meeting':
            self.phase, self.alive = 'MEETING', p['aliveIds']
        elif kind == 'matchEnd':
            self.end = p
        if kind == 'voteEnd':
            self.phase = 'RESULT'

    def tile_of(self, char):
        return ''.join(self.start['map']).index(str(char))

    def way_to(self, target):
        """The next tile, None when already there."""
        farm, here = ''.join(self.start['map']), self.feet.tile()
        found, waiting = {target: None}, [target]
        for tile in waiting:
            if tile == here:
                return found[here]
            for other in (tile - self.COLUMNS, tile + self.COLUMNS, tile - 1, tile + 1):
                if farm[other] != '#' and other not in found:
                    found[other] = tile
                    waiting.append(other)

    def go_to(self, target, seconds=20):
        """Walks there; False when something else came up."""
        until = time.time() + seconds
        while time.time() < until:
            self.look()
            if self.end or self.phase != 'PLAY':
                return False
            if time.time() < self.feet.free_at:
                time.sleep(.05)
                continue
            way = self.way_to(target)
            if way is None:
                return True
            self.feet.step(way, .21)
            self.salt_somebody()
        return False

    def salt_somebody(self):
        if self.salt_at is None or self.is_out or time.time() * 1000 < self.salt_at:
            return
        for i, (x, y) in self.places.items():
            if i != self.me and i not in self.partners and math.hypot(x - self.feet.x, y - self.feet.y) <= 1:
                self.player.game(t='salt', id=i)
                self.salt_at += 1000  # not again before the answer is there
                return


def play_salt_match(player, seen=None):
    """Does the tasks, salts whoever is near as impostor, votes at random until the match ends; the matchEnd payload, None when it stopped.
    [seen]: the first frame to read, for a match that already runs."""
    eyes = SaltEyes(player, match_frames(player) if seen is None else seen)
    until = time.time() + 900
    while time.time() < until:
        eyes.look()
        if eyes.end:
            return eyes.end
        if eyes.phase == 'MEETING' and not eyes.is_out and not eyes.voted:
            time.sleep(random.uniform(.2, 2))
            player.game(t='vote', id=random.choice(eyes.alive + [None]))
            eyes.voted = True
        elif eyes.phase == 'PLAY' and time.time() * 1000 > eyes.starts_at:
            station = eyes.tasks[0] if eyes.tasks else random.randint(1, 8)
            if eyes.go_to(eyes.tile_of(station)) and eyes.tasks:
                player.game(t='taskStart', station=station)
                time.sleep(4.1)
                player.game(t='taskDone', station=station)
        player.game(t='report')
        time.sleep(.2)
    return None


BLOCKFALL_SHAPES = {  # one text per rotation, # = square, the pivot is at row 1, column 1
    'I': ('..../####', '..#./..#./..#./..#.'), 'O': ('.../.##/.##',),
    'J': ('#../###', '.##/.#./.#.', '.../###/..#', '.#./.#./##.'), 'L': ('..#/###', '.#./.#./.##', '.../###/#..', '##./.#./.#.'),
    'S': ('.##/##.', '.#./.##/..#'), 'T': ('.#./###', '.#./.##/.#.', '.../###/.#.', '.#./##./.#.'), 'Z': ('##./.##', '..#/.##/.#.')}


def blockfall_squares(piece, rotation, row, col):
    shape = BLOCKFALL_SHAPES[piece][rotation % len(BLOCKFALL_SHAPES[piece])]
    return [(row + r - 1, col + c - 1) for r, line in enumerate(shape.split('/')) for c, x in enumerate(line) if x == '#']


def blockfall_landed(rows, piece, rotation, row, col):
    """The field (20 texts) after the piece, and how many rows it cleared; written independently of the server."""
    field = [list(r) for r in rows]
    for r, c in blockfall_squares(piece, rotation, row, col):
        field[r][c] = piece
    left = [''.join(r) for r in field if '.' in r]
    return ['.' * 10] * (20 - len(left)) + left, 20 - len(left)


def blockfall_risen(rows, pending, number):
    due = [g for g in pending if g['number'] <= number]
    for g in due:
        rows = rows[g['rows']:] + ['X' * g['hole'] + '.' + 'X' * (9 - g['hole'])] * g['rows']
    return rows, [g for g in pending if g not in due]


def blockfall_weakened(pending, cleared):
    left, rest = max(0, cleared - 1 if cleared < 4 else 4), []
    for g in pending:
        taken = min(left, g['rows'])
        left -= taken
        if g['rows'] > taken:
            rest.append({**g, 'rows': g['rows'] - taken})
    return rest


def blockfall_rows(cells):
    rows = [cells[i:i + 10] for i in range(0, len(cells), 10)]
    return ['.' * 10] * (20 - len(rows)) + rows


def blockfall_cells(rows):
    empty = next((i for i, row in enumerate(rows) if row != '.' * 10), 20)
    return ''.join(rows[empty:])


def blockfall_best(rows, piece):
    """Straight down to the place with few holes and a low field, better two rows at once than one: (rotation, row, col)."""
    def free(rotation, row, col):
        return all(0 <= r < 20 and 0 <= c < 10 and rows[r][c] == '.' for r, c in blockfall_squares(piece, rotation, row, col))
    places = []
    for rotation in range(len(BLOCKFALL_SHAPES[piece])):
        for col in range(-1, 11):
            if not free(rotation, 1, col):
                continue
            row = 1
            while free(rotation, row + 1, col):
                row += 1
            after, cleared = blockfall_landed(rows, piece, rotation, row, col)
            heights = [next((20 - r for r in range(20) if after[r][c] != '.'), 0) for c in range(10)]
            holes = sum(heights[c] - sum(after[r][c] != '.' for r in range(20)) for c in range(10))
            bumps = sum(abs(a - b) for a, b in zip(heights, heights[1:]))
            places.append((.5 * sum(heights) + 3.6 * holes + 1.8 * bumps - (0, -4, 12, 30, 60)[cleared], rotation, row, col))
    return min(places)[1:] if places else None


class BlockfallGame:
    """The own field of a player, kept like in the app: moves count at once, the server's board corrects them."""

    def __init__(self, player, seen):
        self.player, self.seen = player, seen
        self.rows, self.number, self.pending = ['.' * 10] * 20, 0, []
        self.start = player.wait_game('start', 30, seen)
        self.order = self.start['pieces']
        self.own = {}  # what the field looked like before every piece
        self.corrections = []  # boards of the server that were not what the own field said
        self.end = None

    def read_news(self):
        until = len(self.player.socket.frames)
        for frame in self.player.socket.frames[self.seen:until]:
            if frame['type'] == 'game':
                self._handle(frame['payload'])
        self.seen = until

    def _handle(self, payload):
        kind = payload['t']
        if kind == 'matchEnd':
            self.end = payload
        elif kind == 'pieces':
            self.order = self.order[:payload['from']] + payload['pieces']
        elif kind == 'garbage' and payload['userId'] == self.player.id:
            self.pending = self.pending + [payload['garbage']]
        elif kind == 'board' and payload['player']['userId'] == self.player.id:
            self._compare(payload['player'])

    def _compare(self, board):
        number, cells = board['next'], board['cells']
        if self.own.get(number) != cells:
            self.corrections.append((number, self.own.get(number), cells))
            self.rows, self.number, self.own[number] = blockfall_rows(cells), number, cells
        if number == self.number:
            self.pending = board.get('pending', [])

    def best_place(self):
        """None when out, or while waiting for pieces."""
        return blockfall_best(self.rows, self.order[self.number]) if self.number < len(self.order) else None

    def lock(self, rotation, row, col):
        self.player.game(t='lock', number=self.number, rotation=rotation, row=row, col=col)
        self.rows, cleared = blockfall_landed(self.rows, self.order[self.number], rotation, row, col)
        if cleared:
            self.pending = blockfall_weakened(self.pending, cleared)
        else:
            self.rows, self.pending = blockfall_risen(self.rows, self.pending, self.number)
        self.number += 1
        self.own[self.number] = blockfall_cells(self.rows)


def play_blockfall_match(player, think=(.3, .6)):
    """Plays until the match ends: (matchEnd payload, corrections of the own field)."""
    game = BlockfallGame(player, match_frames(player))
    time.sleep(max(0, game.start['startsAt'] / 1000 - time.time()))
    while game.end is None:
        time.sleep(random.uniform(*think))
        game.read_news()
        place = game.best_place()
        if game.end is None and place:
            game.lock(*place)
    return game.end, game.corrections


def wordle_colors(guess, solution):
    """The colors of a guess, written independently of the server."""
    colors, left = ['ABSENT'] * 5, list(solution)
    for i in range(5):
        if guess[i] == solution[i]:
            colors[i] = 'CORRECT'
            left.remove(guess[i])
    for i in range(5):
        if colors[i] == 'ABSENT' and guess[i] in left:
            colors[i] = 'PRESENT'
            left.remove(guess[i])
    return colors


def play_wordle_match(player, words, think=(.3, 1.2)):
    """Finds the words from the own colors until the match ends; the matchEnd payload, None when it stopped."""
    seen, played = match_frames(player), 0
    while True:
        frame = player.socket.wait(lambda f: (f['type'] == 'game' and (f['payload']['t'] == 'matchEnd'
                                              or f['payload']['t'] == 'roundStart' and f['payload']['round'] > played))
                                   or (f['type'] == 'lobby' and f['phase'] == 'LOBBY' and played > 0), 320, seen)
        if frame is None or frame['type'] == 'lobby':
            return None
        start = frame['payload']
        if start['t'] == 'matchEnd':
            return start
        played = start['round']
        time.sleep(max(0, start['startsAt'] / 1000 - time.time()))
        rows = next((r['rows'] for r in reversed(player.games('myRows')) if r['round'] == played), [])
        while len(rows) < 6 and not (rows and set(rows[-1]['states']) == {'CORRECT'}):
            time.sleep(random.uniform(*think))
            possible = [w for w in words if all(wordle_colors(r['word'], w) == r['states'] for r in rows)]
            player.game(t='guess', round=played, row=len(rows), word=random.choice(possible))
            mine = player.socket.wait(lambda f: f['type'] == 'game' and f['payload']['t'] == 'myRows'
                                      and f['payload']['round'] == played and len(f['payload']['rows']) > len(rows), 5, seen)
            if mine is None:
                break  # the round ended before
            rows = mine['payload']['rows']


YATZI_UPPER = ('ONES', 'TWOS', 'THREES', 'FOURS', 'FIVES', 'SIXES')


def yatzi_points(dice):
    """What five dice are worth in every category, written independently of the server."""
    counts = sorted((dice.count(v) for v in set(dice)), reverse=True) + [0]
    runs = [set(range(s, s + n)) <= set(dice) for n in (4, 5) for s in range(1, 8 - n)]
    return {**{name: dice.count(face) * face for face, name in enumerate(YATZI_UPPER, 1)},
            'ONE_PAIR': 10 * (counts[0] >= 2), 'TWO_PAIRS': 20 * (counts[1] >= 2),
            'THREE_OF_A_KIND': sum(dice) * (counts[0] >= 3), 'FOUR_OF_A_KIND': sum(dice) * (counts[0] >= 4),
            'SMALL_STRAIGHT': 30 * any(runs[:3]), 'LARGE_STRAIGHT': 40 * any(runs[3:]),
            'FULL_HOUSE': 25 * (counts[0] >= 3 and counts[1] >= 2), 'CHANCE': sum(dice), 'YAHTZEE': (50 + sum(dice)) * (counts[0] == 5)}


def play_yatzi_match(player, think=(.5, 2)):
    """Plays Yatzi until the match ends; the matchEnd payload, None when it stopped."""
    seen, played = match_frames(player), 0
    while True:
        frame = player.socket.wait(lambda f: (f['type'] == 'game' and (f['payload']['t'] == 'matchEnd' or f['payload']['t'] == 'state'
                                              and f['payload']['currentPlayerId'] == player.id and f['payload']['turn'] > played))
                                   or (f['type'] == 'lobby' and f['phase'] == 'LOBBY' and played > 0), 300, seen)
        if frame is None or frame['type'] == 'lobby':
            return None
        state = frame['payload']
        if state['t'] == 'matchEnd':
            return state
        played, dice = state['turn'], [d['value'] for d in state['dice']]
        time.sleep(random.uniform(*think))
        if state['rollsLeft'] and len(set(dice)) != 1:
            best = max(set(dice), key=lambda v: (dice.count(v), v), default=None)
            player.game(t='roll', turn=played, keep=[i for i, v in enumerate(dice) if v == best])
        else:
            card = next(p['scores'] for p in state['players'] if p['userId'] == player.id)
            points = {c: p for c, p in yatzi_points(dice).items() if c not in card}
            player.game(t='score', turn=played, category=max(points, key=points.get))


def play_undercover_match(player, think=(1, 4)):
    """Plays Undercover with meaningless clues and random votes; the matchEnd payload, None when it stopped."""
    seen, played = match_frames(player), 0

    def is_mine(state):
        alive = next((p['isAlive'] for p in state['players'] if p['userId'] == player.id), False)
        return state['step'] > played and (state['currentPlayerId'] == player.id or state['phase'] == 'VOTING' and alive)
    while True:
        frame = player.socket.wait(lambda f: (f['type'] == 'game' and (f['payload']['t'] == 'matchEnd' or f['payload']['t'] == 'state' and is_mine(f['payload'])))
                                   or (f['type'] == 'lobby' and f['phase'] == 'LOBBY' and played > 0), 300, seen)
        if frame is None or frame['type'] == 'lobby':
            return None
        state = frame['payload']
        if state['t'] == 'matchEnd':
            return state
        played = state['step']
        time.sleep(random.uniform(*think))
        if state['phase'] == 'VOTING':
            others = [p['userId'] for p in state['players'] if p['isAlive'] and p['userId'] != player.id]
            player.game(t='vote', step=played, userId=random.choice(others))
        else:
            player.game(t='guess' if state['phase'] == 'MR_WHITE_GUESS' else 'clue', step=played, text=f'hint {random.randrange(1000)}')


def jass_points(call, cards):
    """What the cards of a trick are worth, written independently of the server."""
    def points(card):
        is_trump = card['suit'] == call
        by_rank = {'SAU': 11, 'TEN': 10, 'KOENIG': 4, 'OBER': 3, 'UNTER': 20 if is_trump else 2, 'NINE': 14 if is_trump else 0,
                   'EIGHT': 0 if call in ('EICHEL', 'LAUB', 'HERZ', 'SCHELLEN') else 8}
        return by_rank.get(card['rank'], 0)
    return sum(points(c['card']) for c in cards)


# Every card but the Weli
STEIGERN_FIVE_DECK = [
    {'suit': suit, 'rank': rank}
    for suit in ('EICHEL', 'LAUB', 'HERZ', 'SCHELLEN')
    for rank in ('SIX', 'SEVEN', 'EIGHT', 'NINE', 'TEN', 'UNTER', 'OBER', 'KOENIG', 'SAU')
    if (suit, rank) != ('SCHELLEN', 'SIX')
]


def play_jass_match(player, think=(.5, 2)):
    """Plays random allowed cards until the match ends; the matchEnd payload, None when it stopped."""
    seen, played = match_frames(player), 0
    states = {}

    def is_mine(state):
        return state['currentSeat'] is not None and state['seats'][state['currentSeat']]['userId'] == player.id

    def next_event(frame):
        if frame['type'] == 'lobby':
            return frame['phase'] == 'LOBBY' and played > 0
        payload = frame.get('payload', {}) if frame['type'] == 'game' else {}
        if payload.get('t') == 'state':
            states[payload['step']] = payload
        if payload.get('t') != 'hand' or payload['step'] <= played:
            return payload.get('t') == 'matchEnd'
        # The hand comes after the state of the same step. Half of the tricks are led early, while the last one still lies there
        state = states.get(payload['step'], {'currentSeat': None, 'phase': None})
        return is_mine(state) or (state['phase'] == 'TRICK_DONE' and payload['playable'] and random.random() < .5)
    while True:
        frame = player.socket.wait(next_event, 150, seen)
        if frame is None or frame['type'] == 'lobby':
            return None
        hand = frame['payload']
        if hand['t'] == 'matchEnd':
            return hand
        played = hand['step']
        time.sleep(random.uniform(*think))
        phase, steigern = states[played]['phase'], states[played]['steigern']
        if hand['playable']:
            player.game(t='play', step=played, weis=True, **random.choice(hand['playable']))
        elif phase == 'BIDDING':
            player.game(t='bid', step=played, points=steigern['nextBid']) if random.random() < .4 else player.game(t='pass', step=played)
        elif phase == 'LAYING_AWAY':
            player.game(t='layAway', step=played, cards=random.sample(hand['cards'], 6))
        elif phase in ('SWAPPING', 'CALLING_PARTNER'):
            wish = random.choice([c for c in STEIGERN_FIVE_DECK if c not in hand['cards']])
            if phase == 'SWAPPING':
                player.game(t='swap', step=played, wish=wish, give=random.choice(hand['cards']))
            else:
                player.game(t='callPartner', step=played, **wish)
        else:
            player.game(t='call', step=played, call=random.choice(states[played]['possibleCalls']))


def play_tarock_match(player, think=(.5, 2)):
    """Does something allowed at random in every step until the match ends; the matchEnd payload, None when it stopped."""
    seen, played = match_frames(player), 0

    def next_event(frame):
        if frame['type'] == 'lobby':
            return frame['phase'] == 'LOBBY' and played > 0
        payload = frame.get('payload', {}) if frame['type'] == 'game' else {}
        if payload.get('t') != 'hand' or payload['step'] <= played:
            return payload.get('t') == 'matchEnd'
        return any(payload[key] for key in ('playable', 'bids', 'canPass', 'callable', 'canChooseHalf', 'layAwayCount')) or is_announcing(payload['step'])

    def is_announcing(step):
        return any(s['step'] == step and s['phase'] == 'ANNOUNCING' and s['seats'][s['currentSeat']]['userId'] == player.id for s in player.games('state')[-3:])
    while True:
        frame = player.socket.wait(next_event, 150, seen)
        if frame is None or frame['type'] == 'lobby':
            return None
        hand = frame['payload']
        if hand['t'] == 'matchEnd':
            return hand
        played = hand['step']
        time.sleep(random.uniform(*think))
        if hand['playable']:
            player.game(t='play', step=played, card=random.choice(hand['playable']))
        elif hand['canPass'] and (not hand['bids'] or random.random() < .8):
            player.game(t='pass', step=played)
        elif hand['bids']:
            player.game(t='bid', step=played, contract=random.choice(hand['bids']))
        elif hand['callable']:
            player.game(t='call', step=played, card=random.choice(hand['callable']))
        elif hand['canChooseHalf']:
            player.game(t='half', step=played, index=random.randrange(2))
        elif hand['layAwayCount']:
            must = hand['mustLayAway']
            free = [card for card in hand['canLayAway'] if card not in must]
            player.game(t='layAway', step=played, cards=must + random.sample(free, hand['layAwayCount'] - len(must)))
        else:
            player.game(t='announce', step=played, bonuses=[], doubles=[target for target in hand['canDouble'] if random.random() < .2])


SWIPE_OPPOSITES = {'UP': 'DOWN', 'DOWN': 'UP', 'LEFT': 'RIGHT', 'RIGHT': 'LEFT'}


def wanted_swipes(arrows):
    return [arrow['points'] if arrow['rule'] == 'ALONG' else SWIPE_OPPOSITES[arrow['points']] for arrow in arrows if arrow['rule'] != 'DONT']


def play_swipe_match(player, react=lambda: random.uniform(.3, .6), last_right_round=1000):
    """Swipes right up to [last_right_round] and wrong after it, until the match ends; the matchEnd payload, None when it stopped."""
    seen, played = match_frames(player), 0
    while True:
        frame = player.socket.wait(lambda f: (f['type'] == 'game' and (f['payload']['t'] == 'matchEnd'
                                              or f['payload']['t'] == 'roundStart' and f['payload']['round'] > played))
                                   or (f['type'] == 'lobby' and f['phase'] == 'LOBBY' and played > 0), 60, seen)
        if frame is None or frame['type'] == 'lobby':
            return None
        start = frame['payload']
        if start['t'] == 'matchEnd':
            return start
        played, reaction, swipes = start['round'], react(), wanted_swipes(start['arrows'])
        if player.id not in start['aliveIds']:
            continue
        if played > last_right_round:
            swipes = [SWIPE_OPPOSITES[swipe] for swipe in swipes] or ['UP']
        if swipes:
            time.sleep(max(0, start['startsAt'] / 1000 + reaction - time.time()))
            player.game(t='swipe', round=played, directions=swipes, reactionMillis=int(reaction * 1000))


def play_schneaggo_match(player, think=(.3, 1)):
    """Plays Schneaggo with random cards, mostly calls out the last one, throws in and catches when it can; the matchEnd payload, None when it stopped."""
    seen, played = match_frames(player), 0

    def is_mine(hand):
        return hand['step'] > played and (hand['playable'] or hand['throwable'] or hand['canDraw'] or hand['canPass'])
    while True:
        frame = player.socket.wait(lambda f: (f['type'] == 'game' and (f['payload']['t'] == 'matchEnd' or f['payload']['t'] == 'hand' and is_mine(f['payload'])))
                                   or (f['type'] == 'lobby' and f['phase'] == 'LOBBY' and played > 0), 300, seen)
        if frame is None or frame['type'] == 'lobby':
            return None
        hand = frame['payload']
        if hand['t'] == 'matchEnd':
            return hand
        played = hand['step']
        time.sleep(random.uniform(*think))
        seats = next(s['seats'] for s in reversed(player.games('state')) if s['step'] == played)
        for seat in seats:
            if seat['isCatchable'] and seat['userId'] != player.id:
                player.game(t='catch', seat=seat['seat'])
        if hand['canCall'] and random.random() < .8:
            player.game(t='call')
        others = [s['seat'] for s in seats if s['userId'] != player.id]
        if hand['playable']:
            player.game(t='play', step=played, cardId=random.choice(hand['playable']), color=random.choice(['ORANGE', 'TEAL', 'PURPLE', 'PINK']), targetSeat=random.choice(others))
        elif hand['throwable']:
            player.game(t='throwIn', step=played, cardId=hand['throwable'][0])
        else:
            player.game(t='draw' if hand['canDraw'] else 'pass', step=played)


def play_io_match(player, think=(.3, 1.2), extra_chance=0):
    """Drives around in Schneagg.io until the match ends: small loops, so some land is won; the matchEnd payload, None when it stopped.
    With [extra_chance] it tries to use an extra after a turn, whether it holds one or not."""
    seen, angle, turn = match_frames(player), random.uniform(-3, 3), random.choice((-1, 1))
    while True:
        frame = player.socket.wait(lambda f: f['type'] == 'game' and f['payload']['t'] == 'matchEnd'
                                   or f['type'] == 'lobby' and f['phase'] == 'LOBBY', random.uniform(*think), seen)
        if frame:
            return frame['payload'] if frame['type'] == 'game' else None
        if player.socket.closed.is_set():
            return None
        angle = (angle + turn * random.uniform(.8, 1.6) + 3.14159) % 6.28318 - 3.14159
        player.game(t='steer', angle=angle)
        if random.random() < extra_chance:
            player.game(t='useExtra')


def io_state(player):
    """What an app knows from the newest snapshot and the ticks after it: land, trails, scores, snails."""
    frames = [f['payload'] for f in player.socket.frames if f['type'] == 'game']
    start = max(i for i, f in enumerate(frames) if f['t'] == 'snapshot')
    snapshot, land, trails = frames[start], {}, {}
    scores, snails = {row[0]: row for row in snapshot['scores']}, snapshot['snails']

    def own(row):
        land.update({tile: row[0] for tile in range(row[1], row[1] + row[2])})
    for row in snapshot['owners']:
        own(row)
    for row in snapshot['trails']:
        trails[row[0]] = row[1:]
    for tick in (f for f in frames[start:] if f['t'] == 'tick'):
        for slot in tick['trailClear']:
            trails.pop(slot, None)
        for row in tick['trailAdd']:
            trails[row[0]] = trails.get(row[0], []) + row[1:]
        for row in tick['own']:
            own(row)
        scores.update({row[0]: row for row in tick.get('scores', [])})
        snails = tick['snails']
    return {'land': {tile: slot for tile, slot in land.items() if slot >= 0}, 'trails': {slot: tiles for slot, tiles in trails.items() if tiles},
            'scores': scores, 'snails': snails}


def distance_meters(lat1, long1, lat2, long2):
    a, b = math.radians(lat1), math.radians(lat2)
    h = math.sin((b - a) / 2) ** 2 + math.cos(a) * math.cos(b) * math.sin(math.radians(long2 - long1) / 2) ** 2
    return 6_371_000 * 2 * math.atan2(math.sqrt(h), math.sqrt(1 - h))


def main():
    args = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    args.add_argument('--port', type=int, required=True)
    args.add_argument('--password', required=True)
    args.add_argument('--users', required=True, help='user names, comma separated')
    where = args.add_mutually_exclusive_group(required=True)
    where.add_argument('--join', metavar='LOBBY_ID')
    where.add_argument('--create', action='store_true')
    args.add_argument('--game', default='SCHNEAGGGUESS_LIVE')
    args.add_argument('--mode', default='POINTS', choices=['POINTS', 'DUEL'])
    args.add_argument('--region')
    args.add_argument('--public', action='store_true')
    args.add_argument('--skill', type=float, default=0.8, help='0 to 1, 1 = always the exact place')
    args.add_argument('--wait', type=float, default=0, help='seconds others have to join')
    o = args.parse_args()

    http = Http(o.port)
    players = [Player(http, o.port, name, o.password).connect() for name in o.users.split(',')]
    lobby_id = o.join
    if o.create:
        host = players[0]
        host.socket.send(type='createLobby', gameId=o.game, visibility='PUBLIC' if o.public else 'FRIENDS')
        lobby_id = host.wait_type('lobby')['lobbyId']
        if o.game == 'SCHNEAGGGUESS_LIVE':
            host.socket.send(type='setSettings', settings={'mode': o.mode, **({'region': o.region} if o.region else {})})
    print('lobby', lobby_id, flush=True)
    for player in players[1 if o.create else 0:]:
        player.socket.send(type='joinLobby', lobbyId=lobby_id)
    time.sleep(o.wait)
    for player in players:
        if not player.wait_type('lobby'):
            raise SystemExit(f"{player.name} could not join: {[f for f in player.socket.frames if f['type'] == 'error']}")
        player.socket.send(type='setReady', ready=True)
    if o.create:
        players[0].wait_lobby(lambda l: all(m['ready'] for m in l['members'] if m['role'] == 'PLAYER'), timeout=300)
        players[0].socket.send(type='start')

    ends = {}

    def play(player):
        if player.wait_type('lobby')['gameId'] == 'SCHNEAGGGUESS_LIVE':
            ends[player.name] = play_guess_match(player, o.skill, log=lambda text: print(text, flush=True))
        elif player.lobby()['gameId'] == 'ODD_ONE_OUT_LIVE':
            ends[player.name] = play_odd_match(player)
        elif player.lobby()['gameId'] == 'BOOM_GRID_LIVE':
            ends[player.name] = play_boom_match(player)
        elif player.lobby()['gameId'] == 'TOWER_LIVE':
            ends[player.name] = play_tower_match(player)
        elif player.lobby()['gameId'] == 'WHO_WROTE_IT_LIVE':
            ends[player.name] = play_who_match(player)
        elif player.lobby()['gameId'] == 'MAZE_LIVE':
            ends[player.name] = play_maze_match(player)
        elif player.lobby()['gameId'] == 'CHESS_LIVE':
            ends[player.name] = play_chess_match(player)
        elif player.lobby()['gameId'] == 'SALT_LIVE':
            ends[player.name] = play_salt_match(player)
        elif player.lobby()['gameId'] == 'YATZI_LIVE':
            ends[player.name] = play_yatzi_match(player)
        elif player.lobby()['gameId'] == 'UNDERCOVER_LIVE':
            ends[player.name] = play_undercover_match(player)
        elif player.lobby()['gameId'] == 'JASS_LIVE':
            ends[player.name] = play_jass_match(player)
        elif player.lobby()['gameId'] == 'TAROCK_LIVE':
            ends[player.name] = play_tarock_match(player)
        elif player.lobby()['gameId'] == 'SWIPE_LIVE':
            ends[player.name] = play_swipe_match(player)
        elif player.lobby()['gameId'] == 'SCHNEAGGO_LIVE':
            ends[player.name] = play_schneaggo_match(player)
        elif player.lobby()['gameId'] == 'SCHNEAGG_IO':
            ends[player.name] = play_io_match(player)
        else:
            ends[player.name] = play_turn_match(player)
    threads = [threading.Thread(target=play, args=(player,)) for player in players]
    [t.start() for t in threads]
    [t.join() for t in threads]
    names = {player.id: player.name for player in players}
    for standing in (next(iter(ends.values())) or {}).get('standings', []) if o.game == 'SCHNEAGGGUESS_LIVE' else []:
        print(standing['place'], names.get(standing['userId'], standing['userId']), standing['totalPoints'], standing['health'])
    for standing in (next(iter(ends.values())) or {}).get('standings', []) if o.game == 'ODD_ONE_OUT_LIVE' else []:
        print(standing['place'], names.get(standing['userId'], standing['userId']), standing['points'], standing['bestReactionMillis'])
    for standing in (next(iter(ends.values())) or {}).get('standings', []) if o.game == 'YATZI_LIVE' else []:
        print(standing['place'], names.get(standing['userId'], standing['userId']), standing['totalScore'])
    if o.game == 'UNDERCOVER_LIVE':
        end = next(iter(ends.values())) or {}
        print(end.get('winner'), end.get('civilianWord'), end.get('undercoverWord'), {names.get(p['userId']): p['role'] for p in end.get('players', [])})
    if o.game == 'JASS_LIVE':
        end = next(iter(ends.values())) or {}
        print('totals', end.get('totals'), 'winners', [names.get(i, i) for i in end.get('winnerIds', [])], 'rounds', end.get('rounds'))
    for row in (next(iter(ends.values())) or {}).get('results', []) if o.game == 'SCHNEAGG_IO' else []:
        print('slot', row['slot'], names.get(row['userId'], 'bot'), 'points', row['points'], 'kills', row['kills'], 'land', row['landTiles'])
    if 'winnerId' in (next(iter(ends.values())) or {}):
        end = next(iter(ends.values()))
        print(end['reason'], 'winner:', names.get(end['winnerId'], end['winnerId']))
    for player in players:
        player.socket.close()
    sys.exit(0 if all(ends.values()) else 1)


if __name__ == '__main__':
    main()
