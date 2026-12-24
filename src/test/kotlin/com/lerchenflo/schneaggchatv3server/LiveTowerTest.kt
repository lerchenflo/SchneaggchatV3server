package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.tower.BASE_WIDTH
import com.lerchenflo.schneaggchatv3server.games.live.tower.FIELD_WIDTH
import com.lerchenflo.schneaggchatv3server.games.live.tower.SlidingBar
import com.lerchenflo.schneaggchatv3server.games.live.tower.Tower
import com.lerchenflo.schneaggchatv3server.games.live.tower.TowerLiveDefinition
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Stack Tower over the game socket (docs/live-tower-frames.md), and its rules. */
class LiveTowerTest {

    private val game = TowerLiveDefinition()
    private val world = LiveWorld(game).also { world -> game.now = { world.time } }
    private val players = listOf("anna", "ben", "cleo").map(world::player)
    private val watcher = world.player("watcher")

    private val bar: JsonNode get() = watcher.games("bar").last().get("bar")
    private val blocks: List<JsonNode> get() = watcher.games("towerStart").last().let { start ->
        start.get("blocks").toList() + watcher.games("placed").filter { it.get("tower") == start.get("tower") }.map { it.get("block") }
    }
    private val current: LivePlayer get() = players.first { it.hex == bar.get("userId").stringValue() }
    private fun JsonNode.number(name: String): Double = get(name).doubleValue()

    private fun LivePlayer.drop(slide: Long, turn: Int = bar.get("turn").intValue()) = game("""{"t":"drop","turn":$turn,"slideMillis":$slide}""")

    private fun startMatch(settings: String = """"towers":"1"""") {
        val lobbyId = world.lobby("TOWER_LIVE", *players.toTypedArray())
        assertNull(players.first().send("""{"type":"setSettings","settings":{$settings}}"""))
        watcher.send("""{"type":"joinLobby","lobbyId":"$lobbyId","asSpectator":true}""")
        world.start(*players.toTypedArray())
    }

    /** When the bar is [off] units beside the block below. */
    private fun slideTo(off: Double = 0.0): Long {
        val x = blocks.last().number("x") + off
        val way = if (bar.get("fromRight").booleanValue()) FIELD_WIDTH - bar.number("width") - x else x
        return (way / bar.number("speed") * 1000).toLong()
    }

    /** Moves the clock without a tick, so the drop arrives at an exact time. */
    private fun dropAt(off: Double = 0.0): String? {
        val slide = slideTo(off)
        world.time = bar.get("startsAt").longValue() + slide
        return current.drop(slide)
    }

    // ── Rules ──

    @Test
    fun `the bar slides from side to side`() {
        val bar = SlidingBar(width = 80.0, speed = 110.0, fromRight = false)
        assertEquals(listOf(0.0, 110.0, 220.0, 110.0, 0.0, 110.0), (0..5).map { bar.xAt(it * 1000L) })
        assertEquals(listOf(220.0, 0.0, 220.0), listOf(0L, 2000L, 4000L).map { bar.copy(fromRight = true).xAt(it) })
    }

    @Test
    fun `what hangs over is cut off, beside the tower everything falls`() {
        val tower = Tower(startSpeed = 120.0)
        val cut = assertNotNull(tower.place("a", 130.0))
        assertEquals(listOf(130.0, 60.0), cut.blocks.last().let { listOf(it.x, it.width) })
        assertEquals(listOf(130.0, 40.0), assertNotNull(cut.place("b", 110.0)).blocks.last().let { listOf(it.x, it.width) })
        assertNull(cut.place("b", 190.0))
        assertNull(cut.place("b", 70.0))
        assertNull(cut.place("b", 189.5), "a rest this thin falls too")
    }

