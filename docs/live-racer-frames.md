# Vollgas online: frames

Draft 2026-12-25 for `/gamews`, on top of the lobby layer ([LIVE_GAMES_SERVER_PLAN.md](LIVE_GAMES_SERVER_PLAN.md), sections 3 to 5). Code: `games/live/racer/`.

Game id `RACER_LIVE`, 1 to 8 drivers with the computer drivers, no teams, no highscores.

**The own car is the phone's.** Steering, speed, hits with the traffic and close passes show at once on the own phone and are then told to the server, which checks them roughly; that is accepted because nothing counts for a highscore. The server owns the traffic, rams, places and the clock, and drives the computer drivers and everybody who is offline. **Nothing a phone sends decides about another driver:** rams come from the server alone, from the places it accepted.

`RacerPhysics.kt`, `RacerCars.kt`, `RacerTraffic.kt`, `RacerHits.kt`, `RacerCar.kt`, `RacerLean.kt`, `RacerRoad.kt` and `RacerShortcuts.kt` are the same files in the app and on the server, only the package differs (checksum test on both sides). **A change has to go into both**, and breaks matches with phones that don't have it yet.

Meters, meters per second. `x` is sideways: 0 is the line in the middle of the road, positive the own side, negative the oncoming one. `place` is along the road from the start line, always the middle of a car. Lanes count from the middle of the road, 0 to 2, on both sides.

## Settings

All reset ready, except `joinRunning`. Nobody can join a running race, only a free ride (`mode` FREE, see "Free ride").

| key | kind | values | default |
|---|---|---|---|
| `mode` | CHOICE | `"FINISH"`, `"LAST_DRIVER"`, `"FREE"` | `"FINISH"` |
| `kilometers` | CHOICE | `"3"`, `"5"`, `"8"`; only counts in FINISH | `"5"` |
| `traffic` | CHOICE | `"NONE"` (user 2026-12-30), `"LIGHT"`, `"NORMAL"`, `"DENSE"`, `"RUSH_HOUR"` | `"NORMAL"` |
| `lanes` | CHOICE | `"1"`, `"2"`, `"3"`, `"4"`: for each direction | `"3"` |
| `curves` | CHOICE | `"NONE"`, `"NORMAL"`, `"STRONG"`, `"EXTREME"`: bends and hills, NONE is straight and flat, EXTREME a mountain pass with hairpins | `"NORMAL"` |
| `impact` | CHOICE | `"NONE"`, `"SOFT"`, `"NORMAL"`, `"HARD"`: how much a crash costs | `"NORMAL"` |
| `drift` | BOOL | drifting with the e-brake (user 2026-12-29). Off: it does nothing | `true` |
| `rails` | BOOL | rails beside the road (user 2026-12-30). Off: everybody may leave the road and drive on the land. Off by default as soon as it has been tried on a phone (see "Off the road") | `true` |
| `surface` | CHOICE | `"ASPHALT"`, `"MIXED"`, `"DIRT"`: what the road is made of (user 2026-12-30). DIRT has no lanes and no traffic. MIXED has long dirt stretches from the seed of the road (`RaceRules.isDirtAt`) | `"ASPHALT"` |
| `botCount` | CHOICE | as in the other games | `"3"`, in a party `"0"` |
| `joinRunning` | CHOICE | as in the other games (`joinMatch`, `canJoin`), only has an effect in FREE | `"NEW_VIEWERS"` |
| `botLevel` | CHOICE | `"EASY"`, `"MEDIUM"`, `"HARD"`: how well the computer drivers drive, also the one for somebody who is away | `"MEDIUM"` |

## Client -> server (`game.payload`)

Every `at` is the server time in ms at which it happened on the phone, at most 500 ms ago.

