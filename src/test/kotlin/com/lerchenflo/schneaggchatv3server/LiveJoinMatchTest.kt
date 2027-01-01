package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.blockfall.BlockfallLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.boomgrid.BoomGridLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.chess.ChessLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.engine.BotIds
import com.lerchenflo.schneaggchatv3server.games.live.engine.BotSeat
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameDefinition
import com.lerchenflo.schneaggchatv3server.games.live.engine.SeatIds
import com.lerchenflo.schneaggchatv3server.games.live.engine.toTakeOver
import com.lerchenflo.schneaggchatv3server.games.live.jass.JassLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.maze.MazeLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.oddoneout.OddOneOutLiveDefinition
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
import com.lerchenflo.schneaggchatv3server.games.live.wordle.WordleLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.yatzi.YatziLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.MapillaryClient.PhotoUrl
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.SchneaggguessPhotoPicker.PickedPhoto
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.SchneaggguessService
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessPhoto
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessRegion
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.bson.types.ObjectId
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/** A viewer takes over a computer player of a running match, or plays the next one (docs/done/join-running-game-plan.md). */
class LiveJoinMatchTest {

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
    private val world: LiveWorld by lazy { LiveWorld(*definitions.toTypedArray()) }
    private val definitions: List<LiveGameDefinition> = listOf(
        TicTacToeLiveDefinition().also { it.now = { world.time } },
        FourInARowLiveDefinition().also { it.now = { world.time } },
        ChessLiveDefinition().also { it.now = { world.time } },
        YatziLiveDefinition().also { it.now = { world.time } },
        TowerLiveDefinition().also { it.now = { world.time } },
        BlockfallLiveDefinition().also { it.now = { world.time } },
        BoomGridLiveDefinition().also { it.now = { world.time } },
        WordleLiveDefinition().also { it.now = { world.time } },
        OddOneOutLiveDefinition().also { it.now = { world.time } },
        SwipeLiveDefinition().also { it.now = { world.time } },
        SchneaggguessLiveDefinition(service, schneaggguessTestRegions, Photos, testRoundSeconds = 0).also { it.now = { world.time } },
        JassLiveDefinition().also { it.now = { world.time } },
        TarockLiveDefinition().also { it.now = { world.time } },
        MazeLiveDefinition().also { it.now = { world.time } },
        SchneaggIoLiveDefinition().also { it.now = { world.time } },
        SaltLiveDefinition().also { it.now = { world.time } },
        SchneaggoLiveDefinition().also { it.now = { world.time } },
        RunnerLiveDefinition().also { it.now = { world.time } },
    )

    init {
        definitions.forEach { it.refreshSettings() }
    }

    private val anna = world.player("anna")
    private val ben = world.player("ben")
    private val cleo = world.player("cleo")

    private fun LivePlayer.set(settings: String) = assertNull(send("""{"type":"setSettings","settings":{$settings}}"""))
    private fun LivePlayer.join(join: Boolean = true) = send("""{"type":"joinMatch","join":$join}""")
    private fun JsonNode.ids(name: String): List<String> = get(name).toList().map { it.stringValue() }
    private fun roleOf(player: LivePlayer): String = player.lobby.get("members").toList().single { it.get("userId").stringValue() == player.hex }.get("role").stringValue()
    private fun bot(number: Int) = BotIds.of(number).toHexString()

    /** Anna plays against computer players, the others watch. */
    private fun watchMatch(gameId: String, settings: String, vararg viewers: LivePlayer) {
        // Schneaggman is the only one of these games that needs two people
        val players = if (gameId == "MAZE_LIVE") arrayOf(anna, cleo) else arrayOf(anna)
        val lobbyId = world.lobby(gameId, *players)
        if (settings.isNotEmpty()) anna.set(settings)
        viewers.forEach { it.send("""{"type":"joinLobby","lobbyId":"$lobbyId","asSpectator":true}""") }
        world.start(*players)
        assertEquals("RUNNING", anna.phase, "$gameId starts: ${anna.all("error")}")
    }

    private fun passUntil(what: String, seconds: Int = 1_500, isDone: () -> Boolean) {
        repeat(seconds * 2) {
            if (isDone()) return
            world.pass(500)
        }
        assertTrue(isDone(), what)
    }

    private fun matchFrames(player: LivePlayer) = player.all("game").map { it.get("payload") }

