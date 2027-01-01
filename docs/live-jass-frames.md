# Jass online: frames

Built 2026-12-23 on `/gamews`, on top of the lobby layer ([LIVE_GAMES_SERVER_PLAN.md](LIVE_GAMES_SERVER_PLAN.md), sections 3 to 5). Code: `games/live/jass/`. Rules and sources: [LIVE_JASS_PLAN.md](done/LIVE_JASS_PLAN.md).

Game id `JASS_LIVE`, 1 to 4 people (5 in Steigern for five), two teams (0 and 1), no highscores. Two variants: Kreuzjass (4 seats) and Steigern (3 seats, one against two; or 5 seats, two against three). Rematch as in every live game ([live-turn-games-frames.md](live-turn-games-frames.md), last section).

## Lobby

| key | kind | values | default |
|---|---|---|---|
| `variant` | CHOICE | `"KREUZJASS"`, `"STEIGERN"` | `"KREUZJASS"` |
| `target` | CHOICE | `"500"` to `"2000"` in steps of 50; in Steigern the goal of the two | `"1000"` |
| `seats` | CHOICE | `"3"`, `"5"`; only Steigern. Changing it sets `minBid` and `target` to what is usual (3: 850 / 1000, 5: 1100 / 1200) unless they are in the same `setSettings` | `"3"` |
| `minBid` | CHOICE | `"500"` to `"2000"` in steps of 50; only Steigern | `"850"` |
| `noTrump` | BOOL | Bock, Geiss and Slalom may be called; only Kreuzjass | `true` |
| `firstRoundTrumpOnly` | BOOL | the first round only allows a suit; `false`: what `noTrump` allows. Only Kreuzjass | `true` |
| `moveSeconds` | CHOICE | `"20"`, `"30"`, `"60"` | `"30"` |
| `bots` | BOOL | computer players fill the empty seats | `true` |
| `botLevel` | CHOICE | `"EASY"`, `"MEDIUM"`, `"HARD"`: how well all computer players play, also the one for somebody who is away | `"MEDIUM"` |
| `messyPile` | BOOL | dropped cards stay where they were dropped, see `dropX` | `false` |

All reset ready. Steigern has `seats` seats: `lobby.members` beyond that become spectators when the variant changes, and get their seat back with Kreuzjass; `maxPlayers` in the lobby list follows. It has no lobby teams (`setTeam` = `NOT_ALLOWED`), the seats go clockwise in join order.

Kreuzjass: partners are the lobby teams: `setTeam`, `assignTeam`, `shuffleTeams`. Whoever has no team gets a free seat clockwise in join order. Exactly two people play together against two computer players, unless both picked a team. `start` is refused with `TOO_FEW_PLAYERS` (an empty seat without `bots`) and `TOO_MANY_PLAYERS` (more than 2 in a team).

## Cards

`{ suit, rank }`. `suit`: `EICHEL`, `LAUB`, `HERZ`, `SCHELLEN`. `rank`: `SIX`, `SEVEN`, `EIGHT`, `NINE`, `TEN`, `UNTER`, `OBER`, `KOENIG`, `SAU`. The Weli is `SCHELLEN` `SIX`.

`call`: `EICHEL`, `LAUB`, `HERZ`, `SCHELLEN`, `BOCK`, `GEISS`, `SLALOM_BOCK`, `SLALOM_GEISS` (Slalom starting with Bock or Geiss).

## Client -> server (`game.payload`)

| t | fields | notes |
|---|---|---|
| `bid` | `step`, `points` | Steigern: at least `steigern.nextBid`, a multiple of 10, at most 3000 |
| `pass` | `step` | Steigern: out of the bidding for good |
| `layAway` | `step`, `cards: [{suit, rank}]` | Steigern, solo player: exactly 6 different ones of the 16 in the own `hand` |
| `swap` | `step`, `wish: {suit, rank}`, `give: {suit, rank}` | Steigern for five, highest bidder: `wish` is a card somebody else holds, `give` an own one |
| `callPartner` | `step`, `suit`, `rank` | Steigern for five, highest bidder: a card somebody else holds now |
| `call` | `step`, `call` | one of `possibleCalls` |
| `push` | `step` | only with `canPush` |
| `play` | `step`, `suit`, `rank`, `weis: Boolean`, `dropX`?, `dropY`? | one of `playable`; `weis`: say the own Weis, only matters in the first trick |
| `back` | | the person plays again after `isAway`; a move does the same |

