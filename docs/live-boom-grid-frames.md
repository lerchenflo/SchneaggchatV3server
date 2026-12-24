# Boom Grid: frames

Built 2026-12-23, several rounds and `mustMove` 2026-12-24, on `/gamews`, on top of the lobby layer ([LIVE_GAMES_SERVER_PLAN.md](LIVE_GAMES_SERVER_PLAN.md), sections 3 to 5). Code: `games/live/boomgrid/`.

Game id `BOOM_GRID_LIVE`, 2 to 16 players, no teams, no highscores. Computer players: [LIVE_GAMES_SERVER_PLAN.md](LIVE_GAMES_SERVER_PLAN.md), "Computer players". Everybody secretly chooses a move and a bomb, then all of it happens at once; the last one standing wins the round.

**Words:** a *turn* is one move and bomb of everybody (called round until 2026-12-24). A *round* is a whole grid until it is decided. A match has 1, 3 or 5 rounds.

Settings (both reset ready): `rounds`, CHOICE `"1"` / `"3"` / `"5"`, default `"3"`. `mustMove`, BOOL, default false, see "Everybody must move".

Rematch as in every live game ([live-turn-games-frames.md](live-turn-games-frames.md), last section).

## Client -> server (`game.payload`)

`choose` { `round`, `turn`, `move`: Int?, `bomb`: Int? }: the whole choice, it replaces the earlier one until the time is up. `move` is the target tile, null = stay (the own tile is `BAD_MOVE`). `bomb` is any tile still on the grid, null = none. Ghosts always send `move` null.

## Server -> client

```
turnStart  { t, round, rounds, turn, gridSize, rings, fallsAfter, startsAt, endsAt, players: [Player] }
chosen     { t, round, turn, userId }
reveal     { t, round, turn, moves: [{userId, from, target, to}], bombs: [{userId, tile}], hitIds, ringFalls, fallenIds, leftIds,
             players: [Player], isRoundOver, nextAt: Long? }
snapshot   { t, round, rounds, turn, gridSize, rings, fallsAfter, startsAt, endsAt, players: [Player], chosenIds, myMove: Int?, myBomb: Int?, lastReveal: reveal? }
matchEnd   { t, winnerIds: [String], standings: [{userId, place, points}] }

Player     { userId, tile, isAlive }
```

- `gridSize`: tiles per side, the same in the whole match. Tile = row * gridSize + column. `round` and `turn` count from 1, `turn` again in every round. `rounds`: how many the match has. `rings`: outer rings already gone.
- **Size by seats, bots included:** up to 8: 6x6, 9 and 10: 7x7, 11 to 13: 8x8, 14 to 16: 9x9 (`gridSizeFor`, `MOST_PLAYERS`).
- **Older apps** draw only 6x6. An app that can draw every size says so in `hello.features` (`"boomGridSize"`), also after a reconnect. For the others `maxPlayers` of the game is 8. While one of them is in the lobby, also as a watcher, it has 8 seats. When more than 8 seats are taken (in the lobby: people, in a match: with bots), such an app can't join, also not to watch: `joinAs` NONE, `LOBBY_FULL`. A member who comes back with one gets `lobbyLeft` CLOSED.
- `fallsAfter`: the next one falls after this turn.
- `Player.tile` of a ghost is where they got out.
- `chosen` comes to everybody, only the first time in a turn, and never says what.
- `reveal.moves` has everybody who was alive at the start of the turn, also who stayed (`target` = `from`). `to` != `target`: bounced back. `bombs` only has those who threw one. `players` are how it is afterwards. `isRoundOver`: this grid is decided. `nextAt` is the time of the next `turnStart`, null when the match is over (`matchEnd` follows at once). With `isRoundOver` and a `nextAt` the next `turnStart` has the next `round`, `turn` 1 and a new grid with everybody alive.
- Nobody is in two of `hitIds`, `fallenIds` and `leftIds`.
- `snapshot` comes to everybody who joins or reconnects. `myMove` and `myBomb` are the receiver's own. With `lastReveal.round == round` and `lastReveal.turn == turn` the turn is over, and `rings` and `players` are how it is after it. In the first turn of a round `lastReveal` is the last one of the grid before.
- `matchEnd` is also the lobby's `results`. `winnerIds`: everybody with the highest total, empty when nobody has a point.

## Rules

- The first turn starts 3 s after the match, the others with their `turnStart`. A turn is 5 s long, also when everybody has chosen. Choices count until 300 ms after `endsAt`, then comes `reveal`; 3.5 s later the next turn, 4.5 s when the ring falls, also when a new round begins.
- Order: moves, bombs, the ring falls.
- Moves are at the same time. Two or more to the same tile all go back; two who would swap tiles both go back; onto a tile somebody stays on or bounced back to: go back too, and so on. Going to a tile somebody else leaves is fine, also in a circle.
- A bomb hits only its own tile, and whoever stands there after the moves, also who threw it. All bombs count at once.
- The outer ring falls after turns 3 and 6, on 8x8 and 9x9 also after turn 9. The 2x2 or 3x3 tiles in the middle never fall.
- Out = ghost: no move any more, but a bomb in every turn, until the next round.
- One left after the bombs wins the round, and no ring falls any more. The falling ring can leave one (wins) or nobody. Nobody left, or 20 turns: a draw.
- Points of a round: how many were out in an earlier turn. First out 0, the last one of four 3; out in the same turn = the same points, whether by bomb, ring or leaving; in a draw the last ones get the same. The totals of all rounds decide the places; equal totals share a place, and the win.
- Start: random tiles, up to 5 steps apart, less with many players.
- Lost connection: what was chosen before still counts, then they stand still. Left the lobby: they stand still (and in the way), throw nothing, and are out at the next `reveal`. Back before that: nothing has happened. Back later: a ghost until the next round. Rounds they miss completely give 0 points. When a round ends and fewer than two players are still there, the match is over.
- For the lobby somebody is only out for good in the last round.

## Everybody must move

With `mustMove` true:
- Whoever is alive and has no `move` when the time is up is pushed to a random tile next to them that still stands, also when they are offline or only chose a bomb. In `reveal` it looks like any other move. They can bounce back, and then stand where they were.
- A bomb on a tile where somebody alive stands at the start of the turn is `BAD_MOVE`, also the own tile and also for ghosts.
- Whoever left the lobby is not pushed.
- Computer players always move.

## Error codes

`NOT_PLAYER` (spectator), `WRONG_ROUND` (another round or turn, before `startsAt`, or over), `BAD_MOVE` (not next to the own tile, a move or bomb off the grid, a ghost that moves, with `mustMove` a bomb on somebody), and from the lobby layer `NOT_RUNNING`, `BAD_MESSAGE`. A refused choice leaves the earlier one standing.