    private val botSettings = mapOf(
        "TIC_TAC_TOE_LIVE" to """"botCount":"1","moveSeconds":"10"""", "FOUR_IN_A_ROW_LIVE" to """"botCount":"1","moveSeconds":"10"""",
        "CHESS_LIVE" to """"botCount":"1","clock":"3"""", "YATZI_LIVE" to """"botCount":"3","moveSeconds":"30"""", "TOWER_LIVE" to """"botCount":"3","towers":"1"""",
        "BLOCKFALL_LIVE" to """"botCount":"3","minutes":"3"""", "BOOM_GRID_LIVE" to """"botCount":"3","mustMove":true""", "WORDLE_LIVE" to """"botCount":"3","rounds":"3","roundSeconds":"60"""",
        "ODD_ONE_OUT_LIVE" to """"botCount":"3","rounds":"10"""", "SWIPE_LIVE" to """"botCount":"9"""", "SCHNEAGGGUESS_LIVE" to """"botCount":"3","roundSeconds":"30"""",
        "JASS_LIVE" to """"target":"500"""", "TAROCK_LIVE" to """"rounds":"4"""", "MAZE_LIVE" to """"rounds":"1","roundSeconds":"60"""", "SCHNEAGG_IO" to """"botCount":"5"""",
        "SCHNEAGGO_LIVE" to """"botCount":"3","rounds":"1"""", "RUNNER_LIVE" to """"botCount":"3","mode":"POINTS","seconds":"90"""",
    )

    @Test
    fun `in every game with computer players a viewer joins, plays on to the end and is in the result`() {
        // Only the free ride of the race has seats, and that one has no end: see RacerFreeRideTest
        val games = definitions.filter { "joinRunning" in it.defaults() && it.gameId != "RACER_LIVE" }
        assertEquals(botSettings.keys, games.map { it.gameId }.toSet(), "every game with computer players has the setting")
        for (gameId in botSettings.keys) {
            watchMatch(gameId, botSettings.getValue(gameId), ben)
            passUntil("$gameId offers a seat", seconds = 20) { ben.hex in ben.lobby.ids("canJoin") }
            assertFalse(anna.hex in anna.lobby.ids("canJoin"), gameId)
            assertNull(ben.join(), gameId)
            passUntil("$gameId gives the seat", seconds = 120) { roleOf(ben) == "PLAYER" }
            assertEquals(emptyList(), ben.lobby.ids("waitsToJoin"), gameId)
            assertTrue(matchFrames(ben).last().toString().contains(ben.hex) || matchFrames(ben).takeLast(4).any { it.toString().contains(ben.hex) }, "$gameId shows the new player")
            assertEquals("NOT_ALLOWED", ben.join(), "$gameId: already plays")

            passUntil("$gameId ends") { ben.phase == "ENDED" || ben.all("error").any { it.get("code").stringValue() == "MATCH_ABORTED" } }
            assertEquals("ENDED", ben.phase, "$gameId ends with a result: ${ben.all("error")}")
            assertTrue(ben.games("matchEnd").single().toString().contains(ben.hex), gameId)
            assertEquals(ben.games("matchEnd").single().toString(), ben.lobby.get("results").toString(), gameId)
            listOf(ben, anna, cleo).forEach { it.send("""{"type":"leaveLobby"}"""); it.received.clear() }
        }
        verify(exactly = 0) { world.results.write(match { it.isNotEmpty() }) }
        assertEquals(0, world.runningTimers)
    }

