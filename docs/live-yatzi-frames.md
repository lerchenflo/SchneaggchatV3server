# Yatzi online: frames

Built 2026-12-23 on `/gamews`, on top of the lobby layer ([LIVE_GAMES_SERVER_PLAN.md](LIVE_GAMES_SERVER_PLAN.md), sections 3 to 5). Code: `games/live/yatzi/`.

Game id `YATZI_LIVE`, 2 to 6 players, no teams, no highscores. Computer players: [LIVE_GAMES_SERVER_PLAN.md](LIVE_GAMES_SERVER_PLAN.md), "Computer players". Rematch as in every live game ([live-turn-games-frames.md](live-turn-games-frames.md), last section).

Setting: `moveSeconds` CHOICE `"30"`, `"60"` (default), `"90"`, for a whole turn with all its rolls; resets ready.

## Client -> server (`game.payload`)

| t | fields | notes |
|---|---|---|
| `roll` | `turn`, `keep: [Int]` | `keep`: indexes (0 to 4) of the dice that stay, `[]` for the first roll; at most 3 rolls |
| `score` | `turn`, `category` | after at least one roll |

`turn` is the one of the newest `state`. It grows with every roll and every score, so a double tap counts once.

Categories: `ONES`, `TWOS`, `THREES`, `FOURS`, `FIVES`, `SIXES`, `ONE_PAIR`, `TWO_PAIRS`, `THREE_OF_A_KIND`, `FOUR_OF_A_KIND`, `SMALL_STRAIGHT`, `LARGE_STRAIGHT`, `FULL_HOUSE`, `CHANCE`, `YAHTZEE`.

## Server -> client

`state` is always the whole match: after every change, and first of all to everybody who joins or reconnects.

```
state    { t, turn, currentPlayerId, turnEndsAt, rollsLeft, dice: [{value, isKept}], players: [Player], lastTurn: LastTurn? }
Player   { userId, scores: {category: points}, upperScore, bonus, totalScore, goneSince: Long?, isSkipped }
LastTurn { userId, dice: [Int], category, points, byTimer }
matchEnd { t, reason: FINISHED | LAST_PLAYER, winnerIds, standings: [{userId, place, totalScore}], players: [Player] }
```

- `players` in turn order; a random player starts.
- `dice` is empty until the player has rolled. `isKept`: this die stayed in the last roll.
- `scores` only has the filled categories.
- `lastTurn`: what the player before scored, because the next turn starts at once. `byTimer`: the time was up and the server chose.
- `matchEnd` is also the lobby's `results`.

## Rules

- The points are the app's (`games/domain/yatzi`), ported one to one: 15 categories, 35 bonus from 63 points in the upper section. A change on one side has to be made on the other. The server rolls.
- Time up: the server scores the free category that is worth most for the dice on the table (equal points: the upper one on the card), after rolling once when nothing was rolled. A move may arrive up to 1 s late.
- Three missed turns in a row: `isSkipped`, the player gets no more turns and keeps the points; the empty categories count 0. Every own roll or score starts the count again.
- A player who lost the connection or left stays in the match in the same way and can come back.
- Only one player left who is not skipped and not gone for more than 30 s: that one wins (`LAST_PLAYER`), whatever the points say. Nobody left: `error MATCH_ABORTED`, no winner, the lobby is in phase LOBBY.
- Otherwise the match ends when all cards are full. Most points win, equal totals share the place.

## Error codes

`NOT_PLAYER` (spectator), `NOT_YOUR_TURN` (also an old `turn`), `BAD_MOVE` (no roll left, dice kept before the first roll, category filled, nothing rolled), and from the lobby layer `NOT_RUNNING`, `BAD_MESSAGE`.
