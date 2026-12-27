# Street race: cars that slide - Plan
Status: in progress · Date: 2026-12-27

## Goal
Like in a real racing game: whoever hits another driver at the rear corner turns their car sideways. The driver has to catch it by steering. The same driving model is the base for drifting on the curved roads (`game-94`).

## Checked before the start (2026-12-27)
The other agent's push (`7ccb1343`) changes no shared file and no frame of the race. New is `botLevel` (`RacerBot.kt`): computer drivers look away for 0.8 to 2 s and brake late now and then. While they look away they only turn the wheel for the bend, nothing else.

## Scope / non-goals
- In this beta: the slide after a hit at the rear corner, for people and computer drivers.
- Prepared, not switched on: starting a slide on purpose (drifting). It comes with `game-94`, on a straight road it has no use.
- Not part of it: the traffic, it already slides (`slideAfter`). Pushing side by side, that is the even push (`RacerLean.kt`).

## Decisions
| # | Question | Decision | Why | Date |
|---|---|---|---|---|
| 1 | What happens to the car | It stands sideways and can't be steered normally. The driver steers against it, then it goes back into the driving direction. Until then it can crash into other cars | user | 2026-12-27 |
| 2 | When does a hit do that | Only a real one: at the rear corner, with a firm push or clearly faster. A soft touch only pushes. Not again within some seconds | user | 2026-12-27 |
| 3 | When is it built | Now, into this beta. The release waits for it | user | 2026-12-27 |
| 4 | Drifting | The slide belongs to the driving model, so that drifting can use it later | user | 2026-12-27 |
| 5 | Does a slide itself cost health | No. Only the hit itself and what the car crashes into | user | 2026-12-27 |
| 6 | Pause until the same car can be turned again | 2 s, normal pushing still works | user | 2026-12-27 |
| 7 | Crash impact | HARD: full. SOFT: turns less and is caught faster. NONE: no slide, only pushing as before | user | 2026-12-27 |
| 8 | When does building start | After the other agent, who works on this server on another device, has pushed to `beta` with files that explain its changes. Then this plan is reworked and the server side starts at once, the app side later. Together with the curved road, obstacles in the forest and maybe jumps | user | 2026-12-27 |
| 9 | Release | The beta release waits for all of it: slide, curved road and forest. This replaces "curves only after the release" from 2026-12-26 | user | 2026-12-27 |
| 10 | Obstacles in the forest | Only on shortcuts: openings in the side barrier lead onto a narrow path with trees, logs and mud, shorter but risky. The road itself stays free of them | user | 2026-12-27 |
| 11 | Jumps | Later, not in this release | user | 2026-12-27 |
| 12 | Curves setting | NONE, NORMAL, STRONG in the lobby, NORMAL is the default as soon as the pull in bends is in | user, asked by the app session | 2026-12-27 |
| 13 | Hills | They affect driving: uphill slower acceleration, downhill faster, never above the normal top speed. A few steep ones up to 12 %. Replaces "only to look at" from the same day | user, asked by the app session | 2026-12-27 |
| 14 | Shortcuts on the left | Yes, on both sides. Crossing the oncoming traffic is the wanted risk | user, asked by the app session | 2026-12-27 |
| 15 | Whom the numbers fit | "The goal is not that the computer drivers are really good, but that normal users can drive." | user, told by the app session | 2026-12-27 |
| 16 | Computer drivers | They only have to be a little annoying. They don't have to reach the finish | user | 2026-12-27 |
| 17 | Who drives the bend | The driver: "the car does not follow the bend at all. The user has to really turn by himself that he gets the bend." Replaces the grip limit of 14 m/s² below which nobody had to do anything | user, told by the app session | 2026-12-27 |
| 18 | Way of the shortcuts | They leave the road at "a completely different angle", and there is also a tunnel where one sees the light at the end. The road goes around a hill, the shortcut through it | user, told by the app session | 2026-12-27 |
| 19 | Shape of the forest | May be curvy. Only the entry is small, inside it is a little wider with trees, so that several drivers can take different ways through at the same time | user | 2026-12-27 |
| 20 | Bigger shortcuts | Some may be bigger, "like skip 2 turns" | user | 2026-12-27 |
| 21 | Feel | "A mix between Mario Kart and Traffic Racer", the guideline for every number | user, told by the app session | 2026-12-27 |
| 22 | Sharp bends | "some even harder turns that the user really has to brake really hard in the hard mode": only with STRONG and a finish | user, told by the app session | 2026-12-27 |
| 23 | Straight on, always | "The car should never follow the street, not even on small turns. It should always drive straight. The user has to do every turning." and "If I am not able to steer, then I will drive into the wall". Also into a shortcut only by steering, "one continuous curve". Replaces that whoever goes straight on finds the way in | user, told by the app session | 2026-12-27 |
| 24 | Not braking for a sharp bend | Must not be faster than braking: lost grip and a strong brake at the outer rail (`RAIL_PRESS`) | server side, follows from 22, for the user to try | 2026-12-27 |
| 25 | How often shortcuts come | Decided after playing | user | 2026-12-27 |
| 26 | Way into a shortcut | "I want it to be hard to take, but also to give real time", the gain moderate ("I don't mean really big"), and whoever tries and misses it has a disadvantage | user, told by the app session | 2026-12-27 |

