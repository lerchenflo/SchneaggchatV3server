# Jass online: frames

Built 2026-12-23 on `/gamews`, on top of the lobby layer ([LIVE_GAMES_SERVER_PLAN.md](LIVE_GAMES_SERVER_PLAN.md), sections 3 to 5). Code: `games/live/jass/`. Rules and sources: [LIVE_JASS_PLAN.md](LIVE_JASS_PLAN.md).

Game id `JASS_LIVE`, 1 to 4 people, two teams (0 and 1), no highscores. Rematch as in every live game ([live-turn-games-frames.md](live-turn-games-frames.md), last section).

## Lobby

| key | kind | values | default |
|---|---|---|---|
| `target` | CHOICE | `"500"`, `"1000"`, `"1500"`, `"2500"` | `"1000"` |
| `noTrump` | BOOL | Bock, Geiss and Slalom may be called | `false` |
| `moveSeconds` | CHOICE | `"20"`, `"30"`, `"60"` | `"30"` |
| `bots` | BOOL | computer players fill the empty seats | `true` |

All reset ready. Partners are the lobby teams: `setTeam`, `assignTeam`, `shuffleTeams`. Whoever has no team gets a free seat clockwise in join order. `start` is refused with `TOO_FEW_PLAYERS` (fewer than 4 people without `bots`) and `TOO_MANY_PLAYERS` (more than 2 in a team).

## Cards

`{ suit, rank }`. `suit`: `EICHEL`, `LAUB`, `HERZ`, `SCHELLEN`. `rank`: `SIX`, `SEVEN`, `EIGHT`, `NINE`, `TEN`, `UNTER`, `OBER`, `KOENIG`, `SAU`. The Weli is `SCHELLEN` `SIX`.

`call`: `EICHEL`, `LAUB`, `HERZ`, `SCHELLEN`, `BOCK`, `GEISS`, `SLALOM_BOCK`, `SLALOM_GEISS` (Slalom starting with Bock or Geiss).

## Client -> server (`game.payload`)

| t | fields | notes |
|---|---|---|
| `call` | `step`, `call` | one of `possibleCalls` |
| `push` | `step` | only with `canPush` |
| `play` | `step`, `suit`, `rank`, `weis: Boolean` | one of `playable`; `weis`: say the own Weis, only matters in the first trick |
| `back` | | the person plays again after `isAway`; a move does the same |

`step` is the one of the newest `state`, so a double tap counts once.

## Server -> client

`state` is the whole match without any hand: after every change, and to everybody who joins or reconnects. Players get their `hand` right after every `state`, with the same `step`. Spectators never get one.

```
state    { t, step, round, phase, phaseEndsAt, seats: [Seat], currentSeat?, starterSeat, isPushed, canPush, possibleCalls, call?,
           table: [{seat, card}], lastTrick?: {cards: [{seat, card}], winnerSeat}, tricksOfTeams: [Int, Int],
           weis: [{seat, points, cards?: [[card]]}], roundScores: [{team, points, reason}], totals: [Int, Int], target }
Seat     { seat, team, userId?, cardCount, goneSince: Long?, isAway }
hand     { t, step, cards, playable, weis: [{cards, points}] }
matchEnd { t, winnerTeam, winnerIds, totals, rounds, seats: [Seat] }
```

- Seats 0 to 3 clockwise, team = seat % 2. `userId` null = a computer player.
- `phase`: `CALLING`, `PLAYING`, `TRICK_DONE` (1.5 s, the finished trick is still in `table`), `ROUND_DONE` (6 s, `roundScores` has the whole round), `MATCH_DONE` (1.5 s, then `matchEnd`). `currentSeat` is null in the last three.
- `starterSeat` had to call first and leads the first trick, also after pushing.
- `hand.playable` and `hand.weis` are only filled when it is the owner's turn; `hand.weis` only in the first trick.
- `weis`: what was said, first only with the points. After the first trick the team that writes its Weis shows the `cards`; for the other team they stay null.
- `roundScores.reason`: `TRICK`, `STOECK`, `WEIS`, `MATSCH`, `WEIS_LOST` (negative), in the order they count.
- `matchEnd` is also the lobby's `results`. `winnerIds` only has people.

## Rules of the match

- Points count one by one in the order of `roundScores`. The match ends as soon as a team has `target`, also in the middle of a round or trick.
- A move may arrive up to 1 s late. Then the computer plays this one move, and says the Weis. After two missed moves in a row `isAway`: the computer plays at its own pace until the person moves, sends `back` or reconnects.
- Connection lost: after 10 s the computer plays. Lobby left: it plays at once. The person can come back at any time.
- Computer players think for 0.8 s. They only know their own hand and what everybody has seen.

## Error codes

`NOT_PLAYER` (spectator), `NOT_YOUR_TURN` (also an old `step` or a pause), `BAD_MOVE` (against the rules, or a card that is not in the hand), and from the lobby layer `NOT_RUNNING`, `BAD_MESSAGE`.
