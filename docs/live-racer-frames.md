# Vollgas online: frames

Draft 2026-12-25 for `/gamews`, on top of the lobby layer ([LIVE_GAMES_SERVER_PLAN.md](LIVE_GAMES_SERVER_PLAN.md), sections 3 to 5). Code: `games/live/racer/`.

Game id `RACER_LIVE`, 1 to 8 drivers with the computer drivers, no teams, no highscores.

**The own car is the phone's.** Steering, speed, hits with the traffic and close passes show at once on the own phone and are then told to the server, which checks them roughly; that is accepted because nothing counts for a highscore. The server owns the traffic, rams, places and the clock, and drives the computer drivers and everybody who is offline. **Nothing a phone sends decides about another driver:** rams come from the server alone, from the places it accepted.

`RacerPhysics.kt`, `RacerTraffic.kt`, `RacerHits.kt` and `RacerCar.kt` are the same files in the app and on the server, only the package differs (checksum test on both sides). **A change has to go into both**, and breaks matches with phones that don't have it yet.

Meters, meters per second. `x` is sideways: 0 is the line in the middle of the road, positive the own side, negative the oncoming one. `place` is along the road from the start line, always the middle of a car. Lanes count from the middle of the road, 0 to 2, on both sides.

## Settings

All reset ready. Nobody can join a running race.

| key | kind | values | default |
|---|---|---|---|
| `mode` | CHOICE | `"FINISH"`, `"LAST_DRIVER"` | `"FINISH"` |
| `kilometers` | CHOICE | `"3"`, `"5"`, `"8"`; only counts in FINISH | `"5"` |
| `traffic` | CHOICE | `"LIGHT"`, `"NORMAL"`, `"DENSE"` | `"NORMAL"` |
| `botCount` | CHOICE | as in the other games | `"0"` |

## Client -> server (`game.payload`)

Every `at` is the server time in ms at which it happened on the phone, at most 500 ms ago.

| t | fields | |
|---|---|---|
| `drive` | `number`, `epoch`, `at`, `x`, `place`, `speed`, `sideways`, `steer`, `gas`, `brake` | about 12 times a second. `number` counts up from 1, `steer` from -1 to 1 |
| `hit` | `epoch`, `at`, `kind`, `id`? | `HEAD_ON`, `REAR`, `SCRAPE` with the id of the vehicle, `RAIL` without |
| `horn` | `at` | light horn, as often as one likes. The app leaves 200 ms between two, the server drops more than 5 in a second without an answer |
| `boost` | `at` | uses the full boost |
| `car` | `model`, `paint` | what the own car looks like, numbers from 0 to 99, only before `startsAt`; `model` also decides the length of the car, `paint` is only passed on. Whoever chose a look in the lobby (`setLook`) already starts with it |

## Server -> client

```
start       { t, startsAt, mode, finish, drivers: [driver], vehicles: [vehicle] }
traffic     { t, vehicles: [vehicle] }                         new ones ahead
changed     { t, vehicles: [vehicle] }                         known ones, anchored again (lane change, speed)
driven      { t, userId, at, x, place, speed, sideways, steer, gas, brake }
hit         { t, userId, at, kind, id, protectedUntil, lives, isOut }
ram         { t, fromId, toId, at, sideways, forward, ownSideways, ownForward }
horn        { t, userId, at }
boost       { t, userId, at, until }
corrected   { t, epoch, at, x, place, speed }                  only to the sender
finished    { t, userId, at, place }
car         { t, userId, model, paint }
snapshot    { t, startsAt, mode, finish, drivers, vehicles, epoch }
matchEnd    { t, winnerIds, standings: [{ userId, place, metres, millis, rams, closePasses, isOut }] }
driver      { userId, x, place, speed, sideways, model, paint, boostUntil, protectedUntil, lives, outAt, finishedAt, lastNumber }
vehicle     { id, kind, isOncoming, lane, at, place, speed, change: { at, to, lasts }, look }
```

- What does not apply is `null`, never left out: `finish` in LAST_DRIVER, `lives` in FINISH, `change` without a lane change, `id` at the rail, `millis` of somebody who didn't finish.
- `at` and `change.at` of a vehicle count from the start of the race, as in the shared files; every other time is server time.
- `change.lasts` in milliseconds: 4000 for a change by chance (indicator 1.5 s before), 2400 for the light horn.
- A change by chance only starts when nobody is beside the vehicle in the third lane while it lasts. The light horn doesn't ask for that.
- `start` comes 4 s before `startsAt`: everybody stands side by side on the own side and goes off at 80 km/h.
- `driven` goes to the others, for a car the server drives to everybody. `hit`, `ram`, `horn` and `boost` go to everybody.
- `ram`: `toId` adds `sideways` and `forward` to its own car, `fromId` the two `own...` values (`RacerCar.pushed`).
- `corrected`: the server did not accept where the phone says it is. It goes on from these values, with the new `epoch`. Comes once per `epoch`, and not at all when `snapshot` already told it; frames with an older `epoch` don't count.
- `snapshot` comes to everybody who joins or reconnects; `epoch` is the receiver's own. `matchEnd` is also the lobby's `results`.
- `place` in `finished` and in `standings` is the rank.

