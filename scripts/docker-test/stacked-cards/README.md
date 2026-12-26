# Blackjack with stacked cards (local test server only)

`build.sh schneaggchat-emu-build:<commit>-cards` builds an image that deals the ranks in `BLACKJACK_CARDS` first, in every match and every rematch. After them the
cards are random again. The normal image doesn't have this code.

Order in a round: one card for everybody who bets (in the order of `state.seats`), one for the bank, once more the same (the bank's second card is hidden), then one card for every
draw in the order they happen. A split draws two: for the left hand, then for the right one.

For **one person, no computer players, bets of 100**:

`BLACKJACK_CARDS="8 6 8 10 8 3 8 10 2 9 10 9 7 10 A 9 8 10 A 10 K A 5 K 10 6 5 5 10 10 10"`

| round | cards | play exactly this |
|---|---|---|
| 1 | 8 8 against 6 | split, split the first hand, split the first hand again: 8 2, 8 9, 8 10, 8 3. First hand HIT (10), STAND; STAND; STAND; last hand HIT (9), STAND. The bank gets 16 and 7: bust |
| 2 | 10 9 against A | insurance is offered, the bank has 19, no blackjack: insurance lost, STAND is a draw |
| 3 | 10 10 against A | insurance is offered, the bank has a blackjack: insurance pays 2:1 |
| 4 | A K against 5 | own blackjack |
| 5 | 6 5 against 5 | DOUBLE (10) = 21, the bank gets 15 and 10: bust |

Whoever plays differently gets other cards from there on.