    @Test
    fun `a near hit loses nothing, three in a row make the tower wider`() {
        val cut = assertNotNull(Tower(startSpeed = 120.0).place("a", 130.0))
        val two = assertNotNull(cut.place("a", 132.9)?.place("b", 127.1))
        assertEquals(listOf(130.0, 60.0, true), two.blocks.last().let { listOf(it.x, it.width, it.isPerfect) })
        assertEquals(listOf(128.5, 63.0), assertNotNull(two.place("c", 130.0)).blocks.last().let { listOf(it.x, it.width) })
        val broken = assertNotNull(two.place("c", 134.0)?.place("a", 134.0))
        assertEquals(56.0, broken.blocks.last().width, "the row starts again")
    }

    @Test
    fun `the tower never leaves the field, gets wider than the ground or slides too fast`() {
        val random = Random(1)
        repeat(500) {
            var tower = Tower(startSpeed = 180.0)
            while (tower.height < 200) tower = tower.place("a", tower.blocks.last().x + random.nextDouble(-4.0, 4.0)) ?: break
            assertTrue(tower.blocks.all { it.x >= 0 && it.x + it.width <= FIELD_WIDTH && it.width in 1.0..BASE_WIDTH })
            assertTrue(tower.nextBar.speed in 180.0..500.0)
        }
    }

    // ── Match ──

    @Test
    fun `everybody builds in turn and sees whose block it is`() {
        startMatch()
        val order = watcher.games("towerStart").single().get("order").toList().map { it.stringValue() }
        assertEquals(players.map { it.hex }.toSet(), order.toSet())
        assertEquals(world.time + 3_000, bar.get("startsAt").longValue())
        repeat(7) { assertNull(dropAt(off = 5.0)) }
        val placed = watcher.games("placed")
        assertEquals(List(7) { order[it % 3] }, placed.map { it.get("block").get("userId").stringValue() })
        assertTrue(players.all { it.games("placed") == placed && it.games("bar") == watcher.games("bar") })
        assertEquals(listOf(false, true, false), watcher.games("bar").take(3).map { it.get("bar").get("fromRight").booleanValue() })
        assertTrue(bar.number("speed") > 120.0 && bar.number("width") < 50.0)
    }