| t | fields | |
|---|---|---|
| `drive` | `number`, `epoch`, `at`, `x`, `place`, `speed`, `sideways`, `steer`, `gas`, `brake`, `turn`?, `turnSpeed`?, `handbrake`?, `drift`? | about 12 times a second. `number` counts up from 1, `steer` from -1 to 1. `speed`, `turn` and `turnSpeed` as below, missing = 0. `handbrake`: the e-brake, missing = `false`. `drift`: 1 = the car drifts to the right, -1 = to the left, 0 or missing = no drift, anything else is a `BAD_MESSAGE`. With the setting off it counts as 0 |
| `hit` | `epoch`, `at`, `kind`, `id`? | `HEAD_ON`, `REAR`, `SCRAPE` with the id of the vehicle, `TREE`, `LOG` with that of the obstacle on a shortcut, `RAIL` without |
| `fell` | `epoch`, `at` | the own car has fallen (`RacerShortcuts.isFallen`): its middle is past the edge of a bridge, or it was too slow for a jump. The phone sends no `drive` until it stands on the road again |
| `backOnRoad` | `epoch`, `at` | stuck off the road (user 2026-12-30): please put my car back. The app offers it to whoever has hardly moved there for 3 s. Never answered with an error, see `corrected` |
| `horn` | `at`, `isOn`? | light horn, held: `true` when it is pressed and again every 500 ms, `false` when it is let go. Missing = `true`. The server drops more than 5 `true` in a second without an answer, never a `false`, except when the horn is off already |
| `boost` | `at` | uses the full boost |
| `blinker` | `side` | `OFF`, `LEFT`, `RIGHT`, `HAZARD`: what the driver switched on, only when it changes. More than 5 in a second are dropped without an answer. Also possible before `startsAt` |
| `car` | `model`, `paint` | the own car, numbers from 0 to 99 (7 supermoto, 8 enduro, user 2026-12-30), only before `startsAt`, in FREE at any time (more than 5 in a second are dropped then). `model` decides how it drives (`carOf` in `RacerCars.kt`), an unknown one drives like the estate; `paint` is only passed on. Whoever chose a look in the lobby (`setLook`) already starts with it |

## Server -> client

```
start       { t, startsAt, mode, finish, lanes, impact, drivers: [driver], vehicles: [vehicle], road, curves, endsAt, chaser, drift, hasTraffic, hasRails, surface }
traffic     { t, vehicles: [vehicle] }                         new ones ahead
changed     { t, vehicles: [vehicle] }                         known ones, anchored again (lane change, speed), at most every 200 ms; answers to the light horn at once
driven      { t, userId, at, x, place, speed, sideways, steer, gas, brake, handbrake, turn, turnSpeed, drift }
hit         { t, userId, at, kind, id, protectedUntil, strength, health, isOut, wreckId }
ram         { t, fromId, toId, at, sideways, forward, ownSideways, ownForward, counts, fromHealth, toHealth, isOut, wreckId, turning }
horn        { t, userId, at, isOn }                            computer drivers let go after 250 ms, 3 of 10 flash twice
jam         { t, at, from, to, isOncoming }                    a traffic jam about 900 m ahead of the first driver
blinker     { t, userId, side }
boost       { t, userId, at, until }
corrected   { t, epoch, at, x, place, speed, turn, turnSpeed, drift, protectedUntil } only to the sender
finished    { t, userId, at, place, endsAt }
caught      { t, userId, at }                                  LAST_DRIVER: by the line, and out
chaser      { place, speed, gain }
car         { t, userId, model, paint }
joined      { t, driver }                                      FREE: somebody has a car from now on
left        { t, userId }                                      FREE: that car is gone
snapshot    { t, startsAt, mode, finish, lanes, impact, drivers, vehicles, epoch, road, curves, endsAt, chaser, drift, hasTraffic, hasRails, surface }
matchEnd    { t, winnerIds, standings: [{ userId, place, metres, millis, rams, closePasses, isOut }] }
driver      { userId, x, place, speed, sideways, model, paint, boostUntil, protectedUntil, health, outAt, finishedAt, lastNumber, blinker, turn, turnSpeed, drift }
vehicle     { id, kind, isOncoming, lane, at, place, speed, change: { at, to, lasts }, look, grumpy, hasHazards, driverId, aside: { at, from, to }, slide: { at, fromX, toX, fromTurns, toTurns, lasts } }
```

