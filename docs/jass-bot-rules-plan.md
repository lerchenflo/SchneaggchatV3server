# Jass: stronger card rules for the computer players - Plan
Status: in progress · Date: 2026-12-24

## Goal
Medium and hard computer players play together like people who know Jass. Source: user, while playing on the test server (request of the app session, 2026-12-24).

## Scope / non-goals
- Server only: no frame, setting or app change.
- Easy stays as it is. No more simulation than today. Bidding, swapping and naming the trump stay as they are.

## Decisions
| # | Question | Decision | Why | Date |
|---|---|---|---|---|
| 1 | Levels | Medium and hard get the rules, hard keeps its simulation on top | user | 2026-12-24 |
| 2 | Way of working | Plan, then build and test | user | 2026-12-24 |
| 3 | Arena | Kotlin in the test folder, own Gradle command, never part of the normal test run | Runs the real bot code; user | 2026-12-24 |
| 4 | A rule that costs points | Improve it, then show the user the numbers, the user decides per rule | user | 2026-12-24 |
| 5 | Slalom: judge a kept card by the direction of the next trick | Only if it brings points | user | 2026-12-24 |
| 6 | Simulation of medium when it names the trump | Stays | Nothing decided about it | 2026-12-24 |
| 7 | Simulation at all | Shall go in the end: a computer player follows a simple decision, it doesn't play out possible rounds on the server. Replaces "hard keeps its simulation" of decision 1 as soon as 8 is met | Doesn't scale; user | 2026-12-24 |
| 8 | Trained agent | Trained once in the arena (Kotlin), up to 10 MB, fast decisions. Taken only if it is clearly better than hard | user | 2026-12-24 |
| 9 | What the levels are for (also for other games) | Easy: really easy, for fun. Medium: normal playing, fun to play with. Hard: as strong as possible; who loses there picks a lower level | user | 2026-12-24 |
| 10 | Which level gets the trained agent | Only hard. Easy and medium stay as they are | user | 2026-12-24 |
| 11 | Night training 24 to 25 December | Today's net grown to 2.4 MB, more varied partners, 6 cores with rests; the better net of the two stays | user | 2026-12-24 |
| 12 | Training code after Jass and Tarock are finished | The code in the test folder goes into git, the two Gradle commands leave `build.gradle.kts`; a note says how to start a training | user | 2026-12-24 |
| 13 | Result of the night training | The grown net stays: 19.8 million rounds, +3.5 ±0.7 points a round against the one before (Trump +2.7, Bock +4.6, Geiss +2.9, Slalom +3.0, Steigern for three +11.0, for five +4.7), with a medium partner +1.3 ±1.2, with an easy one +1.6 ±1.1, against the old simulating hard bot +24.28 ±2.94 | arena | 2026-12-25 |
| 14 | Basic rules for hard (user, after playing against it) | On top of the net (`JassCustom`): four Sau and trump rules always count, the others only while they cost up to 3 points by the bot's own guess. Always following all of them would cost about 5 points a round | arena | 2026-12-26 |
| 15 | Rules of the professional (Föns, Blick) go before our own where they differ | Draws trumps only with strong cards to play afterwards; doesn't lead the suit the partner threw away first | user | 2026-12-26 |
| 16 | "Huambringa" | The last player brings the Sau home when the 10 isn't enough. Never holding it back for a lower card, that costs points | user | 2026-12-26 |
| 17 | Thinking about the last cards | Allowed for hard: last 3 cards in Jass, last 5 in Tarock, 40 possible deals, at most 0.1 s. Changes decision 7 for these moves only | user | 2026-12-26 |
| 18 | Training the rules into the net | No: fixed rules work at once, can be tested and changed one by one | user | 2026-12-26 |
| 19 | Second round of rules after playing against it | Always: no trump when only a trump could beat the partner, the Nell before the Buur, no Buur when a lower trump wins for sure. Up to 8 points: no Buur when a lower trump is enough for now or the partner's trump is winning. Slalom: no wasted Sau (up to 10 points, 8 to the partner), the middle goes first (up to 3). Never wasting the Sau there would cost 1 to 5 points a round | user, arena | 2026-12-26 |
| 20 | The last trump of all | Medium and hard never lead it while they have another card: everybody knows that it wins, so the others throw in few points, and later it takes any trick. With 2 or 3 cards left hard did it in 6 to 7 % of such moments in Kreuzjass, because trying out the last cards promised about 8 to 18 points more; played on with the real cards there was no measurable gain. In Steigern for three it did it in about 10 %, and there it did bring points, mostly on the way to a Matsch. Cost for hard: none in Kreuzjass (-0.03 ±0.05 points a round) and Steigern for five (+0.02 ±0.19), 0.86 ±0.26 in Steigern for three. So hard may lead it while its team has won every trick (then -0.10 ±0.14 in Steigern for three), medium never. Easy stays as it is | user, arena | 2027-01-01 |

## Rules
1. **Lead back**: the partner led a low card of a suit and the best card of that suit fell in the trick. The partner probably holds the best one now: lead that suit.
2. **Not for opponents**: a suit an opponent opened like that is not led, when there is another choice.
3. **Mirrored** when low cards win (the 6 instead of the Sau). In Slalom the sign only counts for tricks of the same direction.
4. **Trumps only from opponents**: no trump is drawn when only the partner can still have some.
5. **Keep high cards**: in a safe trick of the partner the 10 goes first; Sau and König normally stay.
6. The 8 counts 8 without trump: exists (`JassCall.pointsOf`).
7. **Next direction** (decision 5).

## Reuse
- `JassTactics` (rules), `JassSeatView` (what a seat knows), `JassBrain` (levels). Hard plays its simulated rounds with `JassTactics` too, so it gets the rules by itself.
- New: every rule is a value of an enum, so the arena can switch it off.

## Security + privacy
A computer player only uses its own hand and what everybody has seen (`JassSeatView`); the existing test for that stays. The partner is public in Steigern for five too (`callPartner` answers at once).

## Steps
1. Arena and switchable rules, without a change of play - `JassTactics`, `JassBrain`, `JassArena.kt` (test folder), `build.gradle.kts` - check: old against old is exactly even.
2. The rules one by one with a test each - `JassTactics`, `JassRulesTest` - check: arena, all card game tests, time per decision.
3. Numbers into this file, reply to the app session.

## Done criteria + verification
- Every rule has a test, the arena shows what each one brings (points per round with the margin of error, also per call and in Steigern).
- Medium and hard are not weaker than before; hard doesn't think noticeably longer.

## Open points
- None before the arena has run.
