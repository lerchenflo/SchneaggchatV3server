# Schneaggo online: frames

Built 2026-12-24 on `/gamews`, on top of the lobby layer ([LIVE_GAMES_SERVER_PLAN.md](LIVE_GAMES_SERVER_PLAN.md), sections 3 to 5). Code: `games/live/schneaggo/`. Decisions: [schneaggo-plan.md](done/schneaggo-plan.md).

Game id `SCHNEAGGO_LIVE`, 2 to 50 seats, one person is enough with computer players. No teams, no highscores. Taking over a computer player: [join-running-game-plan.md](done/join-running-game-plan.md), at any time. Rematch as in every live game ([live-turn-games-frames.md](live-turn-games-frames.md), last section).

## Lobby

| key | kind | values | default |
|---|---|---|---|
| `rounds` | CHOICE | `"1"`, `"3"`, `"5"` | `"3"` |
| `moveSeconds` | CHOICE | `"10"`, `"15"`, `"30"` | `"15"` |
| `stacking` | BOOL | +2 on +2, +4 on both, never +2 on +4 | `true` |
| `throwIn` | BOOL | exactly the same colored card outside the own turn | `false` |
| `schneaggCards` | BOOL | the four black cards `ALL_DRAW`, `PASS_ON`, `JUMP`, `HUNT` | `true` |
| `penaltyCards` | CHOICE | `"0"` to `"10"`; `"0"`: no calling, no catching | `"2"` |
| `botCount` | CHOICE | `"0"` to `"49"` | `"0"` |
| `botLevel` | CHOICE | `"EASY"`, `"MEDIUM"`, `"HARD"`: how well the computer players play, also the one for somebody who is away | `"MEDIUM"` |
| `joinRunning` | CHOICE | `"NOBODY"`, `"NEW_VIEWERS"`, `"EVERYONE"` | `"NEW_VIEWERS"` |
| `messyPile` | BOOL | dropped cards stay where they were dropped, see `dropX` | `false` |

All but `joinRunning` reset ready.

## Cards

`{ id, color, kind, number }`. `id`: Int, unique within a round. `color`: `ORANGE`, `TEAL`, `PURPLE`, `PINK`, null for a black card. `kind`: `NUMBER`, `SKIP`, `REVERSE`, `DRAW_TWO`, and black `WISH`, `DRAW_FOUR`, `ALL_DRAW`, `PASS_ON`, `JUMP`, `HUNT`. `number`: 0 to 9, only for `NUMBER`.

There is no pile: every card is generated at random, as likely as in a deck of 112 (108 without Schneagg cards).

## Client -> server (`game.payload`)

| t | fields | notes |
|---|---|---|
| `play` | `step`, `cardId`, `color`?, `targetSeat`?, `dropX`?, `dropY`? | one of `playable`. `color` is needed for every black card, `targetSeat` for `JUMP` (not the own seat); other cards ignore both |
| `draw` | `step` | with `canDraw`: one card, or the whole `drawSum` |
| `pass` | `step` | with `canPass`: keep the card just drawn |
| `throwIn` | `step`, `cardId`, `dropX`?, `dropY`? | one of `throwable` |
| `call` | | with `canCall` |
| `catch` | `seat` | a seat with `isCatchable`, not the own one |
| `back` | | the person plays again after `isAway`; every other accepted input does the same |

`step` is the one of the newest `state`.

## Server -> client

`state` goes to everybody after every change and to whoever joins or reconnects. Players get their `hand` right after it with the same `step`, spectators never.

```
state    { t, step, round, rounds, phase, phaseEndsAt, seats: [Seat], currentSeat?, isClockwise, topCard, color, drawSum,
           lastMove?: { seat, kind, card?, drawnCount, targetSeat?, dropX?, dropY? }, roundWinnerSeat?, roundPoints? }
Seat     { seat, userId, cardCount, points, goneSince: Long?, isAway, hasCalled, isCatchable }
hand     { t, step, cards, playable: [id], throwable: [id], canDraw, canPass, canCall }
matchEnd { t, places: [{ userId, place, points }] }
```

- `step` grows with every move and phase. `call`, `catch`, a lost connection and `back` send a new `state` and `hand` with the SAME `step`: always take the newest, and the move of the current player still counts.
- `phase`: `PLAYING`, `ROUND_DONE` (6 s), `MATCH_DONE` (3 s, after the last round instead of `ROUND_DONE`, then `matchEnd`). `currentSeat` is null in the last two; `roundWinnerSeat` and `roundPoints` are only set there.
- `phaseEndsAt` in `PLAYING` is the end of the person's time; computer players move earlier.
- Seats count clockwise from 0, drawn by lot. `userId` is never null, computer players have their `BotIds` id.
- `color` is the color to play, after a black card the picked one. `points` are those of the whole match.
- `matchEnd` is also the lobby's `results`. Best first, equal points share a place.

`lastMove`, null before the first move of a round:

| kind | seat | other fields |
|---|---|---|
| `PLAYED`, `THROWN_IN` | who laid the card | `card`. `JUMP`: `targetSeat` is next. `HUNT`: `targetSeat` drew `drawnCount`. `DRAW_TWO` or `DRAW_FOUR` as the last card of a hand: `targetSeat` drew `drawnCount`, the whole sum. `ALL_DRAW`: everybody but `seat` drew 1, `drawnCount` stays 0 |
| `DREW` | who drew | `drawnCount`: 1 or the whole sum; the card itself is only in the `hand` of the owner |
| `PASSED` | who passed | |
| `CAUGHT` | who caught | `targetSeat` was caught and drew `drawnCount` |

## Rules of the match

- After drawing one card, `playable` has only this card. When it does not fit, the turn is over at once, without `pass`.
- +2 and +4 never draw by themselves, also without `stacking`: `drawSum` is set and the next player sends `draw`. Only as the last card of a hand the next player draws at once.
- `dropX`, `dropY`: where the player let go of the card, from the middle of the table: -1 left or upper edge, 1 right or lower edge. Only for the looks and passed on as sent (limited to -1..1), seen from the seat of whoever dropped it. Null: only tapped, played by the computer, or `messyPile` is off. A missing or strange value never costs the move.
- Throwing in is possible after a `PLAYED` or `THROWN_IN` colored card until the next move of anybody. The effect of the card counts again and play goes on after the thrower. A thrown-in +2 adds to the sum, also without `stacking`.
- `canCall`: on the own turn with two cards and a playable one, or right after getting down to one card. Drawing instead of playing voids the call. Without a call the seat is `isCatchable` until the next move of anybody. Nobody has to call for a hand they were given by `PASS_ON`.
- The first without cards wins the round and gets the points of all other hands: numbers their number, colored special cards 20, black cards 50. A last +2, +4, `ALL_DRAW` or `HUNT` takes effect before. The winner begins the next round.
- Out of time (1 s of grace): the computer draws and the turn is over. After two missed moves in a row `isAway`: the computer plays until the person is back.
- Connection lost: after 10 s the computer plays. Lobby left: it plays at once. The person can come back at any time.
- Computer players, also for people who are away, take 2.5 s for a move, 1.5 s from 10 seats on.

## Error codes

`NOT_PLAYER` (spectator), `NOT_YOUR_TURN` (`play`, `draw`, `pass`: also an old `step` or a pause), `BAD_MOVE` (against the rules, a card that is not in the hand), and from the lobby layer `NOT_RUNNING`, `BAD_MESSAGE`. No error for a `throwIn` with an old `step`, or a `call` or `catch` that is not possible (any more): somebody else was only faster.
