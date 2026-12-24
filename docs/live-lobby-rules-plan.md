# Live games: chat of players who are out, bot takeover, first Jass round, vote to kick - Plan
Status: done · Date: 2026-12-24

## Goal
Four changes the user decided in the app session on 2026-12-24. The app follows the contract below.

## Scope / non-goals
- Only `games/live`, its tests and its docs. Nothing is stored, no database change.
- Lobby messages stay unstored: no history, no later delivery.
- No change to Steigern (its first round already allows Bock).

## Decisions
| # | Question | Decision | By |
|---|---|---|---|
| 1 | Watchers who never played, Undercover and Salt! | Like players who are out: only watchers and players who are out get their messages | user |
| 2 | Messages of the out players after the match | Not delivered later; new messages reach everybody again | user |
| 3 | Points after taking over a bot | The bot's points and kills; the old snail stays out with its own | user |
| 4 | Votes | Can be taken back; run out 60 s after the first voice; only connected players count and vote | user |
| 5 | Running vote | Visible to everybody at once, also in a match and after a reconnect; its end is announced | user |
| 6 | Host during a match | Can't kick alone, watchers included (today watchers can be kicked) | user ("nobody kicks alone") |
| 7 | Who voted | Names are in the state, so an app knows whether its own user voted | user |
| 8 | Which deaths lead to a takeover | Every death (cut, own trail, zone), but not while the player is disconnected | user |
| 9 | Votes at the start and end of a match | Are cleared | user (with 4) |

## Contract
### Features in `welcome`
`outChat`, `botTakeover`, `firstRoundTrump`, `voteKick`.

### 1 Chat
- `chat` gets `outOnly: Boolean`, default false. True: only people who are out or watch got it.
- While a match of Undercover or Salt! runs, `outOnly` is true for everything they write. The living reach everybody.
- Own user out: Undercover `state.players[].isAlive`; Salt! `salted` / `voteEnd.outId` and `snapshot.aliveIds`. Watchers: `members[].role`. No new field: in the lobby state it would tell the living who was salted before the next meeting.

### 2 Schneagg.io
- Setting `respawn`: `OFF` (default), `FREE`, `BOT`.
- At a death the player gets a random living bot at once, with teams only of the own team. Never a stand-in. Several deaths in one tick are settled one after the other, each bot goes once. A bot that dies in the same tick is not available. None left: out as with `OFF`.
- `slots` in the `tick` frame: the bot's slot now has the `userId`, the old slot has `userId: null, bot: true` and stays dead.
- Feed event `BOT_TAKEN`: `slot` = new slot, `by` = old slot. Protection 2 s, visible in the snail's flags.
- The next round of a best of three starts with the original seats.

### 3 Jass
- Setting `firstRoundTrumpOnly`, BOOL, default true, resets ready. False: round 1 allows what `noTrump` allows. Only Kreuzjass. Pushing in round 1 stays impossible.

### 4 Vote to kick
- Client frame `voteKick`: `userId`, `vote: Boolean` (false takes the own vote back, without one nothing happens).
- `lobby` gets `kickVotes: [{ userId, startedBy, voters: [userId], needed, expiresAt }]`, default empty. `voters` holds the votes that count.
- New frame `kickVoteEnded`: `lobbyId`, `userId`, `result: KICKED | EXPIRED | WITHDRAWN | LEFT | CLEARED`.
- `needed` = two thirds of the other connected players, rounded up, at least 2. It follows when people come and go; a disconnected voter's vote doesn't count until they are back.
- Everybody in the lobby can be voted out, also the host and watchers. The host's role passes on as today.
- Voted out: `lobbyLeft` with `KICKED`, no way back into this lobby; in a match like leaving.
- Errors: `NOT_ALLOWED` (watcher, or against oneself), `NOT_MEMBER` (target not in the lobby), `TOO_FEW_PLAYERS` (fewer than two others could vote).
- `kick` of the host in phase RUNNING: `WRONG_PHASE`, now also for watchers.

## Reuse
- `Lobby.kick` / `LobbyManager.left`: removal, ban and leaving the match.
- `RunningMatch.outPlayers`: same way for a second set, who may talk to the living.
- `Lives` respawn: protection and reset of the reported path.
- `JassRound.deal`: `allowedCalls` already carries the rule.

## Compatibility + migration
Released 3.1.2 has no live games. 3.1.3 beta builds: new fields are extra, defaults as today, `BOT_TAKEN` only comes with `BOT`. No migration.

## Security + privacy
- Sender only from the connection. The server filters the chat, the app never gets what it must hide.
- Votes only by members who play; the normal frame limit applies.

## Steps
1. [x] Jass setting: `JassLiveDefinition`, `JassMatch`, `JassRound`, test, `live-jass-frames.md`
2. [x] Bot takeover: `IoSettings`, `IoRoundData`, `SchneaggIoRound`, `SchneaggIoMatch`, test
3. [x] Chat: `LiveGame`, `RunningMatch`, `UndercoverMatch`, `SaltMatch`, `LobbyManager`
4. [x] Chat: `ServerFrame`, tests of the lobby, Undercover and Salt!
5. [x] Vote, rules: new `KickVotes`, `Lobby`, `LiveLimits`, test
6. [x] Vote, frames: `ClientFrame`, `ClientFrameParser`, `ServerFrame`, `LobbyMapper`, `LobbyManager`
7. [x] Vote tests, hostile input test, `LiveFeatures`, `live_test.py`, `LIVE_GAMES_SERVER_PLAN.md`

Each step: compile and the tests it touches. Rollback: revert the step's commit.

## Done criteria + verification
`run.sh unit` and `run.sh live` green after step 7, contract sent to the app session.

## Open points
None.
