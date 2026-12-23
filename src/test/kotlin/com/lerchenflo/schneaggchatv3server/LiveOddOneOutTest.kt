package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.oddoneout.OddOneOutLevel
import com.lerchenflo.schneaggchatv3server.games.live.oddoneout.OddOneOutLiveDefinition
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Odd One Out over the game socket (docs/live-odd-one-out-frames.md). */
class LiveOddOneOutTest {

    private val game = OddOneOutLiveDefinition()
    private val world = LiveWorld(game).also { world -> game.now = { world.time } }
    private val anna = world.player("anna")
    private val ben = world.player("ben")
    private val cleo = world.player("cleo")

    private val LivePlayer.start: JsonNode get() = games("roundStart").last()
    private val LivePlayer.end: JsonNode get() = games("roundEnd").last()
    private val JsonNode.winner get() = get("winnerId").let { if (it.isNull) null else it.stringValue() }
    private val JsonNode.points get() = get("standings").toList().associate { it.get("userId").stringValue() to it.get("points").intValue() }
    private val odd: Int get() = anna.start.get("grid").get("oddIndex").intValue()
    private val wrong: Int get() = (odd + 1) % 9
    private val number: Int get() = anna.start.get("round").intValue()

    private fun LivePlayer.tap(index: Int, reaction: Int, round: Int = number) =
        game("""{"t":"tap","round":$round,"index":$index,"reactionMillis":$reaction}""")

    /** Anna and Ben play, Cleo joins [cleoPlays] or watches. */
    private fun startMatch(cleoPlays: Boolean = false) {
        val players = if (cleoPlays) arrayOf(anna, ben, cleo) else arrayOf(anna, ben)
        val lobbyId = world.lobby("ODD_ONE_OUT_LIVE", *players)
        anna.send("""{"type":"setSettings","settings":{"rounds":"10","difficulty":"LOW"}}""")
        if (!cleoPlays) cleo.send("""{"type":"joinLobby","lobbyId":"$lobbyId","asSpectator":true}""")
        world.start(*players)
    }

    /** Moves the clock without a tick, so taps can arrive at an exact time. */
    private fun after(startMillis: Int) {
        world.time = anna.start.get("startsAt").longValue() + startMillis
    }

    private fun nextRound() {
        val before = number
        while (number == before) world.pass(100)
    }

    @Test
    fun `everybody gets the same grid before it is shown`() {
        startMatch()
        val start = anna.start
        assertEquals(start, ben.start)
        assertEquals(start, cleo.start)
        assertEquals(world.time + 3_000, start.get("startsAt").longValue())
        assertEquals(6_000, start.get("endsAt").longValue() - start.get("startsAt").longValue())
        assertEquals(listOf(1, 10, 3), listOf(start.get("round"), start.get("rounds"), start.get("grid").get("size")).map { it.intValue() })
        assertEquals("WRONG_ROUND", anna.tap(odd, 200))
        after(400)
        assertNull(anna.tap(odd, 400))
        world.pass(300)
        assertEquals(anna.hex, cleo.end.winner)
        assertEquals(world.time + 1_200, cleo.end.get("nextAt").longValue())
        world.pass(1_200)
        assertEquals(2, number)
        assertEquals(world.time + 800, anna.start.get("startsAt").longValue())
    }

    @Test
    fun `the reaction counts, not the arrival`() {
        startMatch()
        after(500)
        assertNull(ben.tap(odd, 500))
        after(700)
        assertNull(anna.tap(odd, 420))
        assertTrue(cleo.games("roundEnd").isEmpty())
        world.pass(100)
        assertEquals(anna.hex, cleo.end.winner)
        assertEquals(listOf(500, 420), cleo.end.get("taps").toList().map { it.get("reactionMillis").intValue() })
    }

    @Test
    fun `nobody can claim more than 300 ms or less than a human reaction`() {
        startMatch()
        after(500)
        assertNull(ben.tap(odd, 500))
        after(790)
        assertNull(anna.tap(odd, -5_000))
        world.pass(100)
        assertEquals(mapOf(ben.hex to 500, anna.hex to 490), cleo.end.get("taps").toList().associate { it.get("userId").stringValue() to it.get("reactionMillis").intValue() })
        assertEquals(anna.hex, cleo.end.winner)

        nextRound()
        after(200)
        anna.tap(odd, 1)
        after(260)
        ben.tap(odd, 999_999)
        world.pass(100)
        assertEquals(listOf(150, 260), cleo.end.get("taps").toList().map { it.get("reactionMillis").intValue() })
    }

    @Test
    fun `a tap after the wait could not win any more, equal reactions go to the first one`() {
        startMatch()
        after(500)
        assertNull(ben.tap(odd, 500))
        world.pass(300)
        assertEquals(ben.hex, cleo.end.winner)
        assertEquals("WRONG_ROUND", anna.tap(odd, 100))

        nextRound()
        after(500)
        ben.tap(odd, 400)
        anna.tap(odd, 400)
        world.pass(100)
        assertEquals(ben.hex, cleo.end.winner)
    }