## Reuse
- `RacerCar` (shared file) moves every car, on phones and on the server: the slide goes in there once. `spinUntil` (up to 0.9 s with less steering) stays for hits from behind.
- `Vehicle.extentAt` (`RacerTraffic.kt`) has the width and length of a turned vehicle: the same formula for the cars of drivers, taken out as one shared function.
- `ram()` (`RacerHits.kt`) finds out who hits whom and how hard: it gets the new case.
- `CrashMotion` in the app already turns cars in the picture. The real angle has to replace it during a slide, not come on top.

## Design
- `CarState` gets `turn`: the angle between where the car points and the direction of the road, in radians, positive to the right. 0 as long as the tires grip. `RacerCar` also keeps how fast it turns.
- The angle counts from the direction of the road, not from a fixed one, so it stays right in a curve.
- **Start:** the hit gives the car a turning speed, by strength, weights and how far behind the middle it is. The rear goes away from the one who hits.
- **During it:** the tires brake the car, more the more it stands across. The gas hardly helps. Steering against the slide turns the car back, steering into it makes it worse, without steering it comes back slowly by itself, so nobody is stuck. Never more than about 100 degrees.
- **End:** nearly straight and hardly turning: the tires grip again.
- **Crashes:** the car is as wide as it stands across, against the traffic, the rail and other drivers.
- **Computer drivers** steer against it, each as well as its skill allows.
- **Drifting later:** another way to start the same slide, by brake and steering in a curve.

Fields, all new and at the end of the frame:
- `drive`, `driven`, `driver`, `corrected`: `turn` (radians) and `turnSpeed` (radians per second, both positive to the right, 0 when it grips). The speed is there so that the others turn evenly between two reports.
- `ram`: `turning` (radians per second for `toId`, 0 for every other ram). Only from the server, the phone starts to slide when the frame arrives.

Agreed with the app side (2026-12-27):
- One step of the slide (angle, turning speed, braking, steering, seconds) is a shared function that needs no `RacerCar`: phones only have the last report of the others.
- A car that slides is not part of a leaning row (`leanOnEachOther`). Whoever touches it does so as a normal hit, with its real width.
- One hit never starts `spinUntil` and a slide together.

