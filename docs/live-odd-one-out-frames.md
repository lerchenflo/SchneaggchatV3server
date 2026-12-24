# Odd One Out online: frames

Built 2026-12-23 on `/gamews`, on top of the lobby layer ([LIVE_GAMES_SERVER_PLAN.md](LIVE_GAMES_SERVER_PLAN.md), sections 3 to 5). Code: `games/live/oddoneout/`.

Game id `ODD_ONE_OUT_LIVE`, 2 to 50 players, no teams. Computer players: [LIVE_GAMES_SERVER_PLAN.md](LIVE_GAMES_SERVER_PLAN.md), "Computer players". No highscores: the app has to know the odd tile to draw it, so a changed app could always win. Rematch as in every live game ([live-turn-games-frames.md](live-turn-games-frames.md), last section).

## Settings

Both reset ready.

| key | kind | values | default |
|---|---|---|---|
| `rounds` | CHOICE | `"10"`, `"20"`, `"30"` | `"20"` |
| `difficulty` | CHOICE | `"LOW"` (3x3), `"MEDIUM"` (4x4), `"HIGH"` (5x5) | `"MEDIUM"` |

## Client -> server (`game.payload`)

`tap` { `round`, `index`, `reactionMillis` }: one per round, final. `index` counts row by row from 0. `reactionMillis` is the time from the moment the app showed the grid to the tap, measured on the device.

## Server -> client

```
roundStart { t, round, rounds, grid, startsAt, endsAt, standings }
grid       { size, palette: A..E, variant: COLOR | SHAPE, oddIndex, oddLighten, oddDelta }
out        { t, round, userId }
roundEnd   { t, round, winnerId: String?, oddIndex, taps: [{userId, index, isRight, reactionMillis}], standings, nextAt: Long? }
snapshot   { t, round, rounds, grid, startsAt, endsAt, standings, outUserIds, myTap: Int?, lastRoundEnd: RoundEnd? }
matchEnd   { t, winnerIds, standings }
standings  [{ userId, place, points, bestReactionMillis: Long? }]
```

- `round` counts from 1.
- `roundStart` comes 0.8 s before `startsAt` (the first one 3 s). The app shows the grid exactly at `startsAt`, on the server's clock.
- `out`: a wrong tap. Of a right one nobody hears before `roundEnd`; the app shows its own as "right, waiting".
- `roundEnd.taps` in the order they arrived, with the reaction that counted. `nextAt` is the time of the next `roundStart`, null after the last round (`matchEnd` follows at once).
- `snapshot` comes to everybody who joins or reconnects. With `lastRoundEnd.round == round` the round is already over.
- `matchEnd` is also the lobby's `results`.

## Rules

- Grid, round time and strength of the difference are the app's formulas (`games/domain/oddoneout`); the round number makes them harder. A change on one side has to be made on the other. Everything random comes from the server.
- The fastest right tap gets 1 point. A wrong tap is out for this round. When all players have tapped, the round ends at once. It still waits for somebody who lost the connection less than 10 s ago, but never longer than the round time; not for somebody who left.
- Fair with different connections: the reaction counts, not the arrival. The server takes `reactionMillis`, but at least the arrival time minus 300 ms, at most the arrival time, and never less than 150 ms. After the first right tap the round stays open for 300 ms; a later tap could not be faster any more. Equal reactions: whoever arrived first. With more than 300 ms round trip a player is at a disadvantage.
- Time up: only taps with a counted reaction within the round time count; they may arrive up to 300 ms late.
- 1.2 s result, then the next `roundStart`.
- Most points win; equal points: the better best reaction of all right taps; still equal: both win. Nobody has a point: no winner.

## Error codes

`NOT_PLAYER` (spectator), `WRONG_ROUND` (another round, before `startsAt`, or over), `ALREADY_TAPPED`, `BAD_TAP` (no such tile), and from the lobby layer `NOT_RUNNING`, `BAD_MESSAGE`.
