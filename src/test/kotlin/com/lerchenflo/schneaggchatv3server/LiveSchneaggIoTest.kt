package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameContext
import com.lerchenflo.schneaggchatv3server.games.live.engine.LobbyPlayer
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.IoFrame
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.SchneaggIoLiveDefinition
import com.lerchenflo.schneaggchatv3server.util.Json
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Schneagg.io over the game socket (docs/LIVE_GAMES_SERVER_PLAN.md, section 7). The game itself is in the SchneaggIo*Tests. */
class LiveSchneaggIoTest {

    private val definition = SchneaggIoLiveDefinition()
    private val world = LiveWorld(definition).also { world -> definition.now = { world.time } }
    private val anna = world.player("anna")
    private val ben = world.player("ben")
    private val watcher = world.player("watcher")
    private lateinit var lobbyId: String

    private fun JsonNode.ints(): List<Int> = toList().map { it.intValue() }
    private fun JsonNode.rows(name: String): List<List<Int>> = get(name)?.toList().orEmpty().map { it.ints() }
    private fun LivePlayer.set(settings: String) = send("""{"type":"setSettings","settings":$settings}""")
    private fun LivePlayer.steer(angle: Double) = game("""{"t":"steer","angle":$angle}""")
    private val roundStart: JsonNode get() = anna.games("roundStart").first()
    private fun slotOf(player: LivePlayer): Int = roundStart.get("slots").toList().first { it.get("userId").let { id -> !id.isNull && id.stringValue() == player.hex } }.get("slot").intValue()

    private fun startMatch(settings: String? = null) {
        lobbyId = world.lobby("SCHNEAGG_IO", anna, ben)
        settings?.let { assertNull(anna.set(it)) }
        world.start(anna, ben)
    }

    /** What an app knows from the frames. */
    private inner class Drawn(player: LivePlayer) {
        private val frames = player.all("game").map { it.get("payload") }.let { frames -> frames.drop(frames.indexOfLast { it.get("t").stringValue() == "snapshot" }) }
        private val snapshot = frames.first()
        val land = IntArray(roundStart.get("map").get("size").intValue().let { it * it }) { -1 }
        val trails = HashMap<Int, List<Int>>()
        var scores: Map<Int, List<Int>> = snapshot.rows("scores").associateBy { it.first() }
        var regionOwners: Map<Int, Int> = snapshot.rows("regionOwners").associate { (region, team) -> region to team }
        var snails: JsonNode = snapshot.get("snails")

        init {
            snapshot.rows("owners").forEach(::own)
            snapshot.rows("trails").forEach(::grow)
            frames.filter { it.get("t").stringValue() == "tick" }.forEach { tick ->
                tick.get("trailClear").ints().forEach { trails.remove(it) }
                tick.rows("trailAdd").forEach(::grow)
                tick.rows("own").forEach(::own)
                scores = scores + tick.rows("scores").associateBy { it.first() }
                regionOwners = regionOwners + tick.rows("regionOwners").associate { (region, team) -> region to team }
                snails = tick.get("snails")
            }
        }

        private fun own(row: List<Int>) = land.fill(row[0], row[1], row[1] + row[2])
        private fun grow(row: List<Int>) { trails[row.first()] = trails[row.first()].orEmpty() + row.drop(1) }
    }

    @Test
    fun `everybody gets the same map and the homes, three seconds later the snails move`() {
        startMatch()
        assertEquals(roundStart, ben.games("roundStart").single())
        val pointsByRegion = roundStart.get("map").get("regions").toList().associate { it.get("type").stringValue() to it.get("points").intValue() }
        assertEquals(mapOf("HOME" to 1, "VILLAGE" to 3, "CENTER" to 5, "FOREST" to 2), pointsByRegion.filterKeys { it in setOf("HOME", "VILLAGE", "CENTER", "FOREST") })
        assertEquals(world.time + 3_000, roundStart.get("startsAt").longValue())
        assertEquals(180_000, roundStart.get("endsAt").longValue() - roundStart.get("startsAt").longValue())
        val map = roundStart.get("map")
        val size = map.get("size").intValue()
        assertEquals(size * size, map.get("tiles").stringValue().length)
        assertEquals(4, roundStart.get("slots").size())
        assertEquals(2, roundStart.get("slots").toList().count { it.get("bot").booleanValue() })
        val homes = Drawn(anna).land.filter { it >= 0 }.groupingBy { it }.eachCount()
        assertEquals(setOf(0, 1, 2, 3), homes.keys, "the homes come before the first tick")
        world.pass(2_900)
        assertTrue(anna.games("tick").isEmpty())
        world.pass(500)
        val ticks = anna.games("tick")
        assertTrue(ticks.size >= 4)
        assertEquals(ticks.indices.toList(), ticks.map { it.get("tick").intValue() }.let { numbers -> numbers.map { it - numbers.first() } })
        assertNotEquals(ticks.first().get("snails"), ticks.last().get("snails"))
        assertEquals(setOf("t", "tick", "snails", "trailAdd", "trailClear", "own", "feed"), ticks[1].propertyNames().toSet() - setOf("scores", "regionOwners", "slots", "pickups", "held", "effects"))
    }

