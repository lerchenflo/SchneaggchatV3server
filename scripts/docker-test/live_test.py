#!/usr/bin/env python3
"""
Test of the live games socket (/gamews) against a running server: connection rules, lobbies, rights,
broken frames, and whole Schneaggguess matches. Started by `run.sh live`, standard library only.

Usage: live_test.py LOG MONGO_CONTAINER PORT PASSWORD SERVER_CONTAINER [GAME_ID...], which it stops at the end.
With game ids only the parts of these games run. `live_test.py --check-games GAME_ID...` only says whether they can.
"""
import json, math, os, random, re, subprocess, sys, threading, time, traceback

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))  # python3 -I leaves the script's folder out
from live_client import Http, LiveSocket, Player, SaltEyes, boom_ring, distance_meters, io_state, jass_points, place_of, play_blockfall_match, play_boom_match, play_chess_match, play_guess_match, play_io_match, play_jass_match, play_maze_match, play_odd_match, play_salt_match, play_schneaggo_match, play_swipe_match, play_tarock_match, play_tower_match, play_turn_match, play_undercover_match, play_wordle_match, play_yatzi_match, wanted_swipes, wordle_colors, yatzi_points

GUESS = 'SCHNEAGGGUESS_LIVE'
GAMES = [
    GUESS, 'TIC_TAC_TOE_LIVE', 'FOUR_IN_A_ROW_LIVE', 'ODD_ONE_OUT_LIVE', 'YATZI_LIVE', 'UNDERCOVER_LIVE', 'JASS_LIVE',
    'SCHNEAGG_IO', 'WORDLE_LIVE', 'BLOCKFALL_LIVE', 'TOWER_LIVE', 'BOOM_GRID_LIVE', 'WHO_WROTE_IT_LIVE', 'MAZE_LIVE',
    'CHESS_LIVE', 'SALT_LIVE', 'TAROCK_LIVE', 'SWIPE_LIVE', 'SCHNEAGGO_LIVE', 'DRAW_GUESS_LIVE', 'SCHNEAGG_RODEO_LIVE',
    'RUNNER_LIVE', 'RACER_LIVE', 'BLACKJACK_LIVE', 'ELEMENTS_LIVE', 'CATEGORIES_LIVE',
]
# The parts that play a game. Those that are not here test the lobby and the connection, and only run in a full run.
GAMES_OF_PARTS = {
    'points_match': [GUESS], 'duel_match': [GUESS], 'spectators': [GUESS],
    'turn_games': ['TIC_TAC_TOE_LIVE', 'FOUR_IN_A_ROW_LIVE'], 'join_match': ['TIC_TAC_TOE_LIVE'], 'switches': ['TIC_TAC_TOE_LIVE'],
    'odd_one_out': ['ODD_ONE_OUT_LIVE'], 'odd_one_out_crowd': ['ODD_ONE_OUT_LIVE'], 'yatzi': ['YATZI_LIVE'], 'undercover': ['UNDERCOVER_LIVE'],
    'jass': ['JASS_LIVE'], 'jass_steigern': ['JASS_LIVE'], 'jass_steigern_five': ['JASS_LIVE'], 'jass_with_bots': ['JASS_LIVE'],
    'schneagg_io': ['SCHNEAGG_IO'], 'schneagg_io_best_of_three': ['SCHNEAGG_IO'], 'wordle': ['WORDLE_LIVE'], 'blockfall': ['BLOCKFALL_LIVE'],
    'tower': ['TOWER_LIVE'], 'boom_grid': ['BOOM_GRID_LIVE'], 'who_wrote_it': ['WHO_WROTE_IT_LIVE'], 'maze': ['MAZE_LIVE'], 'chess': ['CHESS_LIVE'],
    'salt': ['SALT_LIVE'], 'tarock': ['TAROCK_LIVE'], 'swipe': ['SWIPE_LIVE'], 'schneaggo': ['SCHNEAGGO_LIVE'], 'draw_guess': ['DRAW_GUESS_LIVE'],
    'rodeo': ['SCHNEAGG_RODEO_LIVE'], 'runner': ['RUNNER_LIVE'], 'racer': ['RACER_LIVE'], 'blackjack': ['BLACKJACK_LIVE'], 'elements': ['ELEMENTS_LIVE'],
    'party': ['PARTY_LIVE'],
    'against_bots': ['TIC_TAC_TOE_LIVE', 'ODD_ONE_OUT_LIVE', GUESS, 'BOOM_GRID_LIVE', 'BLOCKFALL_LIVE', 'SWIPE_LIVE'],
}


def problem_with(wanted):
    """None when every game in [wanted] has a part."""
    playable = sorted({game for games in GAMES_OF_PARTS.values() for game in games})
    unknown = [game for game in wanted if game not in GAMES and game not in playable]
    untested = [game for game in wanted if game in GAMES and game not in playable]
    if not unknown and not untested:
        return None
    return '\n'.join([f'Unknown game: {game}' for game in unknown] + [f'The live test has no part for {game} yet' for game in untested]
                     + ['Games it can play: ' + ' '.join(playable)])


if sys.argv[1:2] == ['--check-games']:
    sys.exit(problem_with(sys.argv[2:]))

LOG, MONGO, PORT, PASSWORD, SERVER = sys.argv[1], sys.argv[2], int(sys.argv[3]), sys.argv[4], sys.argv[5]
WANTED = list(dict.fromkeys(sys.argv[6:]))
if problem_with(WANTED):
    sys.exit(problem_with(WANTED))
http = Http(PORT)
results = []
JASS_MATCH_SECONDS = 500  # a round takes about 30 s, every trick lies on the table for 2 s
SEED = int(os.environ.get('SEED') or random.randrange(10 ** 9))
random.seed(SEED)
# ERROR lines every local run has: no push keys in the container
ALLOWED_ERRORS = ('init_apns', 'init_firebase', 'send_fcm', 'send_apns')


def check(ok, label, info=''):
    results.append((bool(ok), label))
    print(('ok   ' if ok else 'FAIL ') + label + (f' | {str(info)[:300]}' if info != '' and not ok else ''), flush=True)


def is_wanted(game_id):
    return not WANTED or game_id in WANTED


def equal(got, want, label):
    check(got == want, label, f'got {got}, want {want}')


def mongo(js):
    done = subprocess.run(['docker', 'exec', MONGO, 'mongosh', '--quiet', 'db', '--eval', js], capture_output=True, text=True)
    return done.stdout.strip() + done.stderr.strip()


def create_users(*names):
    mongo("const u = db.users.findOne({username: 'testaccount'});" + ''.join(
        f"db.users.insertOne({{...u, _id: new ObjectId(), username: '{n}', email: '{n}@test.local'}});" for n in names))
    return [Player(http, PORT, n, PASSWORD) for n in names]


def befriend(a, b):
    http.call('POST', f'/users/addfriend/{b.id}', a.token)
    http.call('POST', f'/users/addfriend/{a.id}', b.token)


def block(blocker, blocked):
    """There is no route for it yet, so the row goes into the database."""
    low, high = sorted((blocker.id, blocked.id))
    moment = '{epochSeconds: NumberLong(1), nanosecondsOfSecond: NumberInt(0)}'
    mongo(f"db.users_friendships.insertOne({{userId1: ObjectId('{low}'), userId2: ObjectId('{high}'), requesterId: ObjectId('{blocker.id}'), "
          f"status: 'BLOCKED', createdAt: {moment}, updatedAt: {moment}}})")


def blocked_people(host, blocked, blocker):
    host.connect()
    lobby_id = make_lobby(host)
    block(host, blocked)
    block(blocker, host)
    for player, who in ((blocked, 'blocked by the host'), (blocker, 'who blocked the host')):
        player.connect()
        time.sleep(1)
        check(not any(i['lobbyId'] == lobby_id for f in player.socket.frames if f['type'] == 'lobbies' for i in f['items']), f'{who}: the PUBLIC lobby is not listed')
        for as_spectator in (False, True):
            equal(player.ask(type='joinLobby', lobbyId=lobby_id, asSpectator=as_spectator), 'LOBBY_NOT_FOUND', f'{who}: joining, asSpectator {as_spectator}')
        player.ask(type='joinLobby', lobbyId='f' * 24)
        messages = {f['message'] for f in player.socket.frames if f['type'] == 'error'}
        equal(len(messages), 1, f'{who}: the answer is the one for an unknown lobby, word by word')


def make_lobby(host, *others, visibility='PUBLIC', **settings):
    host.socket.send(type='createLobby', gameId=GUESS, visibility=visibility)
    lobby_id = host.wait_lobby(lambda l: l['hostId'] == host.id and len(l['members']) == 1 and l['phase'] == 'LOBBY')['lobbyId']
    if settings:
        host.socket.send(type='setSettings', settings=settings)
    for player in others:
        player.socket.send(type='joinLobby', lobbyId=lobby_id)
    host.wait_lobby(lambda l: len(l['members']) == 1 + len(others) and all(l['settings'][k] == v for k, v in settings.items()))
    return lobby_id


def start(host, *players, first='roundStart'):
    """Everybody is ready and the host starts; the [first] frame of the match of everybody."""
    everybody = (host, *players)
    for player in everybody:
        player.socket.send(type='setReady', ready=True)
    host.wait_lobby(lambda l: sum(m['ready'] for m in l['members']) == len(everybody))
    marks = [len(p.socket.frames) for p in everybody]
    host.socket.send(type='start')
    firsts = [p.wait_game(first, 15, start=mark) for p, mark in zip(everybody, marks)]
    if not firsts[0]:
        print(f"no {first} for {host.name}, refused with {[f['code'] for f in host.socket.frames[marks[0]:] if f['type'] == 'error']}")
    return firsts


def wait_for_round(payload):
    time.sleep(max(0, payload['startsAt'] / 1000 - time.time()) + .05)


# ── Parts: each has its own users, so they run side by side ──

def connection_rules(p, q):
    equal(LiveSocket(PORT, None).status, 401, 'no token: 401 at the handshake')
    equal(LiveSocket(PORT, 'nonsense').status, 401, 'broken token: 401')
    head, body, sign = p.token.split('.')
    equal(LiveSocket(PORT, f'{head}.{q.token.split(".")[1]}.{sign}').status, 401, "another user's id under the own signature: 401")
    equal(LiveSocket(PORT, None, path=f'/gamews?token={p.token}').status, 401, 'a token in the address does not count')

    old = LiveSocket(PORT, p.token, hello=False)
    old.send(type='hello', protocol=99)
    old.closed.wait(5)
    equal(old.close_code, 4001, 'wrong protocol: 4001')

    silent = LiveSocket(PORT, p.token, hello=False)
    silent.send(type='createLobby', gameId=GUESS, visibility='PUBLIC')
    silent.send_raw(b'{broken')
    check(silent.wait(lambda f: True, 1) is None, 'nothing is answered before hello')
    silent.closed.wait(14)
    equal(silent.close_code, 4002, 'no hello within 10 s: 4002')

    p.connect()
    first = p.socket
    make_lobby(p)
    p.connect()
    first.closed.wait(5)
    equal(first.close_code, 4000, 'a second connection closes the first with 4000')
    lobby = p.wait_type('lobby')
    welcome = p.wait_type('welcome')
    check(lobby and welcome['lobbyId'] == lobby['lobbyId'] and lobby['members'][0]['connected'], 'the lobby moves to the new connection', welcome)
    equal(welcome['userId'], p.id, 'welcome names the user of the token')
    equal(p.ask(type='hello', protocol=1), 'BAD_MESSAGE', 'hello twice')
    equal([g['gameId'] for g in welcome['games']], GAMES, 'welcome lists the games')

    q.connect()
    http.call('POST', '/auth/logout', q.token, {'allDevices': True})
    equal(LiveSocket(PORT, q.token).status, 401, 'after a logout the token opens no game socket')
    q.socket.closed.wait(63)
    equal(q.socket.close_code, 4004, 'and an open one closes within 60 s')
    check(not p.socket.closed.is_set(), 'other users stay connected')


def broken_frames(p):
    p.connect()
    make_lobby(p)
    frames = [b'', b'{', b'[]', b'null', b'"x"', b'{"type":null}', b'{"type":"nope"}', b'{"type":["start"]}', b'{"type":"setReady","ready":"true"}',
              b'{"type":"joinLobby","lobbyId":"zzz"}', b'{"type":"kick","userId":{"$ne":null}}', b'{"type":"setSettings","settings":{"mode":5}}',
              b'{"type":"game"}', b'{"type":"game","payload":"x"}', b'[' * 4000, '{"type":"ä€😀"}'.encode(), b'{"type":"hello","protocol":1e400}']
    for frame in frames:
        mark = len(p.socket.frames)
        p.socket.send_raw(frame)
        error = p.wait_type('error', 5, start=mark)
        equal(error and error['code'], 'BAD_MESSAGE', f'broken frame {frame[:45]!r}')
    check(not p.socket.closed.is_set(), 'broken frames leave the connection open')

    p.socket.send_raw(json.dumps({'type': 'suggestGame', 'gameId': 'x' * 5000}).encode())
    p.socket.closed.wait(5)
    equal(p.socket.close_code, 1009, 'a frame over 4 KB: 1009')
    p.connect()
    p.socket.send_raw(b'\x00\x01', opcode=2)
    p.socket.closed.wait(5)
    check(p.socket.close_code == 1003, 'a binary frame: 1003', ('closed' if p.socket.closed.is_set() else 'still open', p.socket.close_code))

    p.connect()
    began = time.time()
    while not p.socket.closed.is_set() and time.time() - began < 12:
        p.socket.send(type='setReady', ready=True)
        time.sleep(.004)
    codes = [f['code'] for f in p.socket.frames if f['type'] == 'error']
    check(codes and set(codes) == {'RATE_LIMITED'} and len(codes) <= 7, 'too many frames: RATE_LIMITED, once per second', codes)
    equal(p.socket.close_code, 4003, 'a flood of 5 s: 4003')
    p.connect()
    check(p.wait_type('lobby', 5), 'after the flood: back in the own lobby')
    equal(p.ask(type='setReady', ready='x'), 'BAD_MESSAGE', 'after the flood: with a fresh limit')


def lobby_rights(host, friend, stranger):
    befriend(host, friend)
    for player in (host, friend, stranger):
        player.connect()
    check(friend.wait_type('online', 5, friendIds=[host.id]), 'online shows the friend')
    lobby_id = make_lobby(host, visibility='FRIENDS')
    seen = friend.socket.wait(lambda f: f['type'] == 'lobbies' and any(i['lobbyId'] == lobby_id for i in f['items']), 5)
    check(seen and next(i for i in seen['items'] if i['lobbyId'] == lobby_id)['joinAs'] == 'PLAYER', 'a friend sees the FRIENDS lobby')
    check(not any(i['lobbyId'] == lobby_id for f in stranger.socket.frames if f['type'] == 'lobbies' for i in f['items']), 'a stranger does not')
    equal(stranger.ask(type='joinLobby', lobbyId=lobby_id), 'NOT_ALLOWED', 'a stranger can not join it')
    equal(stranger.ask(type='kick', userId=host.id), 'NOT_MEMBER', 'a frame for a lobby one is not in')
    equal(stranger.ask_game(t='guess', round=1, lat=1, long=1), 'NOT_MEMBER', 'a game frame without a lobby')
    equal(stranger.ask(type='answerInvite', lobbyId=lobby_id, accept=True), 'INVITE_EXPIRED', 'an invite nobody sent')
    equal(host.ask(type='invite', userId=stranger.id), 'NOT_FRIENDS', 'inviting a stranger')

    host.socket.send(type='setVisibility', visibility='PRIVATE')
    host.wait_lobby(lambda l: l['visibility'] == 'PRIVATE')
    equal(friend.ask(type='joinLobby', lobbyId=lobby_id), 'NOT_ALLOWED', 'PRIVATE: also a friend needs an invite')
    host.socket.send(type='invite', userId=friend.id)
    check(friend.wait_type('invite', 5, lobbyId=lobby_id, fromUserId=host.id), 'the invite arrives')
    friend.connect()
    check(friend.wait_type('invite', 5, lobbyId=lobby_id), 'and comes again after a reconnect')
    friend.socket.send(type='answerInvite', lobbyId=lobby_id, accept=True)
    check(host.wait_lobby(lambda l: len(l['members']) == 2), 'and lets the friend in')

    for frame in ({'type': 'setVisibility', 'visibility': 'PUBLIC'}, {'type': 'setGame', 'gameId': GUESS}, {'type': 'start'}, {'type': 'cancelStart'},
                  {'type': 'setSettings', 'settings': {'rush': True}}, {'type': 'kick', 'userId': host.id}, {'type': 'toLobby'}):
        equal(friend.ask(**frame), 'NOT_HOST', f"not the host: {frame['type']}")
    # Ids in a frame never change who sends it
    equal(friend.ask(type='start', userId=host.id, hostId=host.id), 'NOT_HOST', "the host's id in the frame does not help")
    equal(host.ask(type='setSettings', settings={'region': 'AT-9'}), 'BAD_SETTINGS', 'an unknown region')
    equal(host.ask(type='setSettings', settings={'mode': 'DUEL', 'nope': True}), 'BAD_SETTINGS', 'an unknown setting')
    equal(host.lobby()['settings']['mode'], 'POINTS', 'a refused patch changes nothing')
    equal(host.ask(type='start'), 'NOT_ALL_READY', 'start before everybody is ready')
    equal(friend.ask_game(t='guess', round=1, lat=1, long=1), 'NOT_RUNNING', 'a guess before the match')

    host.socket.send(type='kick', userId=friend.id)
    check(friend.wait_type('lobbyLeft', 5, reason='KICKED'), 'kicked')
    equal(friend.ask(type='joinLobby', lobbyId=lobby_id), 'KICKED', 'a kicked user stays out')
    friend.connect()
    equal(friend.wait_type('welcome')['lobbyId'], None, 'and has no lobby after a reconnect')


def invited_people(host, first, second, friend_of_first, stranger):
    """Only friends of an invited person, the sender and others who were invited see who is invited."""
    befriend(host, first)
    befriend(host, second)
    befriend(first, friend_of_first)
    for player in (host, first, second, friend_of_first, stranger):
        player.connect()
    lobby_id = make_lobby(host)
    for player in (friend_of_first, stranger):
        player.socket.send(type='joinLobby', lobbyId=lobby_id)
        player.wait_lobby(lambda l: l['lobbyId'] == lobby_id)

    def sees(player, *invited):
        want = {p.id for p in invited}
        return player.wait_lobby(lambda l: {i['userId'] for i in l['invites']} == want)

    def told_stranger():
        return [i for f in stranger.socket.frames if f['type'] == 'lobby' for i in f['invites']]

    for player in (first, second):
        host.socket.send(type='invite', userId=player.id)
    check(sees(host, first, second), 'the sender sees both invites')
    check(sees(friend_of_first, first), 'a friend sees only the invited friend')
    first.socket.send(type='answerInvite', lobbyId=lobby_id, accept=True)
    check(sees(first, second), 'who came in by an invite sees who else is invited')
    check(sees(friend_of_first), 'an accepted invite is gone')
    check(stranger.wait_lobby(lambda l: len(l['members']) == 4), 'the stranger sees the new member')
    equal(told_stranger(), [], 'but never heard of an invite')


