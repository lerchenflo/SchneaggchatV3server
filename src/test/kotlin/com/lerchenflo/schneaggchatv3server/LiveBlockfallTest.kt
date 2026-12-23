package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.blockfall.BlockfallLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.blockfall.Piece
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The Blockfall battle over the game socket (docs/live-blockfall-frames.md). */
class LiveBlockfallTest {

    private var order = "O"
    private val world: LiveWorld = LiveWorld(BlockfallLiveDefinition().apply {
        now = { world.time }
        pieces = { generateSequence(0) { it + 1 }.map { Piece.valueOf(order[it % order.length].toString()) }.iterator() }
    })
    private val anna = world.player("anna")
    private val ben = world.player("ben")
    private val cleo = world.player("cleo")
    private val watcher = world.player("watcher")
    private lateinit var lobbyId: String

    /** All pieces in the order of their letters; with "O" (2 x 2) five next to each other clear two rows. */
    private fun startMatch(vararg players: LivePlayer = arrayOf(anna, ben, cleo), pieces: String = "O", settings: String = "{}") {
        order = pieces
        lobbyId = world.lobby("BLOCKFALL_LIVE", *players)
        anna.send("""{"type":"setSettings","settings":$settings}""")
        watcher.send("""{"type":"joinLobby","lobbyId":"$lobbyId","asSpectator":true}""")
        world.start(*players)
        world.pass(3_000)
    }

    private fun LivePlayer.board(): JsonNode = watcher.games("board").last { it.get("player").get("userId").stringValue() == hex }.get("player")
    private val LivePlayer.next: Int get() = watcher.games("board").lastOrNull { it.get("player").get("userId").stringValue() == hex }?.get("player")?.get("next")?.intValue() ?: 0

    private fun LivePlayer.lock(row: Int, col: Int, rotation: Int = 0, number: Int = next): String? {
        world.time += 100
        return game("""{"t":"lock","number":$number,"rotation":$rotation,"row":$row,"col":$col}""")
    }

    /** Five O next to each other: two full rows. */
    private fun LivePlayer.clearTwo(ground: Int = 18) = (0..8 step 2).forEach { assertNull(lock(ground, it)) }

    private fun JsonNode.pending() = path("pending").toList().map { Triple(it.get("number").intValue(), it.get("rows").intValue(), it.get("hole").intValue()) }

    @Test
    fun `everybody gets the same pieces, never more than ten ahead`() {
        startMatch(pieces = "IJLOSTZ")
        val start = anna.games("start").single()
        assertEquals("IJLOSTZIJL", start.get("pieces").stringValue())
        assertEquals(start, watcher.games("start").single())
        assertEquals(world.time + 300_000, start.get("endsAt").longValue())
        world.pass(13_000 * 4)
        assertTrue(anna.games("pieces").isEmpty())
        world.pass(13_000)
        val sent = anna.games("pieces").single()
        assertEquals(10, sent.get("from").intValue())
        assertEquals("OSTZI", sent.get("pieces").stringValue())
        assertTrue(watcher.games("pieces").isEmpty())
    }

    @Test
    fun `lines, points and the board`() {
        startMatch()
        anna.lock(18, 0)
        assertEquals("OO........OO........", anna.board().get("cells").stringValue())
        assertEquals(setOf("userId", "next", "cells", "score", "lines"), anna.board().propertyNames().toSet(), "nothing on its way, not out: left out")
        (2..8 step 2).forEach { anna.lock(18, it) }
        val board = anna.board()
        assertEquals(listOf("", 300, 2, 5), listOf(board.get("cells").stringValue(), board.get("score").intValue(), board.get("lines").intValue(), board.get("next").intValue()))
    }

