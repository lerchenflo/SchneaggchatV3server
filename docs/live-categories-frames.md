# Stadt-Land-Fluss: frames

Built 2026-12-27 on `/gamews`, on top of the lobby layer ([LIVE_GAMES_SERVER_PLAN.md](LIVE_GAMES_SERVER_PLAN.md), sections 3 to 5). Code: `games/live/categories/`.

Game id `CATEGORIES_LIVE`, 2 to 8 players, no teams, no computer players, no highscores, not in a party. Everybody chooses the categories together, then writes a word with the letter of the round for each of them. The others vote on words that only one player has. Rematch as in every live game ([live-turn-games-frames.md](live-turn-games-frames.md), last section).

## Settings

All reset ready.

| key | kind | values | default |
|---|---|---|---|
| `rounds` | CHOICE | `"3"`, `"5"`, `"8"`, `"10"` | `"5"` |
| `writeSeconds` | CHOICE | `"60"`, `"90"`, `"120"`, `"180"` | `"120"` |
| `rareLetters` | BOOL | with Q, X and Y | `false` |
| `stopEarly` | BOOL | the first who is done hurries the others | `true` |

## Client -> server (`game.payload`)

| t | fields | |
|---|---|---|
| `addCategory` | `preset` or `text` | exactly one of them, the other missing or null. Own ones have 1 to 30 characters after the clean-up |
| `removeCategory` | `id` | |
| `start` | | only the host (also as a spectator), while the categories are chosen |
| `answers` | `round`, `answers: {categoryId: text}`, `isDone` | the whole map, it replaces the earlier one. At most 40 characters each after the clean-up |
| `votes` | `round`, `votes: {wordId: bool}`, `isDone` | the whole map, it replaces the earlier one. Only words of others |
| `next` | `round` | only the host (also as a spectator), during the reveal |

Clean-up: line breaks and control characters become one space, then trimmed. A text with nothing to see is empty.

## Server -> client

```
pickStart  { t, rounds, startsAt, endsAt, players: [userId], categories: [Category] }
categories { t, categories: [Category] }
writeStart { t, round, rounds, letter, startsAt, endsAt, categories: [Category] }
done       { t, round, userId, isDone }
hurry      { t, round, userId, endsAt }
voteStart  { t, round, startsAt, endsAt, words: [Word] }
voted      { t, round, userId, isDone }
reveal     { t, round, letter, answers: [Answer], scores: [Score], nextAt: Long? }
snapshot   { t, phase: PICK | WRITE | VOTE | REVEAL, round, rounds, letter?, startsAt, endsAt, players, categories, doneIds,
             myAnswers: {categoryId: text}, words: [Word], myVotes: {wordId: bool}, lastReveal: reveal?, scores: [Score] }
matchEnd   { t, winnerIds, standings: [{userId, place, points, uniqueWords}] }

Category   { id, preset: CITY | COUNTRY | RIVER | NAME | ANIMAL | JOB | PLANT | FOOD | BRAND | SPORT | null, text? }
Word       { id, categoryId, text, authorId }
Answer     { categoryId, userId, text, state: EMPTY | WRONG_LETTER | REFUSED | SHARED | UNIQUE | ONLY, points, yes, no }
Score      { userId, points, gained }
```

- `categories` comes after every change. A category has either `preset`, which the app translates, or `text`.
- `done` and `voted`: every time `isDone` changes. `hurry`: at most once in a round, its `endsAt` replaces the one of `writeStart`.
- `reveal.answers` has one entry for every category and player, in the order of the categories. `nextAt` is the time of the next `writeStart`, null after the last round (`matchEnd` follows at once).
- `snapshot` comes to everybody who joins or reconnects. `round` is 0 and `letter` null while the categories are chosen. `myAnswers` and `myVotes` are the receiver's own. `words` is empty before the vote. `doneIds`: done with writing, or during VOTE and REVEAL with voting. During REVEAL `startsAt` and `endsAt` are still those of the phase before.
- `matchEnd` is also the lobby's `results`. It has no words.

## Rules

- PICK, once per match, 90 s or until the host sends `start`: every player adds and removes categories, 3 to 10 of them. At the start CITY, COUNTRY, RIVER, NAME, ANIMAL and JOB. The next match in the same lobby begins with the last ones. Two own categories are the same without case and spaces. The server doesn't know the translations, so it takes an own category "City" beside CITY.
- WRITE starts 3 s after `writeStart`, with a letter that was not there before in the match. It ends when everybody is done, else 300 ms after `endsAt`. What was sent until then counts, also from a player who never was done.
- `stopEarly`: the first who is done with every field filled leaves the others 10 s, never more than was left.
- An answer has to begin with the letter. Case, accents, spaces and punctuation in front don't count (Ä is A, É is E).
- The same word: compared without case, accents, spaces, hyphens and punctuation. Two or more players with it: accepted without a vote.
- VOTE, only when a word is from one player only: 20 s and 3 s for every word, at most 90 s. It ends when everybody is done; who has no word of others to vote on counts as done. More no than yes: refused. A tie or no vote: accepted. Votes of players who left the match don't count, a lost connection keeps them.
- Points: `ONLY` 20 (the only accepted answer in its category), `UNIQUE` 10, `SHARED` 5, all others 0. `uniqueWords` counts ONLY and UNIQUE.
- REVEAL is 15 s long, or until the host sends `next`.
- Most points win, equal points share the place. Nobody has a point: no winner.
- Nobody waits for somebody who left, or lost the connection more than 10 s ago. What they wrote stays.

## What stays secret

Before `voteStart` nobody learns what others write, only who is done. Answers, votes and own categories are only in memory: not in the database, not in `results`, not in a log.

## Error codes

`NOT_PLAYER` (spectator), `NOT_HOST` (`start`, `next`), `WRONG_ROUND`, `WRONG_PHASE` (also before `startsAt` and after the time is up), `BAD_CATEGORY` (empty or too long), `CATEGORY_EXISTS`, `UNKNOWN_CATEGORY` (somebody else may have removed it just before), `TOO_FEW_CATEGORIES`, `TOO_MANY_CATEGORIES`, `BAD_ANSWER` (too long, or not a category of the match), `BAD_VOTE` (an own or unknown word), and from the lobby layer `NOT_RUNNING`, `BAD_MESSAGE`. A refused frame changes nothing.
