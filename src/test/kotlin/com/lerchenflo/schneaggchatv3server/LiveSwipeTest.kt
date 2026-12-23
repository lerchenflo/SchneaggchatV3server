package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.swipe.SwipeCourse
import com.lerchenflo.schneaggchatv3server.games.live.swipe.SwipeDirection
import com.lerchenflo.schneaggchatv3server.games.live.swipe.SwipeLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.swipe.SwipeRule
import com.lerchenflo.schneaggchatv3server.games.live.swipe.wantedSwipes
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Swipe as a live match (docs/live-swipe-frames.md). */
class LiveSwipeTest {

    private val definition = SwipeLiveDefinition()
    private val world = LiveWorld(definition).also { world -> definition.now = { world.time } }
    private val anna = world.player("anna")
    private val ben = world.player("ben")
    private val cleo = world.player("cleo")
    private val watcher = world.player("watcher")

    private val start: JsonNode get() = watcher.games("roundStart").last()
    private val round: Int get() = start.get("round").intValue()
    private fun JsonNode.texts(name: String) = get(name).toList().map { it.stringValue() }

    private fun startMatch(vararg players: LivePlayer) {
        val lobbyId = world.lobby("SWIPE_LIVE", *players)
        watcher.send("""{"type":"joinLobby","lobbyId":"$lobbyId","asSpectator":true}""")
        world.start(*players)
        toArrow()
    }

    /** Until the arrow of the running or next round is there. */
    private fun toArrow() {
        while (watcher.games("matchEnd").isEmpty() && (world.time < start.get("startsAt").longValue() || watcher.games("roundEnd").lastOrNull()?.get("round")?.intValue() == round)) world.pass(100)
        world.pass(200)
    }

    private fun toRoundEnd(number: Int = round): JsonNode {
        repeat(60) { if (watcher.games("roundEnd").none { end -> end.get("round").intValue() == number }) world.pass(100) }
        return watcher.games("roundEnd").last()
    }

    private fun wanted(): List<String> = start.get("arrows").toList().mapNotNull { arrow ->
        val points = SwipeDirection.valueOf(arrow.get("points").stringValue())
        when (SwipeRule.valueOf(arrow.get("rule").stringValue())) {
            SwipeRule.ALONG -> points.name
            SwipeRule.AGAINST -> points.opposite.name
            SwipeRule.DONT -> null
        }
    }

    private fun LivePlayer.swipe(directions: List<String>, reaction: Int = 200, number: Int = round) =
        game("""{"t":"swipe","round":$number,"directions":${directions.map { "\"$it\"" }},"reactionMillis":$reaction}""")
    private fun LivePlayer.right(reaction: Int = 200): String? = wanted().let { if (it.isEmpty()) null else swipe(it, reaction) }
    private fun LivePlayer.wrong(): String? = swipe(wanted().ifEmpty { listOf("UP") }.map { SwipeDirection.valueOf(it).opposite.name })

    @Test
    fun `wrong and too late are out, the last one left wins`() {
        startMatch(anna, ben, cleo)
        assertNull(anna.right())
        assertNull(ben.wrong())
        assertNull(cleo.right(reaction = 150))
        val first = toRoundEnd()
        assertEquals(listOf(ben.hex), first.texts("outIds"))
        assertEquals(cleo.hex to 150, first.get("fastestId").stringValue() to first.get("fastestMillis").intValue())
        toArrow()
        assertEquals(setOf(anna.hex, cleo.hex), start.texts("aliveIds").toSet())
        assertEquals("OUT", ben.right())
        assertNull(anna.right())
        val second = toRoundEnd()
        assertEquals(listOf(cleo.hex), second.texts("outIds"), "no swipe is too late")
        assertTrue(second.get("nextAt").isNull)
        val end = watcher.games("matchEnd").single()
        assertEquals(listOf(anna.hex), end.texts("winnerIds"))
        assertEquals(listOf(anna.hex to 1, cleo.hex to 2, ben.hex to 3), end.get("standings").toList().map { it.get("userId").stringValue() to it.get("place").intValue() })
        assertEquals(listOf(2, 1, 0), end.get("standings").toList().map { it.get("rounds").intValue() })
    }

    @Test
    fun `everybody wrong - nobody is out`() {
        startMatch(anna, ben)
        assertNull(anna.wrong())
        assertNull(ben.wrong())
        val end = toRoundEnd()
        assertEquals(true to 0, end.get("wasEverybodyWrong").booleanValue() to end.get("outIds").size())
        toArrow()
        assertEquals(2, start.get("aliveIds").size())
    }

