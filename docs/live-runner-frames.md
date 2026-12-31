# Runner online: frames

Built 2026-12-24 on `/gamews`, on top of the lobby layer ([LIVE_GAMES_SERVER_PLAN.md](LIVE_GAMES_SERVER_PLAN.md), sections 3 to 5). Code: `games/live/runner/`.

Game id `RUNNER_LIVE`, 2 to 8 players with the computer players, no teams, no highscores. Computer players: [LIVE_GAMES_SERVER_PLAN.md](LIVE_GAMES_SERVER_PLAN.md), "Computer players". Rematch as in every live game ([live-turn-games-frames.md](live-turn-games-frames.md), last section).

**The own run is the phone's.** Inputs, crashes and coins show at once on the own phone and are then told to the server, which checks them roughly; that is accepted because nothing counts for a highscore. The server owns the track, pushes, items, lives and points, and runs the computer players and everybody who is offline for more than 10 s.

`RunnerPhysics.kt`, `RunnerObjects.kt`, `RunnerBody.kt`, `RunnerTrack.kt` and `RunnerPatterns.kt` are the same files in the app and on the server, only the package and the imports differ (`RunnerSharedFilesTest` on both sides). The app builds the track of its solo run with the last two. **A change has to go into both**, and breaks matches with phones that don't have it yet.

## Settings

All but `joinRunning` reset ready.

| key | kind | values | default |
|---|---|---|---|
| `mode` | CHOICE | `"LAST_RUNNER"`, `"POINTS"` | `"LAST_RUNNER"` |
| `seconds` | CHOICE | `"90"`, `"120"`, `"180"`; only counts in POINTS | `"120"` |
| `speed` | CHOICE | `"EASY"`, `"NORMAL"`, `"HARD"` | `"NORMAL"` |
| `items` | BOOL | power-ups and attack items on the track | `true` |
| `pushing` | BOOL | whether anybody can push, computer players too; without it no STRONG_PUSH lies on the track | `true` |
| `trackLanes` | CHOICE | `"2"` to `"7"`: how many lanes the track has | `"5"` |

## Client -> server (`game.payload`)

Every `at` is the server time in ms at which it happened on the phone, at most 500 ms ago.

| t | fields | |
|---|---|---|
| `move` | `number`, `epoch`, `at`, `kind`, `lane` | `number` counts up from 1. `kind`: `LANE`, `JUMP`, `DUCK`. `lane`: the target lane (0 to `lanes` - 1 from the left), also for `JUMP` and `DUCK` |
| `hit` | `epoch`, `at`, `id` | crashed into this object |
| `slip` | `epoch`, `at`, `id` | ran into a SLIME, or from the ground against the side of a PLATFORM |
| `coins` | `ids` | collected coins, at most 60 in one frame |
| `take` | `id` | collected an ITEM |
| `push` | `side`, `at`, `targetId`? | `LEFT` or `RIGHT`. `targetId`: the user the app shows as the target |
| `use` | `at` | throws the held SLIME |

## Server -> client

```
start       { t, startsAt, endsAt, mode, speed, lanes, pushing, runners: [runner], sections: [section], objects: [object] }
track       { t, from, to, sections, objects }
moved       { t, userId, number, at, kind, lane }
hit         { t, userId, at, id, lives, points, protectedUntil, epoch, isOut }
slipped     { t, userId, at, id, lane }
collected   { t, userId, coins, points }
took        { t, userId, id, item, until }
push        { t, fromId, toId, side, at, toLane, epoch, isHit, isBlocked, pushSafeUntil }
thrown      { t, userId, object }
moveRefused { t, number, lane, epoch }
snapshot    { t, startsAt, endsAt, mode, speed, lanes, pushing, runners, sections, objects, epoch }
matchEnd    { t, winnerIds, standings: [{ userId, place, points, coins, pushes, metres, lives }] }
section     { from, scene }                 MEADOW, VILLAGE, TUNNEL, FOREST, SNOW
object      { id, kind, lane, at, length, height, speed, item, by, look }
runner      { userId, lane, lives, points, coins, metresFrom, stumbles: [time], protectedUntil, pushSafeUntil, shieldUntil, magnetUntil, highJumpUntil, flyUntil, doubleUntil, held, outAt, lastMove: { number, at, kind, lane } }
```

