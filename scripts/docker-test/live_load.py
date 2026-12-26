#!/usr/bin/env python3
"""
Load test of the live games: as many matches as the server allows, all at once. Started by `run.sh load`,
standard library only. Prints processor, memory, garbage collection, how late the ticks of Schneagg.io
arrive (first one lobby alone, then with everything else) and the bytes every player gets.

Usage: live_load.py LOG MONGO_CONTAINER PORT PASSWORD SERVER_CONTAINER
"""
import json, multiprocessing, os, random, re, statistics, subprocess, sys, threading, time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))  # python3 -I leaves the script's folder out
from live_client import (Http, Player, play_blockfall_match, play_guess_match, play_io_match, play_jass_match, play_odd_match, play_turn_match,
                         play_undercover_match, play_wordle_match, play_yatzi_match)

LOG, MONGO, PORT, PASSWORD, SERVER = sys.argv[1], sys.argv[2], int(sys.argv[3]), sys.argv[4], sys.argv[5]
TICK_MILLIS = 66
RUNNER_LANES, RUNNER_SEATS = 5, 8
SECONDS_ALONE, SECONDS_FULL = 60, 180
WORDS = os.path.join(os.path.dirname(os.path.abspath(__file__)), '../../src/main/resources/games/wordle/de.txt')


def play_wordle(player):
    with open(WORDS) as file:
        play_wordle_match(player, file.read().split())


def play_io(player):
    play_io_match(player, extra_chance=.2)


def play_runner(player):
    """A move every half a second, half of them into another lane, with pushes and coins. The own crashes stay untold."""
    seen = len(player.socket.frames)
    start = player.wait_game('start', 60, start=seen)
    if not start:
        return
    lane, epoch, number, coins = next(r['lane'] for r in start['runners'] if r['userId'] == player.id), 0, 0, {}
    while not player.socket.closed.is_set():
        frames = player.socket.frames[seen:]
        seen += len(frames)
        for frame in (f['payload'] for f in frames if f['type'] == 'game'):
            coins.update({o['id']: o['at'] for o in frame.get('objects', []) if o['kind'] == 'COIN'})
            if frame['t'] == 'push' and frame['toId'] == player.id:
                lane, epoch = frame['toLane'], frame['epoch']
            elif frame['t'] == 'moveRefused':
                lane, epoch = frame['lane'], frame['epoch']
            elif frame['t'] == 'matchEnd':
                return
        now = int(time.time() * 1000)
        seconds = (now - start['startsAt']) / 1000
        if seconds > 0:
            number += 1
            kind = 'LANE' if number % 2 else random.choice(['JUMP', 'DUCK'])
            if kind == 'LANE':
                lane = random.choice([other for other in (lane - 1, lane + 1) if 0 <= other < RUNNER_LANES])
            player.game(t='move', number=number, epoch=epoch, at=now, kind=kind, lane=lane)
            player.game(t='push', side=random.choice(['LEFT', 'RIGHT']), at=now)
            metres = 11 * seconds + .05 * seconds ** 2  # RunnerSpeed.NORMAL
            near = [coin for coin, at in coins.items() if abs(at - metres) < 5]
            if near:
                player.game(t='coins', ids=near)
                [coins.pop(coin) for coin in near]
        time.sleep(random.uniform(.4, .6))


# (game, people per lobby, how they play), one entry per lobby. The server runs at most 30 matches.
IO = ('SCHNEAGG_IO', 8, play_io)
IO_WITH_BOTS = ('SCHNEAGG_IO', 2, play_io)
JASS = ('JASS_LIVE', 4, play_jass_match)
JASS_WITH_BOTS = ('JASS_LIVE', 1, play_jass_match)
LOBBIES = ([IO] * 5 + [IO_WITH_BOTS] * 5 + [JASS] * 5 + [JASS_WITH_BOTS] * 5 + [('SCHNEAGGGUESS_LIVE', 50, lambda p: play_guess_match(p, random.random()))]
           + [('TIC_TAC_TOE_LIVE', 2, play_turn_match)] * 2 + [('FOUR_IN_A_ROW_LIVE', 2, play_turn_match)]
           + [('ODD_ONE_OUT_LIVE', 4, play_odd_match)] + [('YATZI_LIVE', 3, play_yatzi_match)]
           + [('UNDERCOVER_LIVE', 5, play_undercover_match)] + [('WORDLE_LIVE', 4, play_wordle)]
           + [('BLOCKFALL_LIVE', 4, play_blockfall_match)] * 2)
