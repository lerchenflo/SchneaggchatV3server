# Tic Tac Toe and Four in a Row online: frames

Built 2026-12-23 on `/gamews`, on top of the lobby layer ([LIVE_GAMES_SERVER_PLAN.md](LIVE_GAMES_SERVER_PLAN.md), sections 3 to 5). Code: `games/live/turnbased/`.

Game ids `TIC_TAC_TOE_LIVE` and `FOUR_IN_A_ROW_LIVE`. Exactly 2 players, everybody else watches. No teams, no highscores. Computer players: [LIVE_GAMES_SERVER_PLAN.md](LIVE_GAMES_SERVER_PLAN.md), "Computer players".

## Settings

All of them reset ready.

| key | kind | values | default |
|---|---|---|---|
| `bestOf` | CHOICE | `"1"`, `"3"`, `"5"` | `"3"` |
| `moveSeconds` | CHOICE | `"10"`, `"20"`, `"30"`, `"60"` | `"30"` |
| Tic Tac Toe: `vanishing`, `gravity`, `bombs`, `chaos` | BOOL | | `false` |
| Four in a Row: `powerDiscs`, `boardTwist`, `popOut` | BOOL | | `false` |

## Client -> server (`game.payload`)

| t | fields | notes |
|---|---|---|
| `move` | `round`, `turn`, `kind`, ... | `turn` is the one of the newest `state`, so a double tap plays once |
| | Tic Tac Toe: `kind: PLACE \| BOMB`, `row`, `column` | with `gravity` the row only has to be on the board |
| | Four in a Row: `kind: DROP \| POP_OUT`, `column`, `power?: BOMB \| ANVIL \| JOKER` | `power` only with DROP |
| `continue` | `round` | after a round; when both sent it, the next round starts at once |
| `resign` | - | at any time |

## Server -> client

`state` is always the whole match. It comes after every change, and first of all to everybody who joins or reconnects; there is no separate snapshot.

```
state     { t, round, bestOf, turn, seats: [Seat], currentSeat: Int?, turnEndsAt: Long?, board, roundOver: RoundOver? }
Seat      { userId, seat: 0 | 1, wins, goneUntil: Long? }
RoundOver { winnerSeat: Int?, nextAt: Long? }
matchEnd  { t, winnerId: String?, reason: WINS | TIME | FORFEIT | RESIGNED | DRAW, seats: [Seat] }

board, Tic Tac Toe
  { size, winLength, marks: [{id, seat, row, column}], nextToVanishId: Long?, bombsUsed: [seat], turnsUntilShift: Int?,
    winLine: [{row, column}], lastPlacedId: Long?, lastBomb: {row, column}?, lastShift: {isRow, index, forward}? }

board, Four in a Row
  { rows, columns, discs: [{id, seat, row, column, joker}], usedPowers: [{seat, power}], turnsUntilTwist: Int?,
    winLine: [{row, column}], lastDroppedId: Long?, lastBlast: {row, column}?, lastAnvilColumn: Int?,
    lastTwist: {kind: FLIP | ROW_SLIDE, row: Int?, forward: Boolean?}?, lastSkippedSeat: Int? }
```

- Row 0 is the top row, column 0 the left one, as in the app.
- `turn` counts through the whole match. A `state` with a `turn` and `round` the app has already drawn (somebody lost the connection or came back, a round ended) must not play the `last...` animation of an earlier state again; when a round ends, `turn` stays and `roundOver` appears together with the last move.
- `currentSeat` and `turnEndsAt` are null while `roundOver` is set. `roundOver.nextAt` is null after the last round, `matchEnd` follows at once.
- `roundOver.winnerSeat` null: a draw.
- `matchEnd` is also the lobby's `results`.

## Rules

- The rules of both games are the app's engines, ported one to one (`games/domain/tictactoe`, `games/domain/fourinarow`). A change on one side has to be made on the other. Everything random (chaos, board twist, who starts) comes from the server.
- Time up: the turn passes. A move may arrive up to 1 s late. Three own turns missed in a row lose the match (`TIME`); every own move starts the count again.
- In Four in a Row a passed turn counts for the board twist, as in the app. In Tic Tac Toe it does not count for the chaos shuffle: the app has no move timer there, so this is a rule of the server.
- Lost connection or left lobby: 30 s to come back (`goneUntil`), the move timer runs on. After that the other player wins (`FORFEIT`).
- Both gone: when one of them comes back while the other one's 30 s are over, they win. Nobody back: `error MATCH_ABORTED`, no winner, the lobby is in phase LOBBY.
- The match ends with 1, 2 or 3 round wins. Draws count for nobody; after `bestOf` + 2 rounds whoever has more wins gets the match, equal wins are a `DRAW`.
- Round 1: a random player starts. After that the loser starts, after a draw the other one. 6 s break.

## Error codes

`NOT_PLAYER` (spectator), `WRONG_ROUND` (another round, or the round is over), `NOT_YOUR_TURN` (also an old `turn`), `BAD_MOVE` (not allowed by the rules), and from the lobby layer `NOT_RUNNING`, `BAD_MESSAGE`.

## Rematch (every live game)

Client frame `rematch` (no fields), by a player, phase ENDED. `lobby` carries `rematch: [userId]`. When all connected players sent it and there are at least `minPlayers`, the lobby goes to STARTING with the same settings, seats and teams; nobody has to get ready. A lost connection is waited for 5 s. Codes: `WRONG_PHASE`, `NOT_ALLOWED` (spectator), `NO_REGION`.