    @Test
    fun `the frames of a running match add up to what a late spectator gets`() {
        startMatch()
        world.pass(3_000)
        repeat(8) { round ->
            anna.steer(round * 0.9); ben.steer(3 - round * 0.8)
            world.pass(5_000)
            if (anna.phase != "RUNNING") return@repeat
            watcher.send("""{"type":"joinLobby","lobbyId":"$lobbyId","asSpectator":true}""")
            val (played, joined) = Drawn(anna) to Drawn(watcher)
            assertEquals(joined.land.toList(), played.land.toList())
            assertEquals(joined.trails.filterValues { it.isNotEmpty() }, played.trails.filterValues { it.isNotEmpty() })
            assertEquals(joined.scores, played.scores)
            assertEquals(joined.regionOwners.filterValues { it >= 0 }, played.regionOwners.filterValues { it >= 0 })
            assertEquals(joined.snails, played.snails)
            watcher.send("""{"type":"leaveLobby"}""")
        }
        assertTrue(anna.games("tick").size > 100)
    }

    @Test
    fun `steering turns the own snail`() {
        startMatch()
        world.pass(3_100)
        fun angleOf(player: LivePlayer): Double = anna.games("tick").last().get("snails").toList().first { it.get(0).intValue() == slotOf(player) }.get(3).doubleValue()
        val target = if (abs(angleOf(anna)) > 1.5) 0.0 else 3.0
        assertNull(anna.steer(target))
        world.pass(1_000)
        assertEquals(target, abs(angleOf(anna)), 0.01)
        assertEquals("NOT_PLAYER", watcher.run { send("""{"type":"joinLobby","lobbyId":"$lobbyId","asSpectator":true}"""); steer(1.0) })
        listOf("""{"t":"steer"}""", """{"t":"steer","angle":"1"}""", """{"t":"steer","angle":1e999}""", """{"t":"steer","angle":1,"x":5}""", """{"t":"steer","angle":1,"x":5,"y":"5"}""", """{"t":"steer","angle":1,"x":1e999,"y":5}""", """{"t":"x"}""", "{}").forEach { assertEquals("BAD_MESSAGE", anna.game(it), it) }
    }

    @Test
    fun `a bot steers for a lost player until they are back`() {
        startMatch()
        world.pass(3_500)
        fun isStoodIn(): Boolean? = anna.games("tick").last { it.has("slots") }.get("slots").toList().first { it.get("slot").intValue() == slotOf(ben) }.get("standIn").booleanValue()
        ben.disconnect()
        world.pass(100)
        assertEquals(true, isStoodIn())
        ben.received.clear()
        ben.connect()
        assertEquals(listOf("roundStart", "snapshot"), ben.all("game").map { it.get("payload").get("t").stringValue() })
        world.pass(100)
        assertEquals(false, isStoodIn())
        assertEquals(0, anna.games("tick").last().let { if (it.has("slots")) 1 else 0 } - 1, "the change is told once")
        world.pass(100)
        assertTrue(!anna.games("tick").last().has("slots"))
    }

    @Test
    fun `gone while the map is made - the bot steers from the start`() {
        val context = mockk<LiveGameContext>(relaxed = true)
        val sent = mutableListOf<Any>()
        every { context.broadcast(any()) } answers { sent += firstArg<Any>() }
        var mapIsReady = {}
        every { context.runInBackground<Any>(any(), any()) } answers {
            val (work, then) = firstArg<() -> Any>() to secondArg<(Any) -> Unit>()
            mapIsReady = { then(work()) }
        }
        val settings = definition.defaults()
        val match = definition.create(context, listOf(LobbyPlayer(anna.id, null), LobbyPlayer(ben.id, null)), settings, seed = 1)
        match.start()
        match.onDisconnect(ben.id)
        match.onInput(anna.id, Json.mapper.readTree("""{"t":"steer","angle":1.0}"""))
        assertTrue(sent.isEmpty())
        mapIsReady()
        val start = sent.first() as IoFrame.RoundStart
        assertEquals(listOf(ben.hex), start.slots.filter { it.standIn }.map { it.userId })
    }

