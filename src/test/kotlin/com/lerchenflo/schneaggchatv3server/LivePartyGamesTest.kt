package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.blackjack.BlackjackLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.blockfall.BlockfallLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.boomgrid.BoomGridLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.chess.ChessLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.drawguess.DrawGuessLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.engine.BotSeat
import com.lerchenflo.schneaggchatv3server.games.live.elements.ElementsLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameDefinition
import com.lerchenflo.schneaggchatv3server.games.live.engine.LobbyPlayer
import com.lerchenflo.schneaggchatv3server.games.live.engine.SeatIds
import com.lerchenflo.schneaggchatv3server.games.live.engine.toTakeOver
import com.lerchenflo.schneaggchatv3server.games.live.jass.JassLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.maze.MazeLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.oddoneout.OddOneOutLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.party.Party
import com.lerchenflo.schneaggchatv3server.games.live.party.PartyGuest
import com.lerchenflo.schneaggchatv3server.games.live.party.PartyLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.protocol.LiveFeatures
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.rodeo.RodeoLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.runner.RunnerLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.salt.SaltLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.schneaggguess.GuessPhotos
import com.lerchenflo.schneaggchatv3server.games.live.schneaggguess.SchneaggguessLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.SchneaggIoLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.SchneaggoLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.swipe.SwipeLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.tower.TowerLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.turnbased.fourinarow.FourInARowLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.turnbased.tictactoe.TicTacToeLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.undercover.UndercoverLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.whowroteit.WhoWroteItLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.wordle.WordleLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.yatzi.YatziLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.MapillaryClient.PhotoUrl
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.SchneaggguessPhotoPicker.PickedPhoto
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.SchneaggguessService
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessPhoto
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessRegion
import io.mockk.every
import io.mockk.mockk
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant
import org.bson.types.ObjectId
import org.junit.jupiter.api.Test

/** Parties with the real games: which ones can be drawn, and whole matches of them one after the other. */
class LivePartyGamesTest {

    private object Photos : GuessPhotos {
        private val now = Instant.fromEpochSeconds(1_800_000_000)
        override fun pick(region: SchneaggguessRegion, playerIds: List<ObjectId>, count: Int) = (1..count).map {
            val photo = SchneaggguessPhoto(
                regionId = region.id, imageId = "secret$it", lat = 47.4, long = 9.7, photographer = "maria", panorama = true,
                compassAngle = 90.0, addedAt = now, lastCheckedAt = now,
            )
            PickedPhoto(photo, PhotoUrl("https://cdn.example/$it", now + 20.days))
        }

        override fun markSeen(photo: PickedPhoto, playerIds: List<ObjectId>) = Unit
    }

    private val service = mockk<SchneaggguessService> { every { listedRegions() } answers { listOf(schneaggguessTestRegions.find("AT-8")!!) } }
    /** Without Salt!, which goes on for ten minutes when nobody does anything. */
    private val world: LiveWorld by lazy { LiveWorld(*definitions.filter { it !is SaltLiveDefinition }.toTypedArray()) }
    private val definitions: List<LiveGameDefinition> = realGames { world.time }

    private fun realGames(time: () -> Long): List<LiveGameDefinition> = listOf(
        TicTacToeLiveDefinition().also { it.now = time },
        FourInARowLiveDefinition().also { it.now = time },
        ChessLiveDefinition().also { it.now = time },
        YatziLiveDefinition().also { it.now = time },
        TowerLiveDefinition().also { it.now = time },
        BlockfallLiveDefinition().also { it.now = time },
        BoomGridLiveDefinition().also { it.now = time },
        WordleLiveDefinition().also { it.now = time },
        OddOneOutLiveDefinition().also { it.now = time },
        SwipeLiveDefinition().also { it.now = time },
        SchneaggguessLiveDefinition(service, schneaggguessTestRegions, Photos, testRoundSeconds = 0).also { it.now = time },
        JassLiveDefinition().also { it.now = time },
        TarockLiveDefinition().also { it.now = time },
        MazeLiveDefinition().also { it.now = time },
        SchneaggIoLiveDefinition().also { it.now = time },
        SaltLiveDefinition().also { it.now = time },
        SchneaggoLiveDefinition().also { it.now = time },
        RunnerLiveDefinition().also { it.now = time },
        DrawGuessLiveDefinition().also { it.now = time },
        RodeoLiveDefinition().also { it.now = time },
        RacerLiveDefinition().also { it.now = time },
        BlackjackLiveDefinition().also { it.now = time },
        UndercoverLiveDefinition().also { it.now = time },
        WhoWroteItLiveDefinition().also { it.now = time },
        PartyLiveDefinition(),
    )


    init {
        definitions.forEach { it.refreshSettings() }
    }

    private val allFeatures = LiveFeatures.ALL.toSet()

    @Test
    fun `every game that can be drawn starts without computer players`() {
        for (count in 2..8) {
            val guests = List(count) { PartyGuest(ObjectId.get(), allFeatures) }
            val players = guests.map { LobbyPlayer(it.userId, team = null) }
            val drawable = definitions.mapNotNull { Party(PartyLiveDefinition(), listOf(it)).drawNext(guests) }
            println("PARTY $count people: ${drawable.map { it.definition.gameId }}")
            assertTrue(drawable.size > 5, "$count people have more games than one party needs")
            drawable.forEach { assertEquals(0, it.definition.botCount(players, it.settings), "${it.definition.gameId} with $count people") }
        }
    }

