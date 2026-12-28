# Tarock online: frames

Built 2026-12-23 on `/gamews`, on top of the lobby layer ([LIVE_GAMES_SERVER_PLAN.md](LIVE_GAMES_SERVER_PLAN.md), sections 3 to 5). Code: `games/live/tarock/`, shared with Jass: `games/live/cards/`.

Game id `TAROCK_LIVE`, 1 to 4 people, always 4 seats (empty ones are computer players), no teams, no highscores. The seats are drawn by lot. Rematch as in every live game ([live-turn-games-frames.md](live-turn-games-frames.md), last section).

## Settings

All reset ready.

| key | kind | values | default |
|---|---|---|---|
| `rounds` | CHOICE | `"4"`, `"8"`, `"12"`, `"16"`, so everybody deals equally often | `"8"` |
| `moveSeconds` | CHOICE | `"80"`, `"120"`, `"240"`; laying away has twice as long (four times as long as before, user 2026-12-27) | `"120"` |
| `bots` | BOOL | computer players fill the empty seats | `true` |
| `botLevel` | CHOICE | `"EASY"`, `"MEDIUM"`, `"HARD"`: how well the computer players play, also the one for somebody who is away | `"MEDIUM"` |
| `messyPile` | BOOL | dropped cards stay where they were dropped, see `dropX` | `false` |
| `doubling` | BOOL | the game and announcements can be doubled (×2, ×4, ×8). Off: `canDouble` is always empty, and negative games skip `ANNOUNCING` | `true` |
| `contract_<name>` | BOOL | one for every contract but `RUFER`, e.g. `contract_ZWICCOLO`. Off: it is never in `bids`. The Rufer always stays, the forehand has to play something | `true` |

With them a lobby has 24 settings; `setSettings` takes up to 40 in one frame.

## Names

- Card `{ suit, rank }`. `suit`: `HERZ`, `KARO`, `PIK`, `TREFF`, `TAROCK`. Tarock has `rank` 1 (Pagat) to 22 (Sküs), 21 is the Mond. The suits have 1 to 8, the higher one wins: 8 King, 7 Queen, 6 Knight, 5 Jack.
- `contract`, the later outbids the earlier: `RUFER`, `TRISCHAKEN`, `SECHSERDREIER` (these three only for the forehand after three passes), `PICCOLO` = `ZWICCOLO`, `SOLORUFER`, `PAGATRUFER`, `BETTLER`, `UHURUFER`, `FARBENDREIER`, `DREIER`, `PICCOLO_OUVERT` = `ZWICCOLO_OUVERT`, `KAKADURUFER`, `BETTLER_OUVERT`, `QUAPILRUFER`, `FARBENSOLO`, `SOLODREIER`.
- `bonus`: `PAGAT`, `UHU`, `KAKADU`, `QUAPIL`, `KOENIG_ULTIMO`, `TRULL`, `VIER_KOENIGE`, `VALAT`.

## Client -> server (`game.payload`)

All with `step`, the one of the newest `state`, so a double tap counts once.

| t | fields | notes |
|---|---|---|
| `bid` | `contract` | one of `hand.bids` |
| `pass` | | only with `canPass`; out of the bidding for good |
| `call` | `card` | one of `callable` |
| `half` | `index` 0 or 1 | the half of the talon to take |
| `giveUp` | | only with `canGiveUp` |
| `layAway` | `cards` | exactly `layAwayCount` of `canLayAway`, with all of `mustLayAway` |
| `announce` | `bonuses`, `doubles` | of `canAnnounce` and `canDouble`; both may be empty |
| `play` | `card`, `dropX`?, `dropY`? | one of `playable` |
| `back` | no `step` needed | plays again after `isAway`; a move does the same |

## Server -> client

`state` is the whole match without any secret: after every change, and to everybody who joins or reconnects. Players get their `hand` right after every `state`, with the same `step`. Spectators never get one.

```
state    { t, step, round, rounds, phase, phaseEndsAt, seats: [Seat], currentSeat?, dealerSeat, forehandSeat,
           highestBid?, highestSeat?, passedSeats: [Int], bids: [{seat, contract?}], contract?, declarerSeat?, partnerSeat?, isAlone, calledCard?, isFourthKing,
           talon: [[card], [card]], chosenHalf?, laidAwayOpen: [card],
           announcements: [{bonus, seat}], doubles: [{target, seat?, factor}],
           table: [{seat, card, dropX?, dropY?}], lastTrick?: {winnerSeat}, talonCard?, openHands: [{seat, cards}], result?: Result, totals: [Int x4] }
Seat     { seat, userId?, cardCount, tricks, goneSince: Long?, isAway }
hand     { t, step, cards, isPartner, playable, bids, canPass, callable, canChooseHalf, canGiveUp, layAwayCount, canLayAway, mustLayAway, canAnnounce, canDouble }
Result   { contract, declarerSeats: [Int], thirds: [Int], isWon, lines: [{target, isAnnounced, factor, value, isForDeclarer, seat?}], changes: [Int x4] }
matchEnd { t, winnerIds, seats: [Seat], totals, rounds }
```

