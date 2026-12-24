# Runner online: frames

Built 2026-12-24 on `/gamews`, on top of the lobby layer ([LIVE_GAMES_SERVER_PLAN.md](LIVE_GAMES_SERVER_PLAN.md), sections 3 to 5). Code: `games/live/runner/`.

Game id `RUNNER_LIVE`, 2 to 8 players with the computer players, no teams, no highscores. Computer players: [LIVE_GAMES_SERVER_PLAN.md](LIVE_GAMES_SERVER_PLAN.md), "Computer players". Rematch as in every live game ([live-turn-games-frames.md](live-turn-games-frames.md), last section).

**The own run is the phone's.** Inputs, crashes and coins show at once on the own phone and are then told to the server, which checks them roughly; that is accepted because nothing counts for a highscore. The server owns the track, pushes, items, lives and points, and runs the computer players and everybody who is offline for more than 10 s.

`RunnerPhysics.kt`, `RunnerObjects.kt` and `RunnerBody.kt` are the same files in the app and on the server, only the package differs. **A change has to go into both**, and breaks matches with phones that don't have it yet.

## Settings

All but `joinRunning` reset ready.

| key | kind | values | default |
|---|---|---|---|
| `mode` | CHOICE | `"LAST_RUNNER"`, `"POINTS"` | `"LAST_RUNNER"` |
| `seconds` | CHOICE | `"90"`, `"120"`, `"180"`; only counts in POINTS | `"120"` |
| `speed` | CHOICE | `"EASY"`, `"NORMAL"`, `"HARD"` | `"NORMAL"` |
| `items` | BOOL | power-ups and attack items on the track | `true` |

## Client -> server (`game.payload`)

Every `at` is the server time in ms at which it happened on the phone, at most 500 ms ago.

| t | fields | |
|---|---|---|
| `move` | `number`, `epoch`, `at`, `kind`, `lane` | `number` counts up from 1. `kind`: `LANE`, `JUMP`, `DUCK`. `lane`: the target lane (0 to 4 from the left), also for `JUMP` and `DUCK` |
| `hit` | `epoch`, `at`, `id` | crashed into this object |
| `slip` | `epoch`, `at`, `id` | ran into a SLIME, or from the ground against the side of a PLATFORM |
| `coins` | `ids` | collected coins, at most 60 in one frame |
| `take` | `id` | collected an ITEM |
| `push` | `side`, `at` | `LEFT` or `RIGHT` |
| `use` | `at` | throws the held SLIME |

## Server -> client

```
start       { t, startsAt, endsAt, mode, speed, runners: [runner], sections: [section], objects: [object] }
track       { t, from, to, sections, objects }
moved       { t, userId, number, at, kind, lane }
hit         { t, userId, at, id, lives, points, protectedUntil, epoch, isOut }
slipped     { t, userId, at, id, lane }
collected   { t, userId, coins, points }
took        { t, userId, id, item, until }
push        { t, fromId, toId, side, at, toLane, epoch, isHit, isBlocked }
thrown      { t, userId, object }
moveRefused { t, number, lane, epoch }
snapshot    { t, startsAt, endsAt, mode, speed, runners, sections, objects, epoch }
matchEnd    { t, winnerIds, standings: [{ userId, place, points, coins, pushes, metres, lives }] }
section     { from, scene }                 MEADOW, VILLAGE, TUNNEL, FOREST, SNOW
object      { id, kind, lane, at, length, height, speed, item, by, look }
runner      { userId, lane, lives, points, coins, stumbles: [time], protectedUntil, shieldUntil, magnetUntil, highJumpUntil, held, outAt, lastMove: { number, at, kind, lane } }
```

- What does not apply is `null`, never left out: `endsAt` in LAST_RUNNER, `id` of a `hit` over the edge or for staying away, `until` of a held item, most fields of `object`.
- `start` comes 3 s before `startsAt`. `track` comes about 12 s of running ahead, 80 m each.
- `moved` goes to the others; for a runner the server runs, to everybody. All other frames go to everybody, `moveRefused` only to the sender.
- `hit` with unchanged `lives` and `points`: a shield took the crash.
- `push`: `toId` null is a swing at nobody. `isBlocked`: a shield took it. `isHit`: it ends in a crash, the `hit` comes right after it. `epoch` is the pushed runner's new one.
- `moveRefused`, `push` and `slipped` tell the lane that counts from then on.
- `snapshot` comes to everybody who joins or reconnects, and to everybody when somebody took a seat; `epoch` is the receiver's own, objects begin about 40 m behind the pack.
- `matchEnd` is also the lobby's `results`.

## Rules

- **Movement:** all run at the distance the pack has at this moment, minus their own lag. The numbers are in `RunnerPhysics.kt`. A lane change takes 170 ms (340 ms for 2 s after slime), a jump 700 ms.
- **Track:** rows across the five lanes, the first at 60 m. From each lane there is a way through with one lane change per 0.6 s, `LiveRunnerTest` runs thousands of tracks. Nothing stands on a platform, and for 1.3 s behind its end its lane is free. From 25 s on some BLOCKs come towards the runners (`speed`) and meet the pack at `at`.
- **Crash** (BLOCK, LOW, HIGH, front of a PLATFORM): a life in LAST_RUNNER, 100 points in POINTS (never below 0), a stumble and 2 s of protection. The runner goes on through it, at a platform on top of it.
- **Slip:** a stumble without losing anything. Against a platform's side the runner is back in the lane they came from, also when they were on the way through (`RunnerBody.bumpBack`).
- **`epoch`:** goes up with every push that moved the runner and when somebody took over the seat. Moves with another one are refused, `hit` and `slip` ignored.
- **Push:** the nearest unprotected runner in the own lane or the next one on that side, within 4 m, 1.5 s between two. The pushed one lands a lane further and stumbles; over the edge or into a BLOCK, a HIGH or a PLATFORM it is a crash.
- **Items:** MAGNET 8 s, SHIELD for one crash or push within 20 s, HIGH_JUMP 8 s. Held, one at a time: SLIME (into the lane of the nearest runner who is level or ahead, 1.4 s of running in front of them; without one into the lane next to the thrower) and STRONG_PUSH (the next push that finds somebody within 6 m and at most 5 m ahead, two lanes). Everybody has their own coins and items.
- **POINTS:** coin 10, push 50, slime that somebody else slipped on 30. The most points win when the time is up.
- **LAST_RUNNER:** ends when one runner is left, or after 5 minutes: then the lives decide, then the points. Out within 300 ms: more coins is the better place.
- Both end as soon as only computer players run, 500 ms late for what is still on its way.
- **Connection lost:** after 10 s the server runs the runner straight on, after 30 s they are out.
- **Joining** (`joinRunning`): only in POINTS. The viewer takes over a computer player with its points; without any there is a free seat with 0 points in lane 2, or the own old runner with its points for somebody who was away too long. All get 2 s of protection. The `number` of the moves goes on from `lastMove` in the `snapshot`, also after a restart of the app; without a `lastMove` it begins with 1.

## Error codes (`error.code`)

`BAD_MOVE` (too old, no neighbor lane, old number; a `moveRefused` comes too), `BAD_PUSH` (pause), `NO_ITEM`. Others: `NOT_PLAYER`, `NOT_RUNNING`, `OUT`, `BAD_MESSAGE`. Unknown or far objects are ignored without an error.
