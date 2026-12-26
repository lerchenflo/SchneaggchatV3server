# Live games: security check (2026-12-23)

Scope: everything new under `/gamews` and `games/live`, Jass included (`live-jass`). Read against the rules of the skills
`spring-endpoint-security-check` and `security-review`; the frames were also attacked with wrong values (`LiveHostileInputTest`,
`LiveSchneaggguessTest`, `LiveJassTest`: 6,000 frames per game, 20,000 lobby frames).

## Fixed

| Severity | Where | What | Test |
|---|---|---|---|
| HIGH | `FrameFields.double` | One player could end the match of everybody: a number with hundreds of digits in `steer` (Schneagg.io) or `guess` (Schneaggguess) threw an exception inside the game | `LiveHostileInputTest`, `LiveSchneaggguessTest` |
| MEDIUM | `LobbyRules` | A block had no effect: now, whoever blocked whom, the lobby of the other one is not listed, and joining answers like an unknown lobby. Whoever is inside already stays, and only the host counts, not the other members | `LiveLobbyTest`, `LiveSocketHandlerTest`, `live_test.py` |
| MEDIUM | `LobbyRules.visibleInvites`, lobby state | Every member, strangers in a PUBLIC lobby too, got the user ids of the invited people. Now only their friends, the sender, and whoever was invited to the lobby too | `LiveLobbyTest`, `live_test.py` |

## Route

| Route | Caller comes from | Targets checked | Verdict |
|---|---|---|---|
| `/gamews` | access token in the header at the handshake (`anyRequest().authenticated()`, `JwtAuthFilter`) | `lobbyId`: `LobbyRules`; `userId` of invite, kick, team: friend, member, host; game frames: only the own seat | secure, open points below |

No frame carries the id of the person who acts. An ended login or deleted device closes the socket within a minute.

## Open: for a decision

| Severity | Where | What | Suggestion |
|---|---|---|---|
| MEDIUM | Undercover clues | Free text between strangers in PUBLIC lobbies, no report or filter | Undercover only for FRIENDS and PRIVATE (already on the question list) |
| LOW | `LobbyRules` | Setting a lobby to PRIVATE keeps the strangers who are inside | Fine as it is, the host can kick |
| LOW | invites | An invite from a notification stays valid for 10 minutes, also when the friendship ends in between; the lobby list uses friends up to a minute old. Joining and inviting read them fresh | Leave |
| LOW | `joinLobby` | `LOBBY_NOT_FOUND` and `NOT_ALLOWED` differ, so a person with a lobby id learns that the lobby exists. Ids can't be guessed in practice | Leave |
| LOW | access token | A socket outlives its token (at most one hour, longer during a match); the login itself is checked every minute | Leave |
| LOW | lobby state | Goes to all up to 50 members after every lobby frame. The frame limit (30 a second, a lobby frame costs 3) allows 10 of them a second per person | Leave, watch in the load test |
| LOW | slow clients | Up to 256K characters wait per connection before it is closed, times 500 connections in the worst case | Leave |
| LOW | rate limit | Without Redis the HTTP limits let everything through, the handshake too (as for every other route). The limits of the socket itself don't need Redis | Leave |
| LOW | cheating | Odd One Out sends the odd tile, and a spectator can tell a player what is on the open boards. Hidden hands, words, roles and photo positions go only to their owner or come after the round | Leave |

The server has a block function, but no route calls it: until one exists nobody can block anybody, so the rule above only works on rows
set by hand. A friend of both can still invite a blocked person into the lobby: the invite arrives, joining answers `LOBBY_NOT_FOUND`.

## Draw and guess (2026-12-24)

| Input | Checked | Verdict |
|---|---|---|
| `choose`, `draw`, `undo`, `paper`, `clear` | the sender is the drawer of this turn and phase; ids, colors, widths, points and the size of the drawing have limits | secure |
| `guess`, `like` | a player other than the drawer, this turn and phase, 60 characters, each right guess and like once | secure |
| the word | only in frames made for one person until the turn is over; a nearly right guess goes back to its author only; chat of those who know it reaches no guesser; nothing in errors or logs | secure |