    @Test
    fun `the new player really plays, and the computer player is gone`() {
        watchMatch("YATZI_LIVE", """"botCount":"1"""", ben)
        world.pass(200)
        assertNull(ben.join())
        fun state() = ben.games("state").last()
        assertFalse(ben.received.last { it.get("type").stringValue() == "game" }.toString().contains(bot(1)))
        passUntil("ben's turn", seconds = 200) { state().get("currentPlayerId").stringValue() == ben.hex }
        assertNull(ben.game("""{"t":"roll","turn":${state().get("turn")},"keep":[]}"""))
        assertNull(ben.game("""{"t":"score","turn":${state().get("turn")},"category":"CHANCE"}"""))
        assertEquals(ben.hex, state().get("lastTurn").get("userId").stringValue())
        assertEquals(anna.hex, state().get("currentPlayerId").stringValue())

        ben.disconnect()
        assertTrue(anna.games("state").last().get("players").toList().single { it.get("userId").stringValue() == ben.hex }.get("goneSince").isNumber)
        ben.connect()
        assertEquals("PLAYER", roleOf(ben), "the seat is kept")
        assertTrue(state().get("players").toList().single { it.get("userId").stringValue() == ben.hex }.get("goneSince").isNull)
    }

    @Test
    fun `two at the same moment get different computer players, the third none`() {
        watchMatch("JASS_LIVE", "", ben, cleo)
        val dora = world.player("dora")
        val emil = world.player("emil")
        listOf(dora, emil).forEach { it.send("""{"type":"joinLobby","lobbyId":"${anna.lobby.get("lobbyId").stringValue()}","asSpectator":true}""") }
        assertEquals(listOf(null, null, null), listOf(ben, cleo, dora).map { it.join() })
        assertEquals("NOT_ALLOWED", emil.join(), "people have all the seats")
        val seats = anna.games("state").last().get("seats").toList()
        assertEquals(setOf(anna, ben, cleo, dora).map { it.hex }.toSet(), seats.map { it.get("userId").stringValue() }.toSet())
        world.pass(200)
        assertEquals(emptyList(), emil.lobby.ids("canJoin"))
        assertEquals(0, emil.games("hand").size, "a viewer sees no hand")
        listOf(ben, cleo, dora).forEach { player ->
            val own = player.games("hand").last().get("cards").toString()
            assertEquals(1, player.games("hand").map { it.get("cards").toString() }.toSet().size, "only the own hand")
            assertTrue(listOf(anna, ben, cleo, dora).filter { it !== player }.none { it.games("hand").last().get("cards").toString() == own })
        }
    }

    @Test
    fun `the first one to join helps the team with the fewest people`() {
        watchMatch("JASS_LIVE", "", ben, cleo)
        fun teamOf(player: LivePlayer) = anna.games("state").last().get("seats").toList().single { !it.get("userId").isNull && it.get("userId").stringValue() == player.hex }.get("team").intValue()
        assertNull(ben.join())
        assertTrue(teamOf(ben) != teamOf(anna))

        val taken = mutableListOf<String>()
        fun seat(name: String, team: Int?, people: Int) = BotSeat(team, people) { taken += name }
        listOf(seat("a", null, 0), seat("b", null, 0), seat("c", null, 0)).toTakeOver()?.give?.invoke(ben.id)
        listOf(seat("d", null, 0), seat("e", null, 0)).toTakeOver()?.give?.invoke(ben.id)
        listOf(seat("f", 0, 2), seat("g", 1, 1), seat("h", 1, 1), seat("i", 0, 2), seat("j", 1, 1)).toTakeOver()?.give?.invoke(ben.id)
        assertEquals(listOf("b", "d", "h"), taken)
        assertNull(emptyList<BotSeat>().toTakeOver())
    }

    @Test
    fun `where viewers know more, they wait for the end of the round and can take it back`() {
        watchMatch("WORDLE_LIVE", """"botCount":"3","roundSeconds":"60"""", ben, cleo)
        world.pass(5_000)
        assertNull(ben.join())
        assertNull(cleo.join())
        world.pass(200)
        assertEquals(listOf(ben.hex, cleo.hex), ben.lobby.ids("waitsToJoin"))
        assertEquals(emptyList(), ben.lobby.ids("canJoin"))
        assertEquals("SPECTATOR", roleOf(ben))
        assertNull(cleo.join(false))
        world.pass(200)
        assertEquals(listOf(ben.hex) to listOf(cleo.hex), ben.lobby.ids("waitsToJoin") to ben.lobby.ids("canJoin"))
        assertEquals(0, ben.games("rows").size + ben.games("myRows").size, "nothing of the running round")

        passUntil("the round ends", seconds = 120) { ben.games("roundEnd").isNotEmpty() }
        world.pass(200)
        assertEquals("PLAYER" to "SPECTATOR", roleOf(ben) to roleOf(cleo))
        assertTrue(ben.games("snapshot").last().get("lastRoundEnd").toString().contains(ben.hex), "also in the result that is on the screen")
        passUntil("the next round", seconds = 20) { ben.games("roundStart").any { it.get("round").intValue() == 2 } }
        world.pass(3_000)
        assertNull(ben.game("""{"t":"guess","round":2,"row":0,"word":"AAAAA"}"""))
    }

    @Test
    fun `a waiting viewer who goes is forgotten, and is told when no computer player is left`() {
        watchMatch("ODD_ONE_OUT_LIVE", """"botCount":"1"""", ben, cleo)
        world.pass(100)
        assertNull(ben.join())
        assertNull(cleo.join())
        passUntil("ben has the only seat", seconds = 60) { roleOf(ben) == "PLAYER" }
        assertEquals("SPECTATOR", roleOf(cleo))
        val error = cleo.all("error").single()
        assertEquals("NO_FREE_SEAT", error.get("code").stringValue())
        assertTrue(error.get("ref").isNull)
        assertEquals(emptyList(), cleo.lobby.ids("waitsToJoin"))

        listOf(ben, cleo, anna).forEach { it.send("""{"type":"leaveLobby"}"""); it.received.clear() }
        watchMatch("ODD_ONE_OUT_LIVE", """"botCount":"1"""", ben)
        world.pass(100)
        ben.join()
        ben.disconnect()
        world.pass(200)
        ben.connect()
        passUntil("two rounds", seconds = 60) { anna.games("roundEnd").size >= 2 }
        assertEquals("SPECTATOR", roleOf(ben))
    }

    @Test
    fun `the host decides who may join`() {
        watchMatch("YATZI_LIVE", """"botCount":"3","joinRunning":"NOBODY"""", ben)
        world.pass(200)
        assertEquals(emptyList(), ben.lobby.ids("canJoin"))
        assertEquals("NOT_ALLOWED", ben.join())
        assertEquals("NOT_MEMBER", cleo.join())
        listOf(ben, anna).forEach { it.send("""{"type":"leaveLobby"}""") }

        world.lobby("YATZI_LIVE", anna)
        anna.send("""{"type":"setReady","ready":true}""")
        anna.set(""""joinRunning":"EVERYONE"""")
        assertTrue(anna.lobby.get("members").get(0).get("ready").booleanValue(), "doesn't reset ready")
        assertEquals("WRONG_PHASE", anna.join())
        assertEquals("BAD_SETTINGS", anna.send("""{"type":"setSettings","settings":{"joinRunning":"SOME"}}"""))

        val lobbyId = world.lobby("SALT_LIVE", anna)
        assertFalse(anna.lobby.get("settings").has("joinRunning"), "no computer players: $lobbyId")
    }

    @Test
    fun `whoever is out joins again only when everybody may, and leaves the old seat to the computer player`() {
        fun swipeUntilOut(who: String) {
            watchMatch("SWIPE_LIVE", """"botCount":"9","joinRunning":"$who"""")
            passUntil("anna is out", seconds = 60) { anna.games("roundEnd").any { anna.hex in it.ids("outIds") } }
            world.pass(200)
        }
        swipeUntilOut("NEW_VIEWERS")
        assertEquals("NOT_ALLOWED", anna.join())
        anna.send("""{"type":"leaveLobby"}""")
        anna.received.clear()

        swipeUntilOut("EVERYONE")
        assertEquals(listOf(anna.hex), anna.lobby.ids("canJoin"))
        assertNull(anna.join())
        passUntil("anna is in again", seconds = 60) { anna.games("roundStart").last().ids("aliveIds").contains(anna.hex) }
        passUntil("the match ends") { anna.games("matchEnd").isNotEmpty() }
        val standings = anna.games("matchEnd").single().get("standings").toList().map { it.get("userId").stringValue() }
        assertEquals((1..9).map(::bot).toSet() + anna.hex, standings.toSet())
        assertEquals(10, standings.size)
    }

    @Test
    fun `in the middle of a turn at least ten seconds are left`() {
        watchMatch("TIC_TAC_TOE_LIVE", """"botCount":"1","moveSeconds":"10"""", ben)
        fun state() = anna.games("state").last()
        passUntil("the computer player thinks", seconds = 60) { state().get("seats").get(state().get("currentSeat").intValue()).get("userId").stringValue() == bot(1) }
        world.pass(300)
        assertTrue(state().get("turnEndsAt").longValue() < world.time + 10_000)
        assertNull(ben.join())
        assertEquals(world.time + 10_000, state().get("turnEndsAt").longValue())
        listOf(ben, anna).forEach { it.send("""{"type":"leaveLobby"}"""); it.received.clear() }

        watchMatch("CHESS_LIVE", """"botCount":"1","clock":"3"""", ben)
        world.pass(100)
        assertNull(ben.join())
        val seats = ben.games("state").last().get("seats").toList()
        assertTrue(seats.all { it.get("clockMillis").longValue() >= 10_000 })
    }

    @Test
    fun `after the match a viewer joins the rematch, in every game and also in its countdown`() {
        watchMatch("BOOM_GRID_LIVE", """"botCount":"3","rounds":"1","joinRunning":"NOBODY"""", ben, cleo)
        passUntil("the match ends") { anna.phase == "ENDED" }
        assertEquals(setOf(ben.hex, cleo.hex), ben.lobby.ids("canJoin").toSet(), "the setting is only for a running match")
        assertEquals("WRONG_PHASE", ben.join(false))
        assertNull(ben.join())
        assertEquals("PLAYER", roleOf(ben))
        assertEquals(listOf(ben.hex), ben.lobby.ids("rematch"))
        assertEquals("NOT_ALLOWED", anna.join())
        assertNull(anna.send("""{"type":"rematch"}"""))
        world.pass(200)
        assertEquals("STARTING", anna.phase)
        assertEquals(listOf(cleo.hex), cleo.lobby.ids("canJoin"))
        assertNull(cleo.join())
        assertEquals("STARTING", anna.phase)
        world.pass(4_000)
        assertEquals("RUNNING", anna.phase)
        val players = anna.games("turnStart").last().get("players").toList().map { it.get("userId").stringValue() }
        assertEquals((1..3).map(::bot).toSet() + listOf(anna, ben, cleo).map { it.hex }, players.toSet())
    }

    @Test
    fun `not in the first countdown, and without a tap a viewer goes on watching`() {
        val lobbyId = world.lobby("TIC_TAC_TOE_LIVE", anna)
        anna.set(""""botCount":"1","bestOf":"1","moveSeconds":"10"""")
        cleo.send("""{"type":"joinLobby","lobbyId":"$lobbyId","asSpectator":true}""")
        ben.send("""{"type":"joinLobby","lobbyId":"$lobbyId","asSpectator":true}""")
        anna.send("""{"type":"setReady","ready":true}""")
        anna.send("""{"type":"start"}""")
        assertEquals("STARTING", anna.phase)
        assertEquals("WRONG_PHASE", ben.join())
        assertEquals(emptyList(), ben.lobby.ids("canJoin"))
        passUntil("the match ends") { anna.phase == "ENDED" }
        anna.send("""{"type":"rematch"}""")
        world.pass(4_000)
        assertEquals("RUNNING" to "SPECTATOR", ben.phase to roleOf(ben))

        passUntil("the rematch ends") { anna.phase == "ENDED" }
        assertNull(cleo.join())
        assertEquals(0, cleo.lobby.get("botCount").intValue(), "the computer player makes room")
        assertEquals("NO_FREE_SEAT", ben.join())
    }

    @Test
    fun `with people in all seats there is no way into the rematch`() {
        val lobbyId = world.lobby("TIC_TAC_TOE_LIVE", anna, ben)
        cleo.send("""{"type":"joinLobby","lobbyId":"$lobbyId"}""")
        world.start(anna, ben)
        anna.game("""{"t":"resign"}""")
        assertEquals("ENDED", cleo.phase)
        assertEquals(emptyList(), cleo.lobby.ids("canJoin"))
        assertEquals("NO_FREE_SEAT", cleo.join())
    }

    @Test
    fun `ids change places in both directions, texts of people stay`() {
        val (first, second) = BotIds.of(1) to BotIds.of(2)
        val seats = SeatIds(listOf(anna.id, first, second))
        seats.handOver(first, anna.id)
        assertEquals(first, seats.seatOf(anna.id))
        assertEquals(listOf(anna.id, second), seats.bots, "the old seat is a computer player's now")
        val hex = first.toHexString()
        assertEquals("""{"a":"${anna.hex}","$hex":1,"text":"say \"$hex\""}""", seats.shown("""{"a":"$hex","${anna.hex}":1,"text":"say \"$hex\""}"""))
        assertEquals(ben.id, seats.seatOf(ben.id))
    }
}