def lobby_chat(host, second, outsider):
    """Everybody in the lobby gets a chat message, also during a match; nobody else does, and it is kept nowhere."""
    everybody = (host, second, outsider)
    for player in everybody:
        player.connect()
    lobby_id = make_lobby(host, second)

    def said(player):
        return [f for f in player.socket.frames if f['type'] == 'chat']

    def arrives(sender, text, where):
        sender.socket.send(type='chat', text=text)
        for player in (host, second):
            got = player.wait_type('chat', 5, text=text)
            equal(got, {'type': 'chat', 'lobbyId': lobby_id, 'userId': sender.id, 'text': text, 'outOnly': False}, f'chat {where}: {player.name} gets the message of {sender.name}')

    arrives(host, 'chatty text: who wants to play?', 'in the lobby')
    arrives(second, 'chatty text ' + 'ä' * 188, 'with 200 characters')
    count = len(said(host))
    for text, what in (('', 'an empty text'), (' \n ', 'only spaces'), ('x' * 201, '201 characters'), (5, 'a number')):
        equal(second.ask(type='chat', text=text), 'BAD_MESSAGE', f'chat: {what}')
    equal(outsider.ask(type='chat', text='chatty text of an outsider'), 'NOT_MEMBER', 'chat: writing without a lobby')

    check(all(start(host, second)), 'chat: the match starts')
    host.wait_lobby(lambda l: l['phase'] == 'RUNNING')
    arrives(second, 'chatty text during the match', 'during a match')
    time.sleep(.5)
    equal([len(said(p)) for p in (host, second)], [count + 1] * 2, 'chat: every message comes once, a refused one never')
    equal(said(outsider), [], 'chat: nobody outside the lobby gets a message')
    second.connect()
    check(second.wait_type('lobby', 5) and not said(second), 'chat: old messages do not come again after a reconnect')
    leaked = [line for line in open(LOG, errors='ignore') if 'chatty text' in line]
    equal(leaked, [], 'chat: no text is in the server log')


def odd_lobby(host, *others):
    """A lobby of Odd One Out with 10 rounds and everybody ready, started; the first roundStart of the host."""
    make_lobby(host, *others)
    host.socket.send(type='setGame', gameId='ODD_ONE_OUT_LIVE')
    host.wait_lobby(lambda l: l['gameId'] == 'ODD_ONE_OUT_LIVE')
    host.socket.send(type='setSettings', settings={'rounds': '10'})
    host.wait_lobby(lambda l: l['settings']['rounds'] == '10')
    return start(host, *others)[0]


def play_odd(*plans):
    """[plans]: (player, keyword arguments for play_odd_match); the matchEnd of everybody."""
    ends = {}
    threads = [threading.Thread(target=lambda p=p, how=how: ends.update({p.name: play_odd_match(p, **how)})) for p, how in plans]
    [t.start() for t in threads]
    [t.join(120) for t in threads]
    return [ends.get(p.name) for p, _ in plans]


def odd_one_out(host, second, watcher):
    """Two players, one of them with a slow line; refused taps, a spectator, a reconnect."""
    for player in (host, second, watcher):
        player.connect()
    first = odd_lobby(host, second)
    check(first and first == second.games('roundStart')[0], 'odd one out: both get the same grid')
    odd, wrong = first['grid']['oddIndex'], (first['grid']['oddIndex'] + 1) % first['grid']['size'] ** 2

    def tap(player, index, number=1):
        return player.ask_game(t='tap', round=number, index=index, reactionMillis=300)
    equal(tap(host, odd), 'WRONG_ROUND', 'a tap before the grid is shown')
    watcher.socket.send(type='joinLobby', lobbyId=host.lobby()['lobbyId'])
    snap = watcher.wait_game('snapshot', 5)
    check(snap and snap['grid'] == first['grid'] and snap['rounds'] == 10 and snap['myTap'] is None, 'a spectator joins the running match', snap)
    wait_for_round(first)
    equal(tap(host, 99), 'BAD_TAP', 'a tile that does not exist')
    equal(host.ask_game(t='tap', round=1, index='1', reactionMillis=300), 'BAD_MESSAGE', 'a text as tile')
    equal(tap(watcher, odd), 'NOT_PLAYER', 'a spectator can not tap')
    host.game(t='tap', round=1, index=wrong, reactionMillis=300)
    check(watcher.wait_game('out', 5, round=1, userId=host.id), 'a wrong tap is out, everybody sees it')
    equal(tap(host, odd), 'ALREADY_TAPPED', 'no second tap')
    host.connect()
    snap = host.wait_game('snapshot', 5)
    check(snap and snap['round'] == 1 and snap['myTap'] == wrong and snap['outUserIds'] == [host.id], 'a reconnect brings back the round and the own tap', snap)

    # The host sees it earlier, but every tap of theirs is on its way for 0.2 s, longer than the other one is slower
    ends = play_odd((host, {'react': lambda: .35, 'line': .2, 'mistakes': 0}), (second, {'react': lambda: .45, 'mistakes': 0}))
    end = watcher.wait_game('matchEnd', 10)
    check(end and end == ends[0] == ends[1], 'the same matchEnd for players and spectators', (end, ends))
    rounds = [r for r in watcher.games('roundEnd') if len(r['taps']) == 2 and all(t['isRight'] for t in r['taps'])]
    late_wins = [r for r in rounds if r['winnerId'] == host.id and r['taps'][0]['userId'] == second.id]
    check(len(late_wins) >= 5, 'a slow line costs nothing: the faster reaction wins although it arrives later', [r['taps'] for r in rounds])
    check(all(r['winnerId'] == min(r['taps'], key=lambda t: t['reactionMillis'])['userId'] for r in rounds), 'the smallest reaction always wins')
    equal([r['round'] for r in watcher.games('roundEnd')], list(range(1, 11)), 'a spectator saw every round')
    host.wait_lobby(lambda l: l['phase'] == 'ENDED')
    equal(mongo(f"print(db.games_scores.countDocuments({{userId: ObjectId('{host.id}')}}))"), '0', 'no highscore entry')


def odd_one_out_crowd(*players):
    for player in players:
        player.connect()
    host, *others = players
    check(odd_lobby(host, *others), f'odd one out with {len(players)} players starts')
    ends = play_odd(*[(p, {'react': lambda: random.uniform(.4, 1.8), 'line': random.uniform(0, .25), 'mistakes': .2}) for p in players])
    check(ends[0] and all(e == ends[0] for e in ends), 'the same matchEnd for all of them', [e and e['winnerIds'] for e in ends])
    rounds = host.games('roundEnd')
    equal(len(rounds), 10, 'ten rounds')
    check(all(p.games('roundEnd') == rounds for p in others), 'everybody saw the same rounds')
    for r in rounds:
        right = [t for t in r['taps'] if t['isRight']]
        fastest = min((t['reactionMillis'] for t in right), default=None)
        check((r['winnerId'] is None) if not right else r['winnerId'] in [t['userId'] for t in right if t['reactionMillis'] == fastest],
              f"round {r['round']}: the fastest right tap wins", r)
    won = [r['winnerId'] for r in rounds]
    check(ends[0] and all(s['points'] == won.count(s['userId']) for s in ends[0]['standings']), 'points = rounds won')


def boom_grid(*everybody):
    """Eight people play until the end; refused choices, a spectator, a reconnect, and nobody hears of a choice too early."""
    *players, watcher = everybody
    for player in everybody:
        player.connect()
    host = players[0]
    make_lobby(*players[:4])
    host.socket.send(type='setGame', gameId='BOOM_GRID_LIVE')
    lobby = host.wait_lobby(lambda l: l['gameId'] == 'BOOM_GRID_LIVE')
    for player in players[4:]:
        player.socket.send(type='joinLobby', lobbyId=lobby['lobbyId'])
    host.wait_lobby(lambda l: sum(m['role'] == 'PLAYER' for m in l['members']) == len(players))
    watcher.socket.send(type='joinLobby', lobbyId=lobby['lobbyId'], asSpectator=True)
    host.wait_lobby(lambda l: len(l['members']) == len(everybody))
    equal(host.lobby()['maxPlayers'], 8, 'boom grid: apps that did not say they can draw more get eight seats')
    host.socket.send(type='setSettings', settings={'rounds': '1'})
    host.wait_lobby(lambda l: l['settings']['rounds'] == '1')
    first = start(*players, first='turnStart')[0]
    check(first and first['gridSize'] == 6 and len({p['tile'] for p in first['players']}) == len(players) and first['rings'] == 0, 'boom grid: everybody starts on another tile', first)
    if not first:
        return
    equal(host.ask_game(t='choose', round=1, turn=1, move=None, bomb=0), 'WRONG_ROUND', 'a choice before the round starts')
    wait_for_round(first)
    own = next(p['tile'] for p in first['players'] if p['userId'] == host.id)
    equal(watcher.ask_game(t='choose', round=1, turn=1, move=None, bomb=0), 'NOT_PLAYER', 'a spectator can not choose')
    equal(host.ask_game(t='choose', round=1, turn=1, move=own, bomb=0), 'BAD_MOVE', 'the own tile is no move')
    equal(host.ask_game(t='choose', round=1, turn=1, move=None, bomb=36), 'BAD_MOVE', 'a bomb beside the grid')
    equal(host.ask_game(t='choose', round=1, turn=1, move='1', bomb=0), 'BAD_MESSAGE', 'a text as move')
    host.game(t='choose', round=1, turn=1, move=None, bomb=7)
    heard = watcher.wait_game('chosen', 5, round=1, userId=host.id)
    equal(sorted(heard or {}), ['round', 't', 'turn', 'userId'], 'the others only hear that somebody has chosen')
    host.connect()
    snap = host.wait_game('snapshot', 5)
    check(snap and (snap['myMove'], snap['myBomb']) == (None, 7) and host.id in snap['chosenIds'], 'a reconnect brings back the own choice', snap)
    watcher.connect()
    snap = watcher.wait_game('snapshot', 5)
    check(snap and snap['myMove'] is None and snap['myBomb'] is None and snap['lastReveal'] is None, 'a spectator gets no choice', snap)

    ends = {}
    threads = [threading.Thread(target=lambda p=p: ends.update({p.name: play_boom_match(p)})) for p in players]
    [t.start() for t in threads]
    [t.join(280) for t in threads]
    end = watcher.wait_game('matchEnd', 10)
    check(end and all(ends.get(p.name) == end for p in players), 'the same matchEnd for players and spectators', (end, ends))
    reveals = watcher.games('reveal')
    if not end or not reveals:
        return
    bomb = next((b['tile'] for b in reveals[0]['bombs'] if b['userId'] == host.id), None)
    equal(bomb, 7, 'the choice from before the reconnect counts')
    for r in reveals:
        bombed, left = {b['tile'] for b in r['bombs']}, [m for m in r['moves'] if m['userId'] not in r['leftIds']]
        check(sorted(r['hitIds']) == sorted(m['userId'] for m in left if m['to'] in bombed) and len({m['to'] for m in r['moves']}) == len(r['moves']),
              f"turn {r['turn']}: bombs hit after the moves, nobody shares a tile", r)
    check(all(r['turn'] in (3, 6) for r in reveals if r['ringFalls']), 'rings only fall after turns 3 and 6')
    alive = [p for p in reveals[-1]['players'] if p['isAlive']]
    check(len(alive) != 1 or end['winnerIds'] == [alive[0]['userId']], 'the last one wins', end)
    check(all(boom_ring(p['tile']) >= sum(r['ringFalls'] for r in reveals) for p in alive), 'nobody alive stands on a ring that is gone', alive)


def tower(host, slow_line, clumsy, watcher):
    """Three people build the same towers, one with a slow line; refused drops, a spectator, a reconnect, the blame."""
    players = (host, slow_line, clumsy)
    for player in (*players, watcher):
        player.connect()
    make_lobby(*players)
    host.socket.send(type='setGame', gameId='TOWER_LIVE')
    host.wait_lobby(lambda l: l['gameId'] == 'TOWER_LIVE')
    watcher.socket.send(type='joinLobby', lobbyId=host.lobby()['lobbyId'], asSpectator=True)
    host.wait_lobby(lambda l: len(l['members']) == 4)
    ends = {}
    plans = {host: {}, slow_line: {'line': .2, 'off': lambda: 0}, clumsy: {'off': lambda: random.choice((0, 0, 200, -200))}}
    threads = [threading.Thread(target=lambda p=p, how=how: ends.update({p.name: play_tower_match(p, **how)})) for p, how in plans.items()]
    [t.start() for t in threads]
    first = start(*players, first='bar')[0]['bar']
    builder = next(p for p in players if p.id == first['userId'])
    equal(builder.ask_game(t='drop', turn=1, slideMillis=0), 'NOT_YOUR_TURN', 'tower: a drop before the bar slides')
    equal(watcher.ask_game(t='drop', turn=1, slideMillis=0), 'NOT_PLAYER', 'a spectator can not build')
    equal(builder.ask_game(t='drop', turn='1', slideMillis=0), 'BAD_MESSAGE', 'a text as turn')

    watcher.wait_game('placed', 60)
    watcher.connect()
    snap = watcher.wait_game('snapshot', 5)
    check(snap and snap['blocks'][0]['userId'] is None and len(snap['order']) == 3, 'a reconnect brings back the tower', snap)
    [t.join(280) for t in threads]
    end = watcher.wait_game('matchEnd', 10)
    check(end and all(ends.get(p.name) == end for p in players), 'the same matchEnd for players and spectators', (end, ends))
    if not end:
        return
    bars = {f['bar']['turn']: f['bar'] for f in host.games('bar')}
    placed, falls = host.games('placed'), host.games('fallen')
    check(all(f['block']['userId'] == bars[f['turn']]['userId'] for f in placed), 'every block names its builder')
    equal({bar['axis'] for bar in bars.values()}, {'X', 'Z'}, 'tower: bars come from two directions')
    tops = {f['tower']: f['blocks'][-1] for f in host.games('towerStart')}
    for f in placed:
        kept = ('z', 'depth') if bars[f['turn']]['axis'] == 'X' else ('x', 'width')
        if any(f['block'][key] != tops[f['tower']][key] for key in kept):
            check(False, 'tower: only the axis of the bar is cut', f)
        tops[f['tower']] = f['block']
    check(all(f['userId'] == bars[f['turn']]['userId'] for f in falls), 'whoever dropped the last bar gets the blame', falls)
    equal([(t['height'], t['blamedId']) for t in end['towers']], [(f['height'], f['userId']) for f in falls], 'three towers with their height and the blame')
    mine = [f['block'] for f in placed if f['block']['userId'] == slow_line.id]
    check(all(b['isPerfect'] for b in mine) and not any(f['userId'] == slow_line.id for f in falls), 'a slow line costs nothing', mine)
    check(all(s['falls'] == sum(f['userId'] == s['userId'] for f in falls) for s in end['standings']), 'the falls are counted', end)
    host.wait_lobby(lambda l: l['phase'] == 'ENDED')


def who_wrote_it(*everybody):
    """Two rounds: refused frames, a reconnect, the host goes on, and nobody hears of an author before the reveal."""
    *players, watcher = everybody
    for player in everybody:
        player.connect()
    host, second, third, fourth = players
    lobby_id = make_lobby(*players)
    host.socket.send(type='setGame', gameId='WHO_WROTE_IT_LIVE')
    host.wait_lobby(lambda l: l['gameId'] == 'WHO_WROTE_IT_LIVE')
    host.socket.send(type='setSettings', settings={'rounds': '2', 'writeSeconds': '60', 'guessSeconds': '60'})
    host.wait_lobby(lambda l: l['settings']['rounds'] == '2')
    watcher.socket.send(type='joinLobby', lobbyId=lobby_id, asSpectator=True)
    host.wait_lobby(lambda l: len(l['members']) == len(everybody))
    first = start(*players, first='writeStart')[0]
    equal(first and sorted(first['players']), sorted(p.id for p in players), 'who wrote it: everybody writes')
    if not first:
        return
    equal(host.ask_game(t='write', round=1, text='early'), 'WRONG_PHASE', 'a text before the start')
    wait_for_round(first)
    equal(watcher.ask_game(t='write', round=1, text='me too'), 'NOT_PLAYER', 'a text of a spectator')
    equal(host.ask_game(t='write', round=1, text='x' * 201), 'BAD_TEXT', 'a text that is too long')
    equal(host.ask_game(t='write', round=1, text=' \u200b '), 'BAD_TEXT', 'a text with nothing to see')
    texts = {p.id: f'Something about number {n}' for n, p in enumerate(players)}
    for player in reversed(players):
        player.game(t='write', round=1, text=texts[player.id])
    guess = {p.id: p.wait_game('guessStart', 5, round=1) for p in everybody}
    check(all(guess.values()), 'it goes on as soon as everybody has written', guess)
    if not all(guess.values()):
        return
    equal(len({json.dumps((g['texts'], g['authorIds'])) for g in guess.values()}), 1, 'the same texts in the same order for everybody')
    ids = {text['text']: text['id'] for text in guess[watcher.id]['texts']}
    equal([guess[p.id]['ownTextId'] for p in everybody], [ids[texts[p.id]] for p in players] + [None], 'everybody only gets the id of the own text')
    right = {ids[texts[p.id]]: p.id for p in players if p is not host}
    equal(host.ask_game(t='assign', round=1, guesses={**right, ids[texts[host.id]]: host.id}, isDone=True), 'BAD_GUESS', 'a guess about the own text')
    equal(host.ask_game(t='assign', round=1, guesses={t: second.id for t in right}, isDone=True), 'BAD_GUESS', 'the same person twice')
    equal(host.ask_game(t='assign', round=1, guesses={ids[texts[second.id]]: 5}, isDone=True), 'BAD_MESSAGE', 'a number as person')
    host.game(t='assign', round=1, guesses=right, isDone=True)
    watcher.wait_game('done', 5, userId=host.id)
    host.connect()
    snap = host.wait_game('snapshot', 5)
    check(snap and snap['phase'] == 'GUESS' and snap['myGuesses'] == right and snap['myText'] == texts[host.id], 'a reconnect brings back the own text and guesses', snap)
    watcher.connect()
    snap = watcher.wait_game('snapshot', 5)
    check(snap and not snap['myGuesses'] and snap['myText'] is None and snap['ownTextId'] is None and snap['lastReveal'] is None, 'a spectator gets no secret', snap)
    check(not any(p.games('reveal') for p in everybody), 'no reveal so far')
    for player in (second, third, fourth):
        player.game(t='assign', round=1, guesses={}, isDone=True)
    reveal = watcher.wait_game('reveal', 5, round=1)
    equal(reveal and {t['id']: t['authorId'] for t in reveal['texts']}, {ids[texts[p.id]]: p.id for p in players}, 'the reveal has all authors')
    equal(reveal and [s['points'] for s in reveal['scores']], [3, 0, 0, 0], 'a point for each right one')
    equal(second.ask_game(t='next', round=1), 'NOT_HOST', 'only the host goes on')
    host.game(t='next', round=1)
    check(watcher.wait_game('writeStart', 5, round=2), 'the host goes on without waiting')

    for player in players:
        player.game(t='write', round=2, text=texts[player.id])
    check(watcher.wait_game('guessStart', 5, round=2), 'the second round')
    for player in players:
        player.game(t='assign', round=2, guesses={}, isDone=True)
    ends = [p.wait_game('matchEnd', 10) for p in everybody]
    check(ends[0] and all(e == ends[0] for e in ends), 'who wrote it: the same matchEnd for everybody', ends)
    equal(ends[0] and (ends[0]['winnerIds'], [s['recognized'] for s in ends[0]['standings']]), ([host.id], [0, 1, 1, 1]), 'the best one wins, and who was found how often')
    leaked = [line for line in open(LOG, errors='ignore') if 'Something about number' in line]
    equal(leaked, [], 'no text is in the server log')


