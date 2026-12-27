# Stack Tower online: frames

Built 2026-12-23, with two directions (3D) since 2026-12-27, on `/gamews`, on top of the lobby layer ([LIVE_GAMES_SERVER_PLAN.md](LIVE_GAMES_SERVER_PLAN.md), sections 3 to 5). Code: `games/live/tower/`.

Game id `TOWER_LIVE`, 2 to 10 players, no teams. Computer players: [LIVE_GAMES_SERVER_PLAN.md](LIVE_GAMES_SERVER_PLAN.md), "Computer players". Everybody builds the SAME tower, one block each in turn; whoever misses knocks it over and gets the blame. No highscores: the app knows where the bar is, so a changed app could always hit. Rematch as in every live game ([live-turn-games-frames.md](live-turn-games-frames.md), last section).

## Settings

All reset ready.

| key | kind | values | default |
|---|---|---|---|
| `towers` | CHOICE | `"1"`, `"3"`, `"5"`: the match ends when this many have fallen | `"3"` |
| `difficulty` | CHOICE | `"LOW"` (90), `"MEDIUM"` (120), `"HIGH"` (180 units per second at the start) | `"MEDIUM"` |
| `turnSeconds` | CHOICE | `"5"`, `"10"`, `"20"` | `"10"` |

## Client -> server (`game.payload`)

`drop` { `turn`, `slideMillis` }: only the player of the running `bar`. `slideMillis` is the time from `startsAt` to the tap, measured on the device.

## Server -> client

```
towerStart { t, tower, towers, order: [userId], blocks: [Block] }
bar        { t, tower, bar: Bar }
placed     { t, tower, turn, block: Block, droppedPosition }
fallen     { t, tower, turn, userId, droppedPosition, height, isTooSlow, standings, nextAt: Long? }
snapshot   { t, tower, towers, order, blocks: [Block], bar: Bar?, standings, lastFall: fallen? }
matchEnd   { t, winnerIds, standings, towers: [{ height, blamedId }] }

Block      { userId?, x, z, width, depth, isPerfect }
Bar        { turn, userId, axis: "X" | "Z", width, depth, speed, fromEnd, startsAt, endsAt }
standings  [{ userId, place, falls, perfects, blocks }]
```

- The field is a square of 300 by 300 units. `x` and `z` are the lower edges of a block, `width` goes along x, `depth` along z. `tower` and `turn` count from 1, `turn` over the whole match.
- `blocks` go from the ground up; the first one is the ground (`userId` null, x and z 110, width and depth 80). `height` doesn't count it.
- `towerStart` is followed by `bar`; `placed` too, at once. `order` is drawn and the same for the whole match; the next tower goes on with whoever is next.
- `placed.block.userId` built the block: every app can show who placed what. `droppedPosition` is where on its axis the bar was let go, `block` is what stayed of it; the difference is the piece that falls down.
- `fallen.userId` gets the blame. `isTooSlow`: they didn't let go in time. `nextAt` is the time of the next `towerStart`, null after the last tower (`matchEnd` follows at once).
- `snapshot` comes to everybody who joins or reconnects. `bar` is null while everybody looks at the fallen tower, which is `lastFall` then.
- `matchEnd` is also the lobby's `results`.

## Where the bar is

The same formula on both sides, with t = milliseconds since `startsAt` on the server's clock:

```
size     = axis == "X" ? width : depth
travel   = 300 - size
distance = (speed * t / 1000) mod (2 * travel)
way      = distance <= travel ? distance : 2 * travel - distance
position = fromEnd ? travel - way : way     // x or z of the bar, by its axis
```

Before `startsAt` the bar waits at its side. On the other axis it lies exactly over the top block. By the height of the tower (not by `turn`): the first bar goes along X, the second along Z, and so on; the first two start from 0, the next two from the end, and so on. Always read `axis` and `fromEnd`.

## Rules

- What hangs over is cut off, only on the axis of the bar; the next bar is as big as the rest. No overlap, or a rest thinner than 1 unit on that axis: the tower falls.
- At most 3 units beside: perfect, the block keeps its size and lies exactly on top. Three perfect ones in a row, no matter by whom: 5% bigger on the axis of the third one, up to 80.
- Every 5 blocks the bar gets 10% faster, up to 500.
- The first bar starts after 3 s, every other one 0.8 s after the last block. After a fall 4 s, then the next tower (0.8 s).
- Fair with different connections: the server takes `slideMillis`, but at least the arrival time minus 800 ms and at most the arrival time.
- Not dropped until `endsAt` (+ 800 ms for the way): the bar comes down where it is at `endsAt`.
- Whoever lost the connection has 10 s to come back, but not longer than their turn; then the next one gets a `bar` without any blame. Whoever left is passed over at once. The order stays, whoever is back builds again.
- Best place: fewest falls, then most perfect blocks, then most blocks. Equal in everything: a shared place. `winnerIds` are all with place 1.

## Error codes

`NOT_PLAYER` (spectator), `NOT_YOUR_TURN` (somebody else's or an old turn, before `startsAt`, or no bar right now), and from the lobby layer `NOT_RUNNING`, `BAD_MESSAGE`.
