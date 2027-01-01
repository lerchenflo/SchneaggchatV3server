# Live games: game socket, lobbies and Schneagg.io (server)

Status 2026-12-23: **built** since then, on branch `live-bots`, are Tarock ([live-tarock-frames.md](live-tarock-frames.md)), Swipe ([live-swipe-frames.md](live-swipe-frames.md)), computer players in most games and the levels of the Jass ones. Before (branch `live-games-server`): **built** are the socket, the lobby layer and the engine (steps 1 to 3), Schneaggguess live (points and duel), Tic Tac Toe and Four in a Row online (frames in [live-turn-games-frames.md](live-turn-games-frames.md)), Odd One Out online ([live-odd-one-out-frames.md](live-odd-one-out-frames.md)), Yatzi online ([live-yatzi-frames.md](live-yatzi-frames.md)), Undercover online ([live-undercover-frames.md](live-undercover-frames.md)), the Wordle race ([live-wordle-frames.md](live-wordle-frames.md)), the Blockfall battle ([live-blockfall-frames.md](live-blockfall-frames.md)) and Jass ([LIVE_JASS_PLAN.md](done/LIVE_JASS_PLAN.md), [live-jass-frames.md](live-jass-frames.md)). Schneagg.io with everything of night 1 (section 7 and 8, steps 4 to 6). **Open:** its night 2 (step 7). Where the code differs from this plan, the list below counts.

Changes while building:

- Members per lobby: 50 (was 16), because Schneaggguess live has 50 seats.
- Every frame a client sends counts for one limit of 30 per second; a lobby frame counts like 3.
- The friend list is read again before every `joinLobby` and `invite`, so an ended friendship gives no rights. New friends show after the next reconnect or after such a frame.
- The same friend can be invited again by the same user after 10 s at the earliest, also from another lobby (`ALREADY_INVITED`).
- New frame `rematch` (player, phase ENDED) and `LobbyState.rematch: [userId]`, for every live game: when all connected players sent it and there are enough of them, the lobby goes to STARTING with the same settings, seats and teams. A player who lost the connection is waited for 5 s, then the rematch starts without them.
- `welcome.lobbyId`: the lobby the user is still a member of. Open invites are sent again after `welcome`.
- Every player gone for 60 s: the match ends with `MATCH_ABORTED` and the lobby is back in phase LOBBY (not closed).
- `NotificationService` is one more dependency (D4), for the invites below.
- **Invites reach every friend** (user 2026-12-23, replaces "no push" of D8). A friend in the live games area gets the `invite` frame as before, valid 60 s. Everybody else gets a notification, valid 10 minutes: chat socket `gameinvite` for connected devices, push `game_invite` for the others, both with `lobbyId`, `gameId`, `inviterId`, `inviterName`, `message`, `expiresAt`. `welcome` is followed by the open invites, so the friend finds it on arrival. `NOT_ONLINE` is gone.
- `invite` takes an optional `message` (at most 100 characters; line breaks and control characters become spaces, "" = none); the `invite` frame carries it. It is never logged.
- Notifications: one per inviter and friend in 2 minutes (`ALREADY_INVITED`), 20 per inviter and hour (`TOO_MANY_INVITES`), across lobbies.
- Tests: `scripts/docker-test/run.sh live` (`live_test.py`, `live_client.py`) instead of sections in `api_test.py` and `e2e.py`.
- **Ended devices and logouts** (decided by the night run's organizer 2026-12-23, for the user to confirm): every 60 s one read checks whether the device sessions of all game sockets still exist (`LiveSessions`; without a session id: the user). Gone: close 4004, also during a match. On a database error nobody is closed. This adds `RefreshTokenRepository` and `UserRepository` (read only) to the dependencies of D4; still nothing outside `games/live` imports from it. The 60 minutes of section 3 stay as well.
- A round that ends early because everybody is done (Schneaggguess, Odd One Out, Wordle, the vote in Undercover) waits up to 10 s for a player who just lost the connection, never longer than its normal time. Nobody waits for a player who left the lobby.
- `lobbies.joinAs` is `PLAYER` for somebody who left the running match and still plays in it, `SPECTATOR` once they are out for good (duel: eliminated, Yatzi: skipped, Undercover: out). They get their seat back in both cases, for the next match.
- **Schneaggguess round time (2026-12-24).** `roundSeconds`: `"10"`, `"20"`, `"30"` (default, was `"60"`), `"60"`, `"90"`, `"120"`. The break after a round is 12 s, after rounds of 10 and 20 s only 6 s (`roundEnd.nextAt`); the next round starts at once when everybody sends `continue`.
- **Schneaggguess live pins** (setting `livePins`, BOOL, default true): a player sends `pin { round, lat, long }` while choosing a place. Spectators and players who are out get `pin { round, userId, lat, long }`, at most one per player every 200 ms, the newest place wins; `snapshot.pins: [{ userId, lat, long }]` for those who come later. Whoever still plays never gets one, also not after the own guess. A pin that comes too late or with the setting off is ignored without an error.
- **`GET /games/live/overview`** (login token) -> `{ playersOnline, openLobbies, runningMatches }`: connected people in a lobby or match, lobbies the user may see and whose match has not started, all matches of the server.
- **Schneagg.io frames** (7.3): everybody gets a `snapshot` right after `roundStart`, it has the homes. `snapshot` also has `regionOwners: [[regionId, team]]`. In `tick` and in `feed` a field without news is missing, not null. `matchEnd` comes 2 s after `roundEnd`. `hillFactor` is 1 (slower hills are not built).
- **Out players, bot takeover, votes (2026-12-24).** Contract in [live-lobby-rules-plan.md](done/live-lobby-rules-plan.md): `chat.outOnly`, `respawn` = `BOT` with the feed event `BOT_TAKEN`, `firstRoundTrumpOnly` in Jass, `voteKick` with `LobbyState.kickVotes` and `kickVoteEnded`.
- **Party (2026-12-25).** Five random games in a row in one lobby, section 5.9. Feature `party` in `welcome.features` and in the app's `hello.features`, game `PARTY_LIVE`, `lobby.party`.
- **Street race, Blackjack, Fire & Water (2026-12-26).** `RACER_LIVE` ([frames](live-racer-frames.md)), `BLACKJACK_LIVE` ([frames](live-blackjack-frames.md)), `ELEMENTS_LIVE` ([frames](live-elements-frames.md)).
- **Stadt-Land-Fluss (2026-12-27).** `CATEGORIES_LIVE` ([frames](live-categories-frames.md)). `LiveGameContext.keptForNextMatch`: what a game remembers for its next match in the same lobby.
- **Look in the lobby (2026-12-26).** Feature `look` in `welcome.features`, client frame `setLook`, `look` of every member. General, so far only the street race starts with it.
- **Joining a running match (2026-12-24).** Contract in [join-running-game-plan.md](done/join-running-game-plan.md): feature `joinMatch`, client frame `joinMatch`, setting `joinRunning`, `lobby.canJoin` and `lobby.waitsToJoin`. A viewer takes over a computer player, or plays the rematch.
- **Clock and positions (2026-12-23).** `welcome.features: [String]` lists what goes beyond the first version: `time`, `steerPosition`, `boomGridSize`. An app does the same in `hello.features` (optional, at most 50 short texts), so far only `boomGridSize`. Client frame `time { id }` is answered with `time { id, serverTime }`.
- `steer` takes optional `x` and `y` (tile units, both or none): where the app has its own snail. The server's snail then follows these positions instead of driving by itself. It never gets faster, enters every tile on the way and stays out of rocks. Reports more than 5 tiles apart, an app more than 500 ms behind or one that stands still: the server drives on by `angle`, until a report is ahead of its snail and near it. All numbers: `IoTuning`.
- **Computer players (2026-12-23).** Setting `botCount`, CHOICE `"0"` to `"<maxPlayers - 1>"`, resets ready, default `"0"`, Schneagg.io `"3"` (replaces `fillWithBots`). In Schneagg.io, Tic Tac Toe, Four in a Row, Stack Tower, Odd One Out, Wordle, Yatzi, Boom Grid, Schneaggguess, chess, Blockfall, Swipe and Schneaggo. Jass, Tarock and Maze keep their own setting; Undercover, Who wrote it? and Salt! have none.
  - They take free seats behind the people. `lobby.botCount` is how many really play along now, `lobby.minPlayers` how many people are needed with the current settings (all games).
  - Their `userId` is 22 zeros and the number in hex, from 1 (`BotIds`): `000000000000000000000001`. It stands wherever the game has user ids, never in `members`. In Schneagg.io, Jass, Tarock and Maze a bot has `userId` null.
  - Schneagg.io with teams: all teams the same size with at most the wanted number of bots, more only when the people alone don't fill the teams evenly.
  - They play through the same input as people (`BotPlayer`), know only what their seat may know, make mistakes and take their time. Only in Schneaggguess they are told the place and miss it by a random share of the region's size, always inside its outline (`GuessBot`).
  - They send `continue` themselves; only people are asked for a rematch. With bots nothing goes to a highscore board.
- `steer` of a dead or stood-in snail does nothing and is no error. A round starts 3 s after `roundStart`.
- Schneagg.io writes no wins for now (user 2026-12-23: online wins count on no board yet), so `countsForHighscore` is always false; D13, D14 and 8.10 wait.
- All people gone: bots steer on, after 60 s the lobby ends the match (`MATCH_ABORTED`) as in every game.
- The host kicks nobody alone while the match runs (`WRONG_PHASE`), so nobody wins by kicking. Then only a vote can.

Source: client notes `SchneaggchatV3/plans/game-session-lobby-plan.md` and `SchneaggchatV3/plans/schneagg-io-game-plan.md` (both untracked drafts written without project context). This plan replaces their server parts; the client agent rewrites both drafts from the contract here.

---

## 1. Decisions (user 2026-12-06)

| # | Topic | Decision |
|---|---|---|
| D1 | Game logic | **Server-authoritative.** The server runs Schneagg.io (movement, trails, claims, kills, zone, bots, scores). Clients send steering and draw. |
| D2 | Map | The **server generates the map and sends it once** per round. No shared Kotlin module across the two repos; the client only gets tuning constants to predict its own snail. |
| D3 | Code location | Own sub-package `games/live/`. Own socket endpoint `/gamews` registered by its own config class: `WebSocketConfig.kt` and the chat socket stay untouched. |
| D4 | Dependencies | Only: the user id from the handshake (Spring Security checks the token, no import), `FriendsLookupService.getFriends`, `GamesService` (new method to write wins), `util.AppLogger` / `util.Json`. No new collection, nothing outside `games/live` imports from it. |
| D5 | Second socket | The client opens it when the user enters the live game screen and closes it when they leave the live game area. "Online" = connected to `/gamews`. |
| D6 | Online list | Friends on the game screen by id, plus a **total count of all users** on the game screen. |
| D7 | Visibility | Lobby is `PUBLIC`, `FRIENDS` (host's friends) or `PRIVATE` (invite only). |
| D8 | Invites | **Every member** may invite **their own friends** who are on the game screen. Live only, expire after 60 s, **no push**. |
| D9 | Host leaves | Host role passes to the longest-joined member; the lobby stays. |
| D10 | Spectators | Anyone allowed to see a lobby may join a running one as spectator. After the match, spectators take free seats. |
| D11 | Ready | All humans ready to start, **no force start**; host kicks stragglers. Ready resets on game change and on settings marked `resetsReady`. 3 s countdown, cancelled when a player leaves, un-readies or the host cancels. |
| D12 | Night scope | Two nights (section 10). |
| D13 | Highscore | Board `SCHNEAGG_IO` counts **wins, summed** (like Tic Tac Toe). Written by the server only; `/games/upsert` and `/upsertbatch` refuse it. **Counts for the global ranking.** |
| D14 | Bot farming | Wins are written only if **at least 2 humans** played and **at least one human lost** (Solo: at least 2 humans). |
| D15 | Disconnect in a round | A bot steers the snail until the owner returns; the owner can come back any time in the round; their result counts. |
| D16 | Drop-in | Spectators may **take over a living bot** (not a stand-in bot of a disconnected player). Lobby setting `dropIn`, **default on**. |
| D17 | Fog of war | **No fog on the server.** Everyone gets the full state; the client zooms in or out by terrain. Cheating by reading the full state is an accepted risk. The lantern extra becomes a client zoom-out; the server only tracks its timer. |
| D18 | Chat integration | **None for now.** No result card, no start from a chat, neither server nor client. The game first ships on its own to see whether people play it (section 14). |

Decided by the plan (no user question needed, flag if wrong):

- Text frames with JSON (Jackson), one `type` field per frame. Game frames carry an opaque `payload` the lobby layer does not read.
- Tick rate 15 per second. One shared broadcast per tick (no per-player filtering, D17).
- Lobby state is always sent **whole** with a `version` counter, never as a delta.
- Game suggestions: members suggest, the host accepts by setting the game. Protocol is in place; with one live game in v1 the client may hide it.
- Lobby chat: none in v1.
- The existing single-device games (Tower Stack and the rest) stay as they are.
- Telemetry goes into one `AppLogger.info` line per match (tag `live_game_telemetry`), no collection.
- A user has one game connection: a new one replaces the old one (close code 4000) and keeps the lobby membership.
- Best of 3 uses a new map seed every round.

---

## 2. Package layout (`com.lerchenflo.schneaggchatv3server.games.live`)

```
games/live/
  LiveGameSocketConfig.kt     WebSocketConfigurer, registers "/gamews" (own class, own @Configuration)
  LiveGameSocketHandler.kt    connect, hello, parse, frame limits, rate limit, route to LobbyManager
  LiveConnections.kt          userId -> connection, send helpers, keepalive, online list + total count
  LiveFriends.kt              the only caller of FriendsLookupService; friend set cached per connection
  LiveResults.kt              the only caller of GamesService; writes wins on its own executor
  LiveLimits.kt               all limits and timings as constants
  lobby/
    LobbyManager.kt           lobbies by id, membership by user, list per user, invites, expiry sweeps
    Lobby.kt                  state + all mutations (guarded by the lobby's own lock)
    LobbyRules.kt             pure checks (who may see/join/act), unit-tested
  engine/
    LiveGameDefinition.kt     catalog entry + settings schema + normalizeSettings + createGame
    LiveGame.kt               running game interface (input, tick, catch-up, disconnect, results)
    LiveGameContext.kt        what a game may call: broadcast, send, promoteToPlayer, finish
    LiveGameScheduler.kt      tick executor
    SettingSpec.kt
  protocol/
    ClientFrame.kt            sealed, @JsonTypeInfo(property = "type")
    ServerFrame.kt            sealed
    ErrorCode.kt
  schneaggio/
    SchneaggIoDefinition.kt   catalog, schema, presets (zone OFF -> Classic defaults)
    SchneaggIoGame.kt         LiveGame implementation, round/match state machine
    IoTuning.kt               speeds, timings, points, sizes (sent to the client in roundStart)
    map/                      MapGenerator, SliceTemplate, Regions, MapEncoding
    sim/                      Movement, Trails, Claim (flood fill), Zone, Respawn, Scoring, Extras
    bot/BotBrain.kt
    protocol/IoFrames.kt      game payloads
```

Files outside `games/live` that change: `games/model/Game.kt` (new entry + flag), `games/GamesService.kt` (refusal + `recordServerWins`), test scripts (section 9). Nothing else.

Mappers go into `*Mapper.kt` files (house rule).

---

## 3. Connection

- **Endpoint** `GET /gamews` (WebSocket). The handshake passes `JwtAuthFilter` like `/ws`: missing or dead token = 401 before the handler. The handler reads the user id from `session.principal.name` (Spring sets it from the authenticated request). If that turns out empty in step 2, a `HandshakeInterceptor` copies the id from `SecurityContextHolder` into the session attributes (still no import from `core`).
- **Hello:** the client sends `hello` first. Wrong protocol: close 4001 ("update app"). No hello within 10 s: close 4002. Other frames before hello are ignored.
- **One connection per user:** a new connection closes the old one with 4000 (4005 when that one never said `hello`) and takes over the lobby membership.
- **Keepalive:** ping every 15 s, close when no pong for 40 s (own scheduler, same idea as `SocketConnectionHandler.keepaliveSweep`).
- **Sends:** `ConcurrentWebSocketSessionDecorator`, send time limit 2 s, buffer 128 KB. A client that falls behind gets closed; in a round its snail gets a stand-in bot (D15).
- **Frame limits:** text frames up to 4 KB (`session.textMessageSizeLimit`), bigger: close 1009 by the container. Rate limit per connection: 30 frames/s, burst 60; excess frames are dropped with one `error RATE_LIMITED` per second; 5 s of continuous excess: close 4003.
- **Re-auth:** a connection older than 60 min is closed with 4004 while its user is not in a running round (client reconnects with a fresh token). Covers ended devices and logouts, since the game socket does not hear about them.
- **Logging:** client mistakes are WARN at most (rate-limited per connection), never ERROR. The API test fails on unexpected ERROR lines.
- **Close codes:** 4000 replaced, 4001 protocol mismatch, 4002 no hello, 4003 rate limit, 4004 re-auth, 4005 replaced before its `hello` (most likely an own attempt the phone gave up: just connect again), 1012 the server restarts (matches and lobbies are gone; connect again after a moment), 1013 the server is full, 4500 the app read too slowly or gave no pong.

---

## 4. Wire protocol: connection and lobby layer (protocol 1)

All frames are JSON objects with `type`. Ids are 24-hex strings. Times are epoch millis (`Long`) from the server clock; `welcome.serverTime` lets the client compute its offset. Any client frame may carry `ref` (string, max 32): the server echoes it in an `error` caused by that frame.

### 4.1 Client -> server

| type | fields | who | notes |
|---|---|---|---|
| `hello` | `protocol: Int` | anyone | must be first |
| `createLobby` | `gameId`, `visibility` | not in a lobby, or leaves the old one | creator becomes host, settings = game defaults |
| `joinLobby` | `lobbyId`, `asSpectator: Boolean = false` | see 5.2 | leaves a previous lobby first |
| `leaveLobby` | - | member | |
| `setVisibility` | `visibility` | host | |
| `setGame` | `gameId` | host, phase LOBBY | settings reset to defaults, ready reset, suggestions cleared |
| `setSettings` | `settings: {key: value}` | host, phase LOBBY | partial patch, validated by the game's schema, 1 to 40 entries |
| `setTeam` | `team: Int?` | self, if `teamAssignment = PICK` | null = no preference |
| `assignTeam` | `userId`, `team: Int?` | host | |
| `shuffleTeams` | - | host | |
| `setReady` | `ready: Boolean` | player | |
| `setLook` | `model: Int?`, `paint: Int?` | self, also spectators, phase LOBBY or ENDED | what the own car or the like looks like, each 0 to 99; both missing or null takes it back. Ready stays. Dropped by `setGame` and on leaving, stays for a rematch. Only servers with `look` in `welcome.features` know it |
| `setRole` | `role: PLAYER \| SPECTATOR` | self, phase LOBBY | PLAYER only with a free seat |
| `invite` | `userId` | member | own friend, on the game screen, not a member |
| `answerInvite` | `lobbyId`, `accept: Boolean` | invitee | accept = join (bypasses visibility) |
| `kick` | `userId` | host | kicked user can't rejoin this lobby; not in phase RUNNING |
| `voteKick` | `userId`, `vote: Boolean` | player | vote against a member, or take the own vote back |
| `joinMatch` | `join: Boolean` | viewer, or a player who is out | take over a computer player, or play the rematch; false takes a waiting join back |
| `suggestGame` | `gameId: String?` | member | null clears own suggestion |
| `chat` | `text` (1 to 200 characters, one line) | member, in every phase | everybody in the lobby gets `chat` with `lobbyId`, `userId`, `text`, `outOnly`; not stored |
| `start` | - | host, all humans ready | -> STARTING |
| `cancelStart` | - | host, phase STARTING | |
| `toLobby` | - | host, phase ENDED | otherwise automatic after 60 s |
| `game` | `payload: {...}` | member | routed to the running game (players and spectators) |

### 4.2 Server -> client

| type | fields | when |
|---|---|---|
| `welcome` | `protocol`, `userId`, `serverTime`, `games: [GameInfo]` | after hello |
| `online` | `friendIds: [String]`, `total: Int` | after welcome, then on change (batched, max every 2 s) |
| `lobbies` | `items: [LobbyListItem]` | after welcome, then on change (batched, max every 500 ms) |
| `lobby` | `LobbyState` | to all members on every change; to a (re)connecting member |
| `lobbyLeft` | `lobbyId`, `reason: LEFT \| KICKED \| CLOSED \| REPLACED` | you are no longer a member |
| `invite` | `lobbyId`, `gameId`, `fromUserId`, `expiresAt` | you got invited |
| `inviteGone` | `lobbyId` | invite expired, lobby closed or you joined |
| `game` | `lobbyId`, `payload: {...}` | game frames (section 7) |
| `error` | `code`, `message`, `ref?` | refused frame |

```
GameInfo        { gameId, minPlayers, maxPlayers, supportsTeams, settings: [SettingSpec] }
SettingSpec     { key, kind: CHOICE | BOOL, options: [String]?, default: String|Boolean, resetsReady: Boolean }
LobbyListItem   { lobbyId, gameId, hostId, visibility, phase, players: Int, maxPlayers: Int,
                  spectators: Int, joinAs: PLAYER | SPECTATOR | NONE, invited: Boolean }
LobbyState      { lobbyId, version: Long, gameId, visibility, hostId, phase, startsAt: Long?,
                  settings: {key: value}, members: [Member], maxPlayers: Int, botCount: Int,
                  invites: [Invite], suggestions: [{userId, gameId}], results: {...}?,
                  canJoin: [userId], waitsToJoin: [userId] }
Member          { userId, role: PLAYER | SPECTATOR, ready, team: Int?, connected, joinedAt, look: { model, paint }? }
Invite          { userId, invitedBy, expiresAt, declined: Boolean }
```

- `phase`: `LOBBY`, `STARTING` (countdown until `startsAt`), `RUNNING`, `ENDED` (`results` set, game-defined object, Schneagg.io: the `matchEnd` payload).
- `maxPlayers`: seats with the current settings (Jass: 4, 3 or 5), at most the `maxPlayers` of the game.
- `botCount`: bots the game would add with the current members and settings (Schneagg.io: fill rule 8.3), so the lobby can show "+2 bots".
- Names and pictures: the client resolves user ids through the existing `/users/lookup`.
- The client drops a `lobby` frame whose `version` is not newer than the last one it applied.

### 4.3 Error codes

`BAD_MESSAGE` (unparsable, unknown type, missing or wrong field), `RATE_LIMITED`, `UNKNOWN_GAME`, `LOBBY_NOT_FOUND`, `NOT_ALLOWED` (visibility, not invited), `KICKED`, `LOBBY_FULL` (members cap), `NOT_MEMBER`, `NOT_HOST`, `WRONG_PHASE`, `BAD_SETTINGS`, `NOT_ALL_READY`, `TOO_FEW_PLAYERS`, `TOO_MANY_PLAYERS`, `NO_FREE_SEAT`, `NOT_FRIENDS`, `ALREADY_MEMBER`, `ALREADY_INVITED`, `TOO_MANY_INVITES`, `INVITE_EXPIRED`, `SERVER_FULL` (lobby or running-game cap), plus game codes in section 7.4.

---

## 5. Lobby rules

### 5.1 Lifecycle

`LOBBY -> STARTING -> RUNNING -> ENDED -> LOBBY` (again and again); a lobby closes when its last member is gone.

- **STARTING:** 3 s countdown (`startsAt`). Settings, teams and roles are locked. Cancelled (back to LOBBY, ready stays) when the host sends `cancelStart`, a player leaves, un-readies or loses the connection.
- **RUNNING:** the game owns everything inside it. Members can leave; spectators can join.
- **ENDED:** `results` are shown. After `toLobby` or 60 s: LOBBY, ready reset, spectators take free seats in join order, members still disconnected are removed.

### 5.2 Visibility and joining

| | sees it in `lobbies` | may join |
|---|---|---|
| PUBLIC | everyone on the game screen | everyone |
| FRIENDS | friends of the **current** host | same |
| PRIVATE | members and holders of a valid invite | holders of a valid invite |

- Kicked users never see or join that lobby again.
- Phase LOBBY with a free seat: join as PLAYER (unless `asSpectator`). No free seat or any other phase: join as SPECTATOR. Seats = the game's `maxPlayers` (8); members cap 16.
- A valid invite allows joining whatever the visibility.
- Joining another lobby leaves the current one.

### 5.3 Host

- Host-only actions are marked in 4.1. The host can't kick themselves.
- Host leaves or is removed after the grace time: host passes to the member with the earliest `joinedAt`, preferring connected players. The running game is not affected.

### 5.4 Ready

- Only players have ready; spectators and bots don't. Start needs every human player ready and the game's own start check (player count, team fit).
- Reset for everyone on `setGame` and on any changed setting with `resetsReady`. `assignTeam`, `shuffleTeams` and `setTeam` reset the ready of the moved players.

### 5.5 Invites

- Any member invites a friend of their own (`NOT_FRIENDS` otherwise) who is not a member (`ALREADY_MEMBER`), not already invited (`ALREADY_INVITED`). Max 10 pending per lobby.
- Valid 60 s. Declined invites stay in the lobby state (`declined: true`) until they expire, so everyone who sees the invite sees who declined.
- `lobby.invites` differs per member (user 2026-12-24): a friend of the invited person, the sender, and whoever was invited to this lobby too (also after joining) see an invite. Everybody else gets nothing about it.

### 5.6 Disconnects

- Phase LOBBY/STARTING: the member stays 30 s with `connected: false` (a STARTING countdown is cancelled at once), then is removed.
- Phase RUNNING: the member stays until the match ends; the game gets `onDisconnect` (Schneagg.io: stand-in bot, D15).
- Reconnect: `welcome`, `online`, `lobbies`, then `lobby` and, when RUNNING, the game's catch-up frames.
- Every human in a running game disconnected for 60 s: the match is aborted, no results written, lobby closed.

### 5.7 Online list

- On hello the friend set is loaded once (`LiveFriends`) and kept for the connection. Friend changes show after the next reconnect.
- `online.friendIds` = the user's friends connected to `/gamews`; `total` = all users connected.

### 5.8 Limits (`LiveLimits`)

500 connections, 100 lobbies, 30 running games (`SERVER_FULL` beyond), 16 members, 10 pending invites, 50 items in `lobbies` (newest first, the user's own and invited lobbies always included).

### 5.9 Party

The host chooses the game `PARTY_LIVE` (2 to 8 people, no settings). The lobby stays the same one and plays 5 games that the server draws; whoever has the most wins at the end wins the party.

- **Frames:** `lobby.party` is null outside of a party, also before its first countdown: `{ number, total: 5, games: [gameId], winners: [[userId]], wins: { userId: n }, nextAt, winnerIds }`. `number` (from 1) is the game that starts, runs or has just ended, the last one of `games`. `winners` has one entry for every game that is over. `nextAt` is only set between two games, `winnerIds` only when the party is over. `lobby.gameId` and `lobby.settings` are those of the drawn game from STARTING to ENDED, in LOBBY it is `PARTY_LIVE`.
- **Draw:** right before each countdown, among the games that fit the people who are there and their apps. A game says in `partySettings(players)` with which settings it can be in a party; null: not with so many. No game twice; when too few fit, never twice in a row.
- **Wins:** every person in the `winnerIds` a game gives to `context.finish` gets one, a computer player's counts for nobody. A game that breaks off counts without a winner, and the next one begins at once. After 10 minutes every game of a party is broken off like that, for the case that nobody plays on.
- **Between two games** (ENDED): `rematch` = "next game". The countdown (6 s) begins when everybody there has sent it, at the latest at `nextAt` (20 s). It can't be cancelled (`cancelStart` and `setReady`: `WRONG_PHASE`) and goes on when somebody leaves; the game gets the settings for those who are left, or another one is drawn. Whoever joins between two games gets a seat, whoever joins later watches until the next one. Whoever is not connected when the game starts watches it.
- **End:** after 5 games, or when fewer than two people are left for the next one. Whoever has left can't win any more, but keeps the wins for coming back before the end. `rematch` then starts a new party, `toLobby` (also between two games) opens the lobby again with `PARTY_LIVE`.
- **Old apps:** without the feature an app doesn't get the game in `welcome.games`, doesn't see party lobbies, gets `LOBBY_FULL` when joining and `UNKNOWN_GAME` when choosing it. A lobby with such an app in it can't change to a party (`NOT_ALLOWED`).

---

## 6. Game engine interface

```kotlin
interface LiveGameDefinition {
    val gameId: String                 // equals the Game enum name when it has a highscore board
    val minPlayers: Int                // humans
    val maxPlayers: Int
    val supportsTeams: Boolean
    val settings: List<SettingSpec>
    fun normalize(current: Map<String, Any>, patch: Map<String, Any>): Map<String, Any> // BAD_SETTINGS on invalid; an option that is not offered is left out when the patch has others
    fun botCount(players: List<LobbyPlayer>, settings: Map<String, Any>): Int
    fun startCheck(players: List<LobbyPlayer>, settings: Map<String, Any>): ErrorCode?
    fun create(ctx: LiveGameContext, players: List<LobbyPlayer>, settings: Map<String, Any>, seed: Long): LiveGame
}

interface LiveGame {
    val tickMillis: Long?                               // null = no tick loop
    fun onInput(userId: ObjectId, isPlayer: Boolean, payload: JsonNode)  // game errors via ctx.sendError
    fun tick(nowMillis: Long)
    fun onDisconnect(userId: ObjectId)
    fun onReconnect(userId: ObjectId)                   // sends catch-up frames to that user
    fun onSpectatorJoined(userId: ObjectId)             // sends catch-up frames
}

interface LiveGameContext {
    fun broadcast(payload: Any)                         // serialized once, sent to all connected members
    fun send(userId: ObjectId, payload: Any)
    fun sendError(userId: ObjectId, code: String, ref: String?)
    fun promoteToPlayer(userId: ObjectId)               // drop-in: SPECTATOR -> PLAYER
    fun finish(matchEnd, scores = emptyList())          // sends matchEnd -> ENDED; LiveResults writes the scores
}

data class GameResults(val summary: Any, val winners: List<ObjectId>, val countsForHighscore: Boolean)
```

- **Threading:** each lobby has its own lock. Inbound frames take it on the Tomcat thread; ticks take it on `LiveGameScheduler` (2 daemon threads, fixed rate per game). Steering only stores the latest angle; the tick applies it. Friend loading runs at hello, highscore writes on `LiveResults`' own single thread, never on a tick thread. Executors stop in `@PreDestroy`.
- **Tick cost:** one serialization per tick, sent to every member; a slow member never blocks others (send limits, section 3).
- A game exception in `tick` or `onInput`: AppLogger.error once, match aborted, lobby back to LOBBY with no results (a broken game must not loop errors 15 times per second).

---

## 7. Schneagg.io: settings and wire protocol

### 7.1 Settings (`gameId = "SCHNEAGG_IO"`, 1-8 humans, teams)

| key | kind | options | default | resetsReady | night |
|---|---|---|---|---|---|
| `mode` | CHOICE | `TEAMS`, `SOLO` | `TEAMS` | yes | 1 |
| `teamCount` | CHOICE | `AUTO`, `2`, `3`, `4` | `AUTO` | yes | 1 |
| `teamAssignment` | CHOICE | `RANDOM`, `PICK` | `RANDOM` | yes | 1 |
| `zone` | CHOICE | `SHRINK_AND_STOP`, `CLOSE_COMPLETELY`, `OFF` | `SHRINK_AND_STOP` | yes | 1 |
| `roundLength` | CHOICE | `120`, `180`, `240`, `300` (seconds) | `180` | no | 1 |
| `respawn` | CHOICE | `OFF`, `FREE`, `BOT` | `OFF` | no | 1 |
| `mapSize` | CHOICE | `AUTO`, `SMALL`, `LARGE` | `AUTO` | yes | 1 |
| `botLevel` | CHOICE | `EASY`, `MEDIUM` (bots of all skills, mixed), `HARD`: also for the one that drives for somebody who is away | `MEDIUM` | yes | 1 |
| `botCount` | CHOICE | `0` to one less than the seats | `3` | yes | 1 |
| `bestOf` | CHOICE | `1`, `3` | `1` | no | built |
| `extras` | BOOL | | `true` | no | built |
| `dropIn` | BOOL | | `true` | no | 2 |
| `theme` | CHOICE | `RANDOM` (more themes later) | `RANDOM` | yes | 2 |

- Night-2 settings are not in the catalog until night 2 (the client renders the catalog, so no client update is needed when they appear).
- Preset: a patch that sets `zone` to `OFF` also sets `respawn = FREE` and `roundLength = 300` unless the same patch sets them; leaving `OFF` sets `respawn = OFF` and `roundLength = 180` the same way.
- `mapSize`: AUTO 1.0, SMALL 0.8, LARGE 1.25 (`sizeModifier`, shown in `roundStart`).
- `teamCount AUTO` = 2 teams. TEAMS mode caps: 2 teams up to 4 each, 3 or 4 teams up to 2 each.

### 7.2 Game frames, client -> server (`game.payload`)

| `t` | fields | who | notes |
|---|---|---|---|
| `steer` | `angle: Double`, `x: Double?`, `y: Double?` | player | target heading in radians, 0 = +x (east), pi/2 = +y (south, screen down). Send on change, with a position also every 50 to 100 ms, max 20/s. |
| `useExtra` | - | player | BOOST or LANTERN; nothing to use = `NO_EXTRA`; EXTRA_LIFE works by itself |
| `takeOver` | `slot: Int` | spectator | night 2, drop-in (D16) |
| `sizeVote` | `vote: TOO_SMALL \| JUST_RIGHT \| TOO_BIG` | player | night 2, phase ENDED, one per user |

### 7.3 Game frames, server -> client

```
roundStart {
  t: "roundStart", round: Int, roundsToWin: Int, roundsWon: [[team, won]], startsAt: Long, protectionUntil: Long, endsAt: Long,
  map: { size: Int, radius: Double, sizeModifier: Double, theme: String,
         tiles: String,          // size*size chars, row-major, index = y*size + x (legend 8.1)
         regionIds: String,      // base64, one byte per tile, 255 = none
         regions: [{ id, type, ring: OUTER|MIDDLE|CENTER, slice: Int?, points }] },
  slots: [Slot], teams: Int,
  zone: [{ startAt, endAt, fromRadius, toRadius }],   // empty when zone OFF
  tuning: { tickMillis, speed, turnRate, boostFactor, hillFactor, protectionMs, respawnMs }
}
Slot { slot: Int, userId: String?, bot: Boolean, standIn: Boolean, team: Int, shade: Int, slice: Int }
snapshot {   // after roundStart for a (re)joining user, and for spectators joining a running round
  t: "snapshot", tick: Long, owners: [[ownerSlot, startIndex, length]], frozenRadius: Double?,
  trails: [[slot, idx, idx, ...]], snails: [SnailRow], scores: [[slot, points, kills]],
  pickups: [Pickup], held: [{ slot, type, expiresAt }], effects: [{ slot, type, until }], dead: [[slot, respawnAt?]]
}
tick {
  t: "tick", tick: Long,
  snails: [SnailRow],                         // every living snail, every tick
  trailAdd: [[slot, idx, ...]], trailClear: [slot],
  own: [[ownerSlot, startIndex, length]],     // run-length ownership changes, ownerSlot -1 = neutral
  scores: [[slot, points, kills]]?,           // only when changed
  regionOwners: [[regionId, team]]?,          // only when changed, team -1 = none
  pickups: [Pickup]?, held: [{ slot, type, expiresAt }]?, effects: [{ slot, type, until }]?,  // whole list, only when changed
  slots: [Slot]?,                             // only when control changed (stand-in, return, drop-in)
  feed: [FeedEvent]
}
SnailRow   [slot, x, y, angle, flags]          // x/y tile units (2 decimals), flags bit0 protected, bit1 boosted
Pickup     { id, type: EXTRA_LIFE|BOOST|LANTERN, idx, expiresAt }
FeedEvent  { e: TRAIL_CUT|ENCLOSED|SELF_CRASH|ZONE_DEATH|ZONE_WARNING|ZONE_PHASE|REGION_TAKEN|TEAM_OUT|NEW_HOME|BOT_TAKEN|
                EXTRA_SAVED|RESPAWN|DROP_IN, slot?, by?, team?, regionId?, phase? }
roundEnd { t: "roundEnd", round, winnerTeam: Int?, reason: LAST_TEAM|TIMER|ABORTED,
           results: [{ slot, userId?, team: Int? (null in SOLO), points, kills, landTiles }], teamResults: [{ team, score, alive, roundsWon }],
           nextAt: Long? }              // when the next round is made; null after the last one
matchEnd { t: "matchEnd", winnerTeam: Int?, countsForHighscore: Boolean, results: [...], teamResults: [...] }
```

- Team colors and shades are drawn by the client from `team` and `shade`.
- The client predicts only its own snail with `tuning`; others are interpolated between ticks.
- `matchEnd` is also the lobby's `results` in phase ENDED.
- **Best of 3:** 5 s after a round the next one comes with a new map; slots and teams stay, everything else starts fresh. A draw counts for nobody. After 5 rounds the most rounds win, equal ones draw. `scores` and `roundEnd.results` are those of the round, `matchEnd` adds up points and kills of all rounds, its `landTiles` are those of the last one. Who comes back during the break gets `roundStart`, `snapshot` and `roundEnd` of the round that ended.

### 7.4 Game error codes

`NOT_PLAYER`, `NOT_SPECTATOR`, `NOT_RUNNING`, `NO_EXTRA`, `DROP_IN_OFF`, `NOT_A_BOT` (also a stand-in), `SLOT_DEAD`, `ALREADY_VOTED`.

---

## 8. Schneagg.io: rules the server implements

All numbers live in `IoTuning` and are starting values for playtests.

### 8.1 Map

- Square grid `size = 2*ceil(R)+3`, playable tiles inside the circle of radius `R = sqrt(slots * 1500 * sizeModifier / pi)`; bots count as slots.
- Tile legend: `.` VOID, `g` GRASS, `m` MOUNTAIN (blocks), `w` WATER (blocks), `f` FOREST, `h` HILL, `e` FIELD, `H` HOUSE, `L` LANDMARK.
- **Slices:** one per slot, plus a shared center disk (`r < 0.3R`). One slice template is generated in polar coordinates (angle within the slice, radius) from the seed; every tile reads the template at its own polar position, so all slices are rotations of one. Every second slice is mirrored. Rasterization on a square grid differs by a few tiles; that is accepted.
- **Rings and regions** (regions are polar cells, Catan-style): outer ring `0.75R-R` = HOME region at the spawn + 1 FIELD; middle ring `0.3R-0.75R` = FOREST, VILLAGE (houses inside), HILL, MOUNTAIN, one more FIELD; center = one CENTER region with the landmark. Same count of every type per slice; two high-value regions (VILLAGE, CENTER) never touch.
- **Path check:** from every spawn a BFS over passable tiles must reach the center; otherwise the template is regenerated with the next seed.
- Seeded and deterministic (unit test: same seed = same map).
- Themes: one default mix in night 1; `theme` with more values later.

### 8.2 Teams, slots, spawns

- Fill rule (`fillWithBots = true`): TEAMS: team size `max(2, ceil(humans / teams))`, every team filled to that size with bots; SOLO: at least 4 snails. `fillWithBots = false`: humans only, uneven teams allowed, at least 2 humans (SOLO) or every team not empty (TEAMS). Too many humans for the team caps: `TOO_MANY_PLAYERS`.
- `RANDOM` shuffles humans into teams; `PICK` uses `setTeam`/`assignTeam`, the rest is filled in.
- Teams get neighbouring slices. Each slot starts with a round home (radius 2.5) at `0.88R` on its slice's center line, heading to the center.

### 8.3 Movement and trails

- Continuous position in tile units, `speed` 5 tiles/s, heading turns toward the `steer` target by at most `turnRate` (2 pi/s). Blocking tile or VOID ahead: the snail slides along it (since 2026-12-23, before it stood still): only the longer one of dx and dy counts, x when equal, else only the other one, unstretched; both blocked: it only turns. The heading keeps following `steer`.
- Each time the head enters a new tile:
  - own team land and trail not empty -> **claim** (8.4);
  - outside team land -> tile joins the trail; a tile already in the own trail -> **SELF_CRASH**;
  - an enemy trail on that tile, or (2026-12-24) on the tile the head was already on -> that enemy dies (**TRAIL_CUT**, +1 kill). So driving over an enemy's head while outside kills the one with the trail; when both have one there, the one who was there first dies, both when they came in the same step. Teammate trails are harmless.
  - Land taken away under a snail that survives it (protected, extra life): its trail begins on the tile it stands on.
- Mutual cuts in the same tick: both die. Snails never collide with each other.
- First 5 s of a round: nobody can die (`protectionUntil`). Respawned snails are protected 2 s (they can still cut).
- Death: trail removed, held extra dropped (night 2), **land stays** with its owner.

### 8.4 Claim

Boundary = team land + the claimer's trail. Flood fill from VOID over all non-boundary tiles; every tile not reached plus the trail goes to the claimer, except blocking tiles and frozen tiles (8.5). Enemy trails inside the area stay. An enemy whose head is on one of these tiles dies at once (**ENCLOSED**, +1 kill for the claimer; user 2026-12-28), also on own land; not teammates, not protected snails, not somebody on land the claimer's team already had, and an extra life saves (`EXTRA_SAVED`). Then (2026-12-24) free tiles between a newly claimed tile and team land in the same row or column go to the claimer too, when the gap is at most 2 tiles wide (`SMALL_GAP_TILES`); obstacles, frozen tiles and enemy land are no gap, and nobody in a gap dies.

### 8.5 Zone

- `SHRINK_AND_STOP` with round length L: warning 10 s before each shrink; phase 1 `0.08L-0.25L` to `0.7R`, phase 2 `0.33L-0.5L` to `0.5R`, phase 3 `0.58L-0.75L` to `0.3R`, then it stops. `CLOSE_COMPLETELY`: plus phase 4 `0.83L-1.0L` to 0. The plan goes to the client in `roundStart.zone`.
- Head outside the zone: **ZONE_DEATH**. A trail stays when the zone moves over it (user 2026-12-27, before it was removed): it can still be closed, and only the tiles inside the zone become land.
- Land outside the zone is **frozen**: keeps its owner, can't change, still counts for points.
- **New home:** when a shrink phase ends, a team that still has a living or respawning member but no unfrozen land inside the zone gets a 5x5 home at `zoneRadius - 4` on its first slice's center line (nearest passable spot).
- `OFF` (Classic Territory): no zone, no frozen land.

### 8.6 Respawn

- `OFF`: dead until the round ends; a team is out (**TEAM_OUT**) when all its members are dead.
- `FREE`: back after 3 s on the own team's land inside the zone, on the tile farthest from enemy heads; no such land: a new home first (Classic: at the original spawn).

### 8.7 Scores and round end

- Every 10 s each region pays its owning team (more than 50% of its claimable tiles): OUTER 1, MIDDLE 2, VILLAGE +1, CENTER 5. The points go to the team member who owns most tiles in that region. A kill gives +1. Team score = sum of its players.
- End: one team left alive (zone on, respawn OFF) = **LAST_TEAM**; else at the timer: candidates are the alive teams (respawn OFF) or all teams (FREE), highest score wins, tie-break more land in the center ring, then more land; still equal = draw (`winnerTeam = null`).
- Best of 3 (night 2): first team to 2 round wins; 5 s scoreboard between rounds; new seed per round.

### 8.8 Bots

- One `BotBrain` per bot slot, seeded RNG: at home pick an excursion (out 4-10 tiles, sideways, back), return early when an enemy head is within 6 tiles of its trail, the trail is longer than 30 tiles or the next zone edge is near; steer around blocking tiles by looking 3 tiles ahead.
- **Stand-in (D15):** a disconnected player's slot gets the same brain (`standIn: true`) until the owner reconnects; then control goes back at once.
- **Drop-in (D16, night 2):** a spectator's `takeOver` on a living pure bot gives them the slot (land, team, points stay), `promoteToPlayer`, `DROP_IN` feed event.

### 8.9 Extras

As in the client draft section 4: one held at a time, expires 35 s after pickup, uncollected ones vanish after 60 s and come back 15 s later at the next spot of the slice (2 inside and 1 near its border per type, the same for every slice), picked up by driving over, dropped on death. EXTRA_LIFE: a cut or a loop around the snail costs the trail instead of the life. BOOST: `boostFactor` 1.6 for 5 s. LANTERN: effect for 10 s, the client zooms out (D17). Spawn spots once per slice (fields: EXTRA_LIFE, hills: BOOST, forests: LANTERN), a few on slice borders. When two reach one at once, the nearer one gets it. Bots take what they drive over and use a boost when somebody is about to cut them. Not built: HILL tiles at `hillFactor` 0.85.

### 8.10 Results and highscore

- `matchEnd` -> `ctx.finish`. Winners = every human of the winning team at the end: starters (also those whose snail was stood in) and drop-ins. Bots get nothing.
- `countsForHighscore` (D14): at least 2 humans in the match and at least one human not on the winning team (SOLO: at least 2 humans). Draws write nothing. Aborted matches write nothing.
- `LiveResults` calls `GamesService.recordServerWins(Game.SCHNEAGG_IO, winners)`: one `GameScore` per winner, `score = 1`, `timeMillis = 0`, difficulty MEDIUM. A failing write is logged (ERROR) and does not change what players see.

### 8.11 Telemetry (night 2)

At the end of the vote window (60 s after `matchEnd` or `toLobby`) one `AppLogger.info` line, tag `live_game_telemetry`, JSON with the fields of the client draft's `MatchTelemetry` (slots, radius, modifier, round length, zone mode, first contact, first elimination, alive at half time, end reason, land claimed before freeze, votes).

---

## 9. Highscore changes in `games/`

- `Game.SCHNEAGG_IO(higherScoreWins = true, lowerTimeWins = true, sumsWins = true, maxScore = 1, serverOnly = true)`; counts for the global ranking (D13).
- New flag `serverOnly`: `submitScore` and `submitBatchScores` refuse such a game with 400 ("results of SCHNEAGG_IO are recorded by the server").
- New `GamesService.recordServerWins(game, userIds)`: no client checks, one log entry per match.
- The client adds `SCHNEAGG_IO` to its highscore screens (board shows wins).

---

## 10. Build steps

Each step: `./gradlew compileKotlin`, then `scripts/docker-test/run.sh` (or the named part) green before the next. Night shift: multi-file steps in one go, no commits (user reviews in the morning).

**Night 1**

1. `games/`: `SCHNEAGG_IO`, `serverOnly`, refusal, `recordServerWins`; API test refusal lines. (`run.sh api`)
2. Socket base: config, handler, connections, hello/welcome, close codes, keepalive, frame + rate limits, `LiveFriends`, `online`. Verify the principal (section 3). (`run.sh unit`)
3. Lobby layer: `LobbyManager`, `Lobby`, `LobbyRules`, all frames of 4.1 except `game`, `lobbies`, invites, countdown, host pass, disconnect grace, limits, `LiveGameDefinition` + scheduler + `game` routing + `finish` + `LiveResults`. Unit tests for `LobbyRules` and lobby transitions.
4. Schneagg.io map: generator, slices, rings, regions, path check, encoding; unit tests (determinism, equal type counts per slice within a small tolerance, path to center, encoding round trip).
5. Schneagg.io core: night-1 settings, slots/teams/fill, movement, trails, cut/self-crash, claim, zone + frozen + new home, Classic, respawn, scoring, round end, single round, bots, stand-in, `roundStart`/`snapshot`/`tick`/`roundEnd`/`matchEnd`, highscore. Unit tests: claim, cut rules (team, protection, mutual), zone schedule, scoring, end conditions, D14.
6. Tests (section 11) + run the full `run.sh`. Write the night report into this plan's status line.

**Night 2**

7. Extras + hill speed, best of 3, drop-in, telemetry + `sizeVote`, night-2 settings in the catalog, tests extended. Full `run.sh`.
8. Docs: this plan's status, `Todo.md` follow-ups, `docs/domain-model.html` if it lists games, the `schneaggchatv3server` skill (architecture map) gets the `games/live` package.

---

## 11. Tests

- **Unit** (`./gradlew test`): sections 10.3-10.5, plus frame parsing: every client frame with missing / null / wrong-type fields gives `BAD_MESSAGE`, never an exception.
- **API test** (`api_test.py`): a `/gamews` section: hello, every inbound frame of 4.1 and 7.2 once accepted, then the wrong-value pass on socket frames (null, missing, wrong JSON type, too big, invalid id): each must answer `error BAD_MESSAGE` (or the frame limit close for too big), never an ERROR log line. Refusal matrix: every error code of 4.3 and 7.4 with the frame that triggers it, and the `/games/upsert` + `/upsertbatch` refusal for `SCHNEAGG_IO`.
- **End-to-end** (`e2e.py`): two friends connect, `online` shows each other, A creates a FRIENDS lobby, B sees it and joins, a third non-friend does not see it, invite + decline, ready, start, `roundStart` + `snapshot` + ticks arrive, `steer` changes the heading, B disconnects and gets a stand-in, B reconnects and gets `snapshot`, round ends, `matchEnd`, lobby ENDED, `toLobby`; the highscore board matches `matchEnd` (wins only when `countsForHighscore`).
- **Short rounds for tests:** property `schneaggchat.livegames.test-round-seconds` (unset in production), set by `run.sh` for its server container; overrides `roundLength` and scales the zone plan.

---

## 12. Open points

- For the user: Undercover shows clues written by players to strangers in public lobbies, and there is no report function. Allow it only for friends and private lobbies until there is one? (now: public allowed)

- Tuning numbers (`IoTuning`, map size, zone timing) come from playtests via telemetry.

---

### 12.1 Deploy list

Same app, container and database as today. Nothing has to be done in a certain order between server and app: the released app never opens
`/gamews`, the new one needs the new server.

1. **Proxy:** it must let WebSocket through on `/gamews` like on `/ws`, with an idle timeout above 15 s (the server pings that often). Check the config on the server, it is not in this repository.
2. **Env:** nothing new. Schneaggguess needs `MAPILLARY_TOKEN`, which is there already; without it the game lists no regions, the others still run.
3. **Database:** no migration, no new collection, no new index. Lobbies and matches are only in memory, so a restart ends running matches: update when nobody plays.
4. **New values old apps can meet:** `gameinvite` on the chat socket and the push `game_invite`. The released app shows nothing for them. `Game.SCHNEAGG_IO` is a new name in the scores, no result is written for it yet.
5. **Rollback:** the old server just has no `/gamews`. Only rows with `SCHNEAGG_IO` in `gamescores` would be a problem for it, and none are written.
6. **After the start:** no `live_` ERROR in the log. A `live_too_slow` WARN means that a client could not keep up and was disconnected.

### 12.2 Load test (2026-12-23, `scripts/docker-test/run.sh load`)

30 matches at once, as many as the server allows, for 3 minutes, on a container with 2 CPUs and 2 GB. That size is an assumption: the compose
files set no limit, and the size of the production machine is written down nowhere. Both runs have 10 Schneagg.io lobbies with 8 snails (5 with
8 players, 5 with 2 players and bots) and one Schneaggguess lobby with 50 players.

- **Run 1**, 161 players: also 19 lobbies of the other games, without Jass. Schneagg.io had no extras yet.
- **Run 2**, 155 players: also 10 Jass tables (5 with 4 players, 5 with one player and bots) and 9 lobbies of the other games. Schneagg.io with extras.

| | Run 1 | Run 2 |
|---|---|---|
| Processor (100% = one core) | 15% on average, 94% at most | 16% on average, 136% at most |
| Memory before and at the end | 715 and 734 MB | 748 and 763 MB |
| Java heap after a collection | 138 MB | 135 MB |
| Schneagg.io ticks (every 66 ms), lateness | median 0, 99% 7 ms, 99.9% 20 ms, worst 50 ms | median 0, 99% 9 ms, 99.9% 28 ms, worst 89 ms |
| Longest garbage collection pause | 99 ms | 89 ms |
| Data per player and second | Schneagg.io 6.7 KB, Schneaggguess 8.2 KB, Blockfall 4.3 KB, the others 2.3 to 2.9 KB | Schneagg.io 5.9 KB, Schneaggguess 6.8 KB, Blockfall 3.1 KB, Jass 2.2 KB, the others 1.1 to 1.9 KB |

- No connection was lost and the server log had no error of the live games in either run (the test looks for `live_` tags only).
- No Jass and no Yatzi match reached its end in the 3 minutes, so the end of those matches was not part of the load.
- **Found and fixed:** after a match 50 players who tapped "again" at once got 50 whole lobby states each, more than may wait for one client, and 49 of them were disconnected. A waiting state is now replaced by a newer one.
- **Left as it is:** of the 2.3 to 2.9 KB in the quiet games most should be the lobby list, which also goes to people in a match (not measured on its own).
- Clients and server ran on the same machine, so the network plays no part in these numbers.

---

## 13. Handover (not sent yet)

When the user says planning is done: send the client session sections 1, 3 (close codes, hello, reconnect), 4, 5, 7, 8 (rules the client must draw or predict), 9 (board) and 11 (test property, no client impact), as a proposal to confirm before night 1. Client-side points from the decisions:

- Socket open only in the live game area; reconnect with backoff, `hello` first, resend nothing (the server sends full state).
- Names via `/users/lookup`; colors by team/shade; no fog layer, terrain-based zoom (forest in, hills/landmark out, lantern out); no `:game-core` module, the map comes in `roundStart`.
- Generic lobby screen built from `GameInfo.settings`; game suggestion UI optional while there is one live game.
- No chat integration (D18): no result card, no "Start match" in a group, no share button.
- Both client drafts (`game-session-lobby-plan.md`, `schneagg-io-game-plan.md`) are rewritten by the client agent from this contract; their open questions answered here are closed.

---

## 14. Trial and removal

The game ships on its own as a trial: if it is not played, it is removed again (user 2026-12-06).

- **Removal:** delete `games/live/`, `Game.SCHNEAGG_IO` stays (its rows in `gamescores` remain readable; drop the entry only together with those rows), drop the `/gamews` parts of `api_test.py` and `e2e.py` and the test property in `run.sh`. No migration, no other code touched.
- **Usage check:** the `live_game_telemetry` lines (one per match) plus the board entries show how many matches and players there are.

## 15. Later (not built now)

Only if the game is played (user 2026-12-06):

- Start a lobby from a group chat: all group members are invited automatically.
- Result message in the chat after a match.

Both need the chat/message code and would end the "no chat dependency" rule of D4; plan them then.