- What does not apply is `null`, never left out: `finish` in LAST_DRIVER, `chaser` in FINISH, `change` without a lane change, `driverId` of everything but a wreck, `aside` of a vehicle that drives in the middle of its lane, `id` at the rail, `millis` of somebody who didn't finish.
- `at` and `change.at` of a vehicle count from the start of the race, as in the shared files; every other time is server time.
- `start` comes 4 s before `startsAt`: everybody stands side by side on the own side and goes off at 80 km/h.
- `driven` goes to the others, for a car the server drives to everybody. `hit`, `ram`, `horn` and `boost` go to everybody.
- `health` is what is left after it, in the points of the own car (`carOf(model).health` is full). `strength` of a `hit` is 0 to 1 with two digits, for the pictures. `isOut` of a `ram` is about `toId`; the one who rams never goes out by it.
- `wreckId`: the vehicle that the car of whoever is out became. It comes right before that frame in `traffic`. Null when nobody is out, and when no wreck stays (inside a jam, or gone for good without a connection).
- `kind` of a vehicle: `SMALL_CAR`, `VAN`, `TRUCK`, `COACH`, `CAR_WITH_TRAILER`, `WRECK`. `driverId`: whose car a `WRECK` was, for its model, color and picture.
- `aside`: meters beside the middle of the lane, from `from` to `to` within 2 s from `at` on, positive is away from the middle of the road (`Vehicle.xAt`).
- `jam`: `from` is the end a driver reaches first, `to` the other one. Both creep on a bit and `from` comes closer by those who queue up. No message when a jam is over, and none in `snapshot`.
- `lanes` is a number, `impact` and `curves` a text as in the settings.
- `road`: a whole number from 0 to below 2^53. Together with `curves`, `finish` and `lanes` it makes the same `RacerRoad` on every phone.
- `speed`: along the road, **below 0 against the direction of the race**. `sideways`: across it, to the right. Together the real velocity.
- `turn`: from the direction of the road to where the nose points, in radians from -PI to PI and positive to the right, **always set**. `turnSpeed`: how fast the nose turns in the world, in a second, without the bend of the road.
- `drift` (user 2026-12-29): in `start` and `snapshot` a Boolean, whether drifting is allowed in this race. In `driven`, `corrected` and `driver` the side as in `drive`, always set. It is 0 after a `fell`. When the server takes the wheel in a drift, it gives no gas and `drift` becomes 0 within about 2 s.
- `hasTraffic` (user 2026-12-30): in `start` and `snapshot`, `false` with `traffic` NONE and with `surface` DIRT. A phone takes a missing one as `true`.
- `surface` (user 2026-12-30): in `start` and `snapshot`, the setting as it is. A phone takes a missing one as `ASPHALT`.
- `hasRails` (user 2026-12-30): in `start` and `snapshot`, `false` when the lobby has switched `rails` off. A phone takes a missing one as `true`.
- `endsAt`: when the race ends at the latest. `finished` has it too, because the first one who arrives makes it sooner.
- `chaser`: the line of LAST_DRIVER. So many seconds `s` after `startsAt` it is at `place + speed * s + gain * s * s / 2`. No frame comes for its way.
- `turning` of a `ram`: the turning speed that the car of `toId` starts to slide with (`RacerCar.pushed`), 0 for every other ram.
- `slide`: null, or the vehicle is out of control from `slide.at` on and stands there afterwards (`Vehicle.xAt`, `widthAt`). It comes as `changed`, at once after the `hit` that caused it, within 200 ms when another vehicle did.
- `change.lasts` in milliseconds: 3000 for a change by chance (indicator 1.5 s before), 1800 for the light horn and around a wreck. A change by chance only starts when nobody is beside the vehicle in the third lane while it lasts.
- `blinker` of somebody who is out or in the finish is `OFF`; no message tells that.
- `ram`: `toId` adds `sideways` and `forward` to its own car, `fromId` the two `own...` values (`RacerCar.pushed`). `counts` (2026-12-27, always there): this one is added to `rams` in the standings. False for soft ones and when the server only moves two cars apart. Those that only push sideways are for the phones: a car that the server drives already gives way by itself, see "Leaning" under Rules.
- `corrected`: the server did not accept where the phone says it is. It goes on from these values, with the new `epoch`. Comes once per `epoch`, and not at all when `snapshot` already told it; frames with an older `epoch` don't count.
- `fell` (`userId`, `at`, `epoch`, `x`, `place`, `protectedUntil`, `health`, `isOut`) goes to everybody (user 2026-12-28). The car stands again at `x` and `place`, where the shortcut leaves the road, in the outer own lane; `epoch` is the new one of the driver. It costs 30 points times `damageShare` (NONE: none). With HARD the driver is out: `protectedUntil` is null and there is no wreck. No `hit` and no `corrected` comes besides it. Everybody shows the fall for `FALL_MS` (1.2 s), then the car stands there, and `protectedUntil` counts from then on. A `fell` where nobody can fall is answered with `corrected`.
- **Back on the road (user 2026-12-30):** `backOnRoad` counts only without rails, with the current `epoch`, for a car off the road and off every shortcut that has got less than 3 m within the last 2.5 s by its reports, at most once in 3 s. The car then stands in the outer own lane at its `place`, or up to 60 m behind it, so that a car's length is free to every other car and vehicle there. In a traffic jam that lane is full, then it stands in the emergency lane. `turn` 0, no damage, protected as after a fall. Its phone gets `corrected` with the new `epoch` and `protectedUntil`, everybody else a `driven`. In every other case nothing comes back. `protectedUntil` is in every `corrected`, null for a car that is not protected.
- `snapshot` comes to everybody who joins or reconnects; `epoch` is the receiver's own. `matchEnd` is also the lobby's `results`.
- `place` in `finished` and in `standings` is the rank.

## Off the road