`step` is the one of the newest `state`, so a double tap counts once.

## Server -> client

`state` is the whole match without any hand: after every change, and to everybody who joins or reconnects. Players get their `hand` right after every `state`, with the same `step`. Spectators never get one.

```
state    { t, step, round, phase, phaseEndsAt, seats: [Seat], currentSeat?, starterSeat?, isPushed, canPush, possibleCalls, call?,
           table: [{seat, card, dropX?, dropY?}], lastTrick?: {cards: [{seat, card, dropX?, dropY?}], winnerSeat}, tricksOfTeams: [Int, Int],
           weis: [{seat, points, cards?: [[card]]}], roundScores: [{team, points, reason}], multiplier, totals: [Int, Int], target,
           goals?: [Int, Int], steigern?: Steigern }
Steigern { dealerSeat, nextBid?, highestBid?, highestSeat?, passedSeats: [Int], middle: [card], hiddenCards, houseSuit?,
           wishedCard?, giverSeat?, calledCard?, movedSeats: [Int] }
Seat     { seat, team?, userId?, cardCount, goneSince: Long?, isAway }
hand     { t, step, cards, playable, weis: [{cards, points}], laidAway: [card] }
matchEnd { t, winnerTeam, winnerIds, totals, goals, rounds, seats: [Seat] }
```

- Seats count clockwise from 0; always read `team`, only in Kreuzjass it is seat % 2. `userId` null = a computer player.
- `goals`: what team 0 and team 1 have to reach; in Kreuzjass both `target`.
- `phase`: (`BIDDING`, `PASSED_OUT`, `LAYING_AWAY`, `SWAPPING`, `CALLING_PARTNER` only in Steigern, see below), `CALLING`, `PLAYING`, `TRICK_DONE` (2 s, the finished trick is still in `table`), `ROUND_DONE` (6 s, `roundScores` has the whole round), `MATCH_DONE` (2 s, then `matchEnd`). `currentSeat` is null in the last three.
- `starterSeat` had to call first and leads the first trick, also after pushing.
- `hand.playable` and `hand.weis` are only filled when it is the owner's turn; `hand.weis` only in the first trick.
- `dropX`, `dropY`: where the player let go of the card, from the middle of the table: -1 left or upper edge, 1 right or lower edge. Only for the looks and passed on as sent (limited to -1..1), seen from the seat of whoever dropped it. Null: only tapped, played by the computer, or `messyPile` is off. A missing or strange value never costs the move.
- Leading early: during `TRICK_DONE` whoever won the trick has `playable` filled too, and may `play` with the `step` of that `state`. It ends the pause: the next `state` is `PLAYING` for the next seat, with only the new card in `table`. `currentSeat` stays null in the pause, and without an early card it ends after its 2 s with the full move time. A card with the `step` of the pause that arrives just after it still counts, as long as nothing was led. Computer players and people who are away wait for the whole pause. Not after the last trick of a round and not in `MATCH_DONE`.
- `weis`: what was said, first only with the points. After the first trick the team that writes its Weis shows the `cards`; for the other team they stay null.
- `roundScores.reason`: `TRICK`, `STOECK`, `WEIS`, `MATSCH`, `WEIS_LOST` (negative), `LAID_AWAY` (Steigern: the cards laid away, with the last trick), in the order they count. The points already have the `multiplier`.
- `matchEnd` is also the lobby's `results`. `winnerIds` only has people.

## Rules of the match

