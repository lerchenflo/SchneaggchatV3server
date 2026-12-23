# Who wrote it: frames

Built 2026-12-23 on `/gamews`, on top of the lobby layer ([LIVE_GAMES_SERVER_PLAN.md](LIVE_GAMES_SERVER_PLAN.md), sections 3 to 5). Code: `games/live/whowroteit/`.

Game id `WHO_WROTE_IT_LIVE`, 3 to 10 players, no teams, no bots, no highscores. Everybody writes a text about themselves, then assigns the texts of the others to people. Rematch as in every live game ([live-turn-games-frames.md](live-turn-games-frames.md), last section).

## Settings

All reset ready.

| key | kind | values | default |
|---|---|---|---|
| `rounds` | CHOICE | `"1"`, `"2"`, `"3"` | `"1"` |
| `writeSeconds` | CHOICE | `"60"`, `"120"`, `"180"` | `"120"` |
| `guessSeconds` | CHOICE | `"60"`, `"120"`, `"180"` | `"120"` |

## Client -> server (`game.payload`)

| t | fields | |
|---|---|---|
| `write` | `round`, `text` | 1 to 200 characters after the clean-up; replaces the earlier one while everybody writes |
| `assign` | `round`, `guesses: {textId: userId}`, `isDone` | the whole map, it replaces the earlier one. Not the own text, only `authorIds` without the own id, every person at most once |
| `next` | `round` | only the host (also as a spectator), during the reveal |

Clean-up: line breaks and control characters become one space, then trimmed. A text with nothing to see is empty.

## Server -> client

```
writeStart { t, round, rounds, startsAt, endsAt, players: [userId] }
written    { t, round, userId }
guessStart { t, round, startsAt, endsAt, texts: [{id, text}], authorIds: [userId], ownTextId? }
done       { t, round, userId, isDone }
reveal     { t, round, texts: [{id, text, authorId, rightIds: [userId]}], scores: [Score], nextAt: Long? }
snapshot   { t, phase: WRITE | GUESS | REVEAL, round, rounds, startsAt, endsAt, players, writtenIds, doneIds, myText?,
             texts: [{id, text}], authorIds, ownTextId?, myGuesses: {textId: userId}, lastReveal: reveal?, scores: [Score] }
matchEnd   { t, winnerIds, standings: [{userId, place, points, recognized}] }

Score      { userId, points, gained }
```

- `written`: only the first time in a round. `done`: every time `isDone` changes.
- `texts` and `authorIds` are the same for everybody, each in a random order of its own. `ownTextId` is the receiver's own text, null for spectators and for who wrote nothing.
- `reveal.nextAt` is the time of the next `writeStart`, null after the last round (`matchEnd` follows at once). `gained`: in the last round that was revealed.
- `snapshot` comes to everybody who joins or reconnects. `myText`, `ownTextId` and `myGuesses` are the receiver's own. During WRITE `texts` and `authorIds` are empty. During REVEAL `startsAt` and `endsAt` are still those of the phase before; `lastReveal` has everything.
- `matchEnd` is also the lobby's `results`. It has no texts.

## Rules

- The first round starts 3 s after the match, every other phase at once.
- WRITE ends when everybody has written, else 300 ms after `endsAt`. GUESS ends when everybody is done, else the same. Nobody waits for somebody who left, or lost the connection more than 10 s ago; what they wrote and guessed stays.
- Fewer than two texts: straight to the reveal.
- 1 point for every text assigned to its author, also when the player never was done. `recognized`: how often others have found one's own texts, over all rounds.
- REVEAL is 20 s long, or until the host sends `next`.
- Best place: most points, then fewer times recognized; equal in both: a shared place. Nobody has a point: no winner.

## Nobody learns an author too early

No frame before `reveal` says who wrote what, apart from the own text. The server shuffles the texts before it gives them random ids, so neither order nor id tells anything. No error says more than what the player knows anyway. The texts are only in memory: not in the database, not in `results`, not in a log.

## Error codes

`NOT_PLAYER` (spectator), `WRONG_ROUND`, `WRONG_PHASE` (also before `startsAt` and after the time is up), `BAD_TEXT` (empty or too long), `BAD_GUESS`, `NOT_HOST` (`next`), and from the lobby layer `NOT_RUNNING`, `BAD_MESSAGE`. A refused text or guess leaves the earlier one standing.