    @Test
    fun `impossible landings are refused with the right board`() {
        startMatch()
        assertEquals("NOT_PLAYER", watcher.lock(18, 0))
        listOf(17 to 0, 19 to 0, 18 to -1, 18 to 9, 0 to 0, Int.MAX_VALUE to 0, 18 to Int.MAX_VALUE).forEach { (row, col) -> assertEquals("BAD_LOCK", anna.lock(row, col), "$row, $col") }
        listOf(-1, 4).forEach { assertEquals("BAD_LOCK", anna.lock(18, 0, rotation = it)) }
        assertEquals("BAD_LOCK", anna.lock(18, 0, number = 1))
        assertNull(anna.lock(18, 0))
        assertEquals("BAD_LOCK", anna.lock(18, 2, number = 0), "a double tap counts once")
        assertEquals("BAD_LOCK", anna.lock(18, 0), "taken")
        val own = anna.games("board").last().get("player")
        assertEquals(1, own.get("next").intValue())
        assertEquals(1, watcher.games("board").size, "only the player gets the correction")
        assertEquals("BAD_MESSAGE", anna.game("""{"t":"lock","number":1,"rotation":0,"row":18}"""))
        assertEquals("BAD_MESSAGE", anna.game("""{"t":"x"}"""))
    }

    @Test
    fun `nobody is faster than ten pieces per second, nothing before the start`() {
        order = "O"
        world.lobby("BLOCKFALL_LIVE", anna, ben)
        world.start(anna, ben)
        assertEquals("NOT_RUNNING", anna.game("""{"t":"lock","number":0,"rotation":0,"row":18,"col":0}"""))
        world.pass(3_000)
        assertNull(anna.game("""{"t":"lock","number":0,"rotation":0,"row":18,"col":0}"""))
        assertEquals("BAD_LOCK", anna.game("""{"t":"lock","number":1,"rotation":0,"row":18,"col":2}"""))
        world.time += 100
        assertNull(anna.game("""{"t":"lock","number":1,"rotation":0,"row":18,"col":2}"""))
    }

    @Test
    fun `garbage goes round, rises with the piece after the falling one and only when nothing is cleared`() {
        startMatch()
        anna.clearTwo()
        val first = watcher.games("garbage").single()
        val victim = listOf(ben, cleo).single { it.hex == first.get("userId").stringValue() }
        val other = listOf(ben, cleo).single { it !== victim }
        assertEquals(anna.hex, first.get("from").stringValue())
        assertEquals(1, first.get("garbage").get("rows").intValue())
        assertEquals(1, first.get("garbage").get("number").intValue(), "piece 0 may already have landed on the phone")
        anna.clearTwo()
        assertEquals(other.hex, watcher.games("garbage").last().get("userId").stringValue(), "the one who got none")

        assertNull(victim.lock(18, 0))
        assertEquals("OO........OO........", victim.board().get("cells").stringValue(), "not with the falling piece")
        assertEquals(1, victim.board().pending().size)
        assertNull(victim.lock(18, 2))
        val hole = first.get("garbage").get("hole").intValue()
        assertEquals("OOOO......OOOO......" + "XXXXXXXXXX".replaceRange(hole, hole + 1, "."), victim.board().get("cells").stringValue())
        assertTrue(victim.board().pending().isEmpty())
    }

    @Test
    fun `cleared rows weaken the garbage on its way first`() {
        startMatch(anna, ben)
        repeat(3) { anna.clearTwo() }
        assertEquals(3, watcher.games("garbage").size)
        listOf(0, 2).forEach { assertNull(ben.lock(18, it)) }
        assertTrue(ben.board().pending().isEmpty())
        assertEquals(50, ben.board().get("cells").stringValue().length, "two rows of pieces, three of garbage")
        listOf(4, 6).forEach { assertNull(ben.lock(15, it)) }
        anna.clearTwo()
        assertEquals(5, watcher.games("garbage").last().get("garbage").get("number").intValue())
        assertNull(ben.lock(15, 8))
        assertTrue(ben.board().pending().isEmpty(), "two rows cleared = one row of garbage less")
        assertEquals(4, watcher.games("garbage").size, "nothing left to attack with")
        assertEquals(30, ben.board().get("cells").stringValue().length)
    }

    @Test
    fun `without garbage nobody is attacked`() {
        startMatch(settings = """{"garbage":false}""")
        anna.clearTwo()
        assertTrue(watcher.games("garbage").isEmpty())
    }