- What does not apply is `null`, never left out: `endsAt` in LAST_RUNNER, `id` of a `hit` over the edge or for staying away, `until` of a held item, most fields of `object`.
- `pushing`: a boolean, the setting of that name. When it is off, a `push` that comes anyway is ignored without an error.
- `lanes`: a number, the setting `trackLanes`. Every `lane` goes from 0 to `lanes` - 1.
- `start` comes 3 s before `startsAt`. `track` comes about 12 s of running ahead, 80 m each. A `PLATFORM` can reach far beyond `to`.
- `moved` goes to the others; for a runner the server runs, to everybody. All other frames go to everybody, `moveRefused` only to the sender.
- `hit` with unchanged `lives` and `points`: a shield took the crash.
- `push`: `toId` null is a swing at nobody. `isBlocked`: a shield took it. `isHit`: it ends in a crash, the `hit` comes right after it. `epoch` is the pushed runner's new one. `pushSafeUntil`: until then nobody can push `toId` again (user 2026-12-28), 3 s after a push, 2 s when a shield took it; crashes still count, unlike with `protectedUntil`. Null for a swing at nobody.
- `moveRefused`, `push` and `slipped` tell the lane that counts from then on.
- `snapshot` comes to everybody who joins or reconnects, and to everybody when somebody took a seat; `epoch` is the receiver's own, objects begin about 40 m behind the pack.
- `matchEnd` is also the lobby's `results`.

## Rules