    @Test
    fun `whoever misses gets the blame, the most careful one wins`() {
        startMatch(""""towers":"3"""")
        val blamed = (1..3).map { number ->
            repeat(number) { assertNull(dropAt()) }
            val unlucky = current
            assertNull(dropAt(off = -100.0))
            val fallen = watcher.games("fallen").last()
            assertEquals(listOf(number, number), listOf(fallen.get("tower").intValue(), fallen.get("height").intValue()))
            assertEquals(unlucky.hex, fallen.get("userId").stringValue())
            assertEquals(false, fallen.get("isTooSlow").booleanValue())
            if (number < 3) {
                assertEquals(world.time + 4_000, fallen.get("nextAt").longValue())
                assertEquals("NOT_YOUR_TURN", unlucky.drop(0))
                world.pass(4_100)
                assertEquals(number + 1, watcher.games("towerStart").last().get("tower").intValue())
            } else {
                assertTrue(fallen.get("nextAt").isNull)
            }
            unlucky.hex
        }
        val end = watcher.games("matchEnd").single()
        assertEquals(blamed, end.get("towers").toList().map { it.get("blamedId").stringValue() })
        assertEquals(listOf(1, 2, 3), end.get("towers").toList().map { it.get("height").intValue() })
        val standings = end.get("standings").toList()
        assertEquals(3, standings.sumOf { it.get("falls").intValue() })
        assertEquals(6, standings.sumOf { it.get("blocks").intValue() })
        assertEquals(standings.minOf { it.get("falls").intValue() }, standings.first().get("falls").intValue())
        assertEquals(end, watcher.lobby.get("results"))
        assertEquals(0, world.runningTimers)
    }

    @Test
    fun `where the bar was on the own screen counts, for 800 ms at most`() {
        startMatch()
        val slide = slideTo()
        world.time = bar.get("startsAt").longValue() + slide + 750
        assertNull(current.drop(slide))
        assertTrue(watcher.games("placed").last().get("block").get("isPerfect").booleanValue())

        val late = slideTo()
        world.time = bar.get("startsAt").longValue() + late + 900
        assertNull(current.drop(late))
        val off = abs(watcher.games("placed").last().number("droppedX") - 110.0)
        assertEquals(12.0, off, 0.2)
    }

    @Test
    fun `refused drops`() {
        startMatch()
        assertEquals("NOT_YOUR_TURN", current.drop(0), "it does not slide yet")
        world.time = bar.get("startsAt").longValue() + 500
        assertEquals("NOT_YOUR_TURN", players.first { it !== current }.drop(500))
        assertEquals("NOT_YOUR_TURN", current.drop(500, turn = 2))
        assertEquals("NOT_PLAYER", watcher.drop(500))
        listOf("""{"t":"drop","turn":1}""", """{"t":"drop","turn":"1","slideMillis":5}""", """{"t":"fall"}""").forEach { assertEquals("BAD_MESSAGE", current.game(it)) }
        assertTrue(watcher.games("placed").isEmpty() && watcher.games("fallen").isEmpty())
    }

    @Test
    fun `whoever does not let go in time drops it where it is`() {
        startMatch(""""towers":"1","turnSeconds":"5"""")
        val slow = current
        world.pass(3_000 + 5_700)
        assertTrue(watcher.games("placed").isEmpty() && watcher.games("fallen").isEmpty(), "a drop may still be on its way")
        world.pass(200)
        // 600 units: twice over the field and 160 back
        val fallen = watcher.games("fallen").singleOrNull()
        val x = (fallen ?: watcher.games("placed").first()).number("droppedX")
        assertEquals(160.0, x)
        assertEquals(slow.hex, (fallen?.get("userId") ?: watcher.games("placed").first().get("block").get("userId")).stringValue())
    }

    @Test
    fun `a lost connection gives the turn to the next one, without blame`() {
        startMatch()
        val gone = current
        world.pass(3_100)
        gone.disconnect()
        world.pass(9_000)
        assertEquals(gone, current, "a short loss costs nothing")
        world.pass(1_500)
        assertTrue(current !== gone && watcher.games("fallen").isEmpty())
        repeat(4) { assertNull(dropAt()); assertTrue(current !== gone) }
        gone.connect()
        val snapshot = gone.games("snapshot").last()
        assertEquals(blocks, snapshot.get("blocks").toList())
        assertEquals(bar, snapshot.get("bar"))
        repeat(2) { dropAt() }
        assertTrue(watcher.games("placed").last().get("block").get("userId").stringValue() == gone.hex || current === gone)

        val leaver = current
        leaver.send("""{"type":"leaveLobby"}""")
        world.pass(100)
        assertTrue(current !== leaver, "nobody waits for somebody who left")
    }

    @Test
    fun `the match ends also when nobody is there any more`() {
        startMatch(""""towers":"1","turnSeconds":"5"""")
        players.forEach { it.disconnect() }
        world.pass(600_000)
        assertEquals(0, world.runningTimers)
    }

    @Test
    fun `a spectator who comes during the pause sees who did it`() {
        startMatch(""""towers":"3"""")
        dropAt(off = -100.0)
        val late = world.player("late")
        late.send("""{"type":"joinLobby","lobbyId":"${watcher.lobby.get("lobbyId").stringValue()}","asSpectator":true}""")
        val snapshot = late.games("snapshot").single()
        assertTrue(snapshot.get("bar").isNull)
        assertEquals(1, snapshot.get("tower").intValue())
        assertEquals(watcher.games("fallen").single(), snapshot.get("lastFall"))
    }

    @Test
    fun `no frame of a client ends the match of the others`() {
        world.surviveHostileInput(
            "TOWER_LIVE", players, watcher, "bar", settings = null,
            HostileFrame("drop", "turn" to { listOf(it.get("bar").get("turn")) }, "slideMillis" to { listOf(0, 700, 900, 1_000, 5_000) }),
        )
    }
}