def draw_guess(*everybody):
    """A whole round: refused frames, a reconnect and a viewer who joins in the middle of a turn, and nobody gets the word too early."""
    *players, watcher = everybody
    for player in everybody:
        player.connect()
    host = players[0]
    lobby_id = make_lobby(*players)
    host.socket.send(type='setGame', gameId='DRAW_GUESS_LIVE')
    host.wait_lobby(lambda l: l['gameId'] == 'DRAW_GUESS_LIVE')
    host.socket.send(type='setSettings', settings={'rounds': '1', 'drawSeconds': '45', 'twists': False, 'hints': False})
    host.wait_lobby(lambda l: l['settings']['rounds'] == '1')
    watcher.socket.send(type='joinLobby', lobbyId=lobby_id, asSpectator=True)
    host.wait_lobby(lambda l: len(l['members']) == len(everybody))
    words, turn = [], start(*players, first='turnStart')[0]
    check(turn, 'draw: the first turn')
    while turn:
        number = turn['turn']
        drawer = next(p for p in everybody if p.id == turn['drawerId'])
        guessers = [p for p in players if p is not drawer]
        choices = drawer.wait_game('choices', 5, turn=number)
        if number == 1:
            equal(guessers[0].ask_game(t='choose', turn=1, index=0), 'NOT_DRAWER', 'draw: only the drawer chooses')
            equal(drawer.ask_game(t='choose', turn=1, index=3), 'BAD_CHOICE', 'draw: a fourth word')
        drawer.game(t='choose', turn=number, index=0)
        word = drawer.wait_game('word', 5, turn=number)['word']
        words.append(word)
        equal(word, choices['words'][0]['word'], 'draw: the drawer gets the chosen word')
        for piece in ([10, 10, 20, 20], [30, 40]):
            drawer.game(t='draw', turn=number, id=1, kind='PEN', color=2, width=12, isFilled=False, points=piece)
        drawer.game(t='draw', turn=number, id=2, kind='OVAL', color=3, width=6, isFilled=True, points=[100, 100, 900, 700])
        # In the last turn the viewer who joined draws, and nobody gets the own lines back
        check((guessers[0] if drawer is watcher else watcher).wait_game('draw', 5, turn=number, id=2), 'draw: the others see the drawing')
        if number == 1:
            equal(drawer.ask_game(t='draw', turn=1, id=3, kind='PEN', color=2, width=12, isFilled=False, points=[1001, 0]), 'BAD_DRAWING', 'draw: beside the paper')
            equal(guessers[0].ask_game(t='clear', turn=1), 'NOT_DRAWER', 'draw: only the drawer clears')
            equal(drawer.ask_game(t='guess', turn=1, text=word), 'NOT_ALLOWED', 'draw: the drawer does not guess')
            equal(watcher.ask_game(t='guess', turn=1, text=word), 'NOT_PLAYER', 'draw: a viewer does not guess')
            guessers[0].game(t='guess', turn=1, text='qqqqqqqqqqqq')
            check(watcher.wait_game('guess', 5, turn=1, text='qqqqqqqqqqqq'), 'draw: everybody reads a wrong guess')
            guessers[0].connect()
            snap = guessers[0].wait_game('snapshot', 5)
            check(snap and snap['phase'] == 'DRAW' and [e['points'] for e in snap['elements']] == [[10, 10, 20, 20, 30, 40], [100, 100, 900, 700]]
                  and snap['word'] is None and snap['choices'] is None, 'draw: a reconnect brings back the drawing, not the word', snap)
            watcher.socket.send(type='joinMatch', join=True)
            check(watcher.wait_lobby(lambda l: l['waitsToJoin'] == [watcher.id], 5), 'draw: a viewer waits for the end of the turn')
        still_guessing = [p for p in everybody if p is not drawer]
        leaks = [p.name for p in still_guessing for f in p.socket.frames if f['type'] == 'game' and f['payload'].get('word') == word]
        equal(leaks, [], 'draw: nobody has the word too early')
        if watcher.lobby() and {m['userId']: m['role'] for m in watcher.lobby()['members']}[watcher.id] == 'PLAYER' and watcher is not drawer:
            guessers.append(watcher)
        for player in guessers:
            player.game(t='guess', turn=number, text=f'a {word.upper()}')
            check(player.wait_game('word', 5, turn=number, word=word), 'draw: right, also with more around the word')
        guessers[0].game(t='like', turn=number)
        end = watcher.wait_game('turnEnd', 5, turn=number)
        check(end and end['word'] == word and end['reason'] == 'ALL_GUESSED', 'draw: the turn ends when everybody has it', end)
        if not end or end['nextAt'] is None:
            break
        turn = watcher.wait_game('turnStart', 10, turn=number + 1)
    equal(len(words), len(everybody), 'draw: everybody drew once, the viewer who joined too')
    ends = [p.wait_game('matchEnd', 10) for p in everybody]
    check(ends[0] and all(e == ends[0] for e in ends), 'draw: the same matchEnd for everybody', ends)
    equal(ends[0] and ends[0]['mostLiked']['word'], words[0], 'draw: the most liked drawing')
    check(host.wait_lobby(lambda l: l['results'] and l['results']['mostLiked'] is None and l['results']['standings'] == ends[0]['standings'], 5), 'draw: the results without the drawing')
    leaked = [line for line in open(LOG, errors='ignore') if 'qqqqqqqqqqqq' in line]
    equal(leaked, [], 'draw: no guess is in the server log')


def maze(*everybody):
    """Two rounds with computer ghosts: refused frames, a reconnect, and an own count of steps, dots and points."""
    *players, watcher = everybody
    for player in everybody:
        player.connect()
    host = players[0]
    lobby_id = make_lobby(*players)
    host.socket.send(type='setGame', gameId='MAZE_LIVE')
    host.wait_lobby(lambda l: l['gameId'] == 'MAZE_LIVE')
    host.socket.send(type='setSettings', settings={'rounds': '1', 'roundSeconds': '60', 'runners': '2'})
    host.wait_lobby(lambda l: l['settings']['runners'] == '2')
    watcher.socket.send(type='joinLobby', lobbyId=lobby_id, asSpectator=True)
    host.wait_lobby(lambda l: len(l['members']) == len(everybody))
    ends = {}
    threads = [threading.Thread(target=lambda p=p: ends.update({p.name: play_maze_match(p)})) for p in players]
    [t.start() for t in threads]
    first = start(*players)[0]
    equal(first and [(a['isRunner'], a['userId'] is None) for a in first['actors']], [(True, False)] * 2 + [(False, False)] + [(False, True)] * 3, 'maze: two runners, a ghost and three computers')
    if not first:
        return
    equal(watcher.ask_game(t='move', x=9, y=15, put=1), 'NOT_PLAYER', 'a spectator can not walk')
    equal(host.ask_game(t='move', x='9', y=15, put=1), 'BAD_MESSAGE', 'a place that is no number')
    equal(host.ask_game(t='turn', round=1, direction='UP'), 'BAD_MESSAGE', 'the old way to walk is gone')
    wait_for_round(first)
    time.sleep(6)
    late = everybody[1]
    late.connect()
    snap = late.wait_game('snapshot', 5)
    check(snap and len(snap['actors']) == 6 and all('x' in a and 'y' in a for a in snap['actors']), 'a reconnect brings back all actors', snap)
    [t.join(90) for t in threads]
    end = watcher.wait_game('matchEnd', 10)
    check(end and all(ends.get(p.name) == end for p in players), 'maze: the same matchEnd for players and spectators', (end, ends))
    round_end = watcher.wait_game('roundEnd', 1)
    if not end or not round_end:
        return

    where = {a['id']: (a['x'], a['y'], first['startsAt']) for a in first['actors']}
    homes = {i: place[:2] for i, place in where.items()}
    sent_home = {(f['id'], f['backAt']) for t in ('caught', 'ghostEaten') for f in watcher.games(t)}
    in_walls, too_fast = [], []
    for frame in watcher.games('positions'):
        for snail in frame['snails']:
            x, y, at = where[snail['id']]
            if (snail['id'], frame['at']) in sent_home:
                x, y = homes[snail['id']]
            across = abs(snail['x'] - x)
            tiles = math.hypot(min(across, 19 - across), snail['y'] - y)
            if first['maze'][round(snail['y'])][round(snail['x']) % 19] == '#':
                in_walls.append((frame['at'], snail))
            # Saved-up time is walked at twice the speed at most: 100 ms in a tick of 50 ms
            if tiles > max(50, frame['at'] - at) * 2 / 190 + .03:
                too_fast.append((frame['at'], snail, (x, y, at)))
            where[snail['id']] = (snail['x'], snail['y'], frame['at'])
    equal(in_walls, [], 'nobody is in a wall')
    equal(too_fast, [], 'nobody jumps')
    for player in set(players) - {late}:  # a new connection begins without the old frames
        own = next(a['id'] for a in first['actors'] if a['userId'] == player.id)
        placed = 1 + sum(own_id == own for own_id, back_at in sent_home if back_at)
        equal(len(player.games('put')), placed, f'maze: {player.name} is never put back while walking')
    eaten = watcher.games('eaten')
    equal(len({f['tile'] for f in eaten}), len(eaten), 'no dot twice')
    dots = sum(line.count('.') + line.count('o') for line in first['maze'])
    equal([f['dotsLeft'] for f in eaten], list(range(dots - 1, dots - 1 - len(eaten), -1)), 'the dots count down')
    users = {a['id']: a['userId'] for a in first['actors']}
    points = {p.id: 0 for p in players}
    gains = ([(users[f['id']], 5 if f['isBig'] else 1) for f in eaten] + [(users[f['byId']], 10) for f in watcher.games('ghostEaten')]
             + [(users[f['byId']], 15) for f in watcher.games('caught')]
             + [(a['userId'], 20) for a in first['actors'] if a['isRunner'] == (round_end['winner'] == 'RUNNERS')])
    for user_id, gain in gains:
        if user_id:
            points[user_id] += gain
    equal({s['userId']: s['points'] for s in end['standings']}, points, 'maze: the points add up')


def chess(host, second, watcher):
    """A game to mate move by move, with refused moves, a draw offer and a reconnect, then random games until the series is over."""
    everybody, players = (host, second, watcher), (host, second)
    for player in everybody:
        player.connect()
    lobby_id = make_lobby(host, second)
    host.socket.send(type='setGame', gameId='CHESS_LIVE')
    host.wait_lobby(lambda l: l['gameId'] == 'CHESS_LIVE')
    host.socket.send(type='setSettings', settings={'clock': '3', 'bestOf': '3'})
    host.wait_lobby(lambda l: l['settings']['bestOf'] == '3')
    watcher.socket.send(type='joinLobby', lobbyId=lobby_id, asSpectator=True)
    host.wait_lobby(lambda l: len(l['members']) == 3)
    first = start(host, second, first='state')[0]
    check(first and len(first['pieces']) == 32 and len(first['moves']) == 20, 'chess: 32 pieces and 20 moves', first)
    if not first:
        return
    by_id = {p.id: p for p in players}
    white, black = (by_id[next(s['userId'] for s in first['seats'] if s['color'] == color)] for color in ('WHITE', 'BLACK'))

    def cell(name):
        return {'row': 8 - int(name[1]), 'column': ord(name[0]) - ord('a')}

    def move(text, turn):
        return dict(t='move', round=1, turn=turn, **{'from': cell(text[:2]), 'to': cell(text[2:])})
    equal(black.ask_game(**move('e7e5', 1)), 'NOT_YOUR_TURN', 'a move out of turn')
    equal(watcher.ask_game(**move('e2e4', 1)), 'NOT_PLAYER', 'a move of a spectator')
    equal(white.ask_game(**move('e2e5', 1)), 'BAD_MOVE', 'three steps with a pawn')
    equal(white.ask_game(t='acceptDraw', round=1, turn=1), 'BAD_OFFER', 'nothing to accept')
    white.game(t='offerDraw', round=1, turn=1)
    offer = black.wait_game('state', 5, drawOfferedBy=first['currentSeat'])
    check(offer, 'the other one sees the offer')
    black.game(t='declineDraw', round=1, turn=1)
    for turn, text in enumerate(('e2e4', 'e7e5', 'f1c4', 'b8c6', 'd1h5', 'g8f6', 'h5f7'), 1):
        (white if turn % 2 else black).game(**move(text, turn))
        state = watcher.wait_game('state', 5, turn=turn + 1)
        check(state and state['lastMove'] == {'from': cell(text[:2]), 'to': cell(text[2:])}, f'chess: {text}', state)
        if turn == 3:
            black.connect()
            equal(black.wait_game('state', 5, turn=4)['pieces'], state['pieces'], 'a reconnect brings back the board')
    over = watcher.wait_game('state', 5, turn=8)
    equal(over and (over['roundOver']['reason'], over['roundOver']['winnerSeat'], over['moves']), ('CHECKMATE', first['currentSeat'], []), 'mate in four')

    ends = {}
    threads = [threading.Thread(target=lambda p=p: ends.update({p.name: play_chess_match(p, (0, .03), max_moves=60)})) for p in players]
    [t.start() for t in threads]
    for player in players:
        player.game(t='continue', round=1)
    second_game = watcher.wait_game('state', 5, round=2)
    check(second_game and [s['color'] for s in second_game['seats']] == [s['color'] for s in reversed(first['seats'])], 'the colors swap', second_game)
    [t.join(200) for t in threads]
    end = watcher.wait_game('matchEnd', 10)
    check(end and all(ends.get(p.name) == end for p in players), 'chess: the same matchEnd for players and spectators', (end, ends))
    states = watcher.games('state')
    check(all(len(s['pieces']) + len(s['captured']) == 32 for s in states), 'no piece gets lost')
    best = max(s['wins'] for s in states[-1]['seats'])
    winners = [s['userId'] for s in states[-1]['seats'] if s['wins'] == best]
    equal(end and end['winnerId'], winners[0] if len(winners) == 1 else None, 'who has more wins wins the series')


def salt(*everybody):
    """A meeting after the bell, then a match to the end: roles and deaths stay secret, a reconnect brings everything back."""
    *players, watcher = everybody
    for player in everybody:
        player.connect()
    host = players[0]
    lobby_id = make_lobby(*players)
    host.socket.send(type='setGame', gameId='SALT_LIVE')
    host.wait_lobby(lambda l: l['gameId'] == 'SALT_LIVE')
    host.socket.send(type='setSettings', settings={'tasks': '3', 'meetingSeconds': '30'})
    host.wait_lobby(lambda l: l['settings']['tasks'] == '3')
    watcher.socket.send(type='joinLobby', lobbyId=lobby_id, asSpectator=True)
    host.wait_lobby(lambda l: len(l['members']) == len(everybody))
    mark = len(host.socket.frames)
    starts = dict(zip(players, start(*players, first='start')))
    if not all(starts.values()):
        return check(False, 'salt: everybody gets the start', starts)
    impostors = [p for p, s in starts.items() if s['isImpostor']]
    check(len(impostors) == 1 and all((s['saltAt'] is None) == (p not in impostors) for p, s in starts.items()), 'salt: one impostor, and only they know when to salt')
    seen = watcher.wait_game('start', 5)
    check(seen and not seen['isImpostor'] and not seen['tasks'] and seen['saltAt'] is None, 'salt: a spectator gets no role', seen)
    equal(watcher.ask_game(t='move', x=9, y=9, put=1), 'NOT_PLAYER', 'salt: a spectator can not walk')
    equal(host.ask_game(t='move', x=9, put=1), 'BAD_MESSAGE', 'salt: half a place')
    equal(host.ask_game(t='say', text='hello'), 'WRONG_PHASE', 'nobody talks before a meeting')
    wait_for_round(starts[host])
    eyes = SaltEyes(host, mark)
    eyes.look()
    check(eyes.go_to(eyes.tile_of('B')), 'the host walks to the bell')
    equal(len(host.games('put')), 1, 'salt: nobody is put back while walking')
    equal(host.ask_game(t='bell'), 'NOT_READY', 'no bell in the first 15 s')
    hider = impostors[0]
    hidden = eyes if hider is host else SaltEyes(hider, 0)
    hidden.look()
    vents = [tile for tile, char in enumerate(''.join(starts[host]['map'])) if char == 'V']
    check(hidden.go_to(vents[0]), 'salt: the impostor walks to a vent')
    hider.game(t='ventIn')
    check(hider.wait_game('vent', 5, tile=vents[0]), 'salt: goes in and hears how long')
    hider.game(t='ventOut', tile=vents[1])
    check(hider.wait_game('ventAt', 5) and hider.games('put')[-1]['x'] == vents[1] % 27, 'salt: and comes out in another room')
    equal([f['tile'] for f in watcher.games('lid')], vents[:2], 'salt: watchers see both lids move')
    if hider is host:
        check(eyes.go_to(eyes.tile_of('B')), 'salt: back to the bell')
    time.sleep(max(0, starts[host]['startsAt'] / 1000 + 15.1 - time.time()))
    host.game(t='bell')
    meetings = [p.wait_game('meeting', 5) for p in everybody]
    check(meetings[0] and all(m == meetings[0] for m in meetings) and len(meetings[0]['aliveIds']) == len(players), 'the bell calls everybody', meetings)
    players[1].game(t='say', text='nobody may log this salty text')
    check(watcher.wait_game('said', 5), 'everybody can read what is said')
    for player in players:
        player.game(t='vote', id=None)
    result = watcher.wait_game('voteEnd', 5)
    check(result and result['outId'] is None and len(result['votes']) == len(players), 'all votes for nobody: nobody is out', result)
    host.connect()
    snap = host.wait_game('snapshot', 5)
    check(snap and snap['phase'] == 'RESULT' and len(snap['said']) == 1 and snap['isImpostor'] == starts[host]['isImpostor'], 'a reconnect during the result', snap and snap['phase'])
    check(watcher.wait_game('back', 10), 'everybody is back at the start')

    ends = {}
    threads = [threading.Thread(target=lambda p=p: ends.update({p.name: play_salt_match(p, 0)})) for p in players]
    [t.start() for t in threads]
    [t.join(330) for t in threads]
    end = watcher.wait_game('matchEnd', 10)
    check(end and all(ends.get(p.name) == end for p in players), 'salt: the same matchEnd for players and spectators', (end, ends))
    equal(end and end['impostorIds'], [p.id for p in impostors], 'the impostor is named at the end')
    for player, first in starts.items():
        own = next(x['id'] for x in first['players'] if x['userId'] == player.id)
        frames = [f['payload'] for f in player.socket.frames if f['type'] == 'game']
        out = next((n for n, p in enumerate(frames) if p['t'] == 'salted' and p['id'] == own or p['t'] == 'voteEnd' and p['outId'] == own), len(frames))
        if player not in impostors:
            check(not any(p['t'] in ('salted', 'saltAt') for p in frames[:out]), f'salt: {player.name} hears of no salting while alive')
    leaked = [line for line in open(LOG, errors='ignore') if 'salty text' in line]
    equal(leaked, [], 'salt: no text is in the server log')


def blockfall(host, second, third, watcher):
    """Two players with an own copy of the rules play until the end, the third one loses the connection for good."""
    players = (host, second, third)
    for player in (*players, watcher):
        player.connect()
    make_lobby(*players)
    host.socket.send(type='setGame', gameId='BLOCKFALL_LIVE')
    host.wait_lobby(lambda l: l['gameId'] == 'BLOCKFALL_LIVE')
    host.socket.send(type='setSettings', settings={'minutes': '3'})
    host.wait_lobby(lambda l: l['settings']['minutes'] == '3')
    watcher.socket.send(type='joinLobby', lobbyId=host.lobby()['lobbyId'], asSpectator=True)
    host.wait_lobby(lambda l: len(l['members']) == 4)
    ends = {}
    threads = [threading.Thread(target=lambda p=p: ends.update({p.name: play_blockfall_match(p)})) for p in (host, second)]
    [t.start() for t in threads]
    first, _, thirds = start(*players, first='start')
    check(first and len(first['pieces']) == 10 and first == thirds == watcher.wait_game('start', 5), 'blockfall: the same pieces for everybody', first)
    equal(watcher.ask_game(t='lock', number=0, rotation=0, row=18, col=0), 'NOT_PLAYER', 'a spectator can not play')
    equal(third.ask_game(t='lock', number=0, rotation=0, row=18, col=0), 'NOT_RUNNING', 'nothing lands before the start')
    time.sleep(max(0, first['startsAt'] / 1000 + .1 - time.time()))
    equal(third.ask_game(t='lock', number=0, rotation=0, row=5, col=4), 'BAD_LOCK', 'a piece in the air')
    correction = third.wait_game('board', 5)
    check(correction and correction['player']['userId'] == third.id and correction['player']['next'] == 0, 'the own board comes with the error', correction)
    third.socket.vanish()
    time.sleep(16)
    third.connect()
    snap, pieces = third.wait_game('snapshot', 5), third.wait_game('pieces', 5)
    mine = snap and next(p for p in snap['players'] if p['userId'] == third.id)
    check(mine and mine['next'] >= 1 and pieces and pieces['from'] == mine['next'] and 'isOut' not in mine, 'a reconnect brings back the field, the pieces fell on', (mine, pieces))
    third.socket.vanish()
    [t.join(240) for t in threads]

    end = watcher.wait_game('matchEnd', 10)
    check(end and all(ends.get(p.name) and ends[p.name][0] == end for p in (host, second)), 'the same matchEnd for players and spectators', (end, ends))
    for player in (host, second):
        equal(ends[player.name][1], [], 'the own field was always the server\'s')
    boards = [b['player'] for b in watcher.games('board')]
    attacks = watcher.games('garbage')
    print(f"     blockfall: {len(boards)} pieces, {len(attacks)} attacks, {[(s['place'], s['lines'], s['survivedMillis']) for s in end['standings']]}")
    check(len(attacks) >= 3 and all(a['userId'] != a['from'] for a in attacks), 'rows were sent', attacks)
    check(any('X' in b['cells'] for b in boards), 'and rose')
    outs = [o['userId'] for o in watcher.games('out')]
    equal(outs[:1], [third.id], 'half a minute without connection is out')
    check(third.id not in [a['userId'] for a in attacks[-1:]], 'nobody attacks who is out')
    standing = {s['userId']: s for s in end['standings']}
    for player in (host, second):
        last = [b for b in boards if b['userId'] == player.id][-1]
        equal((standing[player.id]['score'], standing[player.id]['lines']), (last['score'], last['lines']), 'score and lines of the last board')
    sizes = [len(json.dumps(f, separators=(',', ':'))) for f in watcher.socket.frames if f['type'] == 'game' and f['payload']['t'] == 'board']
    print(f'     board frames: {sum(sizes) // len(sizes)} bytes on average, {max(sizes)} at most')
    check(sum(sizes) / len(sizes) < 300, 'a board frame is small', max(sizes))


