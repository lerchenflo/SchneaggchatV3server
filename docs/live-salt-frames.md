# Salz!: frames

Built 2026-12-23, free movement since 2026-12-24, on `/gamews`, on top of the lobby layer ([LIVE_GAMES_SERVER_PLAN.md](LIVE_GAMES_SERVER_PLAN.md), sections 3 to 5). Code: `games/live/salt/`.

Game id `SALT_LIVE`, 4 to 10 players, no bots, no highscores, no teams. Snails do tasks on a farm. One of them is an impostor and salts the others. Rematch as in every live game ([live-turn-games-frames.md](live-turn-games-frames.md), last section).

## Settings

All reset ready.

| key | kind | values | default |
|---|---|---|---|
| `impostors` | CHOICE | `"1"`, `"2"`; two only from 7 players, else one | `"1"` |
| `tasks` | CHOICE | `"3"`, `"4"`, `"5"` for each player | `"4"` |
| `meetingSeconds` | CHOICE | `"30"`, `"60"`, `"90"` | `"60"` |
| `vents` | BOOL | the impostor can use vents | `true` |

## Client -> server (`game.payload`)

| t | fields | |
|---|---|---|
| `move` | `x`, `y`, `put` | here is my snail: the app walks by itself and sends this about every 50 ms while it moves, and once when it stops. `put` is the number of the newest `put` frame, moves with an older one are ignored. Ignored too: before the start, during a meeting and its result |
| `taskStart` | `station` | on its tile, an own task that is not done |
| `taskDone` | `station` | 4 s after `taskStart`, without having left its tile |
| `salt` | `id` | impostor only |
| `sabotage` | `kind: DARK \| MIRROR \| SAME` | impostor only |
| `ventIn` | | impostor only, on the tile of a vent |
| `ventOut` | `tile` | inside only; a vent with the same sign, also the one they went into |
| `report` | | near a puddle the player has seen; takes the nearest one |
| `bell` | | on the tile `B` |
| `say` | `text` | 1 to 120 characters after the clean-up (line breaks and control characters become one space, then trimmed) |
| `vote` | `id: Int?` | null = nobody; once, it can't be changed |

## Server -> client

Every frame is made for its receiver.

```
start     { t, startsAt, columns, map: [String], players: [{id, userId, x: Double?, y: Double?}], isImpostor, partnerIds: [id], tasks: [{station, isDone}],
            done, total, saltAt: Long?, ventAt: Long?, sabotageAt: Long?, bellLeft, meetingSeconds }
put       { t, number, x, y, at }                    only to the owner: you are here, and may walk from `at` on
positions { t, at, snails: [{id, x, y}] }
trails    { t, pieces: [Piece] }
gone      { t, ids: [id] }
busy      { t, id, station: Int? }
puddle    { t, id, tile }
progress  { t, done, total }
taskDone  { t, station }
salted    { t, id, byId: Int? }
saltAt    { t, at }
vent      { t, tile, until }
ventAt    { t, at }
lid       { t, tile }
sabotage  { t, kind, until, nextAt: Long? }
meeting   { t, byId, puddleOfId: Int?, endsAt, aliveIds, outIds }
said      { t, id, text }
voted     { t, id }
voteEnd   { t, votes: [{id, forId: Int?}], outId: Int?, wasImpostor: Boolean?, nextAt }
back      { t, startsAt, players: [{id, x, y}], outIds, saltAt: Long?, ventAt: Long?, bellLeft }
snapshot  { t, phase: PLAY | MEETING | RESULT, everything of start as it is now, busy: [{id, station}], aliveIds, puddles: [{id, tile}],
            trails: [Piece], meeting?, said: [{id, text}], votedIds, voteEnd?, sabotage?, vent?: {tile, until} }
matchEnd  { t, winner: SNAILS | IMPOSTORS, reason: TASKS | VOTED | SALTED | LEFT, impostorIds: [userId], winnerIds: [userId],
            standings: [{userId, place, tasks, salted, isImpostor}] }

Piece     { id, tile, to, at }                      snail id went from tile to the neighbour to, also diagonally
```

