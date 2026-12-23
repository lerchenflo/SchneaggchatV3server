# Boom Grid: frames

Built 2026-12-23 on `/gamews`, on top of the lobby layer ([LIVE_GAMES_SERVER_PLAN.md](LIVE_GAMES_SERVER_PLAN.md), sections 3 to 5). Code: `games/live/boomgrid/`.

Game id `BOOM_GRID_LIVE`, 2 to 16 players, no teams, no highscores. Computer players: [LIVE_GAMES_SERVER_PLAN.md](LIVE_GAMES_SERVER_PLAN.md), "Computer players". Everybody secretly chooses a move and a bomb, then all of it happens at once; the last one standing wins. Rematch as in every live game ([live-turn-games-frames.md](live-turn-games-frames.md), last section).

## Client -> server (`game.payload`)

`choose` { `round`, `move`: Int?, `bomb`: Int? }: the whole choice, it replaces the earlier one until the time is up. `move` is the target tile, null = stay (the own tile is `BAD_MOVE`). `bomb` is any tile still on the grid, null = none. Ghosts always send `move` null.

## Server -> client

```
roundStart { t, round, gridSize, rings, fallsAfter, startsAt, endsAt, players: [Player] }
chosen     { t, round, userId }
reveal     { t, round, moves: [{userId, from, target, to}], bombs: [{userId, tile}], hitIds, ringFalls, fallenIds, leftIds,
             players: [Player], nextAt: Long? }
snapshot   { t, round, gridSize, rings, fallsAfter, startsAt, endsAt, players: [Player], chosenIds, myMove: Int?, myBomb: Int?, lastReveal: reveal? }
matchEnd   { t, winnerId: String?, standings: [{userId, place, rounds}] }

Player     { userId, tile, isAlive }
```

- `gridSize`: tiles per side, the same in the whole match. Tile = row * gridSize + column. `round` counts from 1. `rings`: outer rings already gone.
- **Size by seats, bots included:** up to 8: 6x6, 9 and 10: 7x7, 11 to 13: 8x8, 14 to 16: 9x9 (`gridSizeFor`, `MOST_PLAYERS`).
- **Older apps** draw only 6x6. An app that can draw every size says so in `hello.features` (`"boomGridSize"`), also after a reconnect. For the others `maxPlayers` of the game is 8. While one of them is in the lobby, also as a watcher, it has 8 seats. When more than 8 seats are taken (in the lobby: people, in a match: with bots), such an app can't join, also not to watch: `joinAs` NONE, `LOBBY_FULL`. A member who comes back with one gets `lobbyLeft` CLOSED.
- `fallsAfter`: the next one falls after this round.
- `Player.tile` of a ghost is where they got out.
- `chosen` comes to everybody, only the first time in a round, and never says what.
- `reveal.moves` has everybody who was alive at the start of the round, also who stayed (`target` = `from`). `to` != `target`: bounced back. `bombs` only has those who threw one. `players` are how it is afterwards. `nextAt` is the time of the next `roundStart`, null when the match is over (`matchEnd` follows at once).
- Nobody is in two of `hitIds`, `fallenIds` and `leftIds`.
- `snapshot` comes to everybody who joins or reconnects. `myMove` and `myBomb` are the receiver's own. With `lastReveal.round == round` the round is over, and `rings` and `players` are how it is after it.
- `matchEnd` is also the lobby's `results`. `rounds`: survived, so out in round 4 = 3.

## Rules

- The first round starts 3 s after the match, the others with their `roundStart`. A round is 5 s long, also when everybody has chosen. Choices count until 300 ms after `endsAt`, then comes `reveal`; 3.5 s later the next round, 4.5 s when the ring falls.
- Order: moves, bombs, the ring falls.
- Moves are at the same time. Two or more to the same tile all go back; two who would swap tiles both go back; onto a tile somebody stays on or bounced back to: go back too, and so on. Going to a tile somebody else leaves is fine, also in a circle.
- A bomb hits only its own tile, and whoever stands there after the moves, also who threw it. All bombs count at once.
- The outer ring falls after rounds 3 and 6, on 8x8 and 9x9 also after round 9. The 2x2 or 3x3 tiles in the middle never fall.
- Out = ghost: no move any more, but a bomb in every round.
- One left after the bombs wins, and no ring falls any more. The falling ring can leave one (wins) or nobody. Nobody left, or 20 rounds: a draw, `winnerId` null.
- Places after the rounds survived; out in the same round = the same place, whether by bomb, ring or leaving.
- Start: random tiles, up to 5 steps apart, less with many players.
- Lost connection: what was chosen before still counts, then they stand still. Left the lobby: they stand still (and in the way), throw nothing, and are out at the next `reveal`. Back before that: nothing has happened. Back later: a ghost like any other.

## Error codes

`NOT_PLAYER` (spectator), `WRONG_ROUND` (another round, before `startsAt`, or over), `BAD_MOVE` (not next to the own tile, a move or bomb off the grid, a ghost that moves), and from the lobby layer `NOT_RUNNING`, `BAD_MESSAGE`. A refused choice leaves the earlier one standing.