def rodeo(host, second, third, watcher):
    """Three people and a computer player: reports, an attack, a lost connection that rides on, everybody falls."""
    players = (host, second, third)
    for player in (*players, watcher):
        player.connect()
    make_lobby(*players)
    host.socket.send(type='setGame', gameId='SCHNEAGG_RODEO_LIVE')
    host.wait_lobby(lambda l: l['gameId'] == 'SCHNEAGG_RODEO_LIVE')
    host.socket.send(type='setSettings', settings={'mode': 'POINTS', 'botCount': '1'})
    host.wait_lobby(lambda l: l['settings']['mode'] == 'POINTS' and l['settings']['botCount'] == '1')
    watcher.socket.send(type='joinLobby', lobbyId=host.lobby()['lobbyId'], asSpectator=True)
    host.wait_lobby(lambda l: len(l['members']) == 4)
    first, _, _ = start(*players, first='start')
    check(first and first == watcher.wait_game('start', 5) and len(first['riders']) == 4 and first['endsAt'] - first['startsAt'] == 360000, 'rodeo: the same start for everybody', first)

    def ride(player, score):
        return dict(t='ride', score=score, distance=score * 10, height=0, ride='HORSE', wounds=0, gap=45)
    equal(host.ask_game(**ride(host, 1)), 'NOT_RUNNING', 'nobody rides before the start')
    equal(watcher.ask_game(**ride(watcher, 1)), 'NOT_PLAYER', 'a watcher can not ride')
    time.sleep(max(0, first['startsAt'] / 1000 + .1 - time.time()))
    for step in range(1, 41):
        for player, pace in ((host, 3), (second, 2), (third, 1)):
            if player is not third or step < 10:
                player.socket.send(type='game', payload=ride(player, step * pace))
        if step == 10:
            third.socket.vanish()
        time.sleep(.2)
    equal(host.ask_game(t='attack', targetId=second.id), 'NO_CHARGE', 'no attack without a charge')
    host.socket.send(type='game', payload=dict(t='charge', number=1))
    check((host.wait_game('charges', 5) or {}).get('charges') == 1, 'the charge is counted')
    host.socket.send(type='game', payload=dict(t='attack', targetId=second.id))
    attack = second.wait_game('attacked', 5)
    check(attack and (attack['fromId'], attack['toId'], attack['strength']) == (host.id, second.id, 11), 'the attack arrives', attack)
    third.connect()
    snapshot = third.wait_game('snapshot', 5)
    mine = snapshot and next(r for r in snapshot['riders'] if r['userId'] == third.id)
    check(mine and not mine['isOut'] and mine['score'] == 9, 'who lost the connection still rides', mine)
    second.socket.send(type='game', payload=dict(t='struck', id=attack['id']))
    for player, score in ((third, 9), (second, 90), (host, 130)):
        player.socket.send(type='game', payload=dict(t='out', score=score, seconds=9))
    end = watcher.wait_game('matchEnd', 10)
    check(end and end == host.wait_game('matchEnd', 5), 'it ends when no person rides any more', end)
    standing = {s['userId']: s for s in end['standings']}
    equal([standing[p.id]['score'] for p in players], [130, 90, 9], 'the points of everybody')
    equal((standing[host.id]['sent'], standing[second.id]['received']), (1, 1), 'the attack counts')
    seen = {r['userId'] for f in watcher.games('riders') for r in f['riders']}
    check(len(seen) == 4, 'the computer player rides too', seen)


def runner(host, second, watcher):
    """Two people over the whole time, no computer player, which could push first: the track, moves, a push, a lost connection."""
    for player in (host, second, watcher):
        player.connect()
    make_lobby(host, second)
    host.socket.send(type='setGame', gameId='RUNNER_LIVE')
    host.wait_lobby(lambda l: l['gameId'] == 'RUNNER_LIVE')
    host.socket.send(type='setSettings', settings={'mode': 'POINTS', 'seconds': '90', 'botCount': '0'})
    host.wait_lobby(lambda l: l['settings']['seconds'] == '90')
    watcher.socket.send(type='joinLobby', lobbyId=host.lobby()['lobbyId'], asSpectator=True)
    host.wait_lobby(lambda l: len(l['members']) == 3)
    first, _ = start(host, second, first='start')
    check(first and first == watcher.wait_game('start', 5) and [r['lane'] for r in first['runners']] == [2, 1], 'runner: the same start for everybody', first and first['runners'])
    equal(host.ask_game(t='push', side='LEFT', at=0), 'NOT_RUNNING', 'nobody pushes before the start')
    time.sleep(max(0, first['startsAt'] / 1000 + .3 - time.time()))

    def now():
        return int(time.time() * 1000) - 20
    host.game(t='move', number=1, epoch=0, at=now(), kind='JUMP', lane=2)
    seen = second.wait_game('moved', 5, userId=host.id)
    check(seen and seen['kind'] == 'JUMP', 'the others see a jump', seen)
    equal(host.ask_game(t='move', number=2, epoch=0, at=now(), kind='LANE', lane=4), 'BAD_MOVE', 'two lanes at once')
    host.game(t='push', side='LEFT', at=now(), targetId=second.id)
    push = watcher.wait_game('push', 5, fromId=host.id)
    check(push and push['toId'] == second.id and push['toLane'] == 0, 'a push moves the neighbor', push)
    check(push and push['pushSafeUntil'] - push['at'] == 3000, 'nobody can push them again for three seconds', push)
    second.game(t='move', number=1, epoch=0, at=now(), kind='LANE', lane=1)
    refused = second.wait_game('moveRefused', 5)
    check(refused and (refused['lane'], refused['epoch']) == (0, 1), 'what the phone sent before the push counts no more', refused)
    coins = [o for o in first['objects'] if o['kind'] == 'COIN'][:3]
    # At 11 meters per second and a bit faster every second the runner is there by then
    time.sleep(max(0, first['startsAt'] / 1000 + coins[-1]['at'] / 11 - time.time()))
    host.game(t='coins', ids=[o['id'] for o in coins])
    got = watcher.wait_game('collected', 5, userId=host.id)
    check(got and got['coins'] == 3, 'coins count', got)
    second.socket.vanish()
    time.sleep(15)
    second.connect()
    snapshot = second.wait_game('snapshot', 5)
    check(snapshot and snapshot['epoch'] >= 1 and snapshot['objects'], 'a reconnect brings the track back', snapshot and len(snapshot['objects']))
    end = watcher.wait_game('matchEnd', 100)
    check(end and end == host.wait_game('matchEnd', 5) and len(end['standings']) == 2, 'it ends when the time is up', end)
    check(end and all(s['points'] >= s['metres'] > 1000 for s in end['standings']), 'runner: the meters are points at the end', end)
    pieces = watcher.games('track')
    check(all(a['to'] == b['from'] for a, b in zip(pieces, pieces[1:])), 'no hole in the track')
    late = [p['from'] for p in pieces if p['from'] < 80]
    equal(late, [], 'the first pieces come with the start')
    sizes = [len(json.dumps(p, separators=(',', ':'))) for p in pieces]
    print(f'     runner: {len(pieces)} pieces of the track, {sum(sizes) // len(sizes)} characters on average, {max(sizes)} at most')


def wordle(host, second, third, watcher):
    """A whole match, the players find the words from the colors; refused guesses, a reconnect, a spectator."""
    players = (host, second, third)
    for player in (*players, watcher):
        player.connect()
    make_lobby(*players)
    host.socket.send(type='setGame', gameId='WORDLE_LIVE')
    host.wait_lobby(lambda l: l['gameId'] == 'WORDLE_LIVE')
    host.socket.send(type='setSettings', settings={'roundSeconds': '120'})
    host.wait_lobby(lambda l: l['settings']['roundSeconds'] == '120')
    watcher.socket.send(type='joinLobby', lobbyId=host.lobby()['lobbyId'], asSpectator=True)
    first = start(*players)[0]

    def guess(player, word, row=0, number=1):
        return player.ask_game(t='guess', round=number, row=row, word=word)
    equal(guess(host, 'KATZE'), 'WRONG_ROUND', 'wordle: a guess before the start')
    wait_for_round(first)
    equal(guess(watcher, 'KATZE'), 'NOT_PLAYER', 'a spectator can not guess')
    equal(guess(host, 'KATZ'), 'BAD_GUESS', 'four letters')
    equal(guess(host, 'KATZE', row=1), 'WRONG_ROW', 'a row is left out')
    host.game(t='guess', round=1, row=0, word='qqqqq')
    mine = host.wait_game('myRows', 5, round=1)
    equal(mine and [row['word'] for row in mine['rows']], ['QQQQQ'], 'any five letters are a guess')
    # Checked once the word is known: it may have a Q
    colors_of_q = mine and mine['rows'][0]['states']
    host.connect()
    snap, mine = host.wait_game('snapshot', 5), host.wait_game('myRows', 5)
    check(snap and mine and len(mine['rows']) == 1 and next(p for p in snap['players'] if p['userId'] == host.id)['rows'] == [colors_of_q],
          'a reconnect brings back the own rows', (snap, mine))

    with open(os.path.join(os.path.dirname(__file__), '../../src/main/resources/games/wordle/de.txt')) as file:
        words = file.read().split()
    ends = {}
    threads = [threading.Thread(target=lambda p=p: ends.update({p.name: play_wordle_match(p, words)})) for p in players]
    [t.start() for t in threads]
    [t.join(400) for t in threads]
    end = watcher.wait_game('matchEnd', 10)
    check(end and all(ends.get(p.name) == end for p in players), 'the same matchEnd for players and spectators', (end, ends))
    rounds = watcher.games('roundEnd')
    equal([r['round'] for r in rounds], [1, 2, 3], 'three rounds')
    check(len({r['solution'] for r in rounds}) == 3 and all(r['solution'] in words for r in rounds), 'three different words of the list', rounds)
    solutions = {r['round']: r['solution'] for r in rounds}
    equal(colors_of_q, wordle_colors('QQQQQ', solutions[1]), 'the colors of a guess that is no word')
    for player in (second, third):
        check(all(row['states'] == wordle_colors(row['word'], solutions[r['round']]) for r in player.games('myRows') for row in r['rows']),
              'every color is right')
    for r in rounds:
        fastest = sorted((x['solvedMillis'], x['userId']) for x in r['results'] if x['tries'])
        bonus = {user: points for (_, user), points in zip(fastest, (3, 2, 1))}
        check(all(x['points'] == x['foundLetters'] + (7 - x['tries'] + bonus[x['userId']] if x['tries'] else 0) for x in r['results']), f"round {r['round']}: points", r)
    check(all(s['points'] == sum(x['points'] for r in rounds for x in r['results'] if x['userId'] == s['userId']) for s in end['standings']), 'the points add up')
    for player in (*players, watcher):
        frames, known = player.socket.frames, set()
        early = []
        for f in frames:
            if f['type'] != 'game':
                continue
            p = f['payload']
            if p['t'] == 'roundEnd':
                known.add(p['round'])
            elif p['t'] != 'myRows':
                early += [n for n, word in solutions.items() if n not in known and word in json.dumps(p)]
        equal(early, [], 'no solution before the end of its round')
    check(not watcher.games('myRows'), 'a spectator gets no letters')


def yatzi(host, second, third, watcher):
    """A whole match with three players, one of them reconnects in between; refused moves."""
    players = (host, second, third)
    for player in (*players, watcher):
        player.connect()
    lobby_id = make_lobby(host, second, third)
    host.socket.send(type='setGame', gameId='YATZI_LIVE')
    host.wait_lobby(lambda l: l['gameId'] == 'YATZI_LIVE')
    watcher.socket.send(type='joinLobby', lobbyId=lobby_id, asSpectator=True)
    host.wait_lobby(lambda l: len(l['members']) == 4)
    for player in players:
        player.socket.send(type='setReady', ready=True)
    host.wait_lobby(lambda l: sum(m['ready'] for m in l['members']) == 3)
    host.socket.send(type='start')
    first = watcher.wait_game('state', 10, turn=1)
    check(first and first['dice'] == [] and first['rollsLeft'] == 3 and len(first['players']) == 3, 'yatzi starts', first)
    mover = next(p for p in players if p.id == first['currentPlayerId'])
    other = next(p for p in players if p is not mover)
    equal(mover.ask_game(t='score', turn=1, category='CHANCE'), 'BAD_MOVE', 'nothing rolled yet')
    equal(mover.ask_game(t='roll', turn=1, keep=[1]), 'BAD_MOVE', 'nothing to keep yet')
    equal(mover.ask_game(t='roll', turn=1, keep=['1']), 'BAD_MESSAGE', 'a text as die')
    equal(other.ask_game(t='roll', turn=1, keep=[]), 'NOT_YOUR_TURN', 'not your turn')
    equal(watcher.ask_game(t='roll', turn=1, keep=[]), 'NOT_PLAYER', 'a spectator can not roll')
    mover.game(t='roll', turn=1, keep=[], dice=[6, 6, 6, 6, 6])
    equal(mover.ask_game(t='roll', turn=1, keep=[]), 'NOT_YOUR_TURN', 'a double tap rolls once')
    rolled = watcher.wait_game('state', 5, turn=2)
    check(rolled and len(rolled['dice']) == 5 and rolled['rollsLeft'] == 2, 'everybody sees the dice', rolled)
    other.connect()
    equal(other.wait_game('state', 5), rolled, 'a reconnect brings back the whole match')

    ends = {}
    threads = [threading.Thread(target=lambda p=p: ends.update({p.name: play_yatzi_match(p, (0, .03))})) for p in players]
    [t.start() for t in threads]
    [t.join(150) for t in threads]
    end = watcher.wait_game('matchEnd', 10)
    check(end and all(ends.get(p.name) == end for p in players), 'the same matchEnd for players and spectators', (end, ends))
    check(end and all(len(p['scores']) == 15 for p in end['players']), 'all cards are full')
    turns = {s['lastTurn']['userId'] + s['lastTurn']['category']: s['lastTurn'] for s in watcher.games('state') if s['lastTurn']}
    check(len(turns) >= 44 and all(yatzi_points(t['dice'])[t['category']] == t['points'] for t in turns.values()), 'every score is right', len(turns))
    values = [d['value'] for s in watcher.games('state') for d in s['dice'] if not d['isKept']]
    check(set(values) == {1, 2, 3, 4, 5, 6}, 'the server rolls all numbers', set(values))
    best = max(p['totalScore'] for p in end['players'])
    equal(set(end['winnerIds']), {p['userId'] for p in end['players'] if p['totalScore'] == best}, 'most points win')


def texts_in(value):
    """Every text anywhere in a frame."""
    if isinstance(value, str):
        return [value]
    values = value.values() if isinstance(value, dict) else value if isinstance(value, list) else []
    return [text for v in values for text in texts_in(v)]


def undercover(*everybody):
    """A whole match with an undercover and a Mr. White: refused moves, a reconnect, and nobody ever gets a secret of somebody else."""
    *players, watcher = everybody
    for player in everybody:
        player.connect()
    host, *others = players
    lobby_id = make_lobby(host, *others)
    host.socket.send(type='setGame', gameId='UNDERCOVER_LIVE')
    host.wait_lobby(lambda l: l['gameId'] == 'UNDERCOVER_LIVE')
    equal(host.ask(type='setSettings', settings={'mrWhites': '3'}), 'BAD_SETTINGS', 'more Mr. Whites than allowed')
    host.socket.send(type='setSettings', settings={'mrWhites': '1', 'mrWhiteTip': True})
    host.wait_lobby(lambda l: l['settings']['mrWhites'] == '1')
    watcher.socket.send(type='joinLobby', lobbyId=lobby_id, asSpectator=True)
    host.wait_lobby(lambda l: len(l['members']) == len(everybody))
    for player in players:
        player.socket.send(type='setReady', ready=True)
    host.wait_lobby(lambda l: sum(m['ready'] for m in l['members']) == len(players))
    host.socket.send(type='start')
    secrets = {p.id: p.wait_game('secret', 10) for p in players}
    words = [s and s['word'] for s in secrets.values()]
    check(sorted(words.count(w) for w in set(words)) == [1, 1, len(players) - 2] and None in words, 'one undercover, one Mr. White', words)
    check(all(s['isMrWhite'] == (s['word'] is None) == (s['tip'] is not None) for s in secrets.values()), 'only Mr. White gets the tip', secrets)

    first = watcher.wait_game('state', 15, phase='CLUES')
    watcher.socket.send(type='chat', text='secret of a watcher')
    check(watcher.wait_type('chat', 5, outOnly=True), 'a spectator writes to nobody who plays')
    host.socket.send(type='chat', text='hello from a player')
    check(all(p.wait_type('chat', 5, text='hello from a player', outOnly=False) for p in everybody), 'a player writes to everybody')
    check(not any(f['type'] == 'chat' and f['outOnly'] for p in players for f in p.socket.frames), 'no player got the message of the spectator')
    mover = next(p for p in players if p.id == first['currentPlayerId'])
    other = next(p for p in players if p is not mover)
    own = secrets[mover.id]['word']
    check(own, 'Mr. White does not start')
    equal(mover.ask_game(t='clue', step=first['step'], text=f'my {own.upper()}!'), 'BAD_CLUE', 'the own word as clue')
    equal(mover.ask_game(t='clue', step=first['step'], text='x' * 41), 'BAD_MESSAGE', 'a clue that is too long')
    equal(other.ask_game(t='clue', step=first['step'], text='hello'), 'NOT_YOUR_TURN', 'a clue out of turn')
    equal(watcher.ask_game(t='clue', step=first['step'], text='hello'), 'NOT_PLAYER', 'a clue of a spectator')
    equal(mover.ask_game(t='vote', step=first['step'], userId=other.id), 'NOT_YOUR_TURN', 'a vote during the clues')
    other.connect()
    equal(other.wait_game('secret', 5), secrets[other.id], 'a reconnect brings back the own word')

    ends = {}
    threads = [threading.Thread(target=lambda p=p: ends.update({p.name: play_undercover_match(p, (0, .05))})) for p in players]
    [t.start() for t in threads]
    [t.join(200) for t in threads]
    end = watcher.wait_game('matchEnd', 10)
    check(end and all(ends.get(p.name) == end for p in players), 'the same matchEnd for players and spectators', (end, ends))
    equal({w for w in words if w}, {end['civilianWord'], end['undercoverWord']}, 'both words are shown at the end')
    role_words = {'CIVILIAN': end['civilianWord'], 'UNDERCOVER': end['undercoverWord'], 'MR_WHITE': None}
    check(all(secrets[p['userId']]['word'] == role_words[p['role']] for p in end['players']), 'everybody had the word of their role')
    tip = next(s['tip'] for s in secrets.values() if s['tip'])
    for player in everybody:
        secret = secrets.get(player.id, {'word': None, 'tip': None})
        frames = [f for f in player.socket.frames if f.get('payload', {}).get('t') != 'matchEnd' and not f.get('results')]
        leaks = [t for t in texts_in(frames) if t in {end['civilianWord'], end['undercoverWord'], tip} - {secret['word'], secret['tip']}]
        check(not leaks, f'{player.name} never got a secret of somebody else', leaks)
    check(not watcher.games('secret'), 'a spectator gets no secret')
    check(all((p['role'] is None) == p['isAlive'] for s in watcher.games('state') for p in s['players']), 'roles only of players who are out')