    @Test
    fun `a party races to the finish, five kilometers in normal traffic`() {
        val guests = List(3) { PartyGuest(ObjectId.get(), allFeatures) }
        val race = Party(PartyLiveDefinition(), listOf(RacerLiveDefinition())).drawNext(guests)
        assertEquals(mapOf("mode" to "FINISH", "kilometers" to "5", "traffic" to "NORMAL", "lanes" to "3", "curves" to "NORMAL", "impact" to "NORMAL", "drift" to true, "rails" to true, "surface" to "ASPHALT", "botCount" to "0", "botLevel" to "MEDIUM", "joinRunning" to "NEW_VIEWERS"), race?.settings)
    }

    /** Nobody touches anything, so every game has to come to its end by its own clock. */
    @Test
    fun `a whole party of real games goes from match to match, also for somebody who reconnects`() {
        for (count in listOf(2, 3, 5, 8)) {
            val people = List(count) { world.player("p$it", features = allFeatures) }
            val (anna, ben) = people
            world.lobby("PARTY_LIVE", *people.toTypedArray())
            world.start(*people.toTypedArray())
            for (number in 1..5) {
                val name = "game $number of $count people: ${anna.lobby.get("party").get("games")}"
                assertEquals("RUNNING", anna.phase, name)
                assertEquals(anna.lobby.get("party").get("games").toList().last().stringValue(), anna.lobby.get("gameId").stringValue(), name)
                world.pass(5_000)
                if (anna.phase == "RUNNING") {
                    ben.disconnect()
                    world.pass(1_000)
                    ben.received.clear()
                    ben.connect()
                    assertEquals(anna.lobby.get("party"), ben.lobby.get("party"), name)
                    assertTrue(ben.all("game").isNotEmpty(), "$name: what is on the screen comes after a reconnect")
                }
                val startedAt = world.time
                while (anna.phase == "RUNNING" && world.time - startedAt < LONGEST_GAME_MS) {
                    world.pass(500)
                    // All frames of a long race for eight people don't fit into the memory of the tests
                    people.forEach { it.forgetGames() }
                }
                println("PARTY $name took ${(world.time - startedAt) / 1000} s")
                assertEquals("ENDED", anna.phase, name)
                if (number == 5) break
                people.forEach { it.send("""{"type":"rematch"}""") }
                world.pass(100)
                assertEquals("STARTING", anna.phase, name)
                world.pass(6_000)
            }
            val party = anna.lobby.get("party")
            assertEquals(5, party.get("games").toList().map { it.stringValue() }.toSet().size)
            assertEquals(party.get("winners").toList().sumOf { it.size() }, party.get("wins").toList().sumOf { it.intValue() })
            assertTrue(!party.get("winnerIds").isNull)
            people.forEach { it.send("""{"type":"leaveLobby"}""") }
            people.forEach { it.disconnect() }
        }
    }

    private fun LiveWorld.startWithFewest(definition: LiveGameDefinition): List<LivePlayer> {
        for (count in definition.minPlayers..8) {
            val people = List(count) { player("${definition.gameId}$it", features = allFeatures) }
            lobby(definition.gameId, *people.toTypedArray())
            start(*people.toTypedArray())
            // A party counts longer
            pass(3_500)
            if (people.first().phase == "RUNNING") return people
            people.forEach { it.send("""{"type":"leaveLobby"}""") }
        }
        error("${definition.gameId} doesn't start")
    }

    private fun LiveWorld.secondsUntilFree(): Long {
        val since = time
        while (manager.takenMatchPlaces > 0 && time - since < LONGEST_GAME_MS) pass(500)
        return (time - since) / 1000
    }

    @Test
    fun `every game gives its place back when all leave, lose the connection, or only a watcher stays`() {
        lateinit var places: LiveWorld
        val games = realGames { places.time } + ElementsLiveDefinition().also { it.now = { places.time } }
        places = LiveWorld(*games.toTypedArray())
        games.forEach { it.refreshSettings() }
        for (game in games) {
            val leaving = places.startWithFewest(game)
            assertEquals(1, places.manager.takenMatchPlaces, game.gameId)
            leaving.forEach { it.send("""{"type":"leaveLobby"}""") }
            assertEquals(0, places.manager.takenMatchPlaces, "${game.gameId}: everybody left")
            assertEquals(0, places.runningTimers, "${game.gameId}: everybody left")

            places.startWithFewest(game).forEach { it.disconnect() }
            val afterLoss = places.secondsUntilFree()
            assertTrue(afterLoss <= 61, "${game.gameId}: $afterLoss s after everybody lost the connection")
            assertEquals(0, places.runningTimers, "${game.gameId}: everybody lost the connection")

            val watched = places.startWithFewest(game)
            val watcher = places.player("watcher", features = allFeatures)
            watcher.send("""{"type":"joinLobby","lobbyId":"${watched.first().lobby.get("lobbyId").stringValue()}","asSpectator":true}""")
            watched.forEach { it.send("""{"type":"leaveLobby"}""") }
            val afterLeaving = places.secondsUntilFree()
            assertTrue(afterLeaving <= 61, "${game.gameId}: $afterLeaving s with a watcher")
            watcher.send("""{"type":"leaveLobby"}""")

            val idle = places.startWithFewest(game)
            val untouched = places.secondsUntilFree()
            assertEquals(0, places.manager.takenMatchPlaces, "${game.gameId}: nobody plays")
            idle.forEach { it.send("""{"type":"leaveLobby"}""") }
            println("PLACES ${game.gameId}: lost connection $afterLoss s, only a watcher $afterLeaving s, connected but nobody plays $untouched s")
        }
    }

    private companion object {
        const val LONGEST_GAME_MS = 20 * 60_000L
    }
}
