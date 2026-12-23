# Salz!: frames

Built 2026-12-23 on `/gamews`, on top of the lobby layer ([LIVE_GAMES_SERVER_PLAN.md](LIVE_GAMES_SERVER_PLAN.md), sections 3 to 5). Code: `games/live/salt/`.

Game id `SALT_LIVE`, 4 to 10 players, no bots, no highscores, no teams. Snails do tasks on a farm. One of them is an impostor and salts the others. Rematch as in every live game ([live-turn-games-frames.md](live-turn-games-frames.md), last section).

## Settings

All reset ready.

| key | kind | values | default |
|---|---|---|---|
| `impostors` | CHOICE | `"1"`, `"2"`; two only from 7 players, else one | `"1"` |
| `tasks` | CHOICE | `"3"`, `"4"`, `"5"` for each player | `"4"` |
| `meetingSeconds` | CHOICE | `"30"`, `"60"`, `"90"` | `"60"` |

## Client -> server (`game.payload`)

| t | fields | |
|---|---|---|
| `walk` | `direction: UP \| DOWN \| LEFT \| RIGHT \| null` | keeps going; a direction that is blocked is taken as soon as possible; null stops at the next tile. Ignored during a meeting |
| `taskStart` | `station` | standing on it, an own task that is not done |
| `taskDone` | `station` | 4 s after `taskStart`, without having walked away |
| `salt` | `id` | impostor only |
| `sabotage` | `kind: DARK \| MIRROR \| SAME` | impostor only |
| `report` | | near a puddle the player has seen; takes the nearest one |
| `bell` | | standing on `B` |
| `say` | `text` | 1 to 120 characters after the clean-up (line breaks and control characters become one space, then trimmed) |
| `vote` | `id: Int?` | null = nobody; once, it can't be changed |

## Server -> client

Every frame is made for its receiver.

```
start     { t, startsAt, columns, map: [String], players: [{id, userId, tile: Int?}], isImpostor, partnerIds: [id], tasks: [{station, isDone}],
            done, total, saltAt: Long?, sabotageAt: Long?, bellLeft, meetingSeconds }
steps     { t, steps: [Step] }
trails    { t, pieces: [Piece] }
gone      { t, ids: [id] }
busy      { t, id, station: Int? }
puddle    { t, id, tile }
progress  { t, done, total }
taskDone  { t, station }
salted    { t, id, byId: Int? }
saltAt    { t, at }
sabotage  { t, kind, until, nextAt: Long? }
meeting   { t, byId, puddleOfId: Int?, endsAt, aliveIds, outIds }
said      { t, id, text }
voted     { t, id }
voteEnd   { t, votes: [{id, forId: Int?}], outId: Int?, wasImpostor: Boolean?, nextAt }
back      { t, startsAt, players: [{id, tile}], outIds, saltAt: Long?, bellLeft }
snapshot  { t, phase: PLAY | MEETING | RESULT, everything of start as it is now, steps, busy: [{id, station}], aliveIds, puddles: [{id, tile}],
            trails: [Piece], meeting?, said: [{id, text}], votedIds, voteEnd?, sabotage? }
matchEnd  { t, winner: SNAILS | IMPOSTORS, reason: TASKS | VOTED | SALTED | LEFT, impostorIds: [userId], winnerIds: [userId],
            standings: [{userId, place, tasks, salted, isImpostor}] }

Step      { id, from, to, at, millis, isWrap }      as in Schneaggman, isWrap is always false
Piece     { id, tile, to, at }                      snail id has left tile towards to
```

- `map`: 27 rows of 27 characters. `#` wall, space floor, `1` to `8` stations, `B` bell, `S` start tiles. Tile = row * 27 + column. `id` counts from 0 in a random order.
- `steps`: announced up to 100 ms before `at` and never changed. `from == to` with `millis` 0: stands still. Whoever comes into sight comes with the current step, and the next one if it is already announced.
- `gone`: out of sight, or no longer among the living. The two look the same.
- `trails`: slime that came into sight and was not seen being made. What is in `steps` is not repeated here, also not in a snapshot. A piece is there for 15 s from `at`.
- `puddle`: `id` is who was salted. A puddle once seen stays known until the next meeting.
- `salted` goes to the victim, the ghosts, the impostor who did it, and with `byId` null to spectators. `saltAt` only to that impostor. `nextAt`, `saltAt` and `sabotageAt` are null for everybody who is no living impostor.
- `snapshot.players[].tile` is null for somebody out of sight. `snapshot.aliveIds`: for the living as of the last meeting, for ghosts and spectators as it is.
- `snapshot.said` has the newest 100 lines.
- `matchEnd` is also the lobby's `results`. It has no texts.

## Rules

- **Farm:** the garden with the bell in the middle; kitchen (1), cheese cellar (2), barn (3), post office (4), hot tub (5), attic (6), and in the garden the stations 7 and 8. Every room has at least two doors.
- **Walking:** 210 ms for a tile. It starts 4 s after `start` and after every `back`.
- **Sight**, straight distance: 6 tiles, 2.5 during DARK, impostors always 7. Walls block it, for players, puddles, slime and `busy`. The server is a little more generous than the app (it also counts somebody whose last or next tile can be seen), so the app hides the rest itself. Ghosts and spectators see everybody. The living never see ghosts.
- **Slime:** every living player, impostors too, leaves a piece on each tile they leave. Ghosts leave none.
- **Tasks:** those of impostors look the same for the others but never count and send no `progress`. Ghosts go on with theirs. Being salted stops the running task (`busy` with `station` null), and so does a meeting, without a frame of its own.
- **Salting:** up to 1.5 tiles away, first 20 s after the start, then every 25 s, and again 20 s after a meeting has ended. It leaves a puddle.
- **Sabotage:** 12 s, one every 40 s, the first after 20 s; all impostors share it. A meeting ends it. Only DARK changes what the server sends, MIRROR and SAME are up to the app.
- **Meeting:** `report` up to 2 tiles from a puddle, not through a wall; `bell` once for each player and match, not in the first 15 s after the start or a meeting. It ends when all living have voted or 300 ms after `endsAt`. Most votes are out; a tie, or most votes for nobody: nobody is out. `voteEnd` stays for 5 s, then everybody is back at the start, puddles and slime are gone.
- For distances the server allows 0.3 tiles more, for a task 300 ms less, because the app shows everything a moment later.
- **End:** all tasks done (TASKS) or no impostor left: the snails win. As many living impostors as living snails: the impostors win. The reason is then how the last one was lost: VOTED, SALTED or LEFT.
- Whoever left, or lost the connection more than 10 s ago, is out for good and wins nothing. Their tasks don't count any more (`progress` with a smaller `total`). They can come back and watch as a ghost.
- `standings`: the winning side has place 1, everybody else comes after them. `tasks` is 0 for impostors.

## Error codes

`NOT_PLAYER` (spectator), `WRONG_PHASE`, `TOO_FAR`, `NOT_READY` (too early, used up, or not for this player), `BAD_TASK`, `BAD_TEXT`, `BAD_VOTE` (somebody who is not alive), and from the lobby layer `NOT_RUNNING`, `BAD_MESSAGE`. `TOO_FAR` for `salt` is the same for somebody far away, unknown, already out or a partner. The texts are only in memory: not in the database, not in a log.