# Only five full matches of the runner, the game with the most work per tick: with computer players, or with people in all seats
RUNNER_PEOPLE = {'runner': 2, 'runner-people': RUNNER_SEATS}.get(os.environ.get('LOAD_GAME'))
if RUNNER_PEOPLE:
    LOBBIES = [('RUNNER_LIVE', RUNNER_PEOPLE, play_runner)] * 5


def run_lobby(number, names, stop_at, ready, begin, answers):
    """One lobby in its own process, so the test clients don't slow each other down. Plays match after match."""
    game, _, play = LOBBIES[number]
    players = [Player(Http(PORT), PORT, name, PASSWORD).connect() for name in names]
    host = players[0]
    host.socket.send(type='createLobby', gameId=game, visibility='PRIVATE' if len(players) == 1 else 'PUBLIC')
    lobby_id = host.wait_lobby(lambda l: l['phase'] == 'LOBBY')['lobbyId']
    for player in players[1:]:
        player.socket.send(type='joinLobby', lobbyId=lobby_id)
    if game == 'SCHNEAGG_IO':  # all snails stay in the game
        host.socket.send(type='setSettings', settings={'respawn': 'FREE'})
    if game == 'RUNNER_LIVE':
        host.socket.send(type='setSettings', settings={'mode': 'POINTS', 'seconds': '180', 'botCount': str(RUNNER_SEATS - len(players))})
    host.wait_lobby(lambda l: len(l['members']) == len(players), 30)
    ready.release()
    begin.wait()
    matches = []

    def play_on(player):
        while time.time() < stop_at.value and not player.socket.closed.is_set():
            phase = player.lobby()['phase']
            if phase == 'ENDED':
                player.socket.send(type='rematch')
                player.wait_lobby(lambda l: l['phase'] != 'ENDED', 70)
            elif phase == 'LOBBY':
                player.socket.send(type='setReady', ready=True)
                if player is host and host.wait_lobby(lambda l: all(m['ready'] for m in l['members']), 30):
                    host.socket.send(type='start')
                player.wait_lobby(lambda l: l['phase'] != 'LOBBY', 40)
            else:
                play(player)
                if player.wait_lobby(lambda l: l['phase'] == 'ENDED', 5) and player is host:
                    matches.append(1)
    threads = [threading.Thread(target=play_on, args=(p,), daemon=True) for p in players]
    began, before = time.time(), [p.socket.received_bytes for p in players]
    [t.start() for t in threads]
    time.sleep(max(0, stop_at.value - time.time()))
    seconds = time.time() - began
    watched = host.socket
    ticks = [at for at, f in zip(watched.arrived_at, watched.frames) if f['type'] == 'game' and f['payload']['t'] == 'tick']
    answers.put({
        'number': number, 'game': game, 'matches': len(matches), 'ticks': ticks,
        'bytes_per_second': [(p.socket.received_bytes - b) / seconds for p, b in zip(players, before)],
        'closed': [p.socket.close_code for p in players if p.socket.closed.is_set()],
        'errors': sorted({f['code'] for p in players for f in p.socket.frames if f['type'] == 'error'}),
    })


def lateness(ticks):
    """Milliseconds every tick came later than the one before it said; a new match starts a new row."""
    gaps = [(b - a) * 1000 - TICK_MILLIS for a, b in zip(ticks, ticks[1:])]
    return sorted(max(0, gap) for gap in gaps if gap < 2_000)


def show_lateness(label, rows):
    late = sorted(ms for ticks in rows for ms in lateness(ticks))
    if late:
        print(f'{label}: {len(late)} ticks, late by {statistics.median(late):.1f} ms (median), {late[len(late) * 99 // 100]:.1f} (99%), '
              f'{late[len(late) * 999 // 1000]:.1f} (99.9%), {late[-1]:.0f} at most', flush=True)


def docker(*arguments):
    return subprocess.run(['docker', *arguments], capture_output=True, text=True).stdout


def measure(until):
    """(processor percent, memory) of the server every few seconds."""
    samples = []
    while time.time() < until:
        row = docker('stats', '--no-stream', '--format', '{{.CPUPerc}} {{.MemUsage}}', SERVER).split()
        samples.append((float(row[0].rstrip('%')), row[1]))
    return samples


