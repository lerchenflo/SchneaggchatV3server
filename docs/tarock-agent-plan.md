# Tarock: trained computer player - Plan
Status: in progress · Date: 2026-12-24

## Goal
A Tarock (Königrufen) computer player that professional players are astonished by. It learns by playing against itself, like the Jass player, and only does a short calculation for every decision on the server.

## Scope / non-goals
- Every decision of a round is learned: bid, called king, half of the talon (or give up), laying away, announcing and doubling, playing cards.
- The rules stay exactly as they are (`docs/live-tarock-frames.md`, by the scan "TarockRegeln").
- No simulation on the server. Nothing learns on the server.
- Not part of it: playing for the match standing (being behind in the last round). It always plays for the most points per round.

## Decisions
| # | Question | Decision | Why | Date |
|---|---|---|---|---|
| 1 | Rules | Exactly what the server plays today; the professionals use the same | user | 2026-12-24 |
| 2 | Levels | Three like Jass: hard is the trained player at full strength, medium and easy use the same net with mistakes on purpose | user | 2026-12-24 |
| 3 | When it replaces today's player | Only when the arena shows that it is clearly better | user, as for Jass | 2026-12-24 |
| 4 | Simulation | None at any level, a computer player follows a simple decision | user, as for Jass | 2026-12-24 |
| 5 | Training code | In the test folder and in git once Jass and Tarock are finished; the Gradle commands are removed, a note says how to start a training | user | 2026-12-24 |
| 6 | Size | Up to 10 MB like Jass, only as big as it helps | user, as for Jass | 2026-12-24 |

## Reuse
- `cards/CardNet.kt`: calculates the guesses, already for five suits. Tarock is the fifth suit, with inputs of its own for its 22 cards.
- `TarockRound`, `resultOf`, `TarockSeatView`: the rules and what a seat may know.
- Training of Jass (`CardTrainer`, growing a net, varied partners, rests for the processor) and its arena. Changed for both games: points count for each seat instead of for two sides.
- Laying away: start with good ideas and exchange cards as long as the net likes it better (`JassAgent.chooseAway`, +17 points per round in Steigern).

## Design
**Nets.** One for each kind of decision, because they look at different things and have different stakes:
bidding · king, talon and laying away · announcing and doubling · playing in normal games · in Farbenspiele · in negative games and Trischaken.

