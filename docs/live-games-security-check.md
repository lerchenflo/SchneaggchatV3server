# Live games: security check (2026-12-23)

Scope: everything new under `/gamews` and `games/live`, Jass included (`live-jass`). Read against the rules of the skills
`spring-endpoint-security-check` and `security-review`; the frames were also attacked with wrong values (`LiveHostileInputTest`,
`LiveSchneaggguessTest`, `LiveJassTest`: 6,000 frames per game, 20,000 lobby frames).

## Fixed

| Severity | Where | What | Test |
|---|---|---|---|
| HIGH | `FrameFields.double` | One player could end the match of everybody: a number with hundreds of digits in `steer` (Schneagg.io) or `guess` (Schneaggguess) threw an exception inside the game | `LiveHostileInputTest`, `LiveSchneaggguessTest` |

## Route

| Route | Caller comes from | Targets checked | Verdict |
|---|---|---|---|
| `/gamews` | access token in the header at the handshake (`anyRequest().authenticated()`, `JwtAuthFilter`) | `lobbyId`: `LobbyRules`; `userId` of invite, kick, team: friend, member, host; game frames: only the own seat | secure, open points below |

No frame carries the id of the person who acts. An ended login or deleted device closes the socket within a minute.

## Open: for a decision

| Severity | Where | What | Suggestion |
|---|---|---|---|
| MEDIUM | `LobbyRules` | Blocking somebody has no effect here: a blocked person sees and joins the PUBLIC lobbies of the one who blocked them. Notifications about public events do respect a block | Hide the lobby and refuse the join when host and user have a BLOCKED friendship |
| MEDIUM | `LobbyMapper`, lobby state | Every member, strangers in a PUBLIC lobby too, gets the user ids of the people who are invited | Send invites only to the host and the invited person |
| MEDIUM | Undercover clues | Free text between strangers in PUBLIC lobbies, no report or filter | Undercover only for FRIENDS and PRIVATE (already on the question list) |
| LOW | `LobbyRules` | Setting a lobby to PRIVATE keeps the strangers who are inside | Fine as it is, the host can kick |
| LOW | invites | An invite from a notification stays valid for 10 minutes, also when the friendship ends in between; the lobby list uses friends up to an hour old. Joining and inviting read them fresh | Leave |
| LOW | `joinLobby` | `LOBBY_NOT_FOUND` and `NOT_ALLOWED` differ, so a person with a lobby id learns that the lobby exists. Ids can't be guessed in practice | Leave |
| LOW | access token | A socket outlives its token (at most one hour, longer during a match); the login itself is checked every minute | Leave |
| LOW | lobby state | Goes to all up to 50 members after every lobby frame. The frame limit (30 a second, a lobby frame costs 3) allows 10 of them a second per person | Leave, watch in the load test |
| LOW | slow clients | Up to 256K characters wait per connection before it is closed, times 500 connections in the worst case | Leave |
| LOW | rate limit | Without Redis the HTTP limits let everything through, the handshake too (as for every other route). The limits of the socket itself don't need Redis | Leave |
| LOW | cheating | Odd One Out sends the odd tile, and a spectator can tell a player what is on the open boards. Hidden hands, words, roles and photo positions go only to their owner or come after the round | Leave |

Also seen, older than the live games: comments in `SecurityConfig` explain why `/chefdev.html` and some dispatcher types are open.
Listed because every opening that needs a comment should be looked at once by the owner.
