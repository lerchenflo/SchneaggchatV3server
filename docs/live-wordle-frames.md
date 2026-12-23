# Wordle race online: frames

Built 2026-12-23 on `/gamews`, on top of the lobby layer ([LIVE_GAMES_SERVER_PLAN.md](LIVE_GAMES_SERVER_PLAN.md), sections 3 to 5). Code: `games/live/wordle/`.

Game id `WORDLE_LIVE`, 2 to 10 players, no teams, no highscores. Computer players: [LIVE_GAMES_SERVER_PLAN.md](LIVE_GAMES_SERVER_PLAN.md), "Computer players". Rematch as in every live game ([live-turn-games-frames.md](live-turn-games-frames.md), last section).

## Settings

All reset ready.

| key | kind | values | default |
|---|---|---|---|
| `language` | CHOICE | `"DE"`, `"EN"` | `"DE"` |
| `rounds` | CHOICE | `"1"`, `"3"`, `"5"` | `"3"` |
| `roundSeconds` | CHOICE | `"60"`, `"120"`, `"180"`, `"300"` | `"120"` |

## Client -> server (`game.payload`)

`guess` { `round`, `row`, `word` }: `round` counts from 1, `row` from 0 and is the next free row, so a double tap counts once. `word` has five letters A to Z, upper or lower case; it doesn't have to be a real word.

## Server -> client

```
roundStart { t, round, rounds, startsAt, endsAt, players }
myRows     { t, round, rows: [{word, states}] }
progress   { t, round, userId, states, isSolved, isDone, endsAt }
letters    { t, round, found: [{letter, userId}], mixed: String? }
roundEnd   { t, round, solution, results: [{userId, tries: Int?, solvedMillis: Long?, foundLetters, points}], standings, nextAt: Long? }
snapshot   { t, round, rounds, startsAt, endsAt, players, letters, lastRoundEnd: RoundEnd? }
matchEnd   { t, winnerIds, standings }
players    [{ userId, points, rows: [states], isSolved, isDone }]
standings  [{ userId, place, points, totalMillis }]
states     five of CORRECT | PRESENT | ABSENT
```

- `myRows` goes only to the player: after every own guess and after a reconnect, always with all rows of the round.
- `progress` goes to everybody, spectators too, and has only the colors. Nobody but the player ever gets a whole guess.
- `letters` goes to everybody as soon as a guess has a letter of the word nobody had before: `found` in the order they were found, with who had it first, without the place. A letter that is in the word twice can be in there twice. After the first one has the word, `mixed` has all five letters out of order (never the word itself).
- The solution is in no frame before `roundEnd`.
- `endsAt` can get earlier with a `progress`, never later: always show the newest one.
- `roundStart` comes 2 s before `startsAt` (the first one 3 s).
- `snapshot` comes to everybody who joins or reconnects, a player gets `myRows` right after it. With `lastRoundEnd.round == round` the round is already over.
- `nextAt` is the time of the next `roundStart`, 6 s after `roundEnd`; null after the last round (`matchEnd` follows at once and is also the lobby's `results`).

## Rules

- The same word for everybody, six tries. Letters are marked as in the app's offline game.
- After the first one has found it the others have at most 30 s left.
- The round ends when everybody is done, or with the time. Somebody who lost the connection is waited for up to 10 s, somebody who left is not. A guess sent in the last moment still counts when it arrives within 1 s.
- Points: 6 for the first try down to 1 for the sixth, plus 3 / 2 / 1 for the three fastest. Not found: 0. Plus 1 for every letter somebody found first, also without the word; the guess that solves it finds none.
- Most points win. Equal: less time over all rounds, a word that was not found counts as the whole round. Still equal: both win. Nobody has a point: nobody wins.

## Error codes (`error.code`)

`NOT_PLAYER`, `WRONG_ROUND` (not started, over, or another one), `ALREADY_DONE`, `WRONG_ROW`, `BAD_GUESS` (not five letters), `BAD_MESSAGE`.