def show_load(label, samples):
    busy = sorted(cpu for cpu, _ in samples)
    print(f'{label}: processor {statistics.mean(busy):.0f}% on average, {busy[-1]:.0f}% at most (100% = one core), memory {samples[0][1]} -> {samples[-1][1]}', flush=True)


def show_garbage_collection():
    log = docker('exec', SERVER, 'cat', '/tmp/gc.log')
    pauses = [float(ms) for ms in re.findall(r'Pause.* (\d+[.,]\d+)ms', log.replace(',', '.'))]
    heaps = re.findall(r'Pause.* (\d+)M->(\d+)M\((\d+)M\)', log)
    if pauses:
        print(f'garbage collection: {len(pauses)} pauses, {max(pauses):.0f} ms at most; heap after the last one {heaps[-1][1]} of {heaps[-1][2]} MB')


def wait_for_server(http):
    for _ in range(180):
        try:
            if http.call('GET', '/public/test')[0] == 200:
                return
        except OSError:
            pass
        time.sleep(1)
    sys.exit('server not up')


def main():
    http = Http(PORT)
    wait_for_server(http)
    names = [f'load{i}' for i in range(sum(people for _, people, _ in LOBBIES))]
    docker('exec', MONGO, 'mongosh', '--quiet', 'db', '--eval', "const u = db.users.findOne({username: 'testaccount'});" + ''.join(
        f"db.users.insertOne({{...u, _id: new ObjectId(), username: '{n}', email: '{n}@test.local'}});" for n in names))
    time.sleep(20)  # the photo pools fill after startup

    stop_at, ready, answers = multiprocessing.Value('d', 0), multiprocessing.Semaphore(0), multiprocessing.Queue()
    begins, workers = [], []
    for number, (_, people, _) in enumerate(LOBBIES):
        own, names = names[:people], names[people:]
        begins.append(multiprocessing.Event())
        workers.append(multiprocessing.Process(target=run_lobby, args=(number, own, stop_at, ready, begins[-1], answers)))
    [w.start() for w in workers]
    for _ in workers:
        if not ready.acquire(timeout=180):
            sys.exit('not every lobby is ready')
    full_from = time.time() + SECONDS_ALONE
    stop_at.value = full_from + SECONDS_FULL
    print(f'{len(LOBBIES)} lobbies, {sum(people for _, people, _ in LOBBIES)} players', flush=True)
    show_load('idle', measure(time.time() + 6))
    begins[0].set()
    show_load('one lobby', measure(full_from))
    [b.set() for b in begins[1:]]
    show_load('everything', measure(stop_at.value))
    rows = sorted((answers.get(timeout=60) for _ in workers), key=lambda a: a['number'])
    [w.join(10) for w in workers]

    settled = full_from + 10
    show_lateness('Schneagg.io, one lobby alone', [[t for t in rows[0]['ticks'] if t < full_from]])
    show_lateness('Schneagg.io, all lobbies', [[t for t in row['ticks'] if t > settled] for row in rows])
    show_garbage_collection()
    for game in dict.fromkeys(row['game'] for row in rows):
        own = [row for row in rows if row['game'] == game]
        rates = [rate for row in own for rate in row['bytes_per_second']]
        print(f"{game}: {len(own)} lobbies, {sum(row['matches'] for row in own)} matches finished, {statistics.mean(rates):.0f} bytes per second and player, "
              f"{max(rates):.0f} at most, errors {sorted({e for row in own for e in row['errors']})}")
    closed = [code for row in rows for code in row['closed']]
    errors = [re.sub(r'\x1b\[[0-9;]*m', '', line)[:200] for line in open(LOG, errors='ignore') if re.search(r'ERROR.*\[live_|live_too_slow', line)]
    print(f'lost connections: {closed}')
    print(f"slow ticks: {[line.strip()[-80:] for line in open(LOG, errors='ignore') if re.search('live_tick_slow|live_ticks_late|live_timer_stuck', line)]}")
    print('\n'.join(['server log:', *errors[:60]]))
    is_fine = not closed and not errors
    print(f'RESULT {"PASS" if is_fine else "FAIL"}')
    sys.exit(0 if is_fine else 1)


if __name__ == '__main__':
    multiprocessing.set_start_method('spawn')
    main()