LOW, left as it is: a guess with the word among others is right, so somebody can write many words in one guess, and only the frame limit stops a
program that tries the whole list.

## Schneagg Rodeo online (2026-12-24)

| Input | Checked | Verdict |
|---|---|---|
| `ride`, `charge`, `struck`, `out` | only for the sender's own run; `ride` names have a pattern, points may not fall or rise faster than possible | secure |
| `attack` | needs a charge, the target is another rider of this match, at most 2 on their way to one rider | secure |

LOW, left as it is: the run happens on the phone, so a changed app can claim points, distance and charges within the rough limits, never report `out`, and
ignore attacks. Nothing of it counts for a highscore.

## Runner online (2026-12-24)

| Input | Checked | Verdict |
|---|---|---|
| `move` | time, number, epoch, one lane at most; a time in the future counts as now | secure |
| `hit`, `slip`, `coins`, `take` | the object is there and roughly where the runner is, each counts once; at most 60 ids in a frame | secure |
| `push`, `use` | pause, reach and the held item are the server's | secure |

LOW, left as it is: a changed app can never report a crash and claim coins up to 24 m away. The 5 minutes limit the match, nothing counts for a highscore.

Also seen, older than the live games: comments in `SecurityConfig` explain why `/chefdev.html` and some dispatcher types are open.
Listed because every opening that needs a comment should be looked at once by the owner.

## Street race, Blackjack, Fire & Water (2026-12-26)

Read in the same way; each has a hostile-frame test (6,000 frames). Game frames never name who acts or for which team: the seat and its team come from the connection.

| Severity | Where | What | State |
|---|---|---|---|
| MEDIUM | Street race `drive` | Every frame allowed 5 m extra, so many small steps added up to any speed; a silent phone could never lose its last life | Fixed, `LiveRacerTest` |
| LOW | Blackjack `bet` | Every change of a bet sent the whole table to everybody | Fixed: only to the own phone, `LiveBlackjackTest` |
| LOW | Fire & Water takeover | Whoever took over a seat inherited the wish to give up of the player before | Fixed, `LiveElementsTest` |
| MEDIUM | Street race `drive` | Every frame could go back up to 5 m, so a changed app could stay in place for ever: a race with a line would never end | Fixed, `LiveRacerTest` |
| MEDIUM | Blackjack `onArrive` | Every return after a lost connection gave the whole time for a move again: coming back every few seconds held up the table | Fixed: only after a long loss, `LiveBlackjackTest` |
| LOW | Fire & Water `door` | A figure stayed "in the door" while it walked on, and could hold a button for the others at the same time | Fixed, `LiveElementsTest` |
| LOW | Salt! | With all apps open and nobody playing it never ended and kept one of the 30 places | Fixed: aborted after 10 minutes, `LiveSaltTest` |
| LOW | Blackjack takeover | Somebody who takes a computer's seat, leaves and takes it again gives the table new time every time | Open: the host can kick them |
| LOW | Fire & Water race | Two teams that finish within the same 50 ms: the first team always won | Fixed: the one with more stars, `LiveElementsTest` |
| LOW | Street race, Fire & Water | The own car or figure is the phone's: a changed app can leave out own crashes and deaths, or walk through walls at 25 fields a second | Accepted: no highscores |

Fire & Water: gems, levers and doors have to be reachable from the last place and belong to the own element; frames of the other team's world can't be sent at all. Skipping levels gives no lead in a race.

**Look in the lobby (`setLook`) and the level files (2026-12-26), nothing found.** The frame has no `userId`: the member comes from the connection. Two whole numbers from 0 to 99 or nothing, everything else is `BAD_MESSAGE`; nothing is stored in the database. Only members of the lobby see it, and it counts against the limit of lobby frames. The 20 levels are files of the server: no name or path comes from a client, an app only chooses from the settings `levels` and `difficulty`. `ElementsLevelsTest` reads every file, so a broken one fails there and not in a match.

`scripts/docker-test/stacked-cards` deals fixed Blackjack cards. It is outside `src`, so the image from `./Dockerfile` can't contain it; its own image must never go to beta or production.