    @Test
    fun `the end - result, no highscore, back to the lobby`() {
        startMatch("""{"roundLength":"120"}""")
        var seconds = 0
        while (anna.games("roundEnd").isEmpty()) {
            assertTrue(seconds++ < 125, "the round doesn't end")
            world.pass(1_000)
        }
        assertEquals("RUNNING", anna.phase)
        world.pass(2_100)
        val (roundEnd, matchEnd) = anna.games("roundEnd").single() to anna.games("matchEnd").single()
        assertEquals(roundEnd.get("winnerTeam"), matchEnd.get("winnerTeam"))
        assertEquals(4, matchEnd.get("results").size())
        assertEquals(setOf(anna.hex, ben.hex), matchEnd.get("results").toList().mapNotNull { it.get("userId").takeUnless { id -> id.isNull }?.stringValue() }.toSet())
        val teams = roundStart.get("slots").toList().map { it.get("team") }
        listOf(roundEnd, matchEnd).forEach { frame -> assertEquals(teams, frame.get("results").toList().map { it.get("team") }) }
        assertEquals(false, matchEnd.get("countsForHighscore").booleanValue())
        val wins = matchEnd.get("teamResults").toList().associate { it.get("team").intValue() to it.get("roundsWon").intValue() }
        assertEquals(wins.mapValues { (team, _) -> if (matchEnd.get("winnerTeam").let { !it.isNull && it.intValue() == team }) 1 else 0 }, wins)
        assertEquals(matchEnd, anna.lobby.get("results"))
        assertEquals("ENDED", anna.phase)
        assertEquals(0, world.runningTimers)
        verify { world.results.write(emptyList()) }
    }

    @Test
    fun `the results of a solo match have no teams`() {
        startMatch("""{"mode":"SOLO","roundLength":"120"}""")
        repeat(130) { if (anna.games("matchEnd").isEmpty()) world.pass(1_000) }
        val results = (anna.games("roundEnd") + anna.games("matchEnd")).flatMap { it.get("results").toList() }
        assertTrue(results.isNotEmpty() && results.all { it.get("team").isNull })
    }

    @Test
    fun `best of three - a new map after every break, the wins add up`() {
        startMatch("""{"bestOf":"3","roundLength":"120","zone":"CLOSE_COMPLETELY"}""")
        var seconds = 0
        while (anna.games("roundEnd").isEmpty()) { check(seconds++ < 130); world.pass(1_000) }
        val firstEnd = anna.games("roundEnd").single()
        ben.disconnect()
        ben.received.clear()
        ben.connect()
        val returned = ben.all("game").map { it.get("payload") }
        assertEquals(listOf("roundStart", "snapshot", "roundEnd"), returned.map { it.get("t").stringValue() })
        assertEquals(firstEnd, returned.last())
        while (anna.games("matchEnd").isEmpty()) { check(seconds++ < 700); world.pass(1_000) }

        val (starts, ends) = anna.games("roundStart") to anna.games("roundEnd")
        assertTrue(starts.size in 2..5)
        assertEquals(starts.size, ends.size)
        assertEquals(starts.indices.map { it + 1 }, starts.map { it.get("round").intValue() })
        assertEquals(starts.size, starts.map { it.get("map").get("tiles") }.distinct().size)
        assertEquals(1, starts.map { it.get("slots").toList().map { slot -> slot.get("userId") to slot.get("team") } }.distinct().size)
        assertTrue(starts.all { it.get("roundsToWin").intValue() == 2 })
        starts.forEachIndexed { index, start ->
            val winners = ends.take(index).mapNotNull { it.get("winnerTeam").takeUnless { team -> team.isNull }?.intValue() }
            assertEquals(listOf(0, 1).map { team -> listOf(team, winners.count { it == team }) }, start.rows("roundsWon"))
        }
        ends.zip(starts.drop(1)).forEach { (end, next) -> assertTrue(next.get("startsAt").longValue() >= end.get("nextAt").longValue()) }
        assertTrue(ends.last().get("nextAt").isNull)

        val matchEnd = anna.games("matchEnd").single()
        fun points(frame: JsonNode) = frame.get("results").toList().map { it.get("points").intValue() }
        assertEquals(ends.map(::points).reduce { sum, round -> sum.zip(round, Int::plus) }, points(matchEnd))
        assertEquals(ends.last().get("teamResults").toList().map { it.get("roundsWon") }, matchEnd.get("teamResults").toList().map { it.get("roundsWon") })
        assertEquals(0, world.runningTimers)
    }

