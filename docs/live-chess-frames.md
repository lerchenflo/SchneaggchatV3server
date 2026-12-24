# Chess: frames

Built 2026-12-23 on `/gamews`, on top of the lobby layer ([LIVE_GAMES_SERVER_PLAN.md](LIVE_GAMES_SERVER_PLAN.md), sections 3 to 5). Code: `games/live/chess/`.

Game id `CHESS_LIVE`, exactly 2 players, everybody else watches. No highscores. Computer players: [LIVE_GAMES_SERVER_PLAN.md](LIVE_GAMES_SERVER_PLAN.md), "Computer players". A bot answers an offered draw: it only takes it when it is at least two pawns behind. The server decides everything. Rematch as in every live game ([live-turn-games-frames.md](live-turn-games-frames.md), last section).

## Settings

Both reset ready.

| key | kind | values | default |
|---|---|---|---|
| `clock` | CHOICE | `"3"`, `"5"`, `"10"`, `"30"`: minutes for each player | `"10"` |
| `bestOf` | CHOICE | `"1"`, `"3"`, `"5"` | `"1"` |

## Client -> server (`game.payload`)

| t | fields | |
|---|---|---|
| `move` | `round`, `turn`, `from: Cell`, `to: Cell`, `promoteTo?` | castling is the king's move of two squares. `promoteTo` (QUEEN, ROOK, BISHOP, KNIGHT) exactly when the move `promotes` |
| `offerDraw` | `round`, `turn` | also while the other one has to move |
| `acceptDraw`, `declineDraw` | `round`, `turn` | |
| `resign` | `round` | loses this game, a series goes on |
| `continue` | `round` | after a game; when both want on, the next one starts at once |

## Server -> client

```
state    { t, round, bestOf, turn, seats: [Seat], currentSeat: Int?, turnEndsAt: Long?, pieces: [Piece], moves: [Move],
           lastMove: {from: Cell, to: Cell}?, checkedSeat: Int?, captured: [{color, kind}], drawOfferedBy: Int?, roundOver: RoundOver? }
matchEnd { t, winnerId: String?, reason: WINS | FORFEIT | DRAW, roundReason: Reason?, seats: [Seat] }

Cell      { row, column }          row 0 is Black's home row (rank 8), column 0 the a-file
Seat      { userId, seat: 0 | 1, wins, color: WHITE | BLACK, clockMillis: Long, goneSince: Long? }
Piece     { id, color, kind: KING | QUEEN | ROOK | BISHOP | KNIGHT | PAWN, row, column }
Move      { from: Cell, to: Cell, promotes }
RoundOver { winnerSeat: Int?, reason: Reason, nextAt: Long? }
Reason    CHECKMATE | TIME | RESIGNED | STALEMATE | REPETITION | FIFTY_MOVES | MATERIAL | AGREED
```

- `state` is the whole match. Everybody gets the same one after every change, and whoever joins or reconnects gets the newest.
- `turn` grows with every move of the match and with every new game.
- A piece keeps its `id` for the whole game, also after a promotion. A new game starts with new pieces.
- `moves`: all legal moves of `currentSeat`, one entry for each from and to; empty while `roundOver` is set.
- `clockMillis`: left when the frame was sent. For `currentSeat` count down to `turnEndsAt`.
- `checkedSeat`: also set after a checkmate. `captured`: in the order they were taken, `color` is the color of the taken piece.
- `currentSeat` and `turnEndsAt` are null while `roundOver` is set. `roundOver.nextAt` is null after the last game (`matchEnd` follows at once), else 6 s later.
- `roundReason`: how the last game ended, null after a forfeit. `matchEnd` is also the lobby's `results`.

## Rules

- The official moves: castling, en passant, promotion to four kinds.
- Draws need no claim: stalemate, the same position for the third time (same player to move, same rights to castle and to take en passant), 50 moves of each side without a capture or a pawn move, too little material (king against king, with one bishop or knight, or with bishops that all stand on the same color). Checkmate comes before the 50 moves.
- The clock of the first player runs from the first `state` on. At 0 the game is lost, or a draw when the other one could not give mate with any moves. A move that arrives at 0 is too late, there is no grace.
- A lost connection stops nothing, the clock runs on. Leaving the lobby loses the match at once (`FORFEIT`).
- A draw offer stands until the other one moves, accepts or declines. Everybody can make one for each own turn.
- Colors swap every game, the first ones are random.
- A series ends when somebody has more than half of `bestOf`, or after `bestOf` games: more wins win, the same number is a `DRAW`. A drawn game counts, so a single game can end in a draw (unlike Tic Tac Toe and Four in a Row, which play up to two more).

## Error codes

`NOT_PLAYER` (spectator), `WRONG_ROUND` (another game, or it is over), `NOT_YOUR_TURN`, `BAD_MOVE`, `WRONG_TURN` (a draw frame with an old `turn`), `BAD_OFFER` (nothing to answer, or no offer possible now), and from the lobby layer `NOT_RUNNING`, `BAD_MESSAGE`.
