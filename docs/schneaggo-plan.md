# Schneaggo (server) - Plan
Status: approved · Date: 2026-12-24 · App plan: `docs/schneaggo-plan.md` in the app repository (`game-47`)

## Goal
Server part of the online card game Schneaggo (`SCHNEAGGO_LIVE`): rules, clock, computer players and frames on `/gamews`.

## Scope / non-goals
- In: everything in the app plan's decisions 1 to 19 and P1 to P9, except P3 (replaced by S1 below).
- In: taking over a computer player in a running match (`joinMatch`), on top of the shared part that is already built on another device.
- Out: high scores.

## Decisions
| # | Question | Decision | Why | Date |
|---|---|---|---|---|
| S1 | Draw pile | There is none: every card dealt or drawn is generated at random, as likely as in the 112 (108) cards of the deck. It never runs out. Replaces P3 | user | 2026-12-24 |
| S2 | Last card "everybody draws" or "hunt" | Takes effect before the points are counted, like +2 and +4 | user | 2026-12-24 |
| S3 | Pace of the computer players | 2.5 s for every move, 1.5 s from 10 seats on (a round with 50 seats took 15 minutes) | user | 2026-12-24 |
| S4 | `joinMatch` | Already built on another device, not pushed yet (checked 2026-12-24). The rules (step 1) don't need it; the match (step 2) starts once it is on `beta` | user | 2026-12-24 |
| S5 | `call` | Its own input, no `calls` in `play`; `hand.canCall` | app session | 2026-12-24 |

Details that follow from them, approved with this plan (user, 2026-12-24):

| # | Case | Behaviour |
|---|---|---|
| D1 | `call` and `catch` | Send a new `state` with the SAME `step`, so they never make the move of the current player invalid |
| D2 | What ends the time to catch or throw in | The next play, throw-in, draw or pass of anybody |
| D3 | After drawing one card | Only the drawn card may be played, else `pass` |
| D4 | Called with two cards, then drawn instead of played | The call is void |
| D5 | Throw-in | Also by whoever just played; the effect of the card counts again, from the thrower. Not on the first open card of a round. A last card can be thrown in and wins |
| D6 | Stacking off | The next player has to draw the sum; a thrown-in +2 still adds to it (P6) |
| D7 | Last +2 or +4 | The next player draws the whole sum, nobody can add to it any more |
| D8 | Jump | Any other seat, not the own one; the direction stays |
| D9 | Hunt | The found card stays in the hand; black cards don't count as the color |
| D10 | Same points at the end | Same place |

## Reuse
Paths below `src/main/kotlin/com/lerchenflo/schneaggchatv3server/games/live`.

- `cards/CardMatch.kt:18` `CardSeat` (missed moves, away) and `engine/Presence.kt`: seats, connection loss, coming back.
- `engine/Bots.kt`: `botCountSetting`, `BotIds`, `BotPlayer` / `BotDriver`. Every computer player is asked by itself, so it can also call, catch and throw in outside its turn.
- `FrameRateLimit.kt`: 30 frames per second and connection for every frame, covers `catch` and `throwIn` already.
- `engine/LiveGame.kt` `LATE_INPUT_MS`, `refuseSpectator`; `protocol/FrameFields.kt`: strict reading of the inputs.
- Not used: `CardMatch` itself. It only lets the current seat move and is built around tricks. Changing it would risk Jass and Tarock for one game.
- Nothing new is generic.

## Design
New package `schneaggo`:

- `SchneaggoCards.kt`: color, kind, card, points, `SchneaggoSupply` (random cards, ids counted up within the round).
- `SchneaggoRound.kt`: the rules of one round, without clock and network.
- `SchneaggoMatch.kt`: inputs, clock, rounds, points, who gets which frame.
- `SchneaggoBot.kt`: the computer players, also for people who are away.
- `SchneaggoFrames.kt`, `SchneaggoLiveDefinition.kt` (`@Order(19)`).

### Contract
- Settings: `rounds` "1"/"3"/"5" ("3"), `moveSeconds` "10"/"15"/"30" ("15"), `stacking` (true), `throwIn` (false), `schneaggCards` (true), `penaltyCards` "0" to "10" ("2"), `botCount` "0" to "49" ("0"). All reset ready.
- Card: `id` (Int, unique within a round), `color`?, `kind`, `number`?; values as in the app plan.
- `state`, `hand`, `matchEnd`: fields as in the app plan, plus `hand.canCall`. `seats[].userId` is never null. `lastMove.kind`: `PLAYED`, `THROWN_IN`, `DREW`, `PASSED`, `CAUGHT`.
- Inputs: `play` {`step`, `cardId`, `color`?, `targetSeat`?}, `throwIn` {`step`, `cardId`}, `draw` {`step`}, `pass` {`step`}, `call`, `catch` {`seat`}, `back`.
- Errors: `NOT_PLAYER`, `NOT_YOUR_TURN` (also an old `step`), `BAD_MOVE`, and `BAD_MESSAGE`, `NOT_RUNNING` from the lobby layer. A `throwIn` or `catch` that came too late gets no answer.

### Clock
- Person: `moveSeconds` and 1 s for late frames, then the computer draws and passes (a running sum: draws it). After 2 missed moves in a row it plays normally until the person moves, sends `back` or reconnects.
- Computer players: 2.5 s, from 10 seats on 1.5 s. They call, catch and throw in within that time, and forget it now and then.

## Compatibility + migration
Apps without the game show it as "needs an update". Nothing is stored, no migration, no deploy order.

## Security + privacy
- The seat comes only from the connection. Every move is checked: card in the own hand, allowed now, target exists and can be caught.
- `hand` goes only to its owner; `state` has only card counts. A drawn card is never in `lastMove`, only `drawnCount`.
- Cards are generated when they are drawn, so there is no order that could leak. Computer players only use their own hand and what everybody sees.

## Steps
1. Cards and rules - `SchneaggoCards.kt`, `SchneaggoRound.kt`, `SchneaggoRulesTest.kt` - compile, rules test - low risk
2. Needs `joinMatch` on `beta`: pull, read how the other games do it. Match, frames, takeover of a computer player, lobby entry, computer players - `SchneaggoFrames.kt`, `SchneaggoMatch.kt`, `SchneaggoBot.kt`, `SchneaggoLiveDefinition.kt`, `LiveSchneaggoTest.kt` - targeted tests - the game is offered in the lobby from here on
3. End-to-end test and docs - `scripts/docker-test/live_test.py` (game list, one match), `scripts/docker-test/live_client.py`, `docs/live-schneaggo-frames.md`, `Todo.md` - full `run.sh`
4. Contract as built to the app session

Rollback: revert the commit of the step; without `SchneaggoLiveDefinition` nobody can choose the game.

## Done criteria + verification
- Every card, stacking on and off, throwing in, calling and catching, last card with an effect, two players, away and back, a watcher taking over a computer player, hostile frames, no foreign hand in any frame.
- Matches of computer players with 2 and 50 seats to their end.

## Open points
- How the built `joinMatch` hooks into a game: read it before step 2, it may change `CardSeat`, `BotDriver` and `LiveGame`.
