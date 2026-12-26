# Blackjack online: frames

Game id `BLACKJACK_LIVE`, 1 to 7 seats, no teams, no highscores. Protocol around it: `docs/live-games-protocol.md`. All of these are payloads of `game` frames. The chips only exist for one match.

## Lobby settings

| Key | Kind | Values | Default |
|---|---|---|---|
| `rounds` | CHOICE | `"5"`, `"10"`, `"20"` | `"10"` |
| `startChips` | CHOICE | `"100"`, `"200"`, `"500"`, `"1000"`, `"2000"`, `"5000"`, `"10000"` | `"1000"` |
| `moveSeconds` | CHOICE | `"15"`, `"30"`, `"45"`, `"60"`; also for the bets | `"30"` |
| `botCount` | CHOICE | `"0"` to `"6"` | `"0"` |
| `joinRunning` | CHOICE | `"NOBODY"`, `"NEW_VIEWERS"`, `"EVERYONE"` | `"NEW_VIEWERS"` |

All but `joinRunning` reset ready. In a party: 5 rounds, 15 s for a move, 1000 chips, 1 to 7 people.

## Client to server

```
bet     { t, round, amount }                     0: sit this round out. Can be changed until everybody has bet; only the own phone gets a `state` for a change
insure  { t, round, isWanted }
move    { t, round, hand, number, kind }         kind HIT | STAND | DOUBLE | SPLIT, hand: index, number: how many cards the hand has
next    { t, round }                             seen the result, on to the next round. Too late or twice is ignored
back    { t }                                    the computer stops playing for me
```

## Server to client

```
state    { t, step, round, rounds, phase, phaseEndsAt, phaseMillis, startChips, betStep, dealer, seats: [seat], shoeShare, isShuffled }
dealer   { cards: [card | null], value, isSoft, isBlackjack, isBust }
seat     { seat, userId, chips, hasBet, bet, isSittingOut, insurance, hands: [hand], moveEndsAt, currentHand, gained, place, isOut, goneSince, isAway, isReady }
hand     { cards: [card], bet, value, isSoft, state, gained, canHit, canDouble, canSplit }
card     { id, suit, rank }                      suit HEARTS | DIAMONDS | CLUBS | SPADES, rank "2" to "10", "J", "Q", "K", "A"
matchEnd { t, winnerIds, places: [{ userId, place, chips, best, blackjacks }] }
```

- `phase`: `BETTING`, `INSURANCE`, `PLAYING`, `DEALER`, `ROUND_DONE`. Hand `state`: `PLAYING`, `STANDING`, `BUST`, `BLACKJACK`, and once the round is over `WON`, `LOST`, `PUSH`.
- The whole `state` comes after every change, and to everybody who joins or comes back. `step` grows with every change of the game; when somebody only loses the connection or comes back it stays the same.
- What does not apply is null, never left out. Times are server time in milliseconds.
- **Hidden card:** null in `dealer.cards` until `DEALER`; `value`, `isSoft`, `isBlackjack` and `isBust` only count the open cards. During `BETTING` the bank has no cards.
- **Bets during BETTING:** everybody only sees the own `bet`. Of the others `hasBet` is right, `bet` is null and `isSittingOut` false, whatever they chose. `chips` still have the bet in them.
- `chips` from the deal on: without what lies on the table (bets, insurance).
- `insurance`: null when not asked or not answered yet, 0 for no, else what it cost.
- `gained` of a hand: chips more or less than its bet. Of the seat: all hands and the insurance together. Only in `ROUND_DONE`, null for somebody who sat out.
- `place` is the one after the last finished round, 1 for everybody at the start. Equal chips share a place.
- `phaseMillis`: how long the running phase takes in all, in `PLAYING` every move.
- `isReady`: has sent `next`, only in `ROUND_DONE`.
- `phaseEndsAt` in `PLAYING` is the last `moveEndsAt`. In `DEALER` there is a state for every card of the bank, 1 s apart.
- Card `id`s count up in the order the cards are dealt in the match; the hidden card gets its id when it is turned.
- `isShuffled`: the shoe was shuffled before this round.

## Rules

- `startChips` each. `betStep` is a hundredth of them. A bet is `betStep` to all chips in steps of `betStep`, **or exactly all chips**: a blackjack for 3:2 can leave an odd rest. Sitting out is not possible twice in a row.
- `BETTING` takes `moveSeconds`, and is over as soon as everybody has bet. Without a bet in time the last one counts again (first round five steps, 50 of 1000), at most what is left.
- `INSURANCE` takes half of `moveSeconds`, at least 8 s, and comes only when the bank shows an ace and somebody can pay for it. It costs half of the bet, rounded down, and pays 2:1. With an ace or a ten the bank then looks at its hidden card; with a blackjack the round is over at once.
- `PLAYING`: all at the same time. Every hand has its own `moveSeconds`, started anew by each move; then it stands. 21 stands by itself.
- Double: with the first two cards of a hand, also after a split, one more card. Split: two cards of the same value (also J and K), up to 4 hands; both hands get their second card at once. Split aces get that one card and stand. 21 after a split is no blackjack.
- The bank draws up to 16 and stands on every 17. It draws nothing when all hands are bust or a blackjack.
- `ROUND_DONE` 8 s, or until everybody has sent `next` who still has chips and a connection. Nobody waits for computer players or for somebody who is `isAway`; when nobody is left to ask, it takes the 8 s. A blackjack pays 3:2 rounded up, a win 1:1, equal gives the bet back.
- Without chips: out, watches on. The match ends after the last round, or when all people are out. The most chips win; of those without any whoever lasted longer.
- **Slow or gone:** a missed bet or move counts, a missed answer to the insurance doesn't. After two in a row the seat is `isAway`: the computer bets the smallest bet and plays the basic strategy, until `back` or any move. The same for somebody without a connection for 10 s, and at once for somebody who left.
- **Computer players** know what a person in their seat knows, play the basic strategy, never insure and bet about 5 to 15 % of their chips, each with one of three characters.

## Error codes (`error.code`)

`BAD_BET` (not a possible amount, or sitting out twice), `BAD_MOVE` (too few chips, not a pair, a third card already), `TOO_LATE` (another round, phase or hand, or a double tap). Others: `NOT_PLAYER`, `BAD_MESSAGE`.