    @Test
    fun `no room is out, the last one wins`() {
        startMatch()
        fun LivePlayer.tower() { (18 downTo 2 step 2).forEach { assertNull(lock(it, 4)) } }
        ben.tower()
        assertEquals(ben.hex, watcher.games("out").single().get("userId").stringValue())
        assertTrue(ben.board().get("isOut").booleanValue())
        assertEquals("OUT", ben.lock(18, 0))
        assertTrue(watcher.games("matchEnd").isEmpty())
        anna.clearTwo()
        assertEquals(cleo.hex, watcher.games("garbage").single().get("userId").stringValue(), "nobody attacks who is out")
        cleo.lock(18, 0)
        (16 downTo 1 step 2).forEach { cleo.lock(if (it == 16) 17 else it, 4) }
        cleo.disconnect()
        world.pass(31_000)
        val end = watcher.games("matchEnd").single()
        assertEquals(listOf(anna.hex), end.get("winnerIds").toList().map { it.stringValue() })
        assertEquals(listOf(anna, cleo, ben).map { it.hex }, end.get("standings").toList().map { it.get("userId").stringValue() })
        assertEquals(listOf(1, 2, 3), end.get("standings").toList().map { it.get("place").intValue() })
        assertEquals("ENDED", watcher.phase)
        assertEquals(0, world.runningTimers)
    }

    @Test
    fun `too slow - the server drops the piece where it appeared`() {
        startMatch()
        world.pass(12_900)
        assertTrue(watcher.games("board").isEmpty())
        world.pass(100)
        assertEquals(setOf(1), listOf(anna, ben, cleo).map { it.next }.toSet())
        assertEquals("....OO........OO....", anna.board().get("cells").stringValue())
        assertEquals("BAD_LOCK", anna.lock(18, 0, number = 0), "too late")
        assertNull(anna.lock(18, 0))
    }

    @Test
    fun `a lost player has thirty seconds to come back`() {
        startMatch()
        anna.lock(18, 0)
        ben.disconnect(); anna.disconnect()
        world.pass(20_000)
        anna.connect()
        val snapshot = anna.games("snapshot").single()
        val mine = snapshot.get("players").toList().single { it.get("userId").stringValue() == anna.hex }
        assertEquals(anna.next, mine.get("next").intValue())
        assertTrue(anna.next >= 2, "the pieces fell on")
        val pieces = anna.games("pieces").last()
        assertEquals(anna.next, pieces.get("from").intValue())
        assertEquals(10 - anna.next, pieces.get("pieces").stringValue().length)
        assertNull(anna.lock(18, 8))
        world.pass(10_100)
        assertEquals(listOf(ben.hex), watcher.games("out").map { it.get("userId").stringValue() })
    }

    @Test
    fun `when the time is up the best score wins`() {
        startMatch(settings = """{"minutes":"3","garbage":false}""")
        repeat(30) {
            listOf(anna, ben, cleo).forEach { player -> assertNull(player.lock(18, player.next % 5 * 2)) }
            world.pass(5_000)
        }
        ben.clearTwo()
        world.pass(25_000)
        val end = watcher.games("matchEnd").single()
        assertEquals(listOf(ben.hex), end.get("winnerIds").toList().map { it.stringValue() })
        assertEquals(listOf(1, 2, 2), end.get("standings").toList().map { it.get("place").intValue() })
    }

    @Test
    fun `a board frame stays small`() {
        startMatch(pieces = "IJLOSTZ")
        world.pass(60_000)
        val biggest = watcher.received.filter { it.path("payload").path("t").stringValue("") == "board" }.maxOf { it.toString().length }
        assertTrue(biggest in 100..330, "$biggest characters")
    }

    @Test
    fun `every piece has four squares next to each other in every rotation`() {
        Piece.entries.forEach { piece ->
            (0..3).map { piece.shape(it) }.forEach { shape ->
                assertEquals(4, shape.toSet().size)
                assertTrue(shape.all { (row, col) -> shape.any { (r, c) -> kotlin.math.abs(r - row) + kotlin.math.abs(c - col) == 1 } }, piece.name)
            }
        }
        assertEquals(Piece.entries.toSet(), BlockfallLiveDefinition().pieces(Random(1)).asSequence().take(100).toSet())
    }
}