**What it sees** (`TarockNetInputs`), only what its seat knows:
- own cards; for every other seat: which cards it may still hold, what it played and in which trick, which suits it has shown not to have,
- the open talon and what was laid away openly; for the declarer also the own laid away cards,
- the bidding of every seat, the contract, announcements and doubles with their seat,
- the called king, who the partner is or still can be; only the partner itself knows it from the start,
- in Ouvert games all hands after the first trick (today's player ignores them).

**What it learns.** How many points the own seat wins or loses until the end of the round.
- Stakes reach from 10 to over 1000 points. While cards are played the stake is fixed, so it is calculated in stakes there; bids and announcements are compared in points.
- Announcing: it adds one thing after the other as long as each one brings more, so several at once are possible, and Re and Sub too.

**Training.**
- New cards in every round, the arena uses others.
- Rare games (Solodreier, Farbensolo, Ouvert games, Kakadu, Quapil, Valat) are dealt with fitting hands more often than they happen, else it hardly ever sees them.
- Partners and opponents: mostly itself, else earlier versions, versions that misjudge a little like people, and players with simple rules.

**Levels.** Setting `botLevel` with `EASY`, `MEDIUM`, `HARD`, default `MEDIUM`, same names as in Jass. Below hard the guesses get a random error: medium about as strong as today's player, easy clearly weaker but never absurd. The user plays both before they stay.

## Arena
- The same cards are played four times with the seats moved on, so cards and seats decide nothing.
- One new player among three of today's, one of today's among three new ones, and two of each.
- Points per round with the margin of error (99%), for all rounds and for each kind of game; also how often it bids what, and how often it wins it.

## Compatibility + migration
- New lobby setting `botLevel`: the app needs its texts for Tarock (handover to the app session after approval). No other change of a frame, no data.

## Security + privacy
- The player only sees `TarockSeatView`. A test deals the hidden cards again and demands exactly the same inputs, for every kind of decision.

## Steps
1. [x] Training counts points for each seat; Jass learns as before - test folder - test: Jass gives the same lessons as now
2. [x] `TarockNetInputs` - 2 files - test: never sees hidden cards, everything fits
3. [x] Tarock for the training and its arena - test folder - short trainings to compare sizes and settings
4. [x] Long training. The Jass training has to be finished first. Length and processor use: ask before the start
5. [x] Measure and show the numbers. Only when it is clearly better: `TarockAgent` and its net into the server, at first for everybody
6. [x] Levels: setting, mistakes on purpose, tuned in the arena. The app already shows `botLevel` and its three values, nothing to hand over
7. [x] Remove `TarockBrain` and what only it needs from the server (now in the test folder, as an opponent); training code into git, Gradle commands out, note how to train: [card-ai-training.md](card-ai-training.md)
8. [x] Full test run (2026-12-26, all green)

## Done criteria + verification
- Clearly better than today's player in the arena, in all rounds and in no kind of game worse.
- No decision takes longer than 50 ms, no simulation left.
- The professionals play test matches on the test server. Rounds they find wrong are noted, looked at and trained again. The arena can't prove that they are astonished.

## Open points

## Measured (2026-12-24)
Short trainings, points per round against simple rules (two and two):
- What made it learn: averages instead of cut misses, the guess of the next decision as the lesson also across kinds of decisions, lessons skipped when somebody else tried something out in between, 256 lessons at once instead of 1024 (-19 to -6), learning rate 0.003 instead of 0.001 (-6 to +6; 0.008 is worse).
- 15 minutes (1.1 million rounds): +10 against rules, +12 to +15 against today's player. 96,192,96 and 64,128,64 are about the same there.
- The simple rules know the secret partner, so in games with a called king they are stronger than a fair player.
- One array for each row of a net: training 1.6 times as fast, the server too.
- 40 minutes (4.8 million rounds): +14 against rules, +17 against today's player, +4 against the net of 15 minutes (two and two). More training still helps.
- Fewer foreign opponents (4 instead of 6 in 10 rounds): 1 to 2 points worse. Start with a bigger net (160,320,160): 2 to 8 worse in the same time, so it starts with 96,192,96 and grows later.

Night and day of 2026-12-25 (nets grown to 128,256,128; 6.6 and 33.3 million rounds), points per round, ± 99 %, one against three / three against one / two and two:
- Night against 40 minutes: +10.95 ±3.0 / +3.3 ±1.0 / +6.9 ±2.1.
- Day against night: +12.7 ±1.8 / +2.6 ±0.5 / +6.05 ±1.0. More training still helps.
- Day against today's player (`TarockBrain`): +45 ±8 / +8.2 ±1.0 / +21.8 ±3.2, with 0.07 ms a move instead of 3.3 ms. Against simple rules: +32.4 ±0.7 / +6.5 ±0.4 / +17.1 ±0.6.
- It now bids all games, also the open ones and Zwiccolo. Weak spots: Solorufer (wins 43 to 49 %, loses points), Piccolo and Bettler without open cards (about even).
- Levels: a random error on every guess, 0.3 of a game for medium and 0.8 for easy, a quarter of that for bids and announcements. The same error everywhere made easy bid far too high, because of many bids the one with the biggest error wins. Medium is about as strong as `TarockBrain` (0.35: -8 ±9, two and two).

Second night, to 2026-12-26 (43.3 million more rounds, same size), two matches with different deals:
- Against the net of the day: +2.2 ±2.0 / +1.15 ±0.6 / +2.2 ±1.2 and +3.8 ±1.6 / +1.5 ±0.6 / +2.6 ±1.0. More training still helps, but much less than before.
- Better in the open games and Zwiccolo. Solorufer is about the same (wins 52 %, loses a little).
