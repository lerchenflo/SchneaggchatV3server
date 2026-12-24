# Schneaggman: frames

Built 2026-12-23, free movement since 2026-12-24, on `/gamews`, on top of the lobby layer ([LIVE_GAMES_SERVER_PLAN.md](LIVE_GAMES_SERVER_PLAN.md), sections 3 to 5). Code: `games/live/maze/`.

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

`move { t, x, y, put }`: here is my snail. The app walks by itself and sends this about every 50 ms while it moves, and once when it stops.

- x and y are in tiles, two decimals; a whole number is the middle of a tile (x = column, y = row). One of the two is always on the middle line. In the tunnel x runs from -0.5 to 18.5 and jumps from one end to the other.
- `put` is the number of the newest `put` frame. Moves with an older one are ignored.
- Ignored without an answer: before the start, in the pause, while caught or out.

## Server -> client

```
roundStart { t, round, rounds, startsAt, endsAt, columns, maze: [String], lives, actors: [Actor], scores: [{userId, points}] }
put        { t, number, x, y, at }                    only to the owner: you are here, and may walk from `at` on
positions  { t, at, snails: [{ id, x, y }] }
eaten      { t, id, tile, isBig, dotsLeft }
power      { t, until }
caught     { t, id, byId: Int?, livesLeft, backAt: Long? }
ghostEaten { t, id, byId, backAt }
replaced   { t, id }
roundEnd   { t, round, winner: RUNNERS | GHOSTS, reason: CLEARED | CAUGHT | TIME, scores: [{userId, points, gained}], nextAt: Long? }
snapshot   { t, everything of roundStart, powerUntil: Long?, livesById: {id: Int}, outIds: [Int], backAtById: {id: Long},
             lastRoundEnd: roundEnd? }
matchEnd   { t, winnerIds, standings: [{userId, place, points, dots, catches}] }

Actor      { id: Int, userId: String?, isRunner, x, y }     id from 0, userId null: computer
```

- `maze`: 21 rows of 19 characters. `#` wall, `.` dot, `o` big dot, space empty, `=` house door. Tile = row * 19 + column.
- `put`: every time the server decides where a snail is: after `roundStart` and `snapshot`, after the own `caught` and `ghostEaten` (`at` = `backAt`), after taking over a computer ghost, and when a `move` is refused. After a `snapshot` it has the number it already had, so an app that was there all the time goes on walking.
- `positions`: every 50 ms everybody who has moved, where they were at `at`, computer ghosts too. Whoever is missing stands still, so after a pause the snail stood at its old place until 50 ms before the new `at`. The own snail can be in it, the app ignores it. Who was caught or eaten is in it again at `backAt`, at the start; not to be connected with the place before.
- `caught.byId` is null for a runner who left, `backAt` is null for one who is out.
- `replaced`: the computer plays this ghost from now on; its `userId` is null in a later snapshot.
- `roundEnd.nextAt` is the time of the next `roundStart`, null after the last round (`matchEnd` follows at once).
- `snapshot` comes to everybody who joins or reconnects. `maze` and `actors` are as they are now. `livesById` and `outIds` are about runners, `backAtById` is about everybody who is away right now. With `lastRoundEnd.round == round` the round is over.
- `matchEnd` is also the lobby's `results`.

## Rules

- Every round starts 3 s after `roundStart`. Runners begin at their own places in the lower half, ghosts in the house. Who has run the least so far runs next, so everybody runs about equally often.
- The app walks, the server checks: it goes along the reported points itself, at most twice as fast as allowed and only with time that has really passed, at most 1 s saved up. So reports that hung for a second are still followed, and nobody passes a dot or a ghost unseen.
- Refused, answered with `put` to where the server has the snail: a point that can't be reached straight or around one corner, and being more than about 1 s of walking behind. Only ghosts can go through the door.
- One tile takes a runner 190 ms, a ghost 200 ms, a scared ghost 320 ms.
- A dot is eaten as soon as the middle of the runner is on its tile.
- Big dot: all ghosts are scared for 7 s, also those that come back in that time. A runner who touches one sends it to the house for 3 s.
- Touch: closer than 0.6 tiles, checked every 50 ms. The runner's view counts: the ghost is where it was 150 ms ago, because the apps show the others that much later. A caught runner loses one of 3 lives, is back after 2 s and safe for 2 s more. Runners don't touch runners, ghosts don't touch ghosts.
- End: all dots eaten (CLEARED, runners win), all runners out (CAUGHT), time up (TIME); the ghosts win the last two.
- Points: dot 1, big dot 5, eaten ghost 10, caught runner 15, everybody on the winning side 20, also a runner who is out. The computer gets none.
- Most points win the match; the same points share a place. Nobody has a point: no winner.
- Whoever left, or lost the connection more than 10 s ago: a runner is out, a ghost goes on as the computer, also with `fillWithBots` off. In the next round only those who are there take part.
- Computer ghosts take the shortest way to the nearest runner, at a quarter of the crossings a random one, and run away while they are scared.

## Error codes

`NOT_PLAYER` (spectator), and from the lobby layer `NOT_RUNNING`, `BAD_MESSAGE`.
