# Draw and guess: frames

Built 2026-12-24 on `/gamews`, on top of the lobby layer ([LIVE_GAMES_SERVER_PLAN.md](LIVE_GAMES_SERVER_PLAN.md), sections 3 to 5). Code: `games/live/drawguess/`.

Game id `DRAW_GUESS_LIVE`, 2 to 12 players, no teams, no computer players, no highscores. A match has `rounds` rounds, in each everybody draws once, in an order shuffled at the start. One turn: CHOOSE, DRAW, REVEAL. Rematch as in every live game ([live-turn-games-frames.md](live-turn-games-frames.md), last section).

## Settings

All reset ready, except `joinRunning`.

| key | kind | values | default |
|---|---|---|---|
| `language` | CHOICE | `"DE"`, `"EN"`, `"IT"` | `"DE"` |
| `rounds` | CHOICE | `"1"` to `"4"` | `"2"` |
| `drawSeconds` | CHOICE | `"45"`, `"60"`, `"80"`, `"120"` | `"80"` |
| `hints` | BOOL | letters get uncovered over time | `true` |
| `twists` | BOOL | about every third turn has a twist | `true` |
| `joinRunning` | CHOICE | `NOBODY`, `NEW_VIEWERS`, `EVERYONE` | `NEW_VIEWERS` |

## Paper

1000 wide, 750 high, whole numbers, origin top left. Colors: 0 to 11, a fixed palette in the app (0 black, 1 white). Elements also have 12, the paper: always drawn in the current color of the paper, so what is erased stays erased when the paper changes. A `paper` frame can't have it. Width: 6, 12, 24 or 48.

`Element { id, kind: PEN | LINE | RECT | OVAL, color, width, isFilled, points: [x, y, x, y, ...] }`

- LINE, RECT and OVAL have exactly two points. `isFilled` only for RECT and OVAL. The eraser is a PEN with color 12.
- `id`: higher than every id before in this turn, also after an undo. More points for the last PEN element come with the same id, color and width.
- At most 200 points a frame, 400 elements and 8000 points on the paper; undo and clear make room.

## Client -> server (`game.payload`)

| t | fields | |
|---|---|---|
| `choose` | `turn`, `index` | drawer, CHOOSE |
| `draw` | `turn`, `id`, `kind`, `color`, `width`, `isFilled`, `points` | drawer, DRAW: a new element, or more points for the last PEN |
| `undo` | `turn` | drawer, DRAW: removes the last element |
| `paper` | `turn`, `color` | drawer, DRAW: color of the paper |
| `clear` | `turn` | drawer, DRAW: no elements, white paper |
| `guess` | `turn`, `text` | DRAW, 1 to 60 characters after the clean-up |
| `like` | `turn` | DRAW or REVEAL, not the drawer; a second one does nothing |

## Server -> client

```
turnStart  { t, turn, turns, round, rounds, drawerId, endsAt }
choices    { t, turn, words: [{ word, level: 1|2|3 }] }                       only to the drawer, one of each level
drawStart  { t, turn, drawerId, startsAt, endsAt, mask, level, twist }
word       { t, turn, word }                                                  to the drawer, and to a player who has just guessed it
hint       { t, turn, mask }
draw, undo, paper, clear                                                      as sent, to everybody but the drawer
guess      { t, turn, userId, text }                                          a wrong guess
close      { t, turn, text }                                                  only to who guessed; the others get nothing
guessed    { t, turn, userId, points, place }
liked      { t, turn, userId }
turnEnd    { t, turn, drawerId, word?, reason: ALL_GUESSED | TIME | DRAWER_LEFT, scores: [Score], nextAt? }
snapshot   { t, phase: CHOOSE | DRAW | REVEAL, turn, turns, round, rounds, drawerId, startsAt, endsAt, mask?, level?, twist?, paper, elements: [Element],
             choices?, word?, guessedIds, likedIds, guesses: [{ userId, text }], lastTurnEnd?, scores: [Score] }
matchEnd   { t, winnerIds, standings: [{ userId, place, points, guessed, likes }], mostLiked?: { drawerId, word, paper, elements, likes } }

Score      { userId, points, gained }
```

- `turns` is what is expected now: it grows when somebody joins and shrinks when somebody goes.
- `mask`: `_` for every hidden letter, everything else as it is. `twist`: `NONE`, `ONE_COLOR`, `ONE_LINE`, `MIRROR`, `FADING`.
- `turnEnd.word` is null when the drawer went before choosing, `nextAt` after the last turn. Then REVEAL still takes its 6 s, `matchEnd` follows.
- `snapshot` comes to everybody who joins or reconnects. In the first 3 s: `turn` 0, `phase` REVEAL, `drawerId` the first drawer, `endsAt` the first `turnStart`. `choices` only for the drawer; `word` only for the drawer, who has guessed it, and in REVEAL. `guesses`: the last 30 wrong ones.
- `matchEnd` is also the lobby's `results`, but there `mostLiked` is null: the drawing is too big for every lobby state.

## Rules

- First turn 3 s after the match. CHOOSE 12 s, then the middle word. REVEAL 6 s.
- DRAW ends when everybody connected has guessed, 300 ms after `endsAt`, or when the drawer left or is offline for 10 s. Then the drawer gets nothing, the guessers keep their points. Whoever is offline that long is skipped as drawer.
- One player left for 30 s: `matchEnd` with the points so far.
- Guesses: capitals, accents, spaces and punctuation don't count, `ä` is `a` or `ae`, `ß` is `ss`. Other words around it don't matter ("die Hand"), but it has to stand on its own: "Handschuh" is wrong for "Hand", "Schneemann" for "Schnee", and everybody sees it like any wrong guess. Close: one wrong letter, two from 8 letters on.
- Points: 50 + 50 x the share of the time that is left, times 1 / 1.25 / 1.5 for level 1 / 2 / 3, +20 for the first one. The drawer gets the average of everybody who could guess.
- Hints: one letter at 50 % and one at 25 % of the time left, never more than a third of the letters, none up to 3 letters.
- ONE_COLOR: the first element sets the color, free again on an empty paper. 12 (the paper) is always allowed and sets no color; white is a color like the others. ONE_LINE: one PEN element, no undo, no clear. The paper color is always free. MIRROR and FADING only concern the app.
- Joining: ask at any time (`waitsToJoin`), the seat comes in REVEAL. Who joined draws at the end of the round. Not possible in the last turn.
- Best place: most points, then most guessed words; equal in both: a shared place. No points: no winner.

## Nobody learns the word too early

`choices`, `word` and `snapshot` are made for one person. A guess that is nearly right only goes back to its author. In CHOOSE the drawer, in DRAW the drawer and everybody who has guessed only reach each other and the watchers in the lobby chat (`outOnly`). Watchers can read the word there, so they get a seat only after the turn. No error and no log line has a word or a guess in it.

## Words

`src/main/resources/games/drawguess/{de,en,it}.tsv`, level and word per line, about 290 per language. None is offered twice in a match.

## Error codes

`NOT_PLAYER` (spectator), `NOT_DRAWER`, `NOT_ALLOWED` (the drawer guesses or likes), `WRONG_TURN`, `WRONG_PHASE`, `BAD_CHOICE`, `BAD_DRAWING` (beside the paper, unknown color or width, paper full, against the twist, nothing to undo), `BAD_GUESS`, `ALREADY_GUESSED`, and from the lobby layer `NOT_RUNNING`, `BAD_MESSAGE` (wrong type, more than 200 points).