- **Movement:** all run at the distance the pack has at this moment, minus their own lag. The numbers are in `RunnerPhysics.kt`. A lane change takes 170 ms (340 ms for 2 s after slime), a jump 680 ms and 2.8 m, a high one 950 ms and 5 m, quicker up than down (user 2026-12-28). A normal jump only gets over a LOW, a high one over everything.
- **Track:** put together from hand-made pieces, drawn as pictures in `RunnerPatterns.kt`; the rules for a picture stand there. The first obstacle is at 60 m, the first scene is always MEADOW, and the pieces fit the scene. It gets harder with time; behind a hard piece comes one with only coins, and about every half a minute a big one (long roofs, train yard). `speed` also decides how close together everything is and how soon it gets hard (`RunnerDifficulty`): somebody who plays now and then keeps three lives for about 165 s on EASY, 95 s on NORMAL and 65 s on HARD, and in a full match with its pushes for about 85, 60 and 45 s. `RunnerFeelTest` measures the first three.
- **Lanes (user 2026-12-28):** 2 to 7. The patterns are drawn with 5. With fewer lanes some of a pattern that lie side by side are used, with more it goes back from its edge on, and only what keeps the rules below; the gap in a wall is never more than 4 lanes away. A few patterns don't exist with 2, 3, 4 and 6 lanes. The runners start side by side from the middle outward.
- **Always a way through:** one lane change per 0.6 s is enough from every lane, and no free lane is a dead end. After a push at most one crash, and then the 2 s of protection are enough to get out. `LiveRunnerTest` runs thousands of tracks and writes a text picture of two into `build/runner-track-*.txt`.
- **Platforms:** up to four in a row on one lane, with a gap to jump from roof to roof. Behind the last one its lane is free for four lines of a pattern, 1.1 to 1.9 s.
- **Oncoming:** from 25 s on some BLOCKs and PLATFORMs have a `speed`. They meet the pack at `at`. An oncoming PLATFORM (5 to 8 m/s, never with a ramp) has nothing in its lane for 2.5 s before it that could hide it. Its front is a crash and puts the runner on top, its side is a bump, and from another roof somebody can run on over it. Its `length` is the real one; the pack runs only a part of it while it passes.
- **Landing on an obstacle (user 2026-12-28):** whoever comes down on a BLOCK, LOW or HIGH from above, at most 0.2 m below its top, stands on it like on a platform, and the phone sends no `hit`. A normal jump doesn't get that high at a BLOCK or HIGH. What somebody crashed into holds nobody.
- **Crash** (BLOCK, LOW, HIGH, front of a PLATFORM): a life in LAST_RUNNER, 100 points in POINTS (never below 0), a stumble and 2 s of protection. The runner goes on through it, at a platform on top of it.
- **Slip:** a stumble without losing anything. Against a platform's side the runner is back in the lane they came from, also when they were on the way through (`RunnerBody.bumpBack`).
- **`epoch`:** goes up with every push that moved the runner and when somebody took over the seat. Moves with another one are refused, `hit` and `slip` ignored.
- **Computer players** overlook obstacles, react late and time jumps badly, each of them differently: about half of them are out before somebody who plays now and then. They push anybody in reach, not always the nearest.
- **Push:** the nearest runner without `protectedUntil` or `pushSafeUntil` in the own lane or the next one on that side, within 4 m, 1.5 s between two. With a `targetId` it is that one instead, when they are running, unprotected, on that side or in the own lane, and at most 1.5 m farther away than the reach; an own, unknown or impossible id is ignored. The pushed one lands a lane further and stumbles; over the edge or into a BLOCK, a HIGH or a PLATFORM it is a crash. **With 2 lanes a push itself never costs a life:** over the edge, or where something stands in the other lane within the next second, the pushed one stays in the own lane and only stumbles (`toLane` is the own lane, `isHit` false, `epoch` unchanged).
- **Items:** the first within 12 s, then one every 4 to 8 s or a little later; all kinds come up before one comes again, and none twice in a row. MAGNET 8 s (from the other lanes only what is lower than the flight, or at the own height: on the road it does not reach the coins of a propeller), SHIELD for one crash or push within 20 s, HIGH_JUMP 8 s, PROPELLER 6 s, DOUBLE_POINTS 10 s (only on the track in POINTS). Held, one at a time: SLIME (into the lane of the nearest runner who is level or ahead, 1.4 s of running in front of them; without one into the lane next to the thrower) and STRONG_PUSH (the next push that finds somebody within 6 m and at most 5 m ahead, two lanes). Everybody has their own coins and items.
- **PROPELLER:** flies `FLY_HEIGHT` above everything until `flyUntil`. Lanes change as always, jump and duck do nothing. Nobody up there can push (`BAD_PUSH`), be pushed or slip on slime, and `protectedUntil` is at least `flyUntil` + 1.5 s for the landing. About 25 COINs lie in the air for it, from 1 s after the item until shortly before the end of the flight, a few in a row and then over to the next lane.
- **POINTS:** coin 10, push 50, slime that somebody else slipped on 30, all of it twice until `doubleUntil`, by the time of the push or slip and for coins when they reach the server. A crash always costs 100. Every meter is a point too, for whoever joined late only those after `metresFrom` (user 2026-12-31): total = `points` + max(0, meters - `metresFrom`), rounded down. But only at the end: `points` in all other frames is without them, the app adds them by itself; in `matchEnd` they are in `standings[].points`, and the places go by that. The most points win when the time is up.
- **LAST_RUNNER:** ends when one runner is left, or after 5 minutes: then the lives decide, then the points. Out within 300 ms: more coins is the better place.
- Both end as soon as only computer players run, 500 ms late for what is still on its way.
- **Connection lost:** after 10 s the server runs the runner straight on, after 30 s they are out.
- **Joining** (`joinRunning`): only in POINTS. `metresFrom` is how far the pack had come then, 0 for everybody else, and `standings[].metres` stays the whole way. The viewer takes over a computer player with its points; without any there is a free seat with 0 points in the middle lane, or the own old runner with its points and its `metresFrom` for somebody who was away too long. All get 2 s of protection. The `number` of the moves goes on from `lastMove` in the `snapshot`, also after a restart of the app; without a `lastMove` it begins with 1.

## Error codes (`error.code`)

`BAD_MOVE` (too old, no neighbor lane, old number; a `moveRefused` comes too), `BAD_PUSH` (pause), `NO_ITEM`. Others: `NOT_PLAYER`, `NOT_RUNNING`, `OUT`, `BAD_MESSAGE`. Unknown or far objects are ignored without an error.