## Rules

- **Speed:** 80 to 240 km/h, with a boost up to 290. The numbers are in `RacerPhysics.kt`.
- **Length of a car:** every driver's car is as long as its `model` looks: 0 sports car 4.45 m, 1 convertible 4.01, 2 estate 4.48, 3 off-roader 4.55, 4 pickup 4.95, 5 big van 6.0, 6 tractor 3.5, higher numbers start again from 0 (`carLength` in `RacerPhysics.kt`, user 2026-12-26). It counts for hits, close passes, rams and for how far everybody stays away. All are 1.85 m wide.
- **Lowest speed in LAST_DRIVER:** rises by 20 km/h a minute, the same for everybody, from 80 km/h at `startsAt` to 200 km/h (`lowestSpeed` in `RacerPhysics.kt`; the app creates its `RacerCar` with `isPaceRising = true`). Wherever these rules say "down to 80", it is down to the lowest speed of that moment.
- **Traffic:** the server sends it about 900 m ahead of the first driver, and a vehicle is forgotten 150 m behind the last one. Own side 50 to 110 km/h, the slower the farther to the right; oncoming 70 to 110 km/h. Vehicles never drive into each other, and one that comes up behind a driver brakes. Denser with the distance of the first driver, in LAST_DRIVER lighter at the start and much denser later. With a middling driver such a race takes about 2 to 3 minutes.
- **Mostly a way through:** three vehicles of the own side next to each other are avoided: when their speeds or braking would lead there within 8 s, the last one falls back. It still happens now and then in dense traffic, then one has to brake or use the other side (wanted, user 2026-12-26).
- **HEAD_ON:** out at once, also right after another hit. With less than 35 cm of the car in the way it is only a SCRAPE. The same from the side: whoever gets shoved in farther than that is out.
- **REAR:** down to 80 km/h, 0.9 s of spin with 40 % of the steering and no gas, 1.5 s in which no vehicle of the own side can be hit again. When the protection ends inside a vehicle, that one is no new hit for 1 s more, or until the car is free of it.
- **SCRAPE:** from the side: pushed away, 15 % slower. **RAIL:** slower as long as the car leans on it.
- **Ram:** decided by the server from the last places of both, and the same two only again after they were half a car's width apart. Two cars in the same place without anybody ramming are moved apart with a soft `ram`, which does not count in the standings.
- **Light horn:** no pause for the driver. Vehicles of the own side in the driver's lane within 90 m ahead change the lane when there is room, 0.4 s later and within 2.4 s, the rest stays. They come as `changed`. One vehicle looks at a light horn once every 4 s, whoever flashes.
- **Boost:** a pass with less than 0.8 m at 120 km/h or more fills 15 %, past an oncoming vehicle 25 %, a second on the wrong side 8 %. Full: 3 s by the button. The server keeps its own count from the `drive` frames and allows for 20 % less.
- **Checks:** a `drive` must be newer than the last one, in the road, and as far as 80 to 290 km/h allow since the last one, with 3 % and 6 m to spare; what was used of the 6 m comes back with 1 m a second. A `hit` must be near that vehicle at that time; an unknown or far one is ignored. Whoever drives through an oncoming vehicle without telling it is out all the same, when both the places before and after it say so.
- **FINISH:** over the line first, the moment is worked out between two `drive` frames. The race ends 30 s after the first one who finishes, or when everybody is in or out. Who is not in is ranked behind by the distance, who is out behind those.
- **Lives, only in LAST_DRIVER:** everybody starts with 3. A REAR costs one, and without any the driver is out (`isOut` in that `hit`). SCRAPE and RAIL cost nothing, HEAD_ON is out at once whatever is left. While the server drives for somebody whose phone is silent, a REAR does not take the last life in the first 30 s of the silence.
- **LAST_DRIVER:** until one is left, at most 6 minutes; then the distance decides. Out within 300 ms: more distance is the better rank.
- **Computer drivers:** three characters, dealt out in turn: careful ones stay on the own side, racers overtake on the wrong side when nobody comes for long enough, rammers go next to another driver and push when a vehicle or the oncoming traffic is on the other side, and now and then without any reason. Now and then the last two don't look at the oncoming traffic, so some go out. Never two of them after the same driver, no ram in the first 5 s, and after a ram that driver has 7 to 14 s of calm, in which the rammers stay about 15 m behind. People are their first choice.
- **Alone** (1 driver without computer drivers): until the finish, or until out.
- **Connection lost:** after 1 s without a `drive` the car rolls out in its lane, driven by the server; after 10 s a computer driver takes it over, after 30 s it is out.

## Error codes (`error.code`)

`BAD_DRIVE` (a `corrected` comes too), `NOT_READY` (boost not full). Others: `NOT_PLAYER`, `NOT_RUNNING`, `OUT`, `BAD_MESSAGE`.
