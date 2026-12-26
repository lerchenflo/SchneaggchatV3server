# Fire & Water online: frames

Built 2026-12-25 on `/gamews`, on top of the lobby layer ([LIVE_GAMES_SERVER_PLAN.md](LIVE_GAMES_SERVER_PLAN.md), sections 3 to 5). Code: `games/live/elements/`.

Game id `ELEMENTS_LIVE`, 2 to 4 people together or two teams of 2 to 4, no computer players, no highscores, not part of a party. Rematch as in every live game ([live-turn-games-frames.md](live-turn-games-frames.md), last section).

**The own figure is the phone's**: it walks, jumps, pushes a box, takes a gem and dies there at once and is then told to the server, which checks only roughly. The server owns levels, buttons, levers, lifts, walls, fans, gems, doors, deaths, new starts and the clock.

`ElementsLevel.kt`, `ElementsPhysics.kt` and `ElementsMachines.kt` are the same files in the app and on the server, only the package differs; a test on both sides has their checksum. **A change has to go into both.**

## Levels

`src/main/resources/games/elements/two-01.level`, `two-02.level` and so on, `three-…`, `four-…`: the easiest first, without a gap in the numbers. The format is described in `ElementsLevel.kt`. New ones need no new app. Each needs a solution with all gems in `src/test/resources/games/elements/<same name>.proof`, which a test plays.

A lobby only has seats for team sizes with levels. When there are fewer levels than the host wants, the match has as many as there are (`levels` in the frame).

## Settings

All but `joinRunning` reset ready.

| key | kind | values | default |
|---|---|---|---|
| `mode` | CHOICE | `"TOGETHER"`, `"RACE"` (teams are picked in the lobby, both need the same size) | `"TOGETHER"` |
| `levels` | CHOICE | `"3"`, `"5"`, `"10"` | `"3"` |
| `difficulty` | CHOICE | `"EASY"`, `"NORMAL"`, `"HARD"`: from the first, the middle or the last levels | `"EASY"` |
| `onDeath` | CHOICE | `"RESTART"` (all start the level again), `"RESPAWN"` (only this figure, 5 s penalty) | `"RESTART"` |
| `joinRunning` | CHOICE | as in every game; only the seat of somebody who is a stone can be taken over | `"NEW_VIEWERS"` |

`start` is refused with `TOO_FEW_PLAYERS` (odd number in a race), `TOO_MANY_PLAYERS` (more than half in one team) and `BAD_SETTINGS` (no levels for this team size).

## Epoch and team

Every start of a level has a new `epoch`. **It belongs to one team**: in a race both teams count their own. Frames of an older epoch are ignored without an error. `level`, `snapshot`, `machine`, `switches`, `taken`, `died`, `restart`, `stones`, `wishes` and `levelEnd` go to the team; `moved`, `progress` and `matchEnd` to everybody. Who watches gets what team 0 gets.

## Client -> server (`game.payload`)

All have `t` and `epoch`. `at` is the server time in ms at which it happened on the phone.

| t | fields | |
|---|---|---|
| `moves` | `at`, `x`, `y`, `vx`, `vy`, `isGrounded`, `onLift`, `box` | at most 15 a second. `onLift`: id of the lift or null. `box`: `{ id, x, y }` until 1.5 s after the last push, else null. Ignored without an error: older than the last one, more than 1 s ahead, outside of the level, or further away than anybody can get (25 fields a second and 2 to spare). A box that is not within 3 fields and wasn't the sender's before is left out |
| `gem` | `id` | |
| `lever` | `id`, `at`, `isOn` | |
| `died` | `at`, `cause` | `LAVA`, `WATER`, `THORNS`, `CURRENT`, `SLIME` |
| `door` | `isInside` | at every change |
| `again` | `isWanted` | when all want it, the level starts again, no death |
| `giveUp` | `isWanted` | when all want it: the match is over and nobody wins, in a race the other team wins. When somebody is missing: the level is skipped without stars, in a race only once the other team has finished it |

Who lost the connection less than 15 s ago still counts for both wishes; after that, or after leaving, only the others do, and a wish they already have takes effect by itself.

Errors: `OUT_OF_REACH` for a gem, lever or door that isn't there, is too far away or is another element's; `NOT_PLAYER` for who watches; `BAD_MESSAGE` for fields that are missing or wrong. A gem somebody else was faster at is no error: `taken` says who has it.

## Server -> client

| t | fields | |
|---|---|---|
| `level` | `epoch`, `number` (from 1), `levels`, `startsAt`, `level`: `{ name: { en, de, it }, rows, machines }`, `figures`: `[{ userId, element, team }]` of all teams, `targetSeconds`, `mode`, `team` (the receiver's), `isRespawning`, `penaltyMillis`, `progress` | 3 s before `startsAt` |
| `snapshot` | `level` (the frame above), `machines`, `activeIds`, `taken`, `boxes`: `[{ id, x, y }]`, `figures`: `[place]`, `deaths`, `stoneIds`, `again`, `giveUp`, `levelEnd` (or null) | after coming back, for a new viewer, and to everybody when somebody takes over a seat. A figure without a place is at its start |
| `moved` | `epoch`, `team`, `number`, `figures`: `[place]` | at most 20 a second, only who moved |
| place | `userId`, `at`, `x`, `y`, `vx`, `vy`, `isGrounded`, `onLift`, `box` | as sent |
| `machine` | `epoch`, `id`, `from`, `to`, `startedAt` | shares of the way. None for a mover without `by=`, it runs by itself from `startsAt` |
| `switches` | `epoch`, `activeIds` | all active buttons and levers at every change; right after `level` and `restart` when a lever is on from the start |
| `taken` | `epoch`, `id`, `userId` | |
| `died` | `epoch`, `userId`, `at`, `x`, `y`, `penaltyMillis` (5000 with RESPAWN, else 0) | |
| `restart` | `epoch` (the new one), `startsAt`, `deaths` | 0.5 s after `died`, 1 s before `startsAt`. Gems, boxes, machines, `penaltyMillis` and `again` are as at the start of the level; stones and `giveUp` stay |
| `stones` | `epoch`, `userIds` | all of the team who are gone for more than 20 s, or left. Their doors and gems don't count, their figures still press buttons |
| `wishes` | `epoch`, `again`, `giveUp` | ids of who wants it |
| `progress` | `teams`: `[{ team, number, stars }]` | race only, at every end of a level. `number`: **levels the team is through with**, 0 at the start |
| `levelEnd` | `epoch`, `stars`, `millis`, `gems`, `nextAt` | `millis` with penalties, counted from the last start. `nextAt`: when the next `level` frame comes, 5 s later; null after the last level |
| `matchEnd` | `winnerIds`, `levels`: `[{ number, stars, millis, deaths }]`, `teams`: `[{ team, userIds, levels, stars }]` | 3 s after the last `levelEnd`. `levels`: of the winning team, else of team 0. `teams.levels`: finished ones without skipped ones |

Stars: finished, all gems, within `targetSeconds`.

## End

- TOGETHER: everybody who is still there wins when no level was skipped. Nobody wins when all give up or a level takes more than 10 minutes from its first start.
- RACE: the first team through all levels wins (at the same moment the one with more stars), or the one that is left when the other gives up, needs more than 10 minutes for a level or is gone completely.
