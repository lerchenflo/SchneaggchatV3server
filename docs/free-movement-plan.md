# Free movement in Salt! and Schneaggman (server) - Plan
Status: in progress · Date: 2026-12-24 · App plan: `docs/free-movement-plan.md` in the app repository

## Goal
The app moves its own snail by itself and sends where it is; the server checks it. Until now the server moved everybody tile by tile, so every start, stop and turn came late.

## Scope / non-goals
- In: walking of people and computer ghosts in both games, everything that depends on where somebody is.
- Out: rules, maps, points, settings, reach and times (unchanged). Schneagg.io keeps its own way.

## Decisions
The app plan's decisions 1 to 6 are settled. On the server:

| # | Question | Decision | Why | Date |
|---|---|---|---|---|
| S1 | Whose view counts for catching and salting | Of the runner, and of the impostor who salts: the others count where that app shows them, 150 ms ago | user | 2026-12-24 |
| S2 | How long a connection may hang | 1 s of walking, more puts the snail back | user | 2026-12-24 |
| S3 | Where it is committed | Directly on `beta`; both games don't work there with an old app | user | 2026-12-24 |

Details, approved with this plan (user, 2026-12-24):

| # | Case | Behaviour |
|---|---|---|
| D1 | Speed | The server walks along the reported points itself, at most twice as fast as allowed, and only with time that has really passed (at most 1 s saved up). On average nobody is faster than allowed, and nobody passes a ghost, dot or wall unseen |
| D2 | Placing | Every time the server decides where a snail is, its owner gets `put` with a new number. `move` carries the newest number, moves with an older one are ignored. Replaces `seq` and `round` in `move` |
| D3 | Refused | A point that can't be reached along the corridor or through walls, or more than 1 s of walking behind: `put` to where the server has the snail |
| D4 | Moves before the start, in a meeting, while caught, in a break | Ignored without an answer |
| D5 | Dots | Eaten as soon as the middle of the snail is on their tile, half a tile earlier than today |
| D6 | Tasks and bell in Salt! | The tile counts, standing still is not needed any more. A running task stops when the snail leaves the tile |
| D7 | Slime | One piece for every change of tile, also diagonally. Everybody who may see it gets it in `trails`, also the owner |
| D8 | Walls in Salt! | Checked with radius 0.25, the app walks with 0.35: small differences in the calculation are no refusal |

## Reuse
Paths below `src/main/kotlin/com/lerchenflo/schneaggchatv3server/games/live`.

- `schneaggio/sim/ReportedPath.kt`: the idea of following reported points with saved-up time. Not the code: there the server drives on by itself when the app is silent.
- `maze/Maze.kt`, `salt/SaltMap.kt`: walls and ways as they are. `maze/MazeGhostBot.kt` still decides at every tile.
- `salt/SaltSight.kt`: walls and sight stay, only asked with the tile instead of a step.
- New and shared by both games: `walk/Walker.kt`, follows points within the allowed speed and remembers the last 150 ms. Computer ghosts walk with it too, so a computer can take over between two tiles. `MazeStep` goes away.

## Design
x and y are in tiles, two decimals, a whole number is the middle of a tile (x = column, y = row).

### App -> server
Both games, instead of `walk` and `turn`: `move { t, x, y, put }`. About every 50 ms while moving, once on stopping. `put` is the number of the newest `put` frame. Never answered with an error, except `BAD_MESSAGE` for a broken frame and `NOT_PLAYER` for spectators.

### Server -> app
```
put       { t, number, x, y, at }              only to the owner: you are here, and may walk from `at` on
positions { t, at, snails: [{ id, x, y }] }    where they were at server time `at`; instead of `steps`
```

- `put` comes right after `start`, `back`, `snapshot` and `roundStart`, after the own `caught` / `ghostEaten`, after taking over a computer ghost, and when a move is refused.
- `positions` every 50 ms with everybody who has moved, computer ghosts too. Whoever is missing stands still. So after a pause the snail stood at its old place until 50 ms before the new `at`.
- The own snail can be in `positions`; the app ignores it.
- Schneaggman: who was caught or eaten is in `positions` again at `backAt`, at the start. Not to be connected with the place before.
- Schneaggman tunnel: x runs from -0.5 to 18.5 and jumps from one end to the other.
- Salt!: somebody who comes into sight is always in `positions`, also when standing; `gone` as before. New slime for everybody, own too, only in `trails`.

Changed fields:

| Game | Frame | Before | Now |
|---|---|---|---|
| Salt! | `start`, `snapshot`: `players` | `tile`? | `x`?, `y`? (null: out of sight) |
| Salt! | `back`: `players` | `tile` | `x`, `y` |
| Salt! | `snapshot` | `steps` | gone |
| Schneaggman | `roundStart`, `snapshot`: `actors` | `tile`, `direction` | `x`, `y` |
| Schneaggman | `snapshot` | `steps` | gone |

Everything else keeps its fields, also `trails` (`id`, `tile`, `to`, `at`) and `puddle` (`tile`).

## Compatibility + migration
Released 3.1.2 has no online games. Beta apps without the change can't walk in both games: `walk` and `turn` get `BAD_MESSAGE`. Nothing is stored.

## Security + privacy
- The actor comes only from the connection. Coordinates must be finite numbers inside the map.
- Speed and walls: D1, D3. A cheater can at most dash 1 s ahead after standing still for 1 s.
- Salt!: positions and slime go only to who sees them, as today.

## Steps
1. `walk/Walker.kt`, `WalkerTest.kt` - speed, saved-up time, too far behind, history
2. Schneaggman: `MazeActor.kt`, `MazeRound.kt`, `MazeMatch.kt`, `MazeFrames.kt`, `MazeGhostBot.kt` - compile
3. Schneaggman: its tests, `live_client.py`, `live_test.py`, `docs/live-maze-frames.md`
4. Salt!: `SaltActor.kt`, `SaltMatch.kt`, `SaltFrames.kt`, `SaltSight.kt` - compile
5. Salt!: its tests (also why they fail at random), `live_client.py`, `live_test.py`, `docs/live-salt-frames.md`; full `run.sh`

Pushed after step 3 and after step 5, never with one game half done. Rollback: revert the commits of a game.

## Done criteria + verification
- Walking through walls, too fast, before the start, while caught: refused or ignored. Bunched frames after 1 s of silence are followed without `put`.
- Whole matches with computer ghosts, a person leaving and a watcher taking over between two tiles.
- Nobody in Salt! gets a position or slime out of sight.
- With the app on phone and emulator, also on a slow connection (app session).

## Open points
None.