## Curved road (draft, agreed with the app side 2026-12-27, not approved by the user)
- `place` stays along the road and `x` across it. Hits, traffic and `ram` keep calculating on a straight road, the picture bends.
- New shared file `RacerRoad.kt`, a class from (seed, curviness, finish or null): `bendAt(place)` in 1/m, positive to the right, `heightAt(place)` for the picture and `slopeAt(place)` that fits it. Straight for the first 300 m and around the finish. Every piece is computed from its index (LAST_DRIVER has no end), with an own small random generator and whole numbers for every decision, so both sides get the same road.
- `start` and `snapshot`: `road` (own seed, not that of the match) and `curves` (NONE, NORMAL, STRONG), also a lobby setting.
- Bends (decision 17), `steeredAfter` in `RacerPhysics.kt`, the same function for the own car and for those of others: with a straight wheel the car goes straight on, so it gets speed² * bend faster to the outside every second. The wheel has to make up for `BEND_SECONDS` (0.45) * speed² * bend, then the car stays in its lane, more goes to the inside. In between it is even. That is about half of the wheel for radius 380 m at 216 km/h and two thirds for 200 m at 180 km/h. A full wheel holds 200 m up to about 200 (van) to 240 km/h (sports car). `BEND_SECONDS` is the number to change after the test on the phone. Never tighter than 150 m in LAST_DRIVER, where the lowest speed rises to 160 km/h. What the wheel does not hold stays as drift (`Steered`) until it is steered back, on a straight road too.
- Hills: `accelerationAt` and `speedAfter` get the slope, minus 9.81 * slope. Calculated: 12 % takes about a third of the acceleration at 80 % of the top speed and 8 to 13 km/h of the top speed, 6 % is hardly noticeable. Most hills are gentle, a few go up to 12 %, no steep downhill right before a tight bend. Boost, brake, traffic and wrecks don't change, and nobody falls below the lowest speed of LAST_DRIVER. `curves` NONE is flat too. Comes with step c.
- `LeaningCar.steersTo` gets the pull of the bend added, or cars that lean on each other would cancel the bend. The slide step gets the bend, because `turn` counts from the direction of the road.
- Computer drivers turn the wheel as the bend needs it and brake where 70 % of it is not enough, no more effort than that. The traffic follows its lane.
- `RacerRoad.kt` also tells where the next tight bend starts and to which side, for a sign in the app.
- **Numbers for people (decision 15):** a bend starts over 70 m, so there is time to react. First numbers from a simulated normal player: sees the car 0.45 s late, turns the wheel 30 % too little or too much, brakes late. On NORMAL it gets through nearly every bend with at most a touch of the rail and catches most slides. All numbers are constants in one place, the final ones come from the user's test on the phone. The races of computer drivers only check that nothing breaks and no car is far off.
- Shortcuts (decisions 18 and 19): the geometry is `RacerShortcuts.kt` and the detours in `RacerRoad.kt`, both written by the app session. Everything goes by (`place`, `x`) of a car: `roomAt` (edges instead of the two rails), `gainAt` (factor on `place`), `bendAt` (the bend of the road or of the path), `turnBetween` (the angle where the path leaves or joins the road) and the obstacles with id, kind, place, x and size. `isPossible`, `stateAt` and the app use the same functions. The frames stay as they are.
- Measured on 300 roads of 5 km with NORMAL: 1.39 shortcuts a race, 15 roads have none, 15 have no steep hill. With STRONG 1.31, 24 and 55, and 1.7 sharp bends a race, 59 roads have none of those. About a third go past two hills (1340 m of wood), the others past one (wood or tunnel). They are 6 to 10 s shorter at 160 km/h; after braking for the way in and around the trees about 4 to 6 s are left in a tunnel and up to 2 s in a small wood (measured by the app session).
- A tree is a hard hit (`HitKind.TREE`), a log a bump (`HitKind.LOG`), `id` is the number of the obstacle. Mud only slows down, not during a boost. Whoever goes out on the way leaves no wreck.
- No boost for the wrong side while on the way. Computer drivers take no shortcuts and leave whoever is on one alone.
- Order: a) road, b) slide, c) pull in bends, d) shortcuts. `curves` stays NONE by default until c) is in.
- `RacerRoad.kt`: first version from the server side, the app side adjusts the look.

## Compatibility + migration
The street race was never released, so app and server change together. The test server and the beta apps have to be updated at the same time. Nothing is stored.

## Security + privacy
The phone tells `turn` for its own car only. The server checks that it is a number within the allowed range, and that a phone doesn't stay across for free: while it slides, the lowest speed and the way are checked as before. Who hit whom and how hard is decided by the server only.

## Steps
1. Shared driving model: `RacerPhysics.kt`, `RacerCar.kt`, `RacerHits.kt`, `RacerTraffic.kt`, `RacerCarTest.kt`. Check: caught within about 1 to 1.5 s by steering against it, worse without.
2. Server: `RacerMatch.kt`, `RacerFrames.kt`, `RacerDriver.kt`, `LiveRacerTest.kt`, `docs/live-racer-frames.md`. Check: only real hits at the corner, not twice within the pause, hostile values refused.
3. Computer drivers: `RacerBot.kt`, `RacerBalanceTest.kt`. Check: they get through, nothing breaks. The simulated normal player catches most slides.
4. App (other session): the same shared files, the picture of the angle, own control.
5. Test on real phones by the user.

## Done criteria + verification
Checksums of the shared files are the same on both sides, all race tests pass, no car is far off in the balance races, the simulated normal player gets through, and the user has turned somebody around on real phones.

## Open points
- Slide with crash impact NORMAL (the default), which was missing in the question for decision 7: proposal by `CrashImpact.share`, between SOFT and HARD.