def cards_in(value):
    """Every card anywhere in a frame."""
    if isinstance(value, dict) and set(value) == {'suit', 'rank'}:
        return [(value['suit'], value['rank'])]
    values = value.values() if isinstance(value, dict) else value if isinstance(value, list) else []
    return [card for v in values for card in cards_in(v)]


def jass(*everybody):
    """A whole match with four people and a spectator: teams, refused moves, a reconnect, nobody sees a hand of somebody else."""
    *players, watcher = everybody
    for player in everybody:
        player.connect()
    host, *others = players
    lobby_id = make_lobby(host, *others)
    host.socket.send(type='setGame', gameId='JASS_LIVE')
    host.wait_lobby(lambda l: l['gameId'] == 'JASS_LIVE')
    host.socket.send(type='setSettings', settings={'target': '500', 'noTrump': True})
    host.wait_lobby(lambda l: l['settings']['target'] == '500')
    for player in players[:2]:
        player.socket.send(type='setTeam', team=1)
    host.wait_lobby(lambda l: sum(m['team'] == 1 for m in l['members']) == 2)
    watcher.socket.send(type='joinLobby', lobbyId=lobby_id, asSpectator=True)
    host.wait_lobby(lambda l: len(l['members']) == len(everybody))
    for player in players:
        player.socket.send(type='setReady', ready=True)
    host.wait_lobby(lambda l: sum(m['ready'] for m in l['members']) == len(players))
    host.socket.send(type='start')
    first = watcher.wait_game('state', 10)
    check(first and [s['team'] for s in first['seats']] == [0, 1, 0, 1] and {first['seats'][i]['userId'] for i in (1, 3)} == {players[0].id, players[1].id},
          'jass: partners sit opposite', first)
    hands = {p.id: p.wait_game('hand', 5) for p in players}
    equal(len({c for h in hands.values() for c in cards_in(h)}), 36, 'four different hands')
    caller = next(p for p in players if p.id == first['seats'][first['currentSeat']]['userId'])
    other = next(p for p in players if p is not caller)
    check(('SCHELLEN', 'SIX') in cards_in(hands[caller.id]['cards']), 'the Weli calls first')
    equal(caller.ask_game(t='push', step=first['step']), 'BAD_MOVE', 'no pushing in the first round')
    equal(caller.ask_game(t='call', step=first['step'], call='BOCK'), 'BAD_MOVE', 'no Bock in the first round')
    equal(other.ask_game(t='call', step=first['step'], call='HERZ'), 'NOT_YOUR_TURN', 'a call out of turn')
    equal(watcher.ask_game(t='call', step=first['step'], call='HERZ'), 'NOT_PLAYER', 'a call of a spectator')
    caller.game(t='call', step=first['step'], call='HERZ')
    playing = watcher.wait_game('state', 5, phase='PLAYING')
    foreign = hands[other.id]['cards'][0]
    equal(caller.ask_game(t='play', step=playing['step'], weis=True, **foreign), 'BAD_MOVE', 'a card of somebody else')
    other.connect()
    again = other.wait_game('hand', 5)
    equal(again and again['cards'], hands[other.id]['cards'], 'a reconnect brings back the hand')

    ends = {}
    threads = [threading.Thread(target=lambda p=p: ends.update({p.name: play_jass_match(p, (0, .05))})) for p in players]
    [t.start() for t in threads]
    [t.join(JASS_MATCH_SECONDS) for t in threads]
    end = watcher.wait_game('matchEnd', 10)
    check(end and all(ends.get(p.name) == end for p in players), 'the same matchEnd for players and spectators', (end, ends))
    check(max(end['totals']) >= 500 > min(end['totals']), 'the first team with 500 points wins', end['totals'])
    states = {s['step']: s for s in watcher.games('state')}
    tricks = [s for s in states.values() if s['phase'] == 'TRICK_DONE']
    wrong = []
    for state in tricks:
        written = [s for s in state['roundScores'] if s['reason'] == 'TRICK'][-1]
        last = 5 if sum(state['tricksOfTeams']) == 9 else 0
        if written['points'] != jass_points(state['call'], state['lastTrick']['cards']) + last or written['team'] != state['lastTrick']['winnerSeat'] % 2:
            wrong.append(state)
    check(len(tricks) > 9 and not wrong, f'the points of {len(tricks)} tricks are right', wrong[:1])
    check(not watcher.games('hand'), 'a spectator gets no hand')
    for player in players:
        rounds = {s['step']: s['round'] for s in states.values()}
        per_round = {}
        for hand in player.games('hand'):
            per_round.setdefault(rounds.get(hand['step']), set()).update(cards_in(hand))
        check(all(len(cards) <= 9 for cards in per_round.values()), f'{player.name} only ever gets the own nine cards', per_round)
    open_weis = [s for s in states.values() if sum(s['tricksOfTeams']) == 0 and any(w['cards'] for w in s['weis'])]
    check(not open_weis, 'cards of a Weis only after the first trick', open_weis[:1])


def jass_steigern(*everybody):
    """A whole match of three people: bidding, middle, house suit; the hidden cards never come out early."""
    *players, watcher = everybody
    for player in everybody:
        player.connect()
    host, *others = players
    lobby_id = make_lobby(host, *others)
    host.socket.send(type='setGame', gameId='JASS_LIVE')
    host.wait_lobby(lambda l: l['gameId'] == 'JASS_LIVE')
    host.socket.send(type='setSettings', settings={'variant': 'STEIGERN', 'target': '500', 'minBid': '500'})
    lobby = host.wait_lobby(lambda l: l['settings']['variant'] == 'STEIGERN')
    equal(lobby and lobby['botCount'], 0, 'steigern: three seats')
    watcher.socket.send(type='joinLobby', lobbyId=lobby_id, asSpectator=True)
    host.wait_lobby(lambda l: len(l['members']) == len(everybody))
    for player in players:
        player.socket.send(type='setReady', ready=True)
    host.wait_lobby(lambda l: sum(m['ready'] for m in l['members']) == len(players))
    host.socket.send(type='start')
    first = watcher.wait_game('state', 10)
    check(first and first['phase'] == 'BIDDING' and len(first['steigern']['middle']) == 3 and first['goals'] is None, 'the bidding starts with three open cards', first)
    bidder = next(p for p in players if p.id == first['seats'][first['currentSeat']]['userId'])
    bidder.wait_game('hand', 5)
    equal(bidder.ask_game(t='bid', step=first['step'], points=490), 'BAD_MOVE', 'a bid below the minimum')
    equal(watcher.ask_game(t='bid', step=first['step'], points=500), 'NOT_PLAYER', 'a bid of a spectator')

    ends = {}
    threads = [threading.Thread(target=lambda p=p: ends.update({p.name: play_jass_match(p, (0, .05))})) for p in players]
    [t.start() for t in threads]
    [t.join(JASS_MATCH_SECONDS) for t in threads]
    end = watcher.wait_game('matchEnd', 10)
    check(end and all(ends.get(p.name) == end for p in players), 'the same matchEnd for all', (end, ends))
    if not end:
        return
    winner = end['winnerTeam']
    check(end['totals'][winner] >= end['goals'][winner] and end['totals'][1 - winner] < end['goals'][1 - winner], 'the first to the own goal wins', end)
    states = watcher.games('state')
    decided = next(s for s in states if s['phase'] == 'LAYING_AWAY')
    hidden = cards_in(decided['steigern']['middle'][3:])
    bidding = [s for s in states if s['phase'] == 'BIDDING' and s['steigern']['middle'] == decided['steigern']['middle'][:3]]
    steps = {s['step'] for s in bidding}
    early = [f for p in players for f in p.games('hand') if f['step'] in steps] + bidding
    check(len(hidden) == 3 and bidding and not any(set(hidden) & set(cards_in(f)) for f in early), 'nobody gets the hidden cards during the bidding')
    solo = decided['seats'][decided['steigern']['highestSeat']]['userId']
    check(all(not f['laidAway'] for p in players if p.id != solo for f in p.games('hand')), 'only the solo player knows what was laid away')
    called = [s for s in states if s['call']]
    check(all(s['multiplier'] == (2 if s['round'] == 1 or s['call'] == s['steigern']['houseSuit'] else 1) for s in called), 'round 1 and the house suit count double')


def jass_steigern_five(*players):
    """A whole match of five people: a card is swapped, a partner called, and partners never sit side by side."""
    for player in players:
        player.connect()
    host, *others = players
    lobby_id = make_lobby(host, *others[:3])
    host.socket.send(type='setGame', gameId='JASS_LIVE')
    host.wait_lobby(lambda l: l['gameId'] == 'JASS_LIVE')
    host.socket.send(type='setSettings', settings={'variant': 'STEIGERN', 'seats': '5'})
    lobby = host.wait_lobby(lambda l: l['settings']['seats'] == '5')
    equal(lobby and (lobby['settings']['minBid'], lobby['settings']['target'], lobby['botCount']), ('1100', '1200', 1), 'steigern for five: the usual goals')
    host.socket.send(type='setSettings', settings={'minBid': '500', 'target': '500'})
    host.wait_lobby(lambda l: l['settings']['target'] == '500')
    others[3].socket.send(type='joinLobby', lobbyId=lobby_id)
    host.wait_lobby(lambda l: sum(m['role'] == 'PLAYER' for m in l['members']) == 5)
    for player in players:
        player.socket.send(type='setReady', ready=True)
    host.wait_lobby(lambda l: sum(m['ready'] for m in l['members']) == 5)
    host.socket.send(type='start')
    ends = {}
    threads = [threading.Thread(target=lambda p=p: ends.update({p.name: play_jass_match(p, (0, .05))})) for p in players]
    [t.start() for t in threads]
    [t.join(JASS_MATCH_SECONDS) for t in threads]
    end = ends.get(host.name)
    check(end and all(ends.get(p.name) == end for p in players), 'the same matchEnd for all five', ends)
    states = host.games('state')
    called = next((s for s in states if s['phase'] == 'CALLING'), None)
    partners = [s['seat'] for s in called['seats'] if s['team'] == 0] if called else []
    check(len(partners) == 2 and partners[1] - partners[0] in (2, 3), 'partners do not sit side by side', partners)
    check(called and 'BOCK' in called['possibleCalls'] and called['steigern']['calledCard'], 'Bock is allowed in round 1', called)
    check(end and len(end['winnerIds']) == (2 if end['winnerTeam'] == 0 else 3), 'two or three winners', end)


def jass_with_bots(alone):
    """One person and three computer players: the first two tricks."""
    alone.connect()
    make_lobby(alone)
    alone.socket.send(type='setGame', gameId='JASS_LIVE')
    lobby = alone.wait_lobby(lambda l: l['gameId'] == 'JASS_LIVE')
    equal(lobby and lobby['botCount'], 3, 'three computer players fill up')
    alone.socket.send(type='setReady', ready=True)
    alone.wait_lobby(lambda l: l['members'][0]['ready'])
    alone.socket.send(type='start')
    threading.Thread(target=play_jass_match, args=(alone, (0, .05)), daemon=True).start()
    check(alone.socket.wait(lambda f: f['type'] == 'game' and f['payload']['t'] == 'state' and sum(f['payload']['tricksOfTeams']) == 2, 40), 'the computer players play')
    alone.socket.send(type='leaveLobby')


def tarock(*everybody):
    """Two people, two computer players and a spectator: four whole rounds, nobody sees what is secret."""
    host, second, watcher = everybody
    for player in everybody:
        player.connect()
    lobby_id = make_lobby(host, second)
    host.socket.send(type='setGame', gameId='TAROCK_LIVE')
    host.wait_lobby(lambda l: l['gameId'] == 'TAROCK_LIVE')
    host.socket.send(type='setSettings', settings={'rounds': '4'})
    lobby = host.wait_lobby(lambda l: l['settings']['rounds'] == '4')
    equal(lobby and (lobby['botCount'], lobby['minPlayers']), (2, 1), 'tarock: computer players fill up')
    watcher.socket.send(type='joinLobby', lobbyId=lobby_id, asSpectator=True)
    host.wait_lobby(lambda l: len(l['members']) == 3)
    for player in (host, second):
        player.socket.send(type='setReady', ready=True)
    host.wait_lobby(lambda l: sum(m['ready'] for m in l['members']) == 2)
    host.socket.send(type='start')
    first = watcher.wait_game('state', 10)
    check(first and first['phase'] == 'BIDDING' and first['currentSeat'] == (first['forehandSeat'] + 1) % 4, 'the seat after the forehand bids first', first)
    hands = [p.wait_game('hand', 5) for p in (host, second)]
    check(all(hands) and len({c for h in hands for c in cards_in(h['cards'])}) == 24, 'two different hands')
    equal(watcher.ask_game(t='pass', step=first['step']), 'NOT_PLAYER', 'a spectator can not bid')
    second.connect()
    again = second.wait_game('hand', 5)
    equal(again and again['cards'], hands[1] and hands[1]['cards'], 'a reconnect brings back the hand')
    ends = {}
    threads = [threading.Thread(target=lambda p=p: ends.update({p.name: play_tarock_match(p, (0, .05))}), daemon=True) for p in (host, second)]
    [t.start() for t in threads]
    [t.join(JASS_MATCH_SECONDS) for t in threads]
    end = watcher.wait_game('matchEnd', 10)
    check(end and all(ends.get(p.name) == end for p in (host, second)), 'the same matchEnd for players and spectators', (end, ends))
    equal(end and (sum(end['totals']), end['rounds']), (0, 4), 'what one wins the others pay')
    done = {s['round']: s for s in watcher.games('state') if s['phase'] == 'ROUND_DONE'}
    check(len(done) == 4 and all(sum(s['result']['changes']) == 0 and sum(map(len, s['talon'])) == 6 for s in done.values()), 'every round has a result and shows the talon', done)
    check(not watcher.games('hand'), 'a spectator gets no hand')


def swipe(*everybody):
    """Three people: nobody swipes in round 1, one is wrong in round 2, one in round 3, the last one wins."""
    host, second, third, watcher = everybody
    for player in everybody:
        player.connect()
    lobby_id = make_lobby(host, second, third)
    host.socket.send(type='setGame', gameId='SWIPE_LIVE')
    host.wait_lobby(lambda l: l['gameId'] == 'SWIPE_LIVE')
    watcher.socket.send(type='joinLobby', lobbyId=lobby_id, asSpectator=True)
    host.wait_lobby(lambda l: len(l['members']) == 4)
    for player in (host, second, third):
        player.socket.send(type='setReady', ready=True)
    host.wait_lobby(lambda l: sum(m['ready'] for m in l['members']) == 3)
    host.socket.send(type='start')
    first = watcher.wait_game('roundStart', 10)
    check(first and first['startsAt'] / 1000 > time.time() and len(first['aliveIds']) == 3 and wanted_swipes(first['arrows']), 'swipe: the first arrow is announced', first)
    equal(host.ask_game(t='swipe', round=1, directions=['UP'], reactionMillis=300), 'WRONG_ROUND', 'a swipe before the arrow')
    equal(watcher.ask_game(t='swipe', round=1, directions=['UP'], reactionMillis=300), 'NOT_PLAYER', 'a swipe of a spectator')
    equal(host.ask_game(t='swipe', round=1, directions=['NORTH'], reactionMillis=300), 'BAD_MESSAGE', 'an unknown direction')
    nobody = watcher.wait_game('roundEnd', 10)
    equal(nobody and (nobody['wasEverybodyWrong'], nobody['outIds']), (True, []), 'all too late: nobody is out')
    ends = {}
    lasts = {host: 1000, second: 1, third: 2}
    threads = [threading.Thread(target=lambda p=p, last=last: ends.update({p.name: play_swipe_match(p, last_right_round=last)}), daemon=True) for p, last in lasts.items()]
    [t.start() for t in threads]
    [t.join(60) for t in threads]
    end = watcher.wait_game('matchEnd', 10)
    check(end and all(ends.get(p.name) == end for p in lasts), 'the same matchEnd for everybody', (end, ends))
    equal(end and [(s['userId'], s['place'], s['rounds']) for s in end['standings']], [(host.id, 1, 2), (third.id, 2, 1), (second.id, 3, 0)], 'whoever stays in longest is first')
    equal([r['outIds'] for r in watcher.games('roundEnd')], [[], [second.id], [third.id]], 'out one after the other')


def schneaggo(*everybody):
    """Two people, two computer players and a spectator: a whole round with throwing in, nobody sees foreign cards."""
    host, second, watcher = everybody
    for player in everybody:
        player.connect()
    lobby_id = make_lobby(host, second)
    host.socket.send(type='setGame', gameId='SCHNEAGGO_LIVE')
    host.wait_lobby(lambda l: l['gameId'] == 'SCHNEAGGO_LIVE')
    host.socket.send(type='setSettings', settings={'rounds': '1', 'throwIn': True, 'botCount': '2'})
    lobby = host.wait_lobby(lambda l: l['settings']['rounds'] == '1')
    equal(lobby and (lobby['botCount'], lobby['maxPlayers']), (2, 50), 'schneaggo: two computer players, 50 seats')
    watcher.socket.send(type='joinLobby', lobbyId=lobby_id, asSpectator=True)
    host.wait_lobby(lambda l: len(l['members']) == 3)
    for player in (host, second):
        player.socket.send(type='setReady', ready=True)
    host.wait_lobby(lambda l: sum(m['ready'] for m in l['members']) == 2)
    host.socket.send(type='start')
    first = watcher.wait_game('state', 10)
    check(first and first['topCard']['kind'] == 'NUMBER' and [s['cardCount'] for s in first['seats']] == [7] * 4, 'schneaggo: 7 cards each and an open number', first)
    equal(watcher.ask_game(t='draw', step=first['step']), 'NOT_PLAYER', 'schneaggo: a spectator can not draw')
    hands = [p.wait_game('hand', 5) for p in (host, second)]
    check(all(hands) and not {c['id'] for c in hands[0]['cards']} & {c['id'] for c in hands[1]['cards']}, 'schneaggo: two different hands')
    second.connect()
    again = second.wait_game('hand', 5)
    check(again and {c['id'] for c in hands[1]['cards']} <= {c['id'] for c in again['cards']}, 'schneaggo: a reconnect brings back the hand', again)
    ends = {}
    threads = [threading.Thread(target=lambda p=p: ends.update({p.name: play_schneaggo_match(p)}), daemon=True) for p in (host, second)]
    [t.start() for t in threads]
    [t.join(JASS_MATCH_SECONDS) for t in threads]
    end = watcher.wait_game('matchEnd', 10)
    check(end and all(ends.get(p.name) == end for p in (host, second)), 'schneaggo: the same matchEnd for players and spectators', (end, ends))
    done = [s for s in watcher.games('state') if s['phase'] == 'MATCH_DONE'][-1:]
    check(done and end and done[0]['seats'][done[0]['roundWinnerSeat']]['cardCount'] == 0 and end['places'][0]['points'] == done[0]['roundPoints'], 'schneaggo: who has no cards wins the points', (done, end))
    check(not watcher.games('hand') and all((s['lastMove'] or {}).get('card') is None for s in watcher.games('state') if (s['lastMove'] or {}).get('kind') == 'DREW'), 'schneaggo: no hand for a spectator, drawn cards stay secret')


