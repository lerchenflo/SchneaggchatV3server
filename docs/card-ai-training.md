# Training the computer players of the card games

Jass, Tarock and Schneaggo have a trained computer player: `JassAgent`, `TarockAgent`, `SchneaggoAgent`. Each reads one file, `src/main/resources/games/<game>/nets.bin`. The server never trains; it is done by hand on a computer, with the code in `src/test/kotlin/.../cardai/`.

## Start
The commands are not in `build.gradle.kts` (user, 2026-12-24). Paste the block at the end of this file there, and don't commit it.

```
./gradlew cardTrain -Pgame=tarock -Pminutes=480 -Pstart=goon -Pnets=build/card-ai/tarock.bin -Psize=128,256,128 -Pthreads=6 -Ptrust=0.7 -Prate=0.004
./gradlew tarockArena -Pbots=AI,AI2 -Pnets=<new file> -Pnets2=<old file>
```

- `-Pstart`: `new` begins from nothing, `goon` goes on with the file, `grow` makes its nets bigger first. All options: `Train.kt`.
- `-Pnets` is overwritten by the training: copy the net of the server there first, never train on the file in `src/main/resources`.
- A long training makes the computer hot. `-Prest=0.35` lets it rest a third of the time.
- Not at the same time as the arena or the tests: it gets much fewer rounds then.

## What worked
| Game | Size | Trust | Rounds | Start |
|---|---|---|---|---|
| Tarock | 128,256,128, grown from 96,192,96 | 0.7 | about 88 million | rate 0.004, batch 256 |
| Schneaggo | 96,192,96 | 1.0 (0.85 was bad with 2 players) | 4.1 million | 40 minutes, more brings little |
| Jass | see [jass-bot-rules-plan.md](jass-bot-rules-plan.md) | | 19.8 million in the last night | |

## A new net into the server
1. Let it play against the one before in the arena. Only when it leads by more than the margin of error with every way to sit, take it.
2. Copy it to `src/main/resources/games/<game>/nets.bin` and run the tests of the game; they also check that the higher level still wins.
3. When the inputs of a net change (`*NetInputs.kt`), every old file is useless: train again from the start.

## Gradle commands
```kotlin
// Tournament of the Jass computer players, by hand: ./gradlew jassArena -Pbots=EASY,MEDIUM,HARD -Pgame=ALL -Pprecision=1
tasks.register<JavaExec>("jassArena") {
    group = "verification"
    description = "Lets the Jass computer players play against each other"
    classpath = sourceSets["test"].runtimeClasspath
    mainClass = "com.lerchenflo.schneaggchatv3server.JassArenaKt"
    systemProperty("nets", providers.gradleProperty("nets").getOrElse("src/main/resources/games/jass/nets.bin"))
    systemProperty("partner", providers.gradleProperty("partner").getOrElse(""))
    args(
        listOf("bots" to "EASY,MEDIUM,HARD", "game" to "ALL", "precision" to "3", "from" to "1", "against" to "")
            .map { (name, usual) -> providers.gradleProperty(name).getOrElse(usual) },
    )
}

// Trains the nets of a card game by letting it play against itself, see cardai/Train.kt: ./gradlew cardTrain -Pgame=jass -Pminutes=10
tasks.register<JavaExec>("cardTrain") {
    group = "verification"
    description = "Trains a learning computer player"
    classpath = sourceSets["test"].runtimeClasspath
    mainClass = "com.lerchenflo.schneaggchatv3server.cardai.TrainKt"
    maxHeapSize = "4g"
    val game = providers.gradleProperty("game").getOrElse("jass")
    args(
        listOf("game" to game, "minutes" to "10", "nets" to "build/card-ai/$game.bin", "start" to "new", "size" to "96,192,96", "threads" to "8", "rest" to "0", "trust" to "0.5", "batch" to "256", "rate" to "0.001")
            .map { (name, usual) -> providers.gradleProperty(name).getOrElse(usual) },
    )
}

// Tournament of the Tarock computer players, by hand: ./gradlew tarockArena -Pbots=AI,TODAY -Pseconds=60
tasks.register<JavaExec>("tarockArena") {
    group = "verification"
    description = "Lets the Tarock computer players play against each other"
    classpath = sourceSets["test"].runtimeClasspath
    mainClass = "com.lerchenflo.schneaggchatv3server.TarockArenaKt"
    systemProperty("nets", providers.gradleProperty("nets").getOrElse("build/card-ai/tarock.bin"))
    systemProperty("nets2", providers.gradleProperty("nets2").getOrElse(""))
    args(listOf("bots" to "AI,TODAY", "game" to "ALL", "seconds" to "60", "from" to "1").map { (name, usual) -> providers.gradleProperty(name).getOrElse(usual) })
}
```
