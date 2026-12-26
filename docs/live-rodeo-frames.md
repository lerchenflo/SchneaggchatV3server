# Schneagg Rodeo online: frames

Built 2026-12-24 on `/gamews`, on top of the lobby layer ([LIVE_GAMES_SERVER_PLAN.md](LIVE_GAMES_SERVER_PLAN.md), sections 3 to 5). Code: `games/live/rodeo/`.

Game id `SCHNEAGG_RODEO_LIVE`, 2 to 8 players with the computer players, no teams, no highscores. Computer players: [LIVE_GAMES_SERVER_PLAN.md](LIVE_GAMES_SERVER_PLAN.md), "Computer players". Rematch as in every live game ([live-turn-games-frames.md](live-turn-games-frames.md), last section). Nobody can join a running match: who comes later watches until the rematch.

**The run happens on the phone.** Everybody rides an own run with the app's engine and tells the server how it goes. The server shows the riders to each other, hands on the attacks and decides who is out and who wins. It checks the reports only roughly; that is accepted because nothing counts for a highscore.

## Settings

All reset ready. `botCount` as in every game.

| key | kind | values | default |
|---|---|---|---|
| `mode` | CHOICE | `"LAST_RIDER"` (the last one in the saddle wins), `"POINTS"` (the most points win) | `"LAST_RIDER"` |
| `level` | CHOICE | `"LOW"`, `"MEDIUM"`, `"HIGH"`: the game's own levels | `"MEDIUM"` |
| `attacks` | BOOL | | `true` |

## Client -> server (`game.payload`)

| t | fields | |
|---|---|---|
| `ride` | `score`, `distance`, `height`, `ride`, `wounds`, `gap` | the own state, 5 times a second. Whole numbers in the engine's units. `ride`: `HORSE`, `FOOT` or the name of a vehicle (capitals, digits, `_`, at most 40). `wounds` 0 to 4. `gap` is not used yet |
| `charge` | `number` | the run has earned `number` attacks (counts up from 1): one for every third lassoed snail |
| `attack` | `targetId`? | spends a charge |
| `struck` | `id` | attack `id` has reached the own run |
| `out` | `score`, `seconds` | the ravens got the cowboy. The server takes its own time, `seconds` is not used |

## Server -> client

```
start     { t, startsAt, endsAt, mode, level, isAttackOn, seed, riders: [rider] }
riders    { t, riders: [{ userId, score, distance, height, ride, wounds }] }
attacked  { t, id, fromId, toId, strength }
charges   { t, charges }
out       { t, userId, score }
snapshot  { t, startsAt, endsAt, mode, level, isAttackOn, seed, riders: [rider], charges, pending: [attacked] }
matchEnd  { t, winnerIds, standings: [{ userId, place, score, seconds, sent, received }] }
rider     { userId, score, distance, height, ride, wounds, isOut, outAt }
```

- `start` comes 3 s before `startsAt`, `endsAt` is 6 minutes after it. `seed` is a whole number from 0 on.
- `outAt` is `null` while the rider is in.
- `riders` comes 4 times a second with those who changed, the own rider included.
- `attacked` and `out` go to everybody, `charges` only to its owner.
- `snapshot` comes to everybody who joins or reconnects; `charges` and `pending` are the receiver's own.
- `matchEnd` is also the lobby's `results`. `received` counts the attacks that struck.

## Rules

- **Attack:** the ravens of the target come `strength` units closer: 11, one more per full minute of the match, at most 15. The app keeps it while the target can't be struck (vehicle, on foot, protected) and sends `struck` when it did. At most 2 are on their way to one rider. Without a `targetId`: the best opponent who was not attacked in the last 8 s, else the best one with room.
- **Charges:** at most 3 at a time, a further one is lost. One needs three snails, so attack `number` is not possible before `number` x 2.4 s; an impossible or repeated `charge` is ignored without an error. A `charge` that got lost with the connection comes with the next one: 4 after 2 brings two attacks.
- **LAST_RIDER:** ends when one rider is left. Places by the time of going out, within 300 ms by the score. When the time is up, the score decides among those still in.
- **POINTS:** who is out keeps the points. Ends when nobody rides any more or the time is up.
- Both end as soon as no person rides any more, and 500 ms late: the `out` of somebody who fell at the same moment still counts.
- **Connection lost:** the run goes on on the phone. 30 s without a `ride` is out with the last score. Leaving the lobby is out at once.
- **Rough check:** a falling `score` or `distance`, more than 6000 points per second since the last report that counted (at least one second), or other `wounds`: that `ride` is ignored. An `out` with such a score counts with the last good one. `height` is limited to 0 to 400.
- **Computer players** ride at the pace of the app's horse and fall after 100 to 200 s (`LOW`), 80 to 160 s (`MEDIUM`) or 60 to 130 s (`HIGH`), 0.6 s earlier for every unit of an attack.

## Error codes (`error.code`)

`NO_CHARGE`, `BAD_TARGET` (out, not in the match or the player themselves), `BUSY` (enough attacks on their way; the charge is kept). Others: `NOT_PLAYER`, `NOT_RUNNING`, `OUT`, `BAD_MESSAGE`.