With `rails` off (user 2026-12-30) a car drives anywhere up to a fence 150 m beside the road (`RacerLand`, `RacerCourse`: shared files). `place` and `x` stay the only position: off the road `place` is the nearest place of the road and `x` may be far out. On a way of a shortcut `x` begins 1000 m behind the rail.

- A report is checked by the distance on the map when a car is on the land, or gets onto or off a way. A `place` more than 1500 m from the last one is never possible.
- Ranking, finish and the line of LAST_DRIVER count a progress that follows `place` at most as fast as the car could drive (with a boost), so a jump of the nearest place to another leg of a hairpin neither catches anybody at once nor is a free skip. On the road it is `place`. No frame carries it.
- A driver on the land is left out of the traffic, the horn, jams and hunts. The traffic still comes and goes around their progress, so the road is not empty when they return. No close passes, head-on hits or wreck there.
- Cars ram, lean on and push each other there too (`RaceRules.seenFrom`). The values of a `ram` are in each car's own directions, as always.
- Trees are solid: `hit` with `TREE` and the id of the tree (`treesNear`).
- A silent phone's car rolls out and stands. A computer driver drives back to the road, backing up when a tree or a house holds it and then going past it.

## Traffic on dirt

On a `MIXED` road the traffic drives 70 % of its speed on the dirt stretches (user 2026-12-30), told as any change of speed (`changed`). A `DIRT` road has no traffic.

## Houses

Houses stand on the land and are solid. The phone tells a crash into one (from 3 m/s into the wall on) as `hit` with `kind` `TREE` and the id of the house. Trees and houses of the land (ids from `FIRST_TREE` on) can be hit again and again, only not while the car is protected. Those on shortcuts count once per driver.

A car that jumps off the land flies over the road too, and over traffic from 1.8 m on. No frame tells the height: for 2 s after the land the server finds no head-on hits by itself, only those the phone tells.

## Motorcycles

Models 7 and 8 (user 2026-12-30). The server counts as the phone does: they are narrow, a wheelie fills the boost, and a hit of strength 0.35 or more throws the rider off, protected until 2 s later plus the usual time (`protectedUntil` of the `hit`).

## Free ride

`mode` FREE (user 2026-12-30): driving for fun, without an end.

- A parking lot lies behind the start (`RaceRules.hasLot`, `isOnLot`): `place` -240 to 0, `x` -50 to 50.
- `finish`, `chaser` and `endsAt` are `null`, `kilometers` is ignored. Choosing FREE sets `traffic` to NONE, leaving it sets it back to NORMAL; the host can change it either way.
- Nothing costs health: `hit`, `ram` and `fell` come as always, with `health` unchanged, `isOut` false and `wreckId` null. `impact` is still told, a phone takes no damage from it here.
- A person joins with `joinMatch`: the others get `joined` with the `driver`, the new one a `snapshot`. The car stands beside a person who drives, level or up to 60 m behind, protected; without one at the start. It is model 0 and paint 0 until the phone sends `car`. With 8 cars a computer driver goes (`left`) to make room.
- Leaving the lobby removes the car at once (`left`). Without a connection the server drives it on as in a race, then `left`. Whoever comes back gets it again with the same model and paint (`joined`, `snapshot`).
- A computer driver more than 300 m ahead of the foremost person rolls on at about 30 km/h, from 500 m ahead on it stands, until a person is near again. Traffic is only around people. With people many kilometers apart no new vehicles come from 1000 on.
- The race ends when no person drives any more: `matchEnd` with empty `winnerIds` and `standings`.

## Rules

