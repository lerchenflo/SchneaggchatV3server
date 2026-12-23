# Undercover online: frames

Built 2026-12-23 on `/gamews`, on top of the lobby layer ([LIVE_GAMES_SERVER_PLAN.md](LIVE_GAMES_SERVER_PLAN.md), sections 3 to 5). Code: `games/live/undercover/`, words: `src/main/resources/games/undercover/`.

Game id `UNDERCOVER_LIVE`, 3 to 12 players, no teams, no bots, no highscores. Rematch as in every live game ([live-turn-games-frames.md](live-turn-games-frames.md), last section).

## Secrets

- `state` is the same for everybody. It has no field for a word, and a role only of players who are out. `secret` goes to one player only, never to spectators.
- The word lists are in the public app with the civilians' word first, so the server swaps the two words of a pair at random. Otherwise the word would tell the role.
- A clue is refused only for the player's **own** word. The other word is accepted, because an error would confirm it.
- A wrong guess of Mr. White is announced without its text: an undercover who reads their own word there would know their role. `matchEnd` has the texts.
- Civilians and undercovers are not told which of the two they are, not even when they are the only one with their word. A role becomes public when its player is out.
- Words, roles, clues, votes and guesses are never logged.

## Settings

All reset ready.

| key | kind | values | default |
|---|---|---|---|
| `language` | CHOICE | `"EN"`, `"DE"` (of the words) | `"DE"` |
| `undercovers` | CHOICE | `"0"` to `"3"` | `"1"` |
| `mrWhites` | CHOICE | `"0"`, `"1"`, `"2"` | `"0"` |
| `mrWhiteTip` | BOOL | Mr. White gets a tip about the words | `false` |
| `clueSeconds` | CHOICE | `"30"`, `"60"`, `"90"` | `"60"` |
| `voteSeconds` | CHOICE | `"30"`, `"60"`, `"90"` | `"60"` |

`start` is refused with `BAD_SETTINGS` unless there is at least 1 undercover or Mr. White and at least 2 civilians.

## Client -> server (`game.payload`)

| t | fields | notes |
|---|---|---|
| `clue` | `step`, `text` | at most 40 characters on one line; line breaks and control characters become spaces |
| `vote` | `step`, `userId` | one per round, final, not oneself |
| `guess` | `step`, `text` | the voted out Mr. White only, at most 40 characters |

`step` is the one of the newest `state`. It grows with every phase and every clue, so nothing late lands in the wrong turn.

## Server -> client

`state` is always the whole match: after every change, and to everybody who joins or reconnects. Players get their `secret` at the start and again after a reconnect.

```
state    { t, step, round, phase, phaseEndsAt, currentPlayerId?, players: [Player], clues: [{round, userId, text?}],
           votedUserIds, lastVote?: {round, votes: [{userId, targetId}], outUserId?}, lastGuess?: {userId, isRight} }
Player   { userId, isAlive, role?, goneSince: Long? }
secret   { t, word?, isMrWhite, tip? }
matchEnd { t, winner: CIVILIANS | UNDERCOVERS | MR_WHITE, winnerIds, civilianWord, undercoverWord,
           players: [{userId, role, isAlive}], guesses: [{userId, text?, isRight}] }
```

- `phase`: `READ_WORD`, `CLUES`, `VOTING`, `VOTE_RESULT`, `MR_WHITE_GUESS`. `role`: `CIVILIAN`, `UNDERCOVER`, `MR_WHITE`, null while the player is alive.
- `players` in the order of the clues. `currentPlayerId`: who gives a clue or guesses.
- `round` is 0 during `READ_WORD`, then counts from 1. `clues` has those of all rounds; `text` null = the time was up.
- `votedUserIds`: who has voted in this round. For whom is only in `lastVote`, after the vote.
- `secret.word` is null for Mr. White, `tip` only for Mr. White and only with `mrWhiteTip`.
- `matchEnd` is also the lobby's `results`.

## Flow

1. `READ_WORD`, 8 s.
2. `CLUES`: one clue each, in a random order that never starts with a Mr. White. Every round starts one player later.
3. `VOTING`: ends when every living player has voted, or with the time. Somebody who lost the connection is waited for up to 10 s, somebody who left is not. The one with the most votes is out; a tie or no vote at all: nobody.
4. `VOTE_RESULT`, 6 s.
5. `MR_WHITE_GUESS`, 30 s, when a Mr. White was voted out: one guess, compared like in the app (trimmed, upper and lower case the same). Right: this Mr. White wins alone.
6. Win rules of the app: no undercover and no Mr. White alive: civilians. At most one civilian alive: undercovers together with the Mr. Whites. The whole side wins, also those who are out. Otherwise the next round.

- Clue, vote and guess may arrive up to 1 s late.
- Gone for 30 s (lost connection or left): out when the next clue or round begins, with the role shown and without a guess. Everybody gone, or two rounds in a row without any vote: `error MATCH_ABORTED`, the lobby is in phase LOBBY.
- Who is out keeps watching and still only knows the own word.
- "Contains the own word" ignores upper case, accents, spaces and punctuation. A word of up to three letters only counts as a whole word ("MIT" doesn't forbid "mitten").

## Error codes

`NOT_PLAYER` (spectator), `OUT`, `NOT_YOUR_TURN` (also an old `step` or the wrong phase), `ALREADY_VOTED`, `BAD_VOTE` (oneself, out, or no player), `BAD_CLUE` (empty, or contains the own word), and from the lobby layer `NOT_RUNNING`, `BAD_MESSAGE` (also a text that is too long).

## Open question for the user

Clues are texts of players that strangers read in public lobbies. They are cleaned and short, but insults are possible and there is no report function. Should this game be for friends and private lobbies only until there is one? Now it is allowed in public lobbies like every other game.
