# Blockfall battle online: frames

Built 2026-12-23 on `/gamews`, on top of the lobby layer ([LIVE_GAMES_SERVER_PLAN.md](LIVE_GAMES_SERVER_PLAN.md), sections 3 to 5). Code: `games/live/blockfall/`.

Game id `BLOCKFALL_LIVE`, 2 to 8 players, no teams, no highscores. Computer players: [LIVE_GAMES_SERVER_PLAN.md](LIVE_GAMES_SERVER_PLAN.md), "Computer players". Rematch as in every live game ([live-turn-games-frames.md](live-turn-games-frames.md), last section).

**The piece falls on the phone.** The app plays its own field with its existing engine and only tells the server where a piece landed. The server owns the order of the pieces, the fields, the garbage and who is out. It does not check whether the way to a landing place was free; that is accepted because nothing counts for a highscore.

## Settings

All reset ready.

| key | kind | values | default |
|---|---|---|---|
| `difficulty` | CHOICE | `"LOW"` (650 ms per row), `"MEDIUM"` (500), `"HIGH"` (350) | `"MEDIUM"` |
| `garbage` | BOOL | | `true` |
| `minutes` | CHOICE | `"3"`, `"5"`, `"10"` | `"5"` |

## Client -> server (`game.payload`)

`lock` { `number`, `rotation`, `row`, `col` }: piece `number` (from 0) landed there. `rotation` 0 to 3, `row` and `col` of the pivot, exactly as in the app's `Tetromino`.

## Server -> client

```
start     { t, startsAt, endsAt, pieces, players: [player] }
pieces    { t, from, pieces }
board     { t, player }
garbage   { t, userId, from, garbage: {number, rows, hole} }
out       { t, userId }
snapshot  { t, startsAt, endsAt, players: [player] }
matchEnd  { t, winnerIds, standings: [{ userId, place, score, lines, survivedMillis }] }
player    { userId, next, cells, score, lines, pending: [{number, rows, hole}]?, isOut? }
```

- `pieces` is one letter per piece (`IJLOSTZ`). `start` has the first 10. A `pieces` frame goes only to the player who needs more: `from` is the number of its first piece. After a reconnect it begins with the piece that falls now.
- `cells`: 10 characters per row from top to bottom, **without the empty rows at the top**: the last 10 characters are always the lowest row. `.` empty, `X` garbage, else the letter of the piece. Empty text: empty field.
- `next`: number of the piece that falls now. `cells` is the field after piece `next - 1`.
- `pending` is missing when nothing is on its way, `isOut` when the player is still in: the default values are an empty list and `false`.
- `board` goes to everybody after every piece that landed. The player compares it with the own field after piece `next - 1`; when it differs, the server's counts and the app plays on from it with piece `next`.
- `garbage`: `from` sent rows to `userId`. `player.pending` is always the whole list of what is on its way. A `garbage` can arrive although an own `lock` that is still on its way already weakened it. So as soon as a `board` has the same `next` as the own field, its `pending` replaces the own list.
- `snapshot` comes to everybody who joins or reconnects, a player who is still in gets `pieces` right after it.
- `start` comes 3 s before `startsAt`; piece 0 begins to fall at `startsAt`.
- `out` has no place: it is the number of players still in, plus one. `matchEnd` has the final places and is also the lobby's `results`.

## Rules

- Everybody gets the same pieces in the same order. Shapes, rotation, start place (row 1, column 4), points per cleared rows (100 / 300 / 500 / 800) and the speed (+1x every 30 s up to 3x, counted from `startsAt`) are the app's.
- **Garbage:** 2 cleared rows send 1 row, 3 send 2, 4 send 4. It first weakens the garbage on its own way (oldest first), the rest goes to the living opponent who got none for the longest time. The app has to weaken its own `pending` at once too, without waiting for the `board`: the next piece may land before it arrives.
- **When it rises:** with the first landed piece from `number` on that clears nothing, all due garbage at once, in the order of the list, after the piece was put in place. `number` is always the piece after the one that falls now, because that one may already have landed on the phone.
- **Out:** a square is pushed out at the top, or the next piece has no room at its start place.
- **Too slow:** a piece that didn't land within 20 rows of falling + 3 s is dropped straight down from its start place by the server. That also goes on without a connection; after 30 s without one the player is out.
- The last one in wins. When only computer players are left in, the match ends at once. When the time is up the best score of those still in wins, with an equal score all of them.

## Error codes (`error.code`)

`BAD_LOCK`: wrong number, the place is taken or the piece could fall further, or more than ten pieces per second on average. The player gets their own `board` right after it and goes on from there. Others: `NOT_PLAYER`, `NOT_RUNNING`, `OUT`, `BAD_MESSAGE`.