def schneagg_io(host, second, watcher):
    """A round of two minutes: two people and two bots, a lost connection in between, a spectator in the middle of it."""
    for player in (host, second, watcher):
        player.connect()
    lobby_id = make_lobby(host, second)
    host.socket.send(type='setGame', gameId='SCHNEAGG_IO')
    host.wait_lobby(lambda l: l['gameId'] == 'SCHNEAGG_IO')
    host.socket.send(type='setSettings', settings={'zone': 'OFF', 'roundLength': '120'})
    lobby = host.wait_lobby(lambda l: l['settings']['roundLength'] == '120')
    check(lobby and lobby['settings']['respawn'] == 'FREE' and lobby['botCount'] == 2, 'schneagg.io: no zone means respawn, bots fill the teams', lobby)
    for player in (host, second):
        player.socket.send(type='setReady', ready=True)
    host.wait_lobby(lambda l: all(m['ready'] for m in l['members']))
    host.socket.send(type='start')
    first = host.wait_game('roundStart', 10)
    check(first and len(first['map']['tiles']) == first['map']['size'] ** 2 and len(first['slots']) == 4, 'the round starts with a map')
    check(host.wait_game('snapshot', 5) and len(set(io_state(host)['land'].values())) == 4, 'everybody has a home before the first move')
    equal(host.ask_game(t='steer', angle='north'), 'BAD_MESSAGE', 'a text as angle')
    equal(host.ask_game(t='steer', angle=1.0, x=3.0), 'BAD_MESSAGE', 'a place without its y')
    host.socket.send(type='time', id=7)
    answer = host.wait_type('time', 5, id=7)
    check(answer and abs(answer['serverTime'] / 1000 - time.time()) < 5, 'the clock of the server', answer)

    ends = {}
    threads = [threading.Thread(target=lambda p=p: ends.update({p.name: play_io_match(p)}), daemon=True) for p in (host, second)]
    [t.start() for t in threads]
    time.sleep(max(0, first['startsAt'] / 1000 - time.time()) + 15)
    watcher.socket.send(type='joinLobby', lobbyId=lobby_id)
    joined = watcher.wait_game('snapshot', 5)
    check(joined and watcher.wait_game('roundStart', 1), 'a spectator joins the running round')
    equal(watcher.ask_game(t='steer', angle=1.0), 'NOT_PLAYER', 'a spectator can not steer')

    slot = next(s['slot'] for s in first['slots'] if s['userId'] == second.id)

    def stand_in(expected):
        return host.socket.wait(lambda f: f['type'] == 'game' and f['payload']['t'] == 'tick' and any(s['slot'] == slot and s['standIn'] is expected
                                for s in f['payload'].get('slots', [])), 8)
    second.socket.close()
    check(stand_in(True), 'a bot steers for the lost player')
    second.connect()
    check(second.wait_game('snapshot', 5) and stand_in(False), 'the player is back')
    threading.Thread(target=play_io_match, args=(second,), daemon=True).start()

    end = watcher.wait_game('matchEnd', 130)
    threads[0].join(10)
    check(end and ends.get(host.name) == end, 'the same matchEnd for players and spectators', end)
    check(end and not end['countsForHighscore'] and len(end['results']) == 4, 'all four are in the result, no highscore')
    last = watcher.wait_game('roundEnd', 1)
    equal(last and last['reason'], 'TIMER', 'the round ends with the time')
    states = [io_state(p) for p in (host, second, watcher)]
    check(states[0] == states[1] == states[2], 'whoever came later knows the same land, trails and scores')
    per_slot = {row['slot']: row['landTiles'] for row in end['results']}
    equal({s: list(states[0]['land'].values()).count(s) for s in per_slot}, per_slot, 'the land in the frames is the land in the result')
    ticks = host.games('tick')
    check(ticks == sorted(ticks, key=lambda t: t['tick']) and len(ticks) == ticks[-1]['tick'] - ticks[0]['tick'] + 1, 'no tick is missing')
    size = sum(len(json.dumps(t, separators=(',', ':'))) for t in ticks) / len(ticks)
    print(f'     {len(ticks)} ticks in 120 s, {size:.0f} bytes each')
    check(len(ticks) > 120 * 13 and size < 1000, 'about 15 small ticks per second', (len(ticks), size))


def against_bots(*everybody):
    """One person alone against computer players, a game each."""
    turns, odd, guess, boom, blocks, swiper = everybody

    def match_of(player, game_id, bots, play, **settings):
        player.connect(features=['boomGridSize'])
        make_lobby(player)
        player.socket.send(type='setGame', gameId=game_id)
        player.wait_lobby(lambda l: l['gameId'] == game_id)
        player.socket.send(type='setSettings', settings={'botCount': str(bots), **settings})
        lobby = player.wait_lobby(lambda l: l['botCount'] == bots)
        equal(lobby and (lobby['minPlayers'], len(lobby['members'])), (1, 1), f'{game_id}: one person is enough, bots are no members')
        player.socket.send(type='setReady', ready=True)
        player.wait_lobby(lambda l: l['members'][0]['ready'])
        player.socket.send(type='start')
        end = play(player)
        ids = {f'{number:024x}' for number in range(1, bots + 1)} | {player.id}
        players = end and (end.get('standings') or end['seats'])
        check(players and {p['userId'] for p in players} == ids, f'{game_id}: a whole match against {bots}', end)
        check(end and not end.get('countsForHighscore'), f'{game_id}: no highscore against bots', end)
        return end

    def only_watch(player):
        return player.wait_game('matchEnd', 280)

    jobs = {
        'TIC_TAC_TOE_LIVE': lambda: match_of(turns, 'TIC_TAC_TOE_LIVE', 1, play_turn_match),
        'ODD_ONE_OUT_LIVE': lambda: match_of(odd, 'ODD_ONE_OUT_LIVE', 5, play_odd_match),
        GUESS: lambda: match_of(guess, GUESS, 5, lambda player: play_guess_match(player, .8), region='AT-8'),
        'BOOM_GRID_LIVE': lambda: match_of(boom, 'BOOM_GRID_LIVE', 15, only_watch),
        'BLOCKFALL_LIVE': lambda: match_of(blocks, 'BLOCKFALL_LIVE', 7, only_watch),
        'SWIPE_LIVE': lambda: match_of(swiper, 'SWIPE_LIVE', 9, play_swipe_match),
    }
    threads = [threading.Thread(target=job, daemon=True) for game_id, job in jobs.items() if is_wanted(game_id)]
    [t.start() for t in threads]
    [t.join(290) for t in threads]
    if is_wanted('BOOM_GRID_LIVE'):
        equal({frame['gridSize'] for frame in boom.games('turnStart')}, {9}, 'boom grid: 16 seats on 9x9')


def crash_until_match_end(player):
    """Drives loops over the own trail, so every round is over soon."""
    while not player.games('matchEnd'):
        for angle, seconds in ((0, 1.5), (math.pi / 2, .6), (math.pi, .6), (-math.pi / 2, 1.2)):
            player.socket.send(type='game', payload={'t': 'steer', 'angle': angle})
            time.sleep(seconds)


def schneagg_io_best_of_three(host, second):
    """Two people alone, short rounds: a new map every time, and the wins add up."""
    for player in (host, second):
        player.connect()
    make_lobby(host, second)
    host.socket.send(type='setGame', gameId='SCHNEAGG_IO')
    host.wait_lobby(lambda l: l['gameId'] == 'SCHNEAGG_IO')
    host.socket.send(type='setSettings', settings={'mode': 'SOLO', 'botCount': '0', 'bestOf': '3', 'roundLength': '120'})
    host.wait_lobby(lambda l: l['settings']['bestOf'] == '3' and l['botCount'] == 0)
    for player in (host, second):
        player.socket.send(type='setReady', ready=True)
    host.wait_lobby(lambda l: all(m['ready'] for m in l['members']))
    host.socket.send(type='start')
    snapshot = host.wait_game('snapshot', 15)
    equal({p['type'] for p in snapshot['pickups']} if snapshot else None, {'EXTRA_LIFE', 'BOOST', 'LANTERN'}, 'extras lie on the map')
    equal(host.ask_game(t='useExtra'), 'NO_EXTRA', 'using an extra without having one')
    threading.Thread(target=crash_until_match_end, args=(host,), daemon=True).start()
    end = second.wait_game('matchEnd', 200)
    starts, ends = second.games('roundStart'), second.games('roundEnd')
    check(end and 2 <= len(starts) == len(ends) <= 5, 'two to five rounds', (len(starts), len(ends)))
    equal([s['round'] for s in starts], list(range(1, len(starts) + 1)), 'the rounds are counted')
    check(len({s['map']['tiles'] for s in starts}) == len(starts), 'every round has a new map')
    check(all(e['nextAt'] <= s['startsAt'] for e, s in zip(ends, starts[1:])) and ends and ends[-1]['nextAt'] is None, 'a break between the rounds, none after the last')
    winners = [e['winnerTeam'] for e in ends]
    equal([s['roundsWon'] for s in starts], [[[t, winners[:i].count(t)] for t in (0, 1)] for i in range(len(starts))], 'every start tells the wins so far')
    equal(end and [r['points'] for r in end['results']], [sum(e['results'][slot]['points'] for e in ends) for slot in (0, 1)], 'the points of all rounds')
    equal(end and [t['roundsWon'] for t in end['teamResults']], [winners.count(t) for t in (0, 1)], 'the wins in the result')


def invite_as_notification(host, friend):
    """A friend outside the live games area hears of an invite over the chat socket (or a push, not testable here)."""
    befriend(host, friend)
    host.connect()
    lobby_id = make_lobby(host, visibility='PRIVATE')
    chat = LiveSocket(PORT, friend.token, hello=False, path='/ws')
    time.sleep(.5)
    host.socket.send(type='invite', userId=friend.id, message='  one secret\nround? ')
    notice = chat.wait(lambda f: f['_class'] == 'gameinvite', 5) or {}
    left = notice.pop('expiresAt', 0) / 1000 - time.time()
    equal(notice, {'_class': 'gameinvite', 'lobbyId': lobby_id, 'gameId': GUESS, 'inviterId': host.id, 'inviterName': host.name,
                   'message': 'one secret round?'}, 'the chat socket carries the game invite')
    check(590 < left <= 601, 'valid for 10 minutes', left)
    friend.connect()
    check(friend.wait_type('invite', 5, lobbyId=lobby_id, message='one secret round?'), 'the live games area shows it on arrival')
    friend.socket.send(type='answerInvite', lobbyId=lobby_id, accept=True)
    check(host.wait_lobby(lambda l: len(l['members']) == 2), 'and it opens the lobby')
    friend.socket.send(type='leaveLobby')
    friend.wait_type('lobbyLeft', 5)
    friend.socket.close()
    host.wait_lobby(lambda l: len(l['members']) == 1)
    time.sleep(1)  # until the server knows the friend is gone, else it sends a frame instead of a notification
    equal(host.ask(type='invite', userId=friend.id), 'ALREADY_INVITED', 'no second notification within 2 minutes')
    equal(len([f for f in chat.frames if f['_class'] == 'gameinvite']), 1, 'and none was sent')
    check('one secret' not in open(LOG, errors='ignore').read(), 'the text is not in the server log')
    chat.close()


SECRETS = ('imageId', 'mapillaryUrl', 'lat', 'long')


def secrets_before_round_end(player):
    """Frames with a secret or somebody's guess before the roundEnd of their round."""
    leaks, ended = [], set()
    for frame in player.socket.frames:
        payload = frame.get('payload') if frame['type'] == 'game' else None
        if payload is None:
            continue
        if payload['t'] == 'roundEnd':
            ended.add(payload['round'])
            continue
        rest = {k: v for k, v in payload.items() if k not in ('lastRoundEnd', 'myGuess')}
        if any(f'"{s}"' in json.dumps(rest) for s in SECRETS):
            leaks.append(payload)
        last = payload.get('lastRoundEnd')
        if last and last['round'] == payload['round'] and last['round'] not in ended and payload['t'] != 'snapshot':
            leaks.append(payload)
    return leaks


def points_match(host, second, watcher, outsider):
    regions = {r['id']: r for r in json.loads(http.call('GET', '/games/schneaggguess/regions', host.token)[1])['regions']}
    region = 'AT-8-803'
    for player in (host, second, watcher, outsider):
        player.connect()
    lobby_id = make_lobby(host, second, region=region)
    watcher.socket.send(type='joinLobby', lobbyId=lobby_id, asSpectator=True)
    host.wait_lobby(lambda l: len(l['members']) == 3)
    first, _ = start(host, second)
    check(first and first['round'] == 1 and first['rounds'] == 5 and first['endsAt'] - first['startsAt'] == 30_000, 'round 1 starts', first)
    equal(host.ask_game(t='guess', round=1, lat=47, long=9.7), 'WRONG_ROUND', 'a guess before the round starts')
    equal(outsider.ask_game(t='guess', round=1, lat=47, long=9.7), 'NOT_MEMBER', 'an outsider can not guess')

    times = {host.id: 0, second.id: 0}
    totals = {host.id: 0, second.id: 0}
    for number in range(1, 6):
        payload = host.wait_game('roundStart', 20, round=number)
        wait_for_round(payload)
        if number == 1:
            equal(watcher.ask_game(t='guess', round=1, lat=47, long=9.7), 'NOT_PLAYER', 'a spectator can not guess')
            equal(host.ask_game(t='guess', round=2, lat=47, long=9.7), 'WRONG_ROUND', 'a guess for the wrong round')
            equal(host.ask_game(t='guess', round=1, lat=147, long=9.7), 'BAD_GUESS', 'a guess outside the world')
            equal(host.ask_game(t='guess', round=1, lat='47', long=9.7), 'BAD_MESSAGE', 'a guess with a text as latitude')
            equal(host.ask_game(t='continue', round=1), 'WRONG_ROUND', 'continue during a round')
            host.game(t='pin', round=1, lat=47.1, long=9.6)
            pin = watcher.wait_game('pin', 5)
            equal(pin, {'t': 'pin', 'round': 1, 'userId': host.id, 'lat': 47.1, 'long': 9.6}, 'a spectator sees where the host puts the pin')
            watcher.connect()
            snap = watcher.wait_game('snapshot', 5) or {}
            equal(snap.get('pins'), [{'userId': host.id, 'lat': 47.1, 'long': 9.6}], 'and still after a reconnect')
            overview = json.loads(http.call('GET', '/games/live/overview', outsider.token)[1])
            check(overview['playersOnline'] >= 3 and overview['runningMatches'] >= 1, 'the overview counts them', overview)
        lat, long = place_of(payload['photo'], 1)
        # points, damage and a foreign userId in the frame must not count
        host.game(t='guess', round=number, lat=lat, long=long, points=9, userId=second.id)
        check(second.wait_game('guessed', 5, round=number, userId=host.id), f'round {number}: the others see that the host guessed')
        if number == 2:
            equal(host.ask_game(t='guess', round=2, lat=1, long=1), 'ALREADY_GUESSED', 'guessing twice')
        if number == 3:
            second.socket.vanish()
            time.sleep(1)
            second.connect()
            snap = second.wait_game('snapshot', 5)
            check(snap and snap['round'] == 3 and snap['guessedUserIds'] == [host.id] and snap['myGuess'] is None and snap['lastRoundEnd']['round'] == 2,
                  'reconnect in the middle of a round: snapshot', snap)
            watcher.connect()
            check(watcher.wait_game('snapshot', 5, round=3), 'a spectator gets the snapshot too')
        second.game(t='guess', round=number, lat=max(-90, lat - 0.05), long=long)
        end = host.wait_game('roundEnd', 5, round=number)
        check(end and second.wait_game('roundEnd', 5, round=number) == end and watcher.wait_game('roundEnd', 5, round=number) == end,
              f'round {number} ends for all when everybody guessed')
        for guess in end['guesses']:
            distance = distance_meters(guess['lat'], guess['long'], end['lat'], end['long'])
            want = 5000 if distance <= 25 else int(5000 * 2.718281828459045 ** (-10 * distance / regions[region]['diagonalMeters']))
            check(abs(guess['points'] - want) <= 1, f'round {number}: the server scores the distance', (guess, want))
            totals[guess['userId']] += guess['points']
            times[guess['userId']] += guess['timeMillis']
        host.game(t='continue', round=number)
        second.game(t='continue', round=number)
    ends = [p.wait_game('matchEnd', 5) for p in (host, second, watcher)]
    check(ends[0] and ends[0] == ends[1] == ends[2] and ends[0]['winnerIds'] == [host.id] and ends[0]['countsForHighscore'], 'the match ends, the host wins', ends[0])
    equal({s['userId']: s['totalPoints'] for s in ends[0]['standings']}, totals, 'the standings add up')
    for player in (host, second, watcher):
        equal(secrets_before_round_end(player), [], f'{player.name}: no secret before a roundEnd')
    lobby = host.wait_lobby(lambda l: l['phase'] == 'ENDED')
    equal(lobby and lobby['results'], ends[0], 'the lobby shows the results')
    time.sleep(1)
    board = json.loads(http.call('GET', f'/games/highscores?gameid=SCHNEAGGGUESS&regionId={region}', host.token)[1])['entries']
    rows = {e['userId']: (e['score'], e['timeMillis']) for e in board}
    equal({k: rows.get(k) for k in totals}, {k: (totals[k], times[k]) for k in totals}, 'both results are on the board of the region')
    seen = mongo(f"print(db.games_schneaggguess_photos.countDocuments({{regionId: '{region}', $and: [{{'seenBy.userId': ObjectId('{host.id}')}}, {{'seenBy.userId': ObjectId('{second.id}')}}]}}))")
    equal(seen, '5', 'the 5 photos are marked as seen for both')
    check(not host.games('pin') and not second.games('pin'), 'a player never gets a pin')
    host.socket.send(type='toLobby')
    check(host.wait_lobby(lambda l: l['phase'] == 'LOBBY' and l['results'] is None and not any(m['ready'] for m in l['members'])), 'back in the lobby')


def duel_match(host, second, third):
    for player in (host, second, third):
        player.connect()
    make_lobby(host, second, third, mode='DUEL', region='AT-8', rush=True)
    started = start(host, second, third)
    check(all(started) and started[0]['standings'][0]['health'] == 6000, 'a duel starts with 6000 health', started[0])
    ends = {}

    def play(player, skill):
        ends[player.name] = play_guess_match(player, skill, think=(.1, .4))
    threads = [threading.Thread(target=play, args=a) for a in ((host, 1), (second, .3), (third, 0))]
    [t.start() for t in threads]
    [t.join(150) for t in threads]
    end = ends.get(host.name)
    check(end and all(e == end for e in ends.values()) and len(ends) == 3, 'the duel ends for everybody', ends)
    if not end:
        return
    rounds = host.games('roundEnd')
    equal(end['winnerIds'], [host.id], f'the exact guesser wins after {len(rounds)} rounds')
    check(not end['countsForHighscore'], 'a duel is not on the board')
    health = {p.id: 6000 for p in (host, second, third)}
    for row in rounds:
        best = max(g['points'] for g in row['guesses'])
        factor = 1 + max(0, row['round'] - 3) * .5
        for guess in row['guesses']:
            check(abs(guess['damage'] - (best - guess['points']) * factor) <= 1, f"round {row['round']}: damage", guess)
            health[guess['userId']] = max(0, health[guess['userId']] - guess['damage'])
        equal({s['userId']: s['health'] for s in row['standings']}, health, f"round {row['round']}: health")


def frame_mark(player):
    return len(player.socket.frames)