    @Test
    fun `whoever goes on as a bot takes the rounds before along`() {
        startMatch("""{"mode":"SOLO","bestOf":"3","roundLength":"120","respawn":"BOT","botCount":"6"}""")
        repeat(1_000) {
            if (anna.games("matchEnd").isEmpty()) {
                listOf(anna, ben).forEach { it.steer(0.0) }
                world.pass(1_000)
            }
        }
        fun JsonNode.userId() = get("userId").takeUnless { it.isNull }?.stringValue()
        fun resultOf(frame: JsonNode, player: LivePlayer) = frame.get("results").toList().single { it.userId() == player.hex }
        fun winsIn(frame: JsonNode, player: LivePlayer) =
            frame.get("teamResults").toList().single { it.get("team") == resultOf(frame, player).get("slot") }.get("roundsWon").intValue()

        assertTrue(anna.games("tick").any { tick -> tick.get("feed")?.toList().orEmpty().any { it.get("e").stringValue() == "BOT_TAKEN" } }, "somebody took over a bot")
        val ends = anna.games("roundEnd")
        val matchEnd = anna.games("matchEnd").single()
        for (player in listOf(anna, ben)) {
            val won = ends.map { it.get("winnerTeam") == resultOf(it, player).get("slot") }
            ends.forEachIndexed { index, end -> assertEquals(won.take(index + 1).count { it }, winsIn(end, player)) }
            assertEquals(won.count { it }, winsIn(matchEnd, player))
            assertEquals(ends.sumOf { resultOf(it, player).get("points").intValue() }, resultOf(matchEnd, player).get("points").intValue())
        }
    }

    @Test
    fun `extras are in the snapshot, and nothing in the hand is an error`() {
        startMatch()
        val pickups = anna.games("snapshot").single().get("pickups").toList()
        assertEquals(setOf("id", "type", "idx", "expiresAt"), pickups.first().propertyNames().toSet())
        assertEquals(setOf("EXTRA_LIFE", "BOOST", "LANTERN"), pickups.map { it.get("type").stringValue() }.toSet())
        assertEquals("NO_EXTRA", anna.game("""{"t":"useExtra"}"""))
    }

    @Test
    fun `without extras the lists stay empty`() {
        startMatch("""{"extras":false}""")
        val snapshot = anna.games("snapshot").single()
        listOf("pickups", "held", "effects").forEach { assertEquals(0, snapshot.get(it).size(), it) }
    }

    // ── Settings ──

    private fun LivePlayer.setting(key: String): String = lobby.get("settings").get(key).stringValue()

    @Test
    fun `without a zone the round is longer with respawn, unless the host says something else`() {
        world.lobby("SCHNEAGG_IO", anna)
        assertNull(anna.set("""{"zone":"OFF"}"""))
        assertEquals(listOf("FREE", "300"), listOf(anna.setting("respawn"), anna.setting("roundLength")))
        assertNull(anna.set("""{"roundLength":"240"}"""))
        assertEquals(listOf("FREE", "240"), listOf(anna.setting("respawn"), anna.setting("roundLength")))
        assertNull(anna.set("""{"zone":"CLOSE_COMPLETELY"}"""))
        assertEquals(listOf("OFF", "180"), listOf(anna.setting("respawn"), anna.setting("roundLength")))
        assertNull(anna.set("""{"zone":"OFF","roundLength":"120"}"""))
        assertEquals(listOf("FREE", "120"), listOf(anna.setting("respawn"), anna.setting("roundLength")))
        assertEquals("BAD_SETTINGS", anna.set("""{"zone":"NOPE"}"""))
    }

    @Test
    fun `teams and bots`() {
        world.lobby("SCHNEAGG_IO", anna, ben)
        fun bots() = anna.lobby.get("botCount").intValue()
        assertEquals(2, bots())
        anna.set("""{"teamCount":"4"}""")
        assertEquals(2, bots())
        anna.set("""{"botCount":"7"}""")
        assertEquals(6, bots())
        anna.set("""{"botCount":"3"}""")
        anna.set("""{"mode":"SOLO"}""")
        assertEquals(3, bots())
        assertEquals("NOT_ALLOWED", anna.send("""{"type":"setTeam","team":1}"""))
        anna.set("""{"mode":"TEAMS","teamCount":"2","teamAssignment":"PICK","botCount":"0"}""")
        assertEquals(0, bots())
        assertEquals(2, anna.lobby.get("minPlayers").intValue())
        listOf(anna, ben).forEach {
            assertNull(it.send("""{"type":"setTeam","team":1}"""))
            it.send("""{"type":"setReady","ready":true}""")
        }
        assertEquals("TOO_FEW_PLAYERS", anna.send("""{"type":"start"}"""), "a team without anybody")
        anna.set("""{"botCount":"1"}""")
        assertEquals(listOf(2, 1), listOf(bots(), anna.lobby.get("minPlayers").intValue()))
        world.start(anna, ben)
        assertEquals(listOf(1, 1), listOf(anna, ben).map { player -> roundStart.get("slots").get(slotOf(player)).get("team").intValue() })
    }
}