    @Test
    fun `a wrong tap is out, everybody out ends the round without a point`() {
        startMatch()
        after(300)
        assertNull(anna.tap(wrong, 300))
        assertEquals(anna.hex, cleo.games("out").single().get("userId").stringValue())
        assertEquals("ALREADY_TAPPED", anna.tap(odd, 300))
        assertEquals("BAD_TAP", ben.tap(9, 300))
        assertEquals("BAD_TAP", ben.tap(-1, 300))
        assertEquals("WRONG_ROUND", ben.tap(odd, 300, round = 2))
        assertEquals("NOT_PLAYER", cleo.tap(odd, 300))
        listOf("""{"t":"tap","round":1,"index":1}""", """{"t":"tap","round":1,"index":"1","reactionMillis":1}""", """{"t":"x"}""", "{}")
            .forEach { assertEquals("BAD_MESSAGE", ben.game(it), it) }
        world.pass(100)
        assertTrue(cleo.games("roundEnd").isEmpty())
        ben.tap(wrong, 400)
        world.pass(100)
        assertNull(cleo.end.winner)
        assertEquals(mapOf(anna.hex to 0, ben.hex to 0), cleo.end.points)
    }

    @Test
    fun `time up, and a tap that was on its way still counts`() {
        startMatch()
        after(6_200)
        assertNull(anna.tap(odd, 5_950))
        world.pass(300)
        assertEquals(anna.hex, cleo.end.winner)
        nextRound()
        val roundMillis = anna.start.let { it.get("endsAt").longValue() - it.get("startsAt").longValue() }.toInt()
        assertEquals(5_850, roundMillis)
        after(roundMillis + 100)
        assertEquals("WRONG_ROUND", ben.tap(odd, roundMillis + 100))
        world.pass(200)
        assertNull(cleo.end.winner)
    }

    @Test
    fun `a snapshot brings back the round`() {
        startMatch(cleoPlays = true)
        after(400)
        cleo.tap(wrong, 400)
        ben.disconnect()
        cleo.disconnect()
        cleo.connect()
        val snapshot = cleo.games("snapshot").single()
        assertEquals(anna.start.get("grid"), snapshot.get("grid"))
        assertEquals(wrong, snapshot.get("myTap").intValue())
        assertEquals(listOf(cleo.hex), snapshot.get("outUserIds").toList().map { it.stringValue() })
        assertTrue(snapshot.get("lastRoundEnd").isNull)
        anna.tap(odd, 400)
        world.pass(300)
        assertEquals(anna.hex, anna.end.winner)
        ben.connect()
        assertEquals(anna.end, ben.games("snapshot").single().get("lastRoundEnd"))
        assertTrue(ben.games("snapshot").single().get("myTap").isNull)
    }

    @Test
    fun `a round waits for a lost player until its time is up, but not for one who left`() {
        startMatch()
        after(300)
        ben.disconnect()
        anna.tap(wrong, 300)
        world.pass(5_900)
        assertTrue(cleo.games("roundEnd").isEmpty())
        world.pass(100)
        assertEquals(1, cleo.games("roundEnd").size)

        nextRound()
        ben.connect()
        ben.send("""{"type":"leaveLobby"}""")
        after(300)
        anna.tap(wrong, 300)
        world.pass(100)
        assertEquals(2, cleo.games("roundEnd").size)
    }

    @Test
    fun `most points win, equal points go to the best reaction`() {
        startMatch()
        repeat(10) { index ->
            after(400)
            val fast = if (index % 2 == 0) anna else ben
            fast.tap(odd, if (index == 9) 250 else 300)
            world.pass(300)
            if (index < 9) nextRound()
        }
        assertTrue(cleo.end.get("nextAt").isNull)
        val matchEnd = cleo.games("matchEnd").single()
        assertEquals(listOf(ben.hex), matchEnd.get("winnerIds").toList().map { it.stringValue() })
        assertEquals(mapOf(anna.hex to 5, ben.hex to 5), matchEnd.points)
        assertEquals("ENDED", cleo.phase)
        assertEquals(0, world.runningTimers)
    }

    @Test
    fun `nobody ever finds it - no winner`() {
        startMatch()
        world.pass(120_000)
        val matchEnd = cleo.games("matchEnd").single()
        assertEquals(0, matchEnd.get("winnerIds").size())
        assertEquals(listOf(1, 1), matchEnd.get("standings").toList().map { it.get("place").intValue() })
    }

    @Test
    fun `rounds get harder like in the app`() {
        assertEquals(listOf(4500L, 4350L, 2250L, 2200L, 2200L), listOf(0, 1, 15, 16, 29).map { OddOneOutLevel.MEDIUM.roundMillis(it) })
        val grids = (0..29).map { OddOneOutLevel.HIGH.grid(it, Random(it)) }
        assertTrue(grids.all { it.size == 5 && it.isTile(it.oddIndex) })
        assertEquals(0.22f, grids[0].oddDelta)
        assertTrue(grids.zipWithNext().all { (a, b) -> a.oddDelta >= b.oddDelta })
        assertEquals(listOf(0.08f, 0.08f), listOf(13, 29).map { grids[it].oddDelta })
    }
}