    @Test
    fun `one answer per round, only in its time, only from players`() {
        startMatch(anna, ben)
        assertEquals("NOT_PLAYER", watcher.right())
        assertEquals("WRONG_ROUND", anna.swipe(wanted(), number = 9))
        assertEquals("BAD_MOVE", anna.swipe(listOf("UP", "UP")))
        assertEquals("BAD_MESSAGE", anna.swipe(listOf("NORTH")))
        assertNull(anna.right())
        assertEquals("BAD_MOVE", anna.right())
        assertEquals(listOf(anna.hex), watcher.games("answered").map { it.get("userId").stringValue() })
        ben.disconnect()
        ben.connect()
        val snapshot = ben.games("snapshot").last()
        assertEquals(listOf(anna.hex) to false, snapshot.texts("answeredIds") to snapshot.get("hasAnswered").booleanValue())
        assertEquals(listOf(ben.hex), toRoundEnd().texts("outIds"))
    }

    @Test
    fun `an arrow that must not be swiped takes the whole time, whoever waits is right`() {
        startMatch(anna, ben)
        repeat(60) {
            if (wanted().isEmpty()) {
                assertNull(ben.swipe(listOf("UP")))
                val end = toRoundEnd()
                assertEquals(listOf(ben.hex), end.texts("outIds"))
                assertTrue(world.time >= start.get("endsAt").longValue())
                assertEquals(listOf(anna.hex), watcher.games("matchEnd").single().texts("winnerIds"))
                return
            }
            anna.right()
            ben.right()
            toRoundEnd()
            toArrow()
        }
        error("no such arrow in 60 rounds")
    }

    @Test
    fun `whoever leaves is out, also when everybody else is wrong`() {
        startMatch(anna, ben, cleo)
        cleo.send("""{"type":"leaveLobby"}""")
        anna.wrong()
        ben.wrong()
        assertEquals(listOf(cleo.hex), toRoundEnd().texts("outIds"))
        ben.send("""{"type":"leaveLobby"}""")
        toArrow()
        anna.right()
        toRoundEnd()
        assertEquals(listOf(anna.hex), watcher.games("matchEnd").single().texts("winnerIds"))
    }

    @Test
    fun `it gets faster, and the rules come one by one`() {
        val random = Random(1)
        val arrows = (1..40).associateWith { round -> List(300) { SwipeCourse.arrows(round, random) } }
        fun rules(round: Int) = arrows.getValue(round).flatten().map { it.rule }.toSet()
        assertEquals(setOf(SwipeRule.ALONG), rules(3))
        assertEquals(setOf(SwipeRule.ALONG, SwipeRule.AGAINST), rules(7))
        assertEquals(SwipeRule.entries.toSet(), rules(8))
        assertTrue(arrows.getValue(10).flatten().none { it.turnsFrom != null } && arrows.getValue(11).flatten().any { it.turnsFrom != null })
        assertTrue(arrows.getValue(13).all { it.size == 1 } && arrows.getValue(14).any { it.size == 2 })
        assertTrue(arrows.values.flatten().filter { it.size == 2 }.all { it.wantedSwipes().isNotEmpty() })
        val single = arrows.getValue(1).first()
        assertEquals(listOf(2_000L, 600L), listOf(1, 40).map { SwipeCourse.millis(it, single) })
        assertTrue((1..39).all { SwipeCourse.millis(it, single) >= SwipeCourse.millis(it + 1, single) })
    }

    @Test
    fun `bots last a while, make mistakes, and one of them wins`() {
        val lengths = (1..15).map {
            LiveSwipeTest().run {
                world.lobby("SWIPE_LIVE", anna)
                assertNull(anna.send("""{"type":"setSettings","settings":{"botCount":"7"}}"""))
                world.start(anna)
                repeat(400) { if (anna.games("matchEnd").isEmpty()) world.pass(1_000) }
                assertTrue(anna.hex !in anna.games("matchEnd").single().texts("winnerIds"))
                anna.games("roundEnd").size
            }
        }
        println("swipe bots: rounds $lengths")
        assertTrue(lengths.average() in 8.0..30.0, "$lengths")
    }

    @Test
    fun `no frame of a client ends the match of the others`() {
        world.surviveHostileInput(
            "SWIPE_LIVE", listOf(anna, ben, cleo), watcher, "roundStart", settings = null,
            HostileFrame("swipe", "round" to { listOf(it.get("round")) }, "directions" to { SwipeDirection.entries.map { "[\"$it\"]" } }, "reactionMillis" to { listOf(150, 400, 900) }),
        )
    }
}