- `map`: 27 rows of 27 characters. `#` wall, space floor, `1` to `8` stations, `B` bell, `S` start tiles, `V` and `W` vents (spaces when `vents` is off). Tile = row * 27 + column. `id` counts from 0 in a random order.
- x and y are in tiles, two decimals; a whole number is the middle of a tile (x = column, y = row).
- `put`: every time the server decides where a snail is: after `start` and `back`, after a `snapshot` while playing, and when a `move` is refused. After a `snapshot` it has the number it already had, so an app that was there all the time goes on walking.
- `positions`: every 50 ms everybody in sight who has moved, where they were at `at`. Whoever comes into sight is always in it, also when standing. Whoever is missing stands still, so after a pause the snail stood at its old place until 50 ms before the new `at`. The own snail can be in it, the app ignores it.
- `gone`: out of sight, or no longer among the living. The two look the same.
- `trails`: slime that is new for the receiver, just made or found later, own slime too. A piece is there for 15 s from `at`.
- `puddle`: `id` is who was salted. A puddle once seen stays known until the next meeting.
- `salted` goes to the victim, the ghosts, the impostor who did it, and with `byId` null to spectators. Also with `byId` null: the victim hears right after its own frame who else was out already, ghosts and spectators hear of somebody who left, and from `meeting` to `back` everybody does, also the living. `saltAt` only to that impostor. `nextAt`, `saltAt` and `sabotageAt` are null for everybody who is no living impostor.
- `players[].x` and `y` are null for somebody out of sight. `snapshot.aliveIds`: for the living as of the last meeting (during one as it is), for ghosts and spectators as it is.
- `snapshot.said` has the newest 100 lines.
- `vent` (inside, until `until` at most) and `ventAt` (outside, usable again from `at`) go only to that impostor, `ventAt` also after the random exit. `lid` goes to everybody who has the tile in sight, on going in and on coming out, and names nobody. No `put` comes with a `snapshot` while inside.
- `matchEnd` is also the lobby's `results`. It has no texts.

## Rules

- **Farm:** the garden with the bell in the middle; kitchen (1), cheese cellar (2), barn (3), post office (4), hot tub (5), attic (6), and in the garden the stations 7 and 8. Every room has at least two doors.
- **Walking:** freely in any direction, 210 ms for a tile. It starts 4 s after `start` and after every `back`. The app walks, the server checks: it goes along the reported points itself, at most twice as fast as allowed and only with time that has really passed, at most 1 s saved up. Refused, answered with `put` to where the server has the snail: a point that can't be reached straight or around one corner (with 0.25 around the middle), and being more than about 1 s of walking behind.
- **Sight**, straight distance: 6 tiles, 2.5 during DARK, impostors always 7. Walls block it, for players, puddles, slime and `busy`. The server is a little more generous than the app (it counts what can be seen from anywhere on the tile), so the app hides the rest itself. Ghosts and spectators see everybody. The living never see ghosts.
- **Slime:** every living player, impostors too, leaves a piece for each change of tile. Ghosts leave none.
- **Tasks:** those of impostors look the same for the others but never count and send no `progress`. Ghosts go on with theirs. Being salted stops the running task (`busy` with `station` null), and so does a meeting, without a frame of its own.
- **Salting:** up to 1.5 tiles away, first 20 s after the start, then every 25 s, and again 20 s after a meeting has ended. It leaves a puddle. The impostor's view counts: the others are where they were 150 ms ago, because the apps show them that much later.
- **Sabotage:** 12 s, one every 40 s, the first after 20 s; all impostors share it. A meeting ends it. Only DARK changes what the server sends, MIRROR and SAME are up to the app.
- **Vents:** one in each room, `V` in 1, 3, 5, 7 and `W` in 2, 4, 6, 8 (7 and 8: garden left and right). Inside, nobody sees the impostor, also no partner, ghost or spectator; they can only choose where to come out. Not chosen by `until` + 300 ms: a random other vent of the group. Usable from the start, then 15 s after coming out. A meeting ends the stay. The slime ends at the vent.
- **Meeting:** `report` up to 2 tiles from a puddle, not through a wall; `bell` once for each player and match, not in the first 15 s after the start or a meeting. It ends when all living have voted or 300 ms after `endsAt`. Most votes are out; a tie, or most votes for nobody: nobody is out. A vote for somebody who left after it counts as no vote and is not in `voteEnd.votes`; the voter can't vote again and is still in `votedIds`. `voteEnd` stays for 5 s, then everybody is back at the start, puddles and slime are gone.
- For distances the server allows 0.3 tiles more, for a task 300 ms less, because what the app sends takes a moment.
- **Nobody plays:** when no player has done anything for 10 minutes (standing still or only having the app open is nothing), the match is aborted like one whose players are all gone: `error` with `MATCH_ABORTED`, no `matchEnd`, back to the lobby; in a party the next game comes.
- **End:** all tasks done (TASKS) or no impostor left: the snails win. As many living impostors as living snails: the impostors win. The reason is then how the last one was lost: VOTED, SALTED or LEFT.
- Whoever left, or lost the connection more than 10 s ago, is out for good and wins nothing. Their tasks don't count any more (`progress` with a smaller `total`). They can come back and watch as a ghost.
- `standings`: the winning side has place 1, everybody else comes after them. `tasks` is 0 for impostors.

## Error codes

`NOT_PLAYER` (spectator), `WRONG_PHASE`, `TOO_FAR`, `NOT_READY` (too early, used up, or not for this player), `BAD_TASK`, `BAD_TEXT`, `BAD_VOTE` (somebody who is not alive), `BAD_VENT` (no vent of the group), and from the lobby layer `NOT_RUNNING`, `BAD_MESSAGE`. `TOO_FAR` for `salt` is the same for somebody far away, unknown, already out or a partner. The texts are only in memory: not in the database, not in a log.
