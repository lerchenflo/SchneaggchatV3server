# Live Jass (Kreuzjass as played in Vorarlberg)

User 12-23: live Jass with correct rules and "einfachdeutsche" Jass cards, Mohrenjass as the example; answers questions in the morning.
Sources: jassa.at (regeln, kreuzjass, trumpf, schieben, farbzwang, untertrumpfen, weisen, stich-stoeck-weis, matsch, punkte-schreiben, bock-gais-slalom), Mohrenbrauerei FAQ (its online Jass), vol.at Ländlejass, pagat.com (Swiss rules, only to compare). Sources disagree: jassa.at wins.
Mohrenjass itself needs a login, so its play screen was not seen. Known from its help: 4 players or 1 against 3 computer players, Bock / Gaiß / Slalom chosen when the table is made, target 250-10,000, trump shown at the caller's picture, "Am Zug", round counter.

## 1. Rules
Cards: 36, suits EICHEL, LAUB, HERZ, SCHELLEN; ranks 6 7 8 9 10 UNTER OBER KOENIG SAU. Schellen 6 = Weli. 9 each.
Four players, two teams, partners sit opposite. Play goes clockwise.

Points: trump: Unter (Buur) 20, 9 (Nell) 14, Sau 11, 10 = 10, König 4, Ober 3, 8/7/6 = 0. Other suits: Sau 11, 10 = 10, König 4, Ober 3, Unter 2, rest 0. Last trick +5. Round = 157, all nine tricks (Matsch) +100 = 257.
Bock, Gaiß, Slalom: no trump, each 8 counts 8 (9 counts 0, Unter 2), round = 157 as well.
Order high to low: trump: Unter 9 Sau König Ober 10 8 7 6. Other suits and Bock: Sau König Ober Unter 10 9 8 7 6. Gaiß: 6 wins, Sau loses. Slalom: Bock and Gaiß in turn per trick, the caller says which one starts.

Trump: round 1: whoever holds the Weli names one of the four suits (no pushing, no Bock / Gaiß / Slalom) and leads. Then clockwise from round to round. From round 2 the caller may push once to the partner ("schieben"), who must name; no pushing back. Whoever had to call first (the one who pushed) leads in any case.

Play:
- Led suit in hand: play that suit, or a trump. Trumping is always allowed.
- Not in hand: any card.
- Undertrumping: another suit was led and a trump lies in the trick already: a lower trump is forbidden, unless the hand holds only trumps.
- Trump led: play a trump, any of them. The Buur never has to be played: if it is the only trump, any card is allowed.
- Bock / Gaiß / Slalom: only follow suit.

Weis (first trick of every round, said with the own first card): runs of one suit in the normal order (trump too): 3 = 20, 4 = 50, 5 = 100, 6 = 120, 7 = 140, 8 = 160, 9 = 180. Four alike: 10, Ober, König, Sau 100; Nell (9) 150; Unter 200. No Weis: four 6, 7, 8. A card counts in one Weis only.
Best Weis: more points, then more cards, then the higher top card (Gaiß: the lower one), then trump, then who said it first. That team writes ALL its Weis, the other none.
Stöck: König + Ober of trump in one hand: 20 with the second one played, always counts. Not in Bock / Gaiß / Slalom.
Matsch: the team without a trick loses its Weis of this round, its Stöck stay.
End: at the target, also in the middle of a round. Points count trick by trick; in the first trick in the order trick, Stöck, Weis.

## 2. Where sources disagree (my decision, question for the user)
- Weli holder may call Bock / Gaiß in round 1: jassa no, Mohren yes -> no.
- Weis after a Matsch: jassa removed, Mohren stays -> removed.
- Weis only in the first round (vol.at, Mohren "1. Runde") or the first trick of every round (jassa) -> every round.
- Order at the target: jassa trick-Stöck-Weis, Swiss Stöck-Weis-trick -> jassa.
- Swiss multipliers (double, triple): not in any source from Vorarlberg -> none.
- Penalties (lifting the cards, wrong card): make no sense online -> left out, a wrong card can't be played.

## 3. Game
- 1 to 4 people, computer players fill the empty seats (setting `bots`, on) and take over for somebody who is gone or out of time; the person can come back any time.
- Settings: `target` 500 to 2000 in steps of 50, default 1000 (user, 2026-12-23); `noTrump` (Bock, Gaiß, Slalom) default on (user, 2026-12-23); `moveSeconds` 20 / 30 (default) / 60. Pushing always allowed. `bots` default on. Partners are the two lobby teams: pick one with `setTeam`, the host may shuffle; whoever picked none gets the free seats clockwise in join order, so without any choice seats 1+3 play against 2+4.
- The server deals, checks every card, counts, finds Weis and Stöck. Weis: the player sees the own Weis with the first card, already switched on, can switch it off. Stöck come by themselves.
- Secrets as in Undercover: hands only to their owner. Of a Weis everybody first hears only the points, the cards of the winning team after the first trick. Spectators see no hands.
- The app greys out cards that can't be played (list from the server) and shows the last trick on tap.
- No highscores at first (like the other online board games).
- One pure rules class on the server with unit tests for every rule above, above all: undertrumping, Buur, Weis comparison, Stöck, Matsch, end in the middle of a round, sum 157 / 257 over random games.

## 3b. Steigern for three (user, 2026-12-23)
Rules: https://jassa.at/dreier-steigern/ (read again 2026-12-23). Frames and course: [live-jass-frames.md](../live-jass-frames.md), "Steigern".
- "Hübsch" is a normal pass: whoever said it can't bid any more in this deal. The page leaves that open. All three: new cards from the same dealer.
- The dealer of round 1 is drawn. Not built: the variants of the page (Bock in round 1, middle stays secret, calling instead of the middle), playing for money.
- Computer players bid what a hand brought at the median over 6000 measured matches (5 points per value of the hand + 44% of the others' goal - 185) plus 100, and 100 more after every deal nobody wanted. Between computer players the solo player wins about a third of the matches.

## 3c. Steigern for five (user, 2026-12-23)
Rules: https://jassa.at/fuenfer-steigern/ (read 2026-12-23). Frames: [live-jass-frames.md](../live-jass-frames.md), "Steigern for five".
- Swap and partner are never skipped, and neither may be a card the highest bidder holds. The holder of the called card is known at once, since the seats may have to change.
- Partners side by side: the partner changes places with the opponent on their other side.
- Computer players: 8 points per value of the hand + 59% of the others' goal - 230, measured like for three. Between computer players the two win a bit less than half of the matches.

## 4. Cards
Free pictures: only one 19th century deck (Fuchs, Salzburg) on Commons, about 100 x 190 px, too small. Modern cards belong to their makers. So OWN drawings in the style of single German cards: four suit signs as vectors, number cards laid out from them, own figures for Unter (sign low), Ober (sign high), König (crown, sign high), Sau (two big signs), Schellen 6 with "WELI". Small corner sign for reading on a phone.

## 5. Order
1. Rules + tests, 2. match + bots + frames (server), 3. cards, 4. app screen (hand, table, trump at the caller, points, Weis, last trick), 5. play it.
