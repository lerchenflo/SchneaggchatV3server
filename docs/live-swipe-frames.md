# Swipe online: frames

Built 2026-12-23 on `/gamews`, on top of the lobby layer ([LIVE_GAMES_SERVER_PLAN.md](LIVE_GAMES_SERVER_PLAN.md), sections 3 to 5). Code: `games/live/swipe/`.

Game id `SWIPE_LIVE`, 2 to 50 players, no teams. Everybody gets the same arrow at the same moment and swipes along or against it. Wrong, too late, or swiped although it says don't: out, and watching from then on. The last one left wins. No highscores: the app knows what is right, so a changed app could always win. Rematch as in every live game ([live-turn-games-frames.md](live-turn-games-frames.md), last section).

Setting: only `botCount` ([LIVE_GAMES_SERVER_PLAN.md](LIVE_GAMES_SERVER_PLAN.md), "Computer players").

## Client -> server (`game.payload`)

`swipe` { `round`, `directions`: [`UP` | `DOWN` | `LEFT` | `RIGHT`], `reactionMillis` }: one per round, final. One direction for every arrow that has to be swiped, in order. Only a swipe at a single arrow that says don't is sent too, as one direction. `reactionMillis` is the time from the moment the app showed the arrows to the end of the (last) swipe.

## Server -> client

```
roundStart { t, round, arrows: [Arrow], startsAt, endsAt, aliveIds }
Arrow      { points: UP | DOWN | LEFT | RIGHT, rule: ALONG | AGAINST | DONT, turnsFrom? }
answered   { t, round, userId }
roundEnd   { t, round, outIds, wasEverybodyWrong, fastestId?, fastestMillis?, nextAt? }
snapshot   { t, round, arrows, startsAt, endsAt, aliveIds, answeredIds, hasAnswered, lastRoundEnd: RoundEnd? }
matchEnd   { t, winnerIds, standings: [{ userId, place, rounds, bestReactionMillis? }] }
```

- `round` counts from 1. `roundStart` comes 0.7 to 1.5 s before `startsAt` (the first one 3 s), so nobody can swipe to a beat. The app shows the arrows exactly at `startsAt`, on the server's clock.
- 1 or 2 arrows, swiped from the first to the last one; one with `DONT` is left out. `turnsFrom` (missing if it stands still): the arrow points there first and has turned to `points` after half of the time. Only `points` counts.
- `answered` doesn't say if it was right.
- `roundEnd.nextAt`: the next `roundStart`, null after the last round (`matchEnd` follows at once, and is also the lobby's `results`).
- `standings.rounds`: how many were right. Out in the same round is the same place.

## Rules

- Time: 2.0 s in round 1, 7 % less every round, at least 0.6 s; 1.6 times as much for two arrows.
- `AGAINST` from round 4, `DONT` from 8, turning ones from 11, two arrows from 14.
- All wrong in the same round: nobody is out. Whoever left, or lost the connection more than 10 s ago, is out in any case.
- Reaction as in Odd One Out: at least the arrival time minus 300 ms, at most the arrival time, never less than 150 ms. A swipe may arrive up to 300 ms late.
- When everybody has answered, the round is over at once.
- After 80 rounds whoever is still in wins together.

## Error codes

`NOT_PLAYER` (spectator), `OUT` (out of the match), `WRONG_ROUND` (another round, before `startsAt`, too late), `BAD_MOVE` (second answer, wrong number of directions), `BAD_MESSAGE`, `NOT_RUNNING`.
