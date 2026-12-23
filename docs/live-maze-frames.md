# Schneaggman: frames

Built 2026-12-23 on `/gamews`, on top of the lobby layer ([LIVE_GAMES_SERVER_PLAN.md](LIVE_GAMES_SERVER_PLAN.md), sections 3 to 5). Code: `games/live/maze/`.

Game id `MAZE_LIVE`, 2 to 10 players, no teams, no highscores. One to three players run through a maze and eat dots, the others are the ghosts. Own maze, own name. Rematch as in every live game ([live-turn-games-frames.md](live-turn-games-frames.md), last section).

## Settings

All reset ready.

| key | kind | values | default |
|---|---|---|---|
| `runners` | CHOICE | `"1"`, `"2"`, `"3"`; never more than players - 1 | `"1"` |
| `rounds` | CHOICE | `"1"`, `"3"`, `"5"` | `"3"` |
| `roundSeconds` | CHOICE | `"60"`, `"90"`, `"120"` | `"90"` |
| `fillWithBots` | BOOL | computer ghosts until there are 4 ghosts | `true` |

## Client -> server (`game.payload`)

`turn { t, round, direction: UP | DOWN | LEFT | RIGHT }`. Allowed from `roundStart` on. Without an effect for whoever is out.

## Server -> client

```
roundStart { t, round, rounds, startsAt, endsAt, columns, maze: [String], lives, actors: [Actor], scores: [{userId, points}] }
steps      { t, steps: [Step] }
eaten      { t, id, tile, isBig, dotsLeft }
power      { t, until }
caught     { t, id, byId: Int?, livesLeft, backAt: Long? }
ghostEaten { t, id, byId, backAt }
replaced   { t, id }
roundEnd   { t, round, winner: RUNNERS | GHOSTS, reason: CLEARED | CAUGHT | TIME, scores: [{userId, points, gained}], nextAt: Long? }
snapshot   { t, everything of roundStart, steps: [Step], powerUntil: Long?, livesById: {id: Int}, outIds: [Int], backAtById: {id: Long},
             lastRoundEnd: roundEnd? }
matchEnd   { t, winnerIds, standings: [{userId, place, points, dots, catches}] }

Actor      { id: Int, userId: String?, isRunner, tile, direction }     id from 0, userId null: computer
Step       { id, from, to, at, millis, isWrap }
```

- `maze`: 21 rows of 19 characters. `#` wall, `.` dot, `o` big dot, space empty, `=` house door. Tile = row * 19 + column.
- `steps`: everything that was planned in one tick. A step is announced up to 100 ms before `at` and never changed. `from == to` with `millis` 0: stands still, or appears there at `at` (back at the start or in the house). Standing still is told once. `isWrap`: through the tunnel, out on one side and in on the other.
- `caught.byId` is null for a runner who left, `backAt` is null for one who is out.
- `replaced`: the computer plays this ghost from now on; its `userId` is null in a later snapshot.
- `roundEnd.nextAt` is the time of the next `roundStart`, null after the last round (`matchEnd` follows at once).
- `snapshot` comes to everybody who joins or reconnects. `maze` is as it is now, `actors[].tile` is where the current step leads. `steps` has the current step of every actor and the next one if it is already announced. `livesById` and `outIds` are about runners, `backAtById` is about everybody who is away right now. With `lastRoundEnd.round == round` the round is over.
- `matchEnd` is also the lobby's `results`.

## Rules

- Every round starts 3 s after `roundStart`. Runners begin at their own places in the lower half, ghosts in the house. Who has run the least so far runs next, so everybody runs about equally often.
- Everybody keeps the direction. A wanted turn is taken at the next tile where it is possible and stays wanted until then; a newer one replaces it. Turning around is possible at every tile. Only ghosts can go through the door.
- One step takes a runner 190 ms, a ghost 200 ms, a scared ghost 320 ms. A step that was already announced keeps its speed.
- A dot is eaten when the runner has reached its tile.
- Big dot: all ghosts are scared for 7 s, also those that come back in that time. A runner who touches one sends it to the house for 3 s.
- Touch: closer than 0.6 tiles, checked every 50 ms, also when two pass each other. A caught runner loses one of 3 lives, is back after 2 s and safe for 2 s more. Runners don't touch runners, ghosts don't touch ghosts.
- End: all dots eaten (CLEARED, runners win), all runners out (CAUGHT), time up (TIME); the ghosts win the last two.
- Points: dot 1, big dot 5, eaten ghost 10, caught runner 15, everybody on the winning side 20, also a runner who is out. The computer gets none.
- Most points win the match; the same points share a place. Nobody has a point: no winner.
- Whoever left, or lost the connection more than 10 s ago: a runner is out, a ghost goes on as the computer, also with `fillWithBots` off. In the next round only those who are there take part.
- Computer ghosts take the shortest way to the nearest runner, at a quarter of the crossings a random one, and run away while they are scared.

## Error codes

`NOT_PLAYER` (spectator), `WRONG_ROUND` (another round, or the pause), and from the lobby layer `NOT_RUNNING`, `BAD_MESSAGE`.