def spectators(host, second, early, late):
    """Watching in every phase; a spectator never influences the match and never sees the place early."""
    for player in (host, second, early, late):
        player.connect()
    lobby_id = make_lobby(host, second, region='AT-8-803')

    def role(player):
        return next((m['role'] for m in host.lobby()['members'] if m['userId'] == player.id), None)

    def watch(player, **fields):
        mark = frame_mark(player)
        player.socket.send(type='joinLobby', lobbyId=lobby_id, **fields)
        # role() reads the host's state, which may come a moment later
        host.wait_lobby(lambda l: player.id in [m['userId'] for m in l['members']], 5)
        return player.wait_type('lobby', 5, start=mark)

    watch(early, asSpectator=True)
    host.wait_lobby(lambda l: len(l['members']) == 3)
    equal(role(early), 'SPECTATOR', 'phase LOBBY: join as spectator')
    equal(early.ask(type='setReady', ready=True), 'NOT_ALLOWED', 'a spectator can not get ready')
    for player in (host, second):
        player.socket.send(type='setReady', ready=True)
    host.wait_lobby(lambda l: sum(m['ready'] for m in l['members']) == 2)
    host.socket.send(type='start')
    host.wait_lobby(lambda l: l['phase'] == 'STARTING')
    check((watch(late) or {}).get('phase') == 'STARTING' and role(late) == 'SPECTATOR', 'phase STARTING: join as spectator, the countdown goes on')
    late.socket.send(type='leaveLobby')
    first = host.wait_game('roundStart', 15, round=1)
    check(first, 'a spectator who leaves does not stop the countdown')
    wait_for_round(first)

    lat, long = place_of(first['photo'], 1)
    host.game(t='guess', round=1, lat=lat, long=long)
    check(host.wait_game('guessed', 5, round=1), 'the host guessed')
    mark = frame_mark(late)
    joined = watch(late)
    snap = late.wait_game('snapshot', 5, start=mark)
    check(joined and joined['phase'] == 'RUNNING' and snap and snap['round'] == 1 and snap['guessedUserIds'] == [host.id] and snap['myGuess'] is None
          and snap['lastRoundEnd'] is None, 'phase RUNNING: joins in the middle of a round with a snapshot', snap)
    for frame in ({'t': 'guess', 'round': 1, 'lat': 47, 'long': 9.7}, {'t': 'guess', 'round': 1, 'lat': 47, 'long': 9.7, 'userId': second.id},
                  {'t': 'continue', 'round': 1}):
        equal(late.ask_game(**frame), 'NOT_PLAYER', f'a spectator can not {frame["t"]}')
    equal(host.ask(type='kick', userId=second.id), 'WRONG_PHASE', 'the host can not kick a player during a match')
    for frame in ({'type': 'toLobby'}, {'type': 'kick', 'userId': second.id}, {'type': 'cancelStart'}):
        equal(late.ask(**frame), 'NOT_HOST', f"a spectator can not {frame['type']}")
    equal(late.ask(type='setRole', role='PLAYER'), 'WRONG_PHASE', 'a spectator can not take a seat during the match')
    check(not host.games('roundEnd'), 'the round still waits for the second player')
    late.socket.vanish()
    second.game(t='guess', round=1, lat=lat, long=long)
    check(host.wait_game('roundEnd', 3, round=1), 'the round ends without waiting for spectators')
    late.connect()
    check(late.wait_game('snapshot', 5) and late.wait_game('snapshot', 5)['lastRoundEnd']['round'] == 1, 'a spectator comes back in the break')
    for player in (host, second):
        player.game(t='continue', round=1)
    check(host.wait_game('roundStart', 3, round=2), 'the next round starts without spectators saying continue')
    threads = [threading.Thread(target=play_guess_match, args=(p, 1, (.1, .3))) for p in (host, second)]
    [t.start() for t in threads]
    ends = [p.wait_game('matchEnd', 90) for p in (host, early, late)]
    [t.join(30) for t in threads]
    check(ends[0] and ends[0] == ends[1] == ends[2], 'spectators watch to the end')
    equal({s['userId'] for s in (ends[0] or {}).get('standings', [])}, {host.id, second.id}, 'spectators are not in the standings')
    equal([e['round'] for e in early.games('roundEnd')], [1, 2, 3, 4, 5], 'a spectator saw every round')
    for player in (early, late):
        equal(secrets_before_round_end(player), [], f'{player.name}: a spectator sees no place early')

    host.wait_lobby(lambda l: l['phase'] == 'ENDED')
    late.socket.send(type='leaveLobby')
    late.wait_type('lobbyLeft', 5)
    ended = watch(late)
    check(ended and ended['phase'] == 'ENDED' and ended['results'] == ends[0], 'phase ENDED: a newcomer sees the results')
    host.socket.send(type='toLobby')
    host.wait_lobby(lambda l: l['phase'] == 'LOBBY')
    equal((role(early), role(late)), ('SPECTATOR', 'PLAYER'), 'afterwards: who chose to watch stays, the other one has a seat')
    early.socket.send(type='setRole', role='PLAYER')
    check(host.wait_lobby(lambda l: all(m['role'] == 'PLAYER' for m in l['members'])), 'and can take a seat too')

    # A duel with the former spectator as player, and a watcher who comes in the middle
    second.socket.send(type='leaveLobby')
    host.wait_lobby(lambda l: len(l['members']) == 3)
    host.socket.send(type='setSettings', settings={'mode': 'DUEL'})
    host.wait_lobby(lambda l: l['settings']['mode'] == 'DUEL')
    late.socket.send(type='leaveLobby')
    host.wait_lobby(lambda l: len(l['members']) == 2)
    marks = [frame_mark(host), frame_mark(early)]
    check(all(start(host, early)), 'the former spectator plays')
    results_of = {}

    def play(player, skill):
        results_of[player.name] = play_guess_match(player, skill, (.1, .3))
    # play_guess_match starts at the newest frame, which is the roundStart both just got
    threads = [threading.Thread(target=play, args=a) for a in ((host, 1), (early, 0))]
    [t.start() for t in threads]
    host.wait_game('roundEnd', 30, start=marks[0], round=1)
    mark = frame_mark(late)
    watch(late)
    snap = late.wait_game('snapshot', 5, start=mark)
    check(snap and snap['mode'] == 'DUEL' and all(s['health'] is not None for s in snap['standings']), 'joins a running duel in the middle', snap)
    end = late.wait_game('matchEnd', 90, start=mark)
    [t.join(30) for t in threads]
    check(end and end['winnerIds'] == [host.id] and end == results_of.get(host.name), 'and watches the duel to its end', end)


# The server drops what comes faster than a person can tap
SWITCH_PAUSE = .3


def switches(host, second):
    """Every switch in the settings of every game: with a ready player, with computer players and after a match."""
    welcome = host.connect().wait_type('welcome')
    second.connect()
    make_lobby(host, second)

    def refusals():
        return [f['code'] for player in (host, second) for f in player.socket.frames if f['type'] == 'error']

    def flip_all(game):
        for key in [spec['key'] for spec in game['settings'] if spec['kind'] == 'BOOL']:
            before = host.lobby()['settings'][key]
            for wanted in (not before, before):
                second.socket.send(type='setReady', ready=True)
                host.wait_lobby(lambda l: any(m['ready'] for m in l['members']))
                host.socket.send(type='setSettings', settings={key: wanted})
                time.sleep(SWITCH_PAUSE)
                if not host.wait_lobby(lambda l: l['settings'][key] is wanted, 5):
                    broken.append((game['gameId'], key, wanted))

    broken = []
    games = {game['gameId']: game for game in welcome['games']}
    for game_id, game in games.items():
        host.socket.send(type='setGame', gameId=game_id)
        host.wait_lobby(lambda l: l['gameId'] == game_id)
        flip_all(game)
    equal(broken, [], f'every switch of {len(games)} games can be flipped there and back')
    equal(refusals(), [], 'and none of it is refused')

    for game_id in ('TIC_TAC_TOE_LIVE', 'FOUR_IN_A_ROW_LIVE'):
        second.socket.send(type='leaveLobby')
        host.wait_lobby(lambda l: len(l['members']) == 1)
        host.socket.send(type='setGame', gameId=game_id)
        host.wait_lobby(lambda l: l['gameId'] == game_id)
        host.socket.send(type='setSettings', settings={'botCount': '1', 'bestOf': '1'})
        host.wait_lobby(lambda l: l['settings']['botCount'] == '1')
        keys = [spec['key'] for spec in games[game_id]['settings'] if spec['kind'] == 'BOOL']
        for moment in ('with a computer player', 'after a match'):
            if moment == 'after a match':
                start(host, first='state')
                host.game(t='resign')
                host.wait_lobby(lambda l: l['phase'] == 'ENDED', 60)
                equal(host.ask(type='setSettings', settings={keys[0]: True}), 'WRONG_PHASE', 'no settings while the result is shown')
                host.socket.send(type='toLobby')
                host.wait_lobby(lambda l: l['phase'] == 'LOBBY')
            for key in keys:
                wanted = not host.lobby()['settings'][key]
                host.socket.send(type='setSettings', settings={key: wanted})
                check(host.wait_lobby(lambda l: l['settings'][key] is wanted, 5), f'{game_id}: {key} {moment}')
        second.socket.send(type='joinLobby', lobbyId=host.lobby()['lobbyId'])
        host.wait_lobby(lambda l: len(l['members']) == 2)


def turn_games(host, second, watcher):
    """Tic Tac Toe and Four in a Row: whole matches, rematch, a lost connection, resigning."""
    for player in (host, second, watcher):
        player.connect()
    lobby_id = make_lobby(host, second)
    host.socket.send(type='setGame', gameId='TIC_TAC_TOE_LIVE')
    host.wait_lobby(lambda l: l['gameId'] == 'TIC_TAC_TOE_LIVE')
    host.socket.send(type='setSettings', settings={'moveSeconds': '20'})
    host.wait_lobby(lambda l: l['settings']['moveSeconds'] == '20')
    watcher.socket.send(type='joinLobby', lobbyId=lobby_id)
    host.wait_lobby(lambda l: len(l['members']) == 3)

    def play_to_the_end():
        ends = {}
        threads = [threading.Thread(target=lambda p=p: ends.update({p.name: play_turn_match(p, (0, .05))})) for p in (host, second)]
        [t.start() for t in threads]
        [t.join(90) for t in threads]
        return ends.get(host.name), ends.get(second.name)

    def wait_first_state(mark):
        return host.wait_game('state', 15, start=mark, round=1, turn=1)

    def get_ready():
        for player in (host, second):
            player.socket.send(type='setReady', ready=True)
        host.wait_lobby(lambda l: sum(m['ready'] for m in l['members']) == 2)
        mark = frame_mark(host)
        host.socket.send(type='start')
        return wait_first_state(mark)

    check(get_ready(), 'tic tac toe starts with the first state')
    equal(watcher.ask_game(t='move', round=1, turn=1, kind='PLACE', row=0, column=0), 'NOT_PLAYER', 'a spectator can not move')
    mover, other = (host, second) if host.games('state')[-1]['currentSeat'] == 0 else (second, host)
    equal(other.ask_game(t='move', round=1, turn=1, kind='PLACE', row=0, column=0), 'NOT_YOUR_TURN', 'not your turn')
    equal(mover.ask_game(t='move', round=1, turn=1, kind='PLACE', row=9, column=0), 'BAD_MOVE', 'outside the board')
    equal(mover.ask_game(t='move', round=1, turn=1, kind='PLACE', row='0', column=0), 'BAD_MESSAGE', 'a text as row')
    ends = play_to_the_end()
    seen = watcher.wait_game('matchEnd', 5)
    check(ends[0] and ends[0] == ends[1] == seen, 'tic tac toe: a whole match, the same end for everybody', (ends, seen))
    check(seen and (seen['reason'], seen['winnerId'] is None) in (('WINS', False), ('DRAW', True)), 'with a winner or a draw', seen)

    host.wait_lobby(lambda l: l['phase'] == 'ENDED')
    equal(watcher.ask(type='rematch'), 'NOT_ALLOWED', 'a spectator can not ask for a rematch')
    marks = [frame_mark(p) for p in (host, watcher)]
    host.socket.send(type='rematch')
    check(watcher.wait_lobby(lambda l: l['rematch'] == [host.id]), 'everybody sees who wants a rematch')
    second.socket.send(type='rematch')
    check(wait_first_state(marks[0]), 'a rematch starts without getting ready')
    second.socket.vanish()
    gone = host.socket.wait(lambda f: f['type'] == 'game' and f['payload']['t'] == 'state' and any(s['goneUntil'] for s in f['payload']['seats']), 5, marks[0])
    check(gone, 'the other player sees that the connection is lost')
    second.connect()
    back = second.wait_game('state', 5)
    check(back and not any(s['goneUntil'] for s in back['seats']), 'and plays on after the reconnect', back)
    second.game(t='resign')
    end = watcher.wait_game('matchEnd', 5, start=marks[1])
    check(end and (end['reason'], end['winnerId']) == ('RESIGNED', host.id), 'resigning loses the match', end)

    host.wait_lobby(lambda l: l['phase'] == 'ENDED')
    host.socket.send(type='toLobby')
    host.wait_lobby(lambda l: l['phase'] == 'LOBBY')
    host.socket.send(type='setGame', gameId='FOUR_IN_A_ROW_LIVE')
    host.wait_lobby(lambda l: l['gameId'] == 'FOUR_IN_A_ROW_LIVE')
    twists = {'bestOf': '1', 'powerDiscs': True, 'popOut': True, 'boardTwist': True}
    host.socket.send(type='setSettings', settings=twists)
    host.wait_lobby(lambda l: all(l['settings'][k] == v for k, v in twists.items()))
    mark = frame_mark(watcher)
    check(get_ready(), 'four in a row starts')
    ends = play_to_the_end()
    seen = watcher.wait_game('matchEnd', 5, start=mark)
    check(ends[0] and ends[0] == ends[1] == seen, 'four in a row: a whole match with all twists', (ends, seen))
    check(any(s['board']['lastTwist'] for s in watcher.games('state') if 'columns' in s['board']), 'the board twisted on the way')


def churn(*players):
    """Everybody joins, leaves, breaks off and starts at the same time: the server must stay consistent."""
    for player in players:
        player.connect()
    lobby_id = make_lobby(players[0], *players[1:])
    until = time.time() + 15

    def noise(player, index):
        turn = index
        while time.time() < until:
            turn += 1
            if turn % 7 == 0:
                player.socket.vanish()
                player.connect()
            elif turn % 5 == 0:
                player.socket.send(type='leaveLobby')
                player.socket.send(type='joinLobby', lobbyId=lobby_id)
            else:
                player.socket.send(type='setReady', ready=True)
                player.socket.send(type='start')
                player.game(t='guess', round=1, lat=47, long=9)
            time.sleep(.15)
    threads = [threading.Thread(target=noise, args=(p, i)) for i, p in enumerate(players)]
    [t.start() for t in threads]
    [t.join(40) for t in threads]
    check(not any(t.is_alive() for t in threads), 'churn: nobody hangs')
    time.sleep(1.5)
    for player in players:
        player.connect()
    for player in players:
        if player.wait_type('welcome')['lobbyId'] != lobby_id:
            player.socket.send(type='joinLobby', lobbyId=lobby_id)
    time.sleep(1)
    states = [p.lobby() for p in players]
    check(all(states) and len({(s['lobbyId'], s['version']) for s in states}) == 1 and all(s == states[0] for s in states),
          'churn: everybody ends with the same lobby state', [s and (s['version'], s['phase']) for s in states])
    check(states[0] and {m['userId'] for m in states[0]['members']} == {p.id for p in players} and all(m['connected'] for m in states[0]['members']),
          'churn: everybody is a connected member once', states[0] and states[0]['members'])
    for player in players:
        versions = [f['version'] for f in player.socket.frames if f['type'] == 'lobby']
        check(versions == sorted(versions), f'churn: {player.name} gets lobby states in order', versions)


def vote_kick(host, second, third, watcher):
    """Two thirds of the others vote somebody out, in the lobby and during a match; a running vote survives a reconnect."""
    everybody = (host, second, third, watcher)
    for player in everybody:
        player.connect()
    lobby_id = make_lobby(host, second, third)
    watcher.socket.send(type='joinLobby', lobbyId=lobby_id, asSpectator=True)
    host.wait_lobby(lambda l: len(l['members']) == 4)

    def votes(lobby):
        return [(v['userId'], v['startedBy'], v['voters'], v['needed']) for v in lobby['kickVotes']]

    equal(watcher.ask(type='voteKick', userId=host.id, vote=True), 'NOT_ALLOWED', 'vote: not as a spectator')
    equal(host.ask(type='voteKick', userId=host.id, vote=True), 'NOT_ALLOWED', 'vote: not against oneself')
    equal(host.ask(type='voteKick', userId='f' * 24, vote=True), 'NOT_MEMBER', 'vote: not against somebody outside')
    second.socket.send(type='voteKick', userId=third.id, vote=True)
    running = [(third.id, second.id, [second.id], 2)]
    check(all(p.wait_lobby(lambda l: votes(l) == running, 5) for p in everybody), 'vote: everybody sees it')
    host.connect()
    check(host.wait_lobby(lambda l: votes(l) == running, 5), 'vote: still there after a reconnect')
    second.socket.send(type='voteKick', userId=third.id, vote=False)
    check(host.wait_type('kickVoteEnded', 5, userId=third.id, result='WITHDRAWN'), 'vote: taken back')

    check(all(start(host, second, third)), 'vote: the match starts')
    host.wait_lobby(lambda l: l['phase'] == 'RUNNING')
    for target in (third, watcher):
        equal(host.ask(type='kick', userId=target.id), 'WRONG_PHASE', 'vote: the host kicks nobody alone during a match')
    for player in (host, second):
        player.socket.send(type='voteKick', userId=third.id, vote=True)
    check(third.wait_type('lobbyLeft', 5, reason='KICKED'), 'vote: kicked during the match')
    check(watcher.wait_type('kickVoteEnded', 5, userId=third.id, result='KICKED'), 'vote: the others learn how it ended')
    equal(third.ask(type='joinLobby', lobbyId=lobby_id), 'KICKED', 'vote: no way back')
    equal(host.lobby()['phase'], 'RUNNING', 'vote: the match goes on')
    equal(host.ask(type='voteKick', userId=second.id, vote=True), 'TOO_FEW_PLAYERS', 'vote: not with two players')


def join_match(host, second, third):
    """A viewer takes over a computer player of a running match, another one plays the rematch."""
    for player in (host, second, third):
        player.connect()
    check('joinMatch' in host.wait_type('welcome')['features'], 'join: the server tells that it can do it')
    lobby_id = make_lobby(host)
    host.socket.send(type='setGame', gameId='TIC_TAC_TOE_LIVE')
    host.wait_lobby(lambda l: l['gameId'] == 'TIC_TAC_TOE_LIVE')
    equal(host.lobby()['settings'].get('joinRunning'), 'NEW_VIEWERS', 'join: the default')
    host.socket.send(type='setSettings', settings={'botCount': '1', 'bestOf': '1'})
    host.wait_lobby(lambda l: l['botCount'] == 1)
    for viewer in (second, third):
        viewer.socket.send(type='joinLobby', lobbyId=lobby_id, asSpectator=True)
    host.wait_lobby(lambda l: len(l['members']) == 3)
    equal(second.ask(type='joinMatch', join=True), 'WRONG_PHASE', 'join: not before the match')
    equal(second.ask(type='joinMatch', join='yes'), 'BAD_MESSAGE', 'join: a text instead of true')
    host.socket.send(type='setReady', ready=True)
    host.wait_lobby(lambda l: any(m['ready'] for m in l['members']))
    host.socket.send(type='start')
    check(second.wait_lobby(lambda l: sorted(l['canJoin']) == sorted([second.id, third.id]), 10), 'join: both viewers can')
    equal(host.ask(type='joinMatch', join=True), 'NOT_ALLOWED', 'join: not when already playing')
    mark = frame_mark(host)
    second.socket.send(type='joinMatch', join=True)
    check(all(p.wait_lobby(lambda l: {m['userId']: m['role'] for m in l['members']}[second.id] == 'PLAYER' and not l['canJoin'], 5) for p in (host, second, third)),
          'join: everybody sees the new player, no seat is left')
    state = host.wait_game('state', 5, start=mark)
    equal(sorted(seat['userId'] for seat in state['seats']), sorted([host.id, second.id]), 'join: in the seat of the computer player')
    check(third.ask(type='joinMatch', join=True) in ('NO_FREE_SEAT', 'NOT_ALLOWED'), 'join: too late')
    second.ask_game(t='resign')
    end = third.wait_game('matchEnd', 5)
    equal(end and end['winnerId'], host.id, 'join: the new player resigns')
    equal(third.ask(type='joinMatch', join=True), 'NO_FREE_SEAT', 'join: two people play the rematch already')
    second.socket.send(type='leaveLobby')
    check(third.wait_lobby(lambda l: l['canJoin'] == [third.id], 5), 'join: a free seat for the rematch')
    third.socket.send(type='joinMatch', join=True)
    check(host.wait_lobby(lambda l: l['rematch'] == [third.id], 5), 'join: the viewer wants the rematch')
    host.socket.send(type='rematch')
    check(host.wait_lobby(lambda l: l['phase'] == 'RUNNING', 10), 'join: the rematch runs')