- **Cars:** every model has its own top speed, acceleration, steering, health and weight (`RacerCars.kt`); a boost is 50 km/h on top. Every model has its own `length` (user 2026-12-26): it counts for hits, close passes, rams and for how far everybody stays away. The width is the same for all. Everybody starts at 80 km/h (`START_SPEED`), and can stop completely (user 2026-12-28). The brake held on after that is the reverse gear, up to 30 km/h.
- **Free driving (user 2026-12-28):** the car goes where its nose points, and the road does nothing to it: a straight wheel is straight on in the world, into the rail if nobody steers. The wheel turns the nose, always with the same force to the side, so a tight bend needs less speed; nobody turns in a circle smaller than 6 m. Everybody can turn around and drive anywhere on the road. `place` and `x` stay those along and across the road: on the inside of a bend `place` grows faster (`RacerShortcuts.gainAt`), and the road turns away under the car (`CarState.straightOn`). 60 m behind the start is a barrier.
- **Tires (user 2026-12-28):** what a car goes across its nose is gone in about 0.06 s. Faster than 2.8 m/s, or with the nose turning by itself, it slides (`CarState.isSliding`), and the tires take off only 16 m/s a second.
- **Drifting (user 2026-12-29):** the e-brake with the wheel turned at least 40 %, from 20 km/h on, breaks the rear wheels loose (`driftFrom`, `CarState.driftedOn` in `RacerPhysics.kt`). Steering into the bend turns the car farther across, up to 40 degrees, with gas alone only from half the wheel on. Counter-steering with gas holds the drift at 17 to 31 degrees; with the wheel about straight or nearly fully against it, or without gas, it ends within about half a second (user 2026-12-30). Full gas with the wheel nearly all the way in a slow sharp turn starts one without the e-brake (`handbrake` is `false` then), only for people. A drift is no slide: nobody spins by it, and it protects from nothing. A hit that turns the car ends it, a push to the side does not. With gas it gets at most 10 km/h faster than the car was when it began, only a boost goes above that; there is no push at the end (user 2026-12-30). Computer drivers don't drift.
- **Traffic:** the server sends it about 900 m ahead of the first driver, and a vehicle is forgotten 150 m behind the last one. Own side 115 to 140, 100 to 125 and 80 to 105 km/h from the middle outwards, trucks and coaches at most 110, with a trailer 105: only about 40 km/h slower than the drivers (user 2026-12-29). Oncoming 90 to 110, 80 to 100 and 70 to 85 km/h, trucks at most 85, with a trailer 80. So at the start (80 km/h) and after a crash the traffic is faster than a driver: whoever comes from behind brakes for the car. Vehicles never drive into each other, and one that comes up behind a driver brakes. Denser with the distance of the first driver, in LAST_DRIVER lighter at the start and much denser later. With a middling driver such a race takes about 2 to 3 minutes.
- **No traffic (user 2026-12-30):** with NONE nobody drives on either side, there are no jams and no accidents, and `vehicles` in `start` is empty. Only the wreck of a destroyed driver lies on the road and comes in `traffic` as always. Trees, logs and mud on shortcuts stay.
- **How much of it:** a vehicle per lane every 150 m (LIGHT), 90 m (NORMAL), 45 m (DENSE) or 32 m (RUSH_HOUR) on average at the start, in stretches of 300 to 900 m: calm (gaps × 1.5), mixed, thick (× 0.6) or many trucks (× 0.8), never the same twice in a row and never two hard ones in a row. The own side is seldom empty for more than 250 m (up to about 360 m, measured 2026-12-29), except in front of a jam: the traffic there drives away from it. Outside of the lane next to the middle about 1 in 8 pulls a trailer.
- **Traffic jams:** none in LIGHT, about every 5 km in NORMAL, 2.5 km in DENSE, 1.5 km in RUSH_HOUR, on the oncoming side a bit rarer, the first after 1.3 km at the earliest. 200 to 450 m long, 21 to 30 km/h, so that a driver can stay behind it. The lane next to the middle keeps to the middle, the two others away from it: between them an emergency lane of 3.35 m is open around `x` = 3.5 (oncoming -3.5). Whoever comes up from behind brakes, opens it 120 m before and switches the hazard lights on. Nobody changes lanes there or reacts to the light horn.
- **Lanes (user 2026-12-26):** 1 to 4 for each direction. With one lane nobody can change it: the traffic there drives 112 to 125 km/h on the own side and 82 to 95 km/h on the other one, with bigger gaps, and whoever is flashed at pulls over to the shoulder for about 5 s (`aside`, over 2 s, back over 2 s) and stays there longer while a driver is beside or right behind. In a jam all of them stand on the shoulder, and the emergency lane of 2.3 m or more is around `x` = 1.15. Wrecks always end on the shoulder. Nothing falls back to keep a way open, the way past is the shoulder trick or the other side.
- **Out of control (user 2026-12-26):** a vehicle that is hit hard enough slides (`slideAfter` in `RacerHits.kt`) and takes others along it slides into. The same two count once a second. Whoever comes up behind brakes with at most 10 m/s², so it can end in a pile-up. Afterwards it stands like a wreck: it is a REAR, the traffic goes around it. When such cars leave no lane open, they are moved to the edge of the road 3 s later (another `slide`, 2.5 s). A WRECK never slides.
- **Impact (user 2026-12-26):** `share`, `damageShare` and `deadlyFrom` in `CrashImpact` (`RacerHits.kt`). `share` is for speed, control and boost, `damageShare` for health and the lasting loss of top speed. The points below are for HARD and are multiplied by `damageShare`, those of a ram too. NONE slows a car down like NORMAL, but costs no health at all (user 2026-12-27), and with NONE and SOFT a HEAD_ON is never the end at once. Pushes and sliding traffic are the same in every setting.
- **Wrecks:** the car of whoever is out stays as a `WRECK`, rolls out within 2 s and has its hazard lights on. Mostly in its lane, 1 in 4 on the shoulder, and always there when another wreck lies within 80 m. From the wrong side 4 of 10 slide back to the own side. The traffic changes lanes around it. Hitting it is a REAR and pushes it on a bit. It is gone 150 m behind the last driver.
- **Mostly a way through:** three vehicles of the own side next to each other are avoided, wrecks counted: when their speeds or braking would lead there within 8 s, the last one falls back. It still happens now and then in dense traffic, then one has to brake or use the other side (wanted, user 2026-12-26). In a jam the emergency lane is the way.
- **HEAD_ON:** out at once when enough of the car is hit (HARD: half, NORMAL: three quarters) (`isDeadly`), also right after another hit. With less it costs 50 points and more, up to 120 at full strength where it is not deadly: the car keeps 60 % of its speed, spins and is pushed aside. With less than 35 cm of the car in the way it is only a SCRAPE. The same from the side: whoever gets shoved in is hit.
- **REAR:** by the strength, from the difference of the speeds (full from 150 km/h on) and how much of the car is hit: from a jolt of 5 km/h without a spin down to a standstill and 0.9 s of spin with 40 % of the steering and no gas. Then 0.6 to 1.5 s in which no vehicle of the own side can be hit again. When the protection ends inside a vehicle, that one is no new hit for 1 s more, or until the car is free of it.
- **Slower after hard hits (user 2026-12-26):** a REAR from strength 0.5 on costs 4 to 10 % of the top speed for the rest of the race, a survived HEAD_ON 10 %, never below 70 % (`powerLost`, `RacerCar.power`). A boost stays as fast as in a new car. No frame tells it: every phone knows it of its own car, the server of those it drives.
- **SCRAPE:** from the side: pushed away, 15 % slower. **RAIL:** what goes into it is lost, along it the car goes on with some friction, one hit in 0.5 s at most. Up to about 80 degrees the rail turns the nose along itself, with gas also from a standstill and below 40 km/h right beside it; straight into it the car stands and needs the reverse gear. Below 50 km/h it brakes less, so the gas gets a slow car away from there (user 2026-12-30). It costs 1 to 8 points up to 36 km/h into it, then up to 100 at 160 km/h (`railDamageOf`). **Along it through a hard bend (user 2026-12-28):** what the bend needs and the tires don't hold (`railPressure`) presses the car on: it slows down hard, and every 0.5 s it is a new hit that costs health like one with 1 s of that pressure as its speed. With NORMAL a sharp bend at 200 km/h is over 1.3 to 1.5 s sooner than for somebody who brakes and costs 26 to 34 points, a hairpin more than any car has. With NONE it costs only speed: the rail holds harder there, and the car gets no gas for 1.5 s. Where the tires hold the bend, touching the rail stays cheap.
- **Health:** the same in both modes. REAR costs 4 to 34 points by its strength, RAIL as above, SCRAPE 1 to 5, a ram 3 to 12 for the one who is pushed (half as much again beside a jam) and a third of it for the one who rams (not below 1 point left). None of it heals. While a car is protected only HEAD_ON and rams cost something. At 0 the driver is out. While the server drives for somebody whose phone is silent, 1 point stays in the first 30 s of the silence.
- **Ram:** decided by the server from the last places of both, and the same two only again after they were half a car's width apart. A heavier car pushes harder and is pushed less, by the weights in `RacerCars.kt`. Two cars in the same place without anybody ramming are moved apart with a soft `ram`, which does not count in the standings.
- **Leaning (user 2026-12-27):** after they touched, whoever leans on another car goes sideways with it at one speed, so both point the same way, between what the two drivers steer to and nearer to the heavier car. Pushed into the next car, all three do. Against a rail or a vehicle of the traffic nobody goes sideways any more. Who steers away is free at once. The server does that on every tick for the cars it drives (`RacerLean.kt`), every phone does it for its own car, no frame.
- **Bends (user 2026-12-27):** no bend is driven by itself, however gentle. A tight bend (radius 200 to 280 m with NORMAL, 150 to 230 m with STRONG) may also need the brake, `RacerRoad.nextTightBend` tells it early, `paceFor` how fast holds. With STRONG and a finish, 30 % of the tight ones are sharp (`isSharp`, radius 55 to 80 m, 63 to 90 degrees). The road can be on the way back below a car that points the other way: `RacerRoad.bendAt` has one sign for both directions.
- **Pass (user 2026-12-28):** `curves` EXTREME. Uphill with 13 %, beside a shortcut 4.5 %, 150 to 290 m straight on, then a hairpin of 165 degrees, to the right and to the left in turn, no other bends. About 60 to 90 km/h hold in a hairpin, by the car and `lanes` (user 2026-12-29: fits drifting). The traffic drives 32 to 42 km/h everywhere on a pass, also between the hairpins, so no frame has to tell a speed at every one; jams are slower. Computer drivers brake for every hairpin, also when they don't look at the traffic, and don't go to the wrong side 110 m before one or in it.
- **Hills:** up to 12 %, uphill the gas does less and downhill more, never above the normal top speed. The brake and a boost don't change.
- **Turned by a hit (user 2026-12-28):** hit at a rear corner, firmly from the side or clearly faster, the nose turns (`turningBy` in `RacerHits.kt`), the car goes on where it went. Its driver catches it by steering to the other side than it points. **Only with HARD** a firm hit turns it past 90 degrees: then nothing brings it back, it rolls out backwards and stays that way around, and its driver has to turn back alone. With NORMAL and SOFT it always comes back, with NONE nobody turns. Afterwards it is protected for 1.5 s, also against HEAD_ON as long as it slides or points the wrong way. The same car can't be turned again within 2 s. A sliding car takes no part in the leaning.
- **Mountain pass (user 2026-12-28), `curves` EXTREME:** one hairpin after the other (`RacerRoad.hairpins`), alternating sides, legs of 150 to 290 m between them, 13 % uphill (4.5 % beside a shortcut), no jams. Each turns by about 165 degrees, so that the legs move apart; the radius (17 to 24 m) depends on `lanes`. About 60 to 90 km/h hold. A fast hit into the rail costs a lot of health, so nobody gets far without braking. The traffic drives 32 to 42 km/h and changes no lane there.
- **Head-on (user 2026-12-28):** `strength` is how much of the car is hit times how fast the two come together, 1 from 160 km/h on. So with NORMAL a full hit is the end from 120 km/h together, with HARD from 80. A slower one costs speed and health, the car gets out of the way, and the other vehicle slides or stops with its hazard lights on and drives on after 2.5 s. It is a HEAD_ON whenever the two come towards each other (`Vehicle.comesTowards`), also on the own side against the direction of the race; driving along with the oncoming traffic, it is a REAR.
- **Far left edge (user 2026-12-28):** no safe place. About 3 of 10 vehicles of the outermost oncoming lane drive close to the edge (an ended `aside` that is not 0). Every 700 to 1300 m cars stand on the oncoming side after an accident: normal oncoming vehicles with speed 0, `hasHazards` and an ended `slide`. One is always at the edge, 4 of 10 times they close the whole oncoming side. The own side always stays free.
- **Shortcuts (user 2026-12-27):** ways through the forest or a tunnel, on both sides, never with `curves` NONE (`RacerShortcuts.kt`, no frame: everybody gets the same from `road`). The road is straight for 120 m where one leaves and comes back, the way itself bends off, and nobody gets on it without steering. The way in is tight and narrow (about 120 to 145 km/h, steering early), the way out easy; whoever hits the tip beside it hard loses the grip for 1.1 s as in a sharp bend. On one `x` is beyond the rail and `place` grows faster than the speed (`gainAt`). A TREE is a hard hit: slower by speed and how much of the car is in the way, a spin, pushed aside, 8 to 40 points, then protected like after a REAR. A LOG costs up to 40 % of the speed and 3 to 12 points, no spin. Mud slows down towards 80 km/h, not during a boost, and is no hit. Each tree and log counts once for every driver. Whoever goes out there leaves no wreck. Computer drivers take none and leave whoever is on one alone, the light horn clears no lane from there, and the boost doesn't fill beyond the left rail.
- **Shortcuts on the pass (user 2026-12-28), `curves` EXTREME:** from one leg to the next one past every second hairpin (80 %), on its inner side, `ShortcutKind` GRAVEL (little grip, a log), FOREST (trees), BRIDGE (one car wide, no rails) and DARK_TUNNEL. Some of FOREST and BRIDGE have a `jump`: a ramp and a gap of 7 m, from about 33 km/h on the car lands behind it, in the air no wheel and no pedal counts. Whoever falls: see `fell`. Computer drivers don't take them.
- **Light horn:** no pause for the driver. It reaches 5 s ahead at the driver's speed, at least 90 m, and only the driver's own lane. About 8 of 10 vehicles there indicate at once and move over within 1.8 s, each with a delay of 0.15 to 0.8 s; trucks less often. Whoever has no room indicates, changes the speed a bit and moves as soon as there is some, within 3 s. Nobody else pulls into that lane for 4 s. About 1 in 15 is `grumpy`: it stays, or cuts in from the next lane, never so late that less than 1.5 s are left. A vehicle makes up its mind once for every driver, however often they flash. All of it comes as `changed`.
- **Boost:** a pass with less than 0.8 m at 120 km/h or more fills 15 %, past an oncoming vehicle 25 %, past one in a jam 2 %, a second on the wrong side 8 %, a second of drifting 12 % from 50 km/h along the race on, also on a shortcut. Without traffic every second fills 4 % (`EMPTY_ROAD_FILL`), so it is full after 25 s, drifting comes on top and the wrong side gives nothing extra (user 2026-12-30). Full: 3 s by the button. The server keeps its own count from the `drive` frames and allows for 20 % less.
- **Checks:** `turnSpeed` is at most 10, or it is a `BAD_DRIVE`. A `drive` must be newer than the last one, in the road, and not farther away, in both directions, than the top speed of the car (50 more, as much as a push from behind can give, and with a boost another 50) allow since the last one, with 3 % and 6 m to spare; what was used of the 6 m comes back with 1 m a second. A `hit` must be near that vehicle at that time; an unknown or far one is ignored. Whoever drives through an oncoming vehicle without telling it is out all the same, when both the places before and after it say so. On a shortcut `place` grows `gain` times as fast (5 to 7 on a pass), so there it is that much more. After a time without reports a `boost` counts although the server has seen too few close passes: it adds what may have been missed, once and for 30 s.
- **FINISH:** over the line first, the moment is worked out between two `drive` frames. Only in the direction of the race. It ends 60 s after the first one who finishes (user 2026-12-28), when everybody is in or out, or after 2 minutes and 90 s for every kilometer. When nobody gets there, whoever came farthest wins. Who is not in is ranked behind by the distance, who is out behind those.
- **LAST_DRIVER:** a line starts 300 m behind the start and gets faster and faster, whoever it catches is out (user 2026-12-28, `RacerChaser.kt`): 60 km/h and 40 more every minute, on a pass 30 and 15, without traffic there 30 and 25 (user 2026-12-30, or nobody would be caught). Until one is left, at most 10 minutes; then the distance decides. Out within 300 ms: more distance is the better rank.
- **Computer drivers:** take different cars. Three characters: careful ones stay on the own side and drive at 85 to 92 % of the top speed of their car, the others at 95 to 100 %. Racers overtake on the wrong side when nobody comes for long enough, and ram whoever is beside them anyway. Rammers get the heavy cars, go next to another driver and push when a vehicle or the oncoming traffic is on the other side, and now and then without any reason. Now and then the last two don't look at the oncoming traffic, and all of them don't look at the traffic at all for 0.8 to 2 s and stay in their lane, so some go out. Some also brake too late. `botLevel` changes how fast they react, how often they do such things and how late they brake, `"EASY"` drives 10 % slower too. They flash when somebody slower is in their lane. Never two of them after the same driver, no ram in the first 5 s, and after a ram that driver has 5 to 9 s of calm. They go for whoever is nearest, a person counts as 30 m nearer. As slow as the traffic around them they fall back to get into a free lane. The traffic behind brakes calmly for a slow driver.
- **How many computer drivers go out** (measured 2026-12-27, 16 races of 7 each, impact NORMAL, three lanes, 5 km):

  | `botLevel` | FINISH NORMAL | DENSE | RUSH_HOUR | LAST_DRIVER NORMAL | DENSE | RUSH_HOUR |
  |---|---|---|---|---|---|---|
  | `EASY` | 44 % | 41 % | 15 % | 258 s | 264 s | 345 s |
  | `MEDIUM` | 25 % | 38 % | 11 % | 243 s | 223 s | 341 s |
  | `HARD` | 15 % | 16 % | 3 % | 291 s | 258 s | 349 s |

  Wanted for `MEDIUM`: NORMAL 15 to 20 %, DENSE and RUSH_HOUR 25 to 45 %, LAST_DRIVER 4 to 5 minutes. RUSH_HOUR stays below it: looking away longer in slow traffic brought 21 %, but NORMAL 35 %. The values are in `RacerSkill.random` and `RacerBotLevel` (`RacerBot.kt`, only on the server), `RacerBalanceTest` checks them.
- **Alone** (1 driver without computer drivers): until the finish, or until out.
- **Connection lost:** after 1 s without a `drive` the car rolls out along the road, driven by the server; after 10 s a computer driver takes it over, after 30 s it is out.

## Error codes (`error.code`)

`BAD_DRIVE` (a `corrected` comes too), `NOT_READY` (boost not full). Others: `NOT_PLAYER`, `NOT_RUNNING`, `OUT`, `BAD_MESSAGE`.