- `phase`: `BIDDING`, `CALLING_KING`, `CHOOSING_TALON`, `LAYING_AWAY`, `ANNOUNCING`, `PLAYING`, `TRICK_DONE` (the finished trick is still in `table`), `ROUND_DONE` (10 s). `currentSeat` is null in the last two, and at the end of a short `LAYING_AWAY` (see `talon`). After the last round `matchEnd` follows, it is also the lobby's `results`.
- Seats count in playing order from 0. `userId` null = a computer player.
- `bids`: everything said in the bidding of this round, in this order; `contract` null = passed.
- `partnerSeat` is null while it is a secret; the partner alone knows it from `hand.isPartner`. `isAlone`: everybody knows that the declarer has no partner, the called card lay in the open talon.
- `isFourthKing`: the declarer has three kings and called the fourth one; `calledCard` is null until it was seen.
- `talon`: both halves while the declarer chooses and lays away, and in `ROUND_DONE`. It lies open for at least 8 s: when the declarer is faster, `LAYING_AWAY` goes on for the rest with `currentSeat` null and nothing to do. Empty in games without the open talon (`SECHSERDREIER`, solo games) until then. `talonCard`: Trischaken, the card that goes with the running trick.
- `laidAwayOpen`: Tarock that had to be laid away; it is shown to all.
- `openHands`: all four in the Ouvert games after the first trick.
- `target` is `"GAME"` or a bonus. `doubles.seat` is set in negative games, where every opponent doubles alone; `factor` 2, 4 or 8. The declarer's answer (`"GAME"`) goes to everybody who doubled.
- Lines of the hand are only filled when it is the owner's turn. `canAnnounce` is empty in the answering rounds.
- `dropX`, `dropY`: where the player let go of the card, from the middle of the table: -1 left or upper edge, 1 right or lower edge. Only for the looks and passed on as sent (limited to -1..1), seen from the seat of whoever dropped it. Null: only tapped, played by the computer, or `messyPile` is off. A missing or strange value never costs the move.
- Leading early as in Jass: during `TRICK_DONE` whoever won the trick has `playable` filled and may `play` with that `step`.
- `result.thirds`: card points in thirds (210 in all), [declarers, others]; four values in Trischaken; empty in negative games. A line's `value` is what each opponent pays for it, already with factor and bonuses. Giving up: `isWon` false and one `GAME` line for the others.

## Rules

By the user's rules (scan "TarockRegeln"). In short:

- 12 cards each, 6 in the talon. The seat after the dealer is the forehand. Forehand leads in positive games and Trischaken, the declarer in negative games.
- The others bid first, one after another, the forehand last. If all three pass, the forehand has to choose a game, only then also its own (`TRISCHAKEN`, `RUFER`, `SECHSERDREIER`).
- Follow suit, else play a Tarock. Only in negative games the table has to be beaten if possible, and the Pagat is played as the last Tarock.
- The Pagat wins the trick in which the whole Trull lies.
- Farbenspiele: Tarock beats nothing, a suit card is led as long as there is one.
- 35 points and two cards more (107 thirds) win. Every trick: four times the game, announced eight times.
- A bird (`PAGAT` last, `UHU` the one before, ...) or king ultimo that is caught counts for the others, announced twice as much. In games without the talon all bonuses count twice.
- `SOLORUFER` with the called king in the talon: its half counts for the declarer.
- Trischaken: whoever has most points pays 10 to each, 20 with more than half of the points; the forehand twice as much; somebody without a trick gets it all.

Decided where the scan leaves it open: Piccolo and Zwiccolo have the same rank; a tie in Trischaken, all of them pay; a negative game ends as soon as it is lost; Quapilrufer is played with a partner (the text says so, the table on page 11 prints "Allein").

## Computer players, away

One strength. They only know what somebody in that seat knows: hidden cards are dealt at random in a way that fits everything seen so far, played to the end, and the best average wins. Somebody whose time runs out twice, or who has left, is played by the computer (`isAway`), but then it bids and announces nothing.

## Error codes

`NOT_PLAYER` (spectator), `NOT_YOUR_TURN` (also an old `step`), `BAD_MOVE` (not allowed by the rules), `BAD_MESSAGE` (unknown names, broken fields), `NOT_RUNNING`.