- Points count one by one in the order of `roundScores`. The match ends as soon as a team has its goal (`goals`), also in the middle of a round or trick.
- A move may arrive up to 1 s late. Then the computer plays this one move, and says the Weis. After two missed moves in a row `isAway`: the computer plays at its own pace until the person moves, sends `back` or reconnects.
- Connection lost: after 10 s the computer plays. Lobby left: it plays at once. The person can come back at any time.
- Computer players think for 0.8 s. They only know their own hand and what everybody has seen.

## Steigern (3 seats)

Team 0 is the solo player, team 1 the other two. All of this is null, empty or 1 in Kreuzjass, and `steigern` itself is null there.

1. `BIDDING`: everybody has 10 cards; `steigern.middle` has the 3 open cards, `hiddenCards` = 3. The seat left of `dealerSeat` starts, clockwise, `currentSeat` bids or passes. `nextBid` is the lowest allowed bid. `team` of the seats and `goals` are null, `starterSeat` too. Out of time or away = pass; only after three deals in a row without a bid the computer also bids for people who are away.
2. `PASSED_OUT` (2 s): all three passed. Then new cards from the same dealer, `BIDDING` again, still round 1. The hidden cards of the old deal are never shown.
3. `LAYING_AWAY` (twice `moveSeconds`): the bidding is over. `highestSeat` is the solo player, `goals` = [bid, `target`]. `middle` has all 6 cards for everybody, and they are in the solo player's `hand.cards` already (16, `cardCount` too). `layAway` picks 6.
4. `CALLING`: the solo player names one of the four suits (`possibleCalls`, no pushing, no Bock). It becomes `houseSuit`. `middle` is empty from here on; only the solo player finds the 6 cards in `hand.laidAway`, for this round.
5. `PLAYING`: the solo player leads. 12 tricks. Round 1 counts double (`multiplier` = 2).
6. From round 2 on there is no bidding and no calling: 12 cards each, `call` is already set (the last card, turned over, is trump), the round starts with `PLAYING`, the seat left of the dealer leads. `multiplier` = 2 when trump is the `houseSuit`, else 1. The solo player deals rounds 2 and 3, then clockwise.

First to the own goal wins, also in the middle of a round. A pass before anybody bid is the "Hübsch" of the rules.

## Steigern for five (5 seats)

The same frames; this is what differs from three. Team 0 is the highest bidder and their partner, team 1 the other three.

1. 35 cards, the Weli is out: 7 cards each in every round. No middle: `middle` is empty, `hiddenCards` 0, `laidAway` always empty.
2. After `BIDDING` comes `SWAPPING` (twice `moveSeconds`) instead of `LAYING_AWAY`. `goals` are set, `team` is still null. `highestSeat` sends `swap`.
3. `CALLING_PARTNER`: everybody sees `wishedCard` and `giverSeat`; the card given back is only in the `hand` of the two. `highestSeat` sends `callPartner`: whoever holds that card is the partner for the whole match.
4. `CALLING`: `team` and `calledCard` are set (`calledCard` stays for the match), `wishedCard` and `giverSeat` are null again. `possibleCalls` are the four suits and `BOCK`, no pushing. PARTNERS NEVER SIT SIDE BY SIDE: if they would, the partner has changed places with an opponent in this very `state`. `movedSeats` has the two seats then, else it is empty, and it stays for the match. People, cards, `dealerSeat` and `team` have moved along, the highest bidder never moves. So always take `userId` from `seats`, and the own seat anew from every `state`.
5. Round 1 counts double, also with Bock. After Bock `houseSuit` is the trump of round 2.
6. The highest bidder deals round 2, the partner round 3, then clockwise.

## Error codes

`NOT_PLAYER` (spectator), `NOT_YOUR_TURN` (also an old `step`, or a pause, except for who may lead early), `BAD_MOVE` (against the rules, a card that is not in the hand, or a move of another phase), and from the lobby layer `NOT_RUNNING`, `BAD_MESSAGE`.
