# Join a running live game - Server plan
Status: built, full test run still to do · Date: 2026-12-24

Behaviour and the user's decisions 1 to 8: `SchneaggchatV3/docs/join-running-game-plan.md`. This is the server side and the contract it built.

## Contract
- `welcome.features` has `joinMatch`.
- Setting `joinRunning`, CHOICE `NOBODY` / `NEW_VIEWERS` (default) / `EVERYONE`, does not reset ready. In the 15 games with computer players. `EVERYONE`: also players who are out of the running match.
- Client frame `joinMatch` { `join`: Boolean }.
  - Match runs: takes over a computer player, in Schneaggguess, Word Guess, Odd One Out and Swipe at the end of the running round (there at once during the pause between two rounds). `join: false` takes a waiting join back; without one nothing happens.
  - `ENDED`, or the countdown of a rematch: a viewer becomes a player who wants the rematch (is ready). A computer player makes room. `join: false` is refused.
- `lobby` has two new lists of user ids, default empty:
  - `canJoin`: for whom `joinMatch` works right now. In a match it depends on the setting and on a computer player that is still in; after it on a free seat.
  - `waitsToJoin`: who gets a seat at the end of the round. They are not in `canJoin`.
- After a takeover: first `lobby` (role `PLAYER`), then everybody gets the state of the match as after a reconnect, with the user id in place of the computer player's, also in earlier results and in `matchEnd`. Two exceptions: in Schneagg.io only the new player gets `roundStart` and `snapshot`, the others see it in `slots` of the next `tick` (no feed event); whoever was out and joined again leaves the old seat to the computer player.
- Errors: `NOT_ALLOWED` (setting, or already playing), `NO_FREE_SEAT` (no computer player left; also without `ref`, when that turns out at the end of the round), `WRONG_PHASE` (lobby, first countdown), `BAD_MESSAGE`.
- Turn-based games: in the middle of the computer player's turn at least 10 s are left. Stack Tower: the bar starts again.

## Decisions of the server
| # | Question | Decision | Why |
|---|---|---|---|
| 1 | How a seat changes hands | Games whose computer players have a user id keep that id inside for the seat. `RunningMatch` knows who sits there and exchanges the ids in both directions | One place instead of eleven games with ids in maps, guesses and results |
| 2 | Games with nameless computer players (Jass, Tarock, Schneaggman, Schneagg.io) | Put the user into the seat themselves | Their frames already say `userId: null` for a computer player |
| 3 | Who may join | Checked in the lobby, and once more when the seat is given | Somebody may have left meanwhile |
| 4 | High scores | A match that began with a computer player never counts, also when people took over all of them | As decided for matches with computer players |
| 5 | Boom Grid | Whoever is out counts as out for the lobby too, as in the other games | `EVERYONE` needs it; in the lobby list such a player now returns as a viewer until the next match |
| 6 | Even number of computer players | The better one of the two in the middle | |

## Security
The user id comes only from the connection. A seat's hidden cards go to whoever has it now. Membership, role, setting and a free computer player are checked by the server.

## Compatibility
Released 3.1.2 has no live games. Older beta apps ignore the new fields and never send the frame.

## Steps
1. Protocol, lobby, engine
2. Games with user ids for their computer players
3. Jass, Tarock, Schneaggman, Schneagg.io
4. Tests for all 15 games, two joins at once, no computer player left, rematch, hidden cards; docs