def party(host, second, late, old):
    """A party of real games starts; an app that doesn't know parties has nothing to do with it."""
    for player in (host, second, late):
        player.connect(features=['party'])
    old.connect()
    welcome = host.wait_type('welcome')
    check('party' in welcome['features'] and welcome['games'][0]['gameId'] == 'PARTY_LIVE', 'party: first in the list of games')
    check(all(g['gameId'] != 'PARTY_LIVE' for g in old.wait_type('welcome')['games']), 'party: an old app does not get it')
    equal(old.ask(type='createLobby', gameId='PARTY_LIVE', visibility='PUBLIC'), 'UNKNOWN_GAME', 'party: an old app can not choose it')
    host.socket.send(type='createLobby', gameId='PARTY_LIVE', visibility='PUBLIC')
    lobby = host.wait_lobby(lambda l: l['gameId'] == 'PARTY_LIVE')
    check(lobby['party'] is None and lobby['settings'] == {} and lobby['maxPlayers'] == 8, 'party: a lobby without settings', lobby)
    listed = lambda frame: any(item['lobbyId'] == lobby['lobbyId'] for item in frame['items'])
    check(second.socket.wait(lambda f: f['type'] == 'lobbies' and listed(f), 10), 'party: the lobby is in the list')
    check(not any(f['type'] == 'lobbies' and listed(f) for f in old.socket.frames), 'party: an old app does not see the lobby')
    equal(old.ask(type='joinLobby', lobbyId=lobby['lobbyId']), 'LOBBY_FULL', 'party: an old app can not join')
    host.socket.send(type='setReady', ready=True)
    host.wait_lobby(lambda l: l['members'][0]['ready'])
    equal(host.ask(type='start'), 'TOO_FEW_PLAYERS', 'party: not alone')
    second.socket.send(type='joinLobby', lobbyId=lobby['lobbyId'])
    second.socket.send(type='setReady', ready=True)
    host.wait_lobby(lambda l: len(l['members']) == 2 and all(m['ready'] for m in l['members']))
    host.socket.send(type='start')
    lobby = host.wait_lobby(lambda l: l['phase'] == 'RUNNING', 10)
    state = lobby and lobby['party']
    check(state and (state['number'], state['total'], state['games'], state['winners'], state['nextAt'], state['winnerIds']) == (1, 5, [lobby['gameId']], [], None, None),
          'party: the first game runs', lobby)
    equal(state and state['wins'], {host.id: 0, second.id: 0}, 'party: everybody begins without a win')
    equal(host.ask(type='setGame', gameId='SWIPE_LIVE'), 'WRONG_PHASE', 'party: nobody chooses the game')
    equal(host.ask(type='rematch'), 'WRONG_PHASE', 'party: no next game during a game')
    late.socket.send(type='joinLobby', lobbyId=lobby['lobbyId'])
    seen = late.wait_lobby(lambda l: l['lobbyId'] == lobby['lobbyId'])
    check(seen and seen['party'] == state and [m['role'] for m in seen['members'] if m['userId'] == late.id] == ['SPECTATOR'], 'party: who comes later watches first', seen)


def blackjack(host, second, watcher):
    """Two people and two computer players for five rounds; nobody sees the hidden card or a foreign bet too early."""
    for player in (host, second, watcher):
        player.connect()
    make_lobby(host, second)
    host.socket.send(type='setGame', gameId='BLACKJACK_LIVE')
    lobby = host.wait_lobby(lambda l: l['gameId'] == 'BLACKJACK_LIVE')
    host.socket.send(type='setSettings', settings={'rounds': '5', 'moveSeconds': '10', 'startChips': '2000', 'botCount': '2'})
    host.wait_lobby(lambda l: l['settings']['rounds'] == '5' and l['settings']['moveSeconds'] == '30' and l['botCount'] == 2)
    watcher.socket.send(type='joinLobby', lobbyId=lobby['lobbyId'], asSpectator=True)
    host.wait_lobby(lambda l: len(l['members']) == 3)
    first = start(host, second, first='state')[0]
    check(first and first['phase'] == 'BETTING' and len(first['seats']) == 4, 'blackjack: starts with the bets', first)
    equal((first and first['startChips'], first and first['betStep'], first and first['phaseMillis']), (2000, 20, 30000), 'blackjack: chips, steps and time from the settings, an old option is left out')
    equal(host.ask_game(t='bet', round=1, amount=30), 'BAD_BET', 'blackjack: only whole steps')
    equal(host.ask_game(t='move', round=1, hand=0, number=2, kind='HIT'), 'TOO_LATE', 'blackjack: no card before the bets')
    equal(watcher.ask_game(t='bet', round=1, amount=10), 'NOT_PLAYER', 'blackjack: a spectator can not bet')

    def play(player):
        done = None
        until = time.time() + 200
        while time.time() < until and not player.games('matchEnd'):
            time.sleep(.05)
            state = player.games('state')[-1]
            seat = next(s for s in state['seats'] if s['userId'] == player.id)
            if state['step'] == done:
                continue
            if state['phase'] == 'BETTING' and not seat['hasBet'] and not seat['isOut']:
                player.game(t='bet', round=state['round'], amount=min(100, seat['chips']))
            elif state['phase'] == 'INSURANCE' and seat['hands'] and seat['insurance'] is None:
                player.game(t='insure', round=state['round'], isWanted=False)
            elif seat['currentHand'] is not None:
                hand = seat['hands'][seat['currentHand']]
                player.game(t='move', round=state['round'], hand=seat['currentHand'], number=len(hand['cards']), kind='HIT' if hand['value'] < 15 else 'STAND')
            elif state['phase'] == 'ROUND_DONE' and not seat['isReady'] and not seat['isOut']:
                player.game(t='next', round=state['round'])
            else:
                continue
            done = state['step']
    threads = [threading.Thread(target=play, args=(p,)) for p in (host, second)]
    [t.start() for t in threads]
    [t.join(210) for t in threads]
    ends = [p.wait_game('matchEnd', 10) for p in (host, second, watcher)]
    check(ends[0] and all(e == ends[0] for e in ends), 'blackjack: the same matchEnd for everybody', ends)
    states = watcher.games('state')
    check(all(s['bet'] is None for state in states if state['phase'] == 'BETTING' for s in state['seats']), 'blackjack: no bet is seen before all have bet')
    hidden = [state for state in states if state['phase'] in ('INSURANCE', 'PLAYING')]
    check(hidden and all(state['dealer']['cards'][1] is None for state in hidden), 'blackjack: the hidden card stays hidden')
    rounds = {state['round']: state for state in states if state['phase'] == 'ROUND_DONE'}
    equal(sorted(rounds), [1, 2, 3, 4, 5], 'blackjack: five rounds')
    check(any(s['isReady'] for state in rounds.values() for s in state['seats']), 'blackjack: who wants the next round is seen')
    check(ends[0] and rounds and {p['userId']: p['chips'] for p in ends[0]['places']} == {s['userId']: s['chips'] for s in rounds[max(rounds)]['seats']}, 'blackjack: the chips of the last round count')


def elements(host, second, watcher):
    """Two people through three levels; the places are not walked, the server only checks what can be reached in the time."""
    for player in (host, second, watcher):
        player.connect()
    make_lobby(host, second)
    host.socket.send(type='setGame', gameId='ELEMENTS_LIVE')
    lobby = host.wait_lobby(lambda l: l['gameId'] == 'ELEMENTS_LIVE')
    watcher.socket.send(type='joinLobby', lobbyId=lobby['lobbyId'], asSpectator=True)
    host.wait_lobby(lambda l: len(l['members']) == 3)
    first = start(host, second, first='level')[0]
    check(first and first['number'] == 1 and first['levels'] == 3 and first['level']['rows'] and first['level']['name']['de'], 'elements: the first level', first)
    if not first:
        return
    equal(sorted(f['element'] for f in first['figures']), ['FIRE', 'WATER'], 'elements: one is fire, one is water')
    time.sleep(max(0, first['startsAt'] / 1000 - time.time()) + .3)
    rows = first['level']['rows']
    row = next(i for i, text in enumerate(rows) if '1' in text)
    place = dict(x=rows[row].index('1') + 1.0, y=row + 1.0, vx=7, vy=0, isGrounded=True, onLift=None, box=None)
    fire, water = ((host, second) if first['figures'][0]['userId'] == host.id else (second, host)) if first['figures'][0]['element'] == 'FIRE' else ((second, host) if first['figures'][0]['userId'] == host.id else (host, second))
    fire.game(t='moves', epoch=1, at=int(time.time() * 1000), **place)
    moved = watcher.wait_game('moved', 5)
    check(moved and moved['figures'][0]['userId'] == fire.id and moved['figures'][0]['x'] == place['x'], 'elements: everybody sees where somebody is', moved)
    equal(watcher.ask_game(t='door', epoch=1, isInside=True), 'NOT_PLAYER', 'elements: a spectator has no figure')
    equal(water.ask_game(t='gem', epoch=1, id=99), 'OUT_OF_REACH', 'elements: a gem that is not there')
    fire.game(t='died', epoch=1, at=int(time.time() * 1000), cause='WATER')
    check(second.wait_game('died', 5, userId=fire.id), 'elements: everybody sees who died')
    again = watcher.wait_game('restart', 5)
    check(again and again['epoch'] == 2 and again['deaths'] == 1, 'elements: the level starts again', again)
    second.connect()
    snapshot = second.wait_game('snapshot', 5)
    check(snapshot and snapshot['level']['epoch'] == 2 and snapshot['deaths'] == 1, 'elements: who comes back sees the level as it is', snapshot)
    epoch, starts = 2, again['startsAt'] if again else first['startsAt']
    for number in (1, 2, 3):
        time.sleep(max(0, starts / 1000 - time.time()) + 2)
        for player in (host, second):
            player.game(t='door', epoch=epoch, isInside=True)
        end = watcher.wait_game('levelEnd', 5, epoch=epoch)
        check(end and end['stars'] >= 1 and (end['nextAt'] is None) == (number == 3), f'elements: level {number} is finished', end)
        if number < 3:
            following = watcher.wait_game('level', 15, number=number + 1)
            check(following and following['epoch'] == epoch + 1, f'elements: level {number + 1} comes by itself', following)
            if not following:
                return
            epoch, starts = following['epoch'], following['startsAt']
    ends = [p.wait_game('matchEnd', 10) for p in (host, second, watcher)]
    check(ends[0] and all(e == ends[0] for e in ends) and sorted(ends[0]['winnerIds']) == sorted([host.id, second.id]), 'elements: both win', ends)


def racer(driver, watcher):
    """One person alone drives 3 km at the lowest speed; the server sends the traffic and stops what is not possible."""
    for player in (driver, watcher):
        player.connect()
    make_lobby(driver)
    driver.socket.send(type='setGame', gameId='RACER_LIVE')
    lobby = driver.wait_lobby(lambda l: l['gameId'] == 'RACER_LIVE')
    driver.socket.send(type='setSettings', settings={'kilometers': '3', 'traffic': 'LIGHT', 'botCount': '0', 'lanes': '2', 'impact': 'SOFT'})
    driver.wait_lobby(lambda l: l['settings']['kilometers'] == '3')
    watcher.socket.send(type='joinLobby', lobbyId=lobby['lobbyId'], asSpectator=True)
    driver.wait_lobby(lambda l: len(l['members']) == 2)
    driver.socket.send(type='setLook', model=42, paint=9)
    check(watcher.wait_lobby(lambda l: any(m['userId'] == driver.id and m['look'] == {'model': 42, 'paint': 9} for m in l['members'])), 'racer: everybody in the lobby sees the chosen car')
    driver.socket.send(type='setReady', ready=True)
    driver.wait_lobby(lambda l: any(m['ready'] for m in l['members']))
    driver.socket.send(type='start')
    first = driver.wait_game('start', 15)
    check(first and first['finish'] == 3000 and first['lanes'] == 2 and first['impact'] == 'SOFT' and len(first['drivers']) == 1 and first['drivers'][0]['health'] == 90 and first['drivers'][0]['model'] == 42 and first['vehicles'], 'racer: the start has the traffic', first)
    if not first:
        return
    driver.game(t='car', model=2, paint=5)
    check(watcher.wait_game('car', 5, model=2, paint=5), 'racer: everybody sees the own car')
    equal(watcher.ask_game(t='horn', at=0), 'NOT_PLAYER', 'racer: a spectator has no horn')
    own = first['drivers'][0]
    speed, number, begin = own['speed'], 0, first['startsAt'] / 1000
    time.sleep(max(0, begin - time.time() + 0.3))
    epoch, place, at = 0, own['place'], begin

    def drive(x=own['x'], jump=0.0):
        nonlocal number, place, at
        now = time.time()
        place, at, number = place + speed * (now - at), now, number + 1
        driver.game(t='drive', number=number, epoch=epoch, at=int(now * 1000), x=x, place=place + jump, speed=speed, sideways=0, steer=0, gas=False, brake=False)
    for _ in range(10):
        drive()
        time.sleep(0.1)
    check(watcher.wait_game('driven', 5, userId=driver.id), 'racer: the others see it drive')
    drive(jump=700.0)
    corrected = driver.wait_game('corrected', 5)
    check(corrected and corrected['place'] < 200, 'racer: nobody jumps ahead', corrected)
    if not corrected:
        return
    epoch, place, at = corrected['epoch'], corrected['place'], corrected['at'] / 1000
    check(first['hasRails'] is True and first['hasTraffic'] is True and first['surface'] == 'ASPHALT', 'racer: rails, traffic and surface are told', first)
    driver.game(t='backOnRoad', epoch=epoch, at=int(time.time() * 1000))  # ignored, or there would be a second corrected at the end
    driver.game(t='horn', at=int(time.time() * 1000), isOn=True)
    check(watcher.wait_game('horn', 5, userId=driver.id, isOn=True), 'racer: everybody sees the light horn')
    driver.game(t='horn', at=int(time.time() * 1000), isOn=False)
    check(watcher.wait_game('horn', 5, userId=driver.id, isOn=False), 'racer: everybody sees the end of the light horn')
    until = time.time() + 170
    while time.time() < until and not driver.games('finished') and not driver.games('matchEnd'):
        drive()
        time.sleep(0.1)
    check(driver.wait_game('finished', 5, userId=driver.id, place=1), 'racer: over the line')
    end = driver.wait_game('matchEnd', 10)
    check(end and end['winnerIds'] == [driver.id] and end['standings'][0]['metres'] == 3000, 'racer: the result', end)
    equal(len(driver.games('corrected')), 1, 'racer: a normal drive is never corrected')


def main():
    for _ in range(180):
        try:
            if http.call('GET', '/public/test')[0] == 200:
                break
        except OSError:
            pass
        time.sleep(1)
    else:
        sys.exit('server not up')
    for _ in range(60):  # the server answers before it has made the account the others are copied from
        if mongo("db.users.countDocuments({username: 'testaccount'})") == '1':
            break
        time.sleep(1)
    names = [f'live{i}' for i in range(1, 179)]
    users = create_users(*names)
    needs_photos = is_wanted(GUESS) or is_wanted('PARTY_LIVE')
    for _ in range(120 if needs_photos else 0):  # the photo pools fill after startup
        code, text = http.call('GET', '/games/schneaggguess/regions', users[0].token)
        if code == 200 and {'AT-8', 'AT-8-803'} <= {r['id'] for r in json.loads(text).get('regions') or []}:
            break
        time.sleep(1)
    parts = [(connection_rules, 2), (broken_frames, 1), (lobby_rights, 3), (invited_people, 5), (blocked_people, 3), (lobby_chat, 3), (vote_kick, 4), (join_match, 3), (party, 4), (racer, 2), (blackjack, 3), (elements, 3), (points_match, 4), (duel_match, 3), (spectators, 4), (turn_games, 3), (switches, 2), (invite_as_notification, 2), (odd_one_out, 3), (odd_one_out_crowd, 20), (wordle, 4), (blockfall, 4), (yatzi, 4), (undercover, 6), (jass, 5), (tower, 4), (boom_grid, 9), (who_wrote_it, 5), (draw_guess, 4), (rodeo, 4), (runner, 3), (maze, 4), (chess, 3), (salt, 6), (jass_steigern, 4), (jass_steigern_five, 5), (jass_with_bots, 1), (tarock, 3), (swipe, 4), (schneaggo, 3), (against_bots, 6), (schneagg_io, 3), (schneagg_io_best_of_three, 2), (churn, 5)]
    if WANTED:
        parts = [(part, count) for part, count in parts if set(GAMES_OF_PARTS.get(part.__name__, [])) & set(WANTED)]

    def run(part, own):
        try:
            part(*own)
        except Exception:
            check(False, f'{part.__name__} stopped', traceback.format_exc()[-300:])
        finally:
            # A match that a part leaves open would take one of the 30 places until the end
            for player in own:
                if player.socket and not player.socket.closed.is_set():
                    player.socket.send(type='leaveLobby')
    threads = []
    last = users[0]
    for part, count in parts:
        own, users = users[:count], users[count:]
        threads.append(threading.Thread(target=run, args=(part, own), name=part.__name__))
    # The server runs 30 matches at once, so some parts wait until some of the others are over
    later = [t for t in threads if len(threads) > 12 and t.name in ('odd_one_out_crowd', 'against_bots', 'draw_guess', 'rodeo', 'runner', 'racer', 'blackjack', 'elements', 'swipe', 'schneaggo', 'maze',
                                           'salt', 'jass_with_bots', 'schneagg_io_best_of_three')]
    others = [t for t in threads if t not in later]
    [t.start() for t in others]
    while sum(t.is_alive() for t in others) > len(others) // 3:
        time.sleep(1)
    [t.start() for t in later]
    [t.join() for t in threads]

    errors = [re.sub(r'\x1b\[[0-9;]*m', '', line)[:240] for line in open(LOG, errors='ignore')
              if re.search(r'\bERROR\b', line) and not any(tag in line for tag in ALLOWED_ERRORS)]
    equal(errors, [], 'no ERROR line in the server log')
    last.connect()
    subprocess.run(['docker', 'stop', '-t', '30', SERVER], capture_output=True)
    last.socket.closed.wait(5)
    equal(last.socket.close_code, 1012, 'the server stops: 1012')
    failed = [label for ok, label in results if not ok]
    if failed:
        print(f'To play the same again: SEED={SEED} for this script, and in the server')
        [print(line.strip()[:200]) for line in open(LOG, errors='ignore') if 'live_match_started' in line]
    scope = f'only {" ".join(WANTED)}, NOT the full run' if WANTED else 'full run, all games'
    print(f'RESULT {"FAIL" if failed else "PASS"}: {len(results) - len(failed)} of {len(results)} ({scope})')
    sys.exit(1 if failed else 0)


if __name__ == '__main__':
    main()
