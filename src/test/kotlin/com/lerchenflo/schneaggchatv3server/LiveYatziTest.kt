package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.yatzi.YatziCard
import com.lerchenflo.schneaggchatv3server.games.live.yatzi.YatziCategory
import com.lerchenflo.schneaggchatv3server.games.live.yatzi.YatziDie
import com.lerchenflo.schneaggchatv3server.games.live.yatzi.YatziEngine
import com.lerchenflo.schneaggchatv3server.games.live.yatzi.YatziGame
import com.lerchenflo.schneaggchatv3server.games.live.yatzi.YatziLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.yatzi.scoreDice
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Yatzi over the game socket (docs/live-yatzi-frames.md). */
class LiveYatziTest {

    private val definition = YatziLiveDefinition()
    private val world = LiveWorld(definition).also { world -> definition.now = { world.time } }
    private val anna = world.player("anna")
    private val ben = world.player("ben")
    private val cleo = world.player("cleo")
    private val watcher = world.player("watcher")

    private val state: JsonNode get() = watcher.games("state").last()
    private val matchEnd: JsonNode get() = watcher.games("matchEnd").single()
    private val turn: Int get() = state.get("turn").intValue()
    private val dice: List<Int> get() = state.get("dice").toList().map { it.get("value").intValue() }
    private val current: LivePlayer get() = playerOf(state.get("currentPlayerId").stringValue())
    private fun playerOf(id: String) = listOf(anna, ben, cleo).single { it.hex == id }
    private fun LivePlayer.card(): JsonNode = state.get("players").toList().single { it.get("userId").stringValue() == hex }
    private fun JsonNode.texts(name: String) = get(name).toList().map { it.stringValue() }

    private fun LivePlayer.roll(keep: String = "[]", at: Int = turn) = game("""{"t":"roll","turn":$at,"keep":$keep}""")
    private fun LivePlayer.score(category: String, at: Int = turn) = game("""{"t":"score","turn":$at,"category":"$category"}""")

    private fun startMatch(vararg players: LivePlayer) {
        val lobbyId = world.lobby("YATZI_LIVE", *players)
        watcher.send("""{"type":"joinLobby","lobbyId":"$lobbyId","asSpectator":true}""")
        world.start(*players)
    }

    @Test
    fun `a turn - three rolls with kept dice, then a category`() {
        startMatch(anna, ben)
        assertEquals(world.time + 60_000, state.get("turnEndsAt").longValue())
        assertEquals(listOf(0, 3), listOf(state.get("dice").size(), state.get("rollsLeft").intValue()))
        val player = current
        val other = if (player === anna) ben else anna

        assertEquals("BAD_MOVE", player.score("CHANCE"), "nothing rolled")
        assertEquals("BAD_MOVE", player.roll("[0]"), "nothing to keep yet")
        assertEquals("NOT_YOUR_TURN", other.roll())
        assertEquals("NOT_PLAYER", watcher.roll())
        assertNull(player.roll())
        assertEquals("NOT_YOUR_TURN", player.roll(at = turn - 1), "a double tap rolls once")
        listOf("""{"t":"roll","turn":2}""", """{"t":"roll","turn":2,"keep":[1.5]}""", """{"t":"roll","turn":2,"keep":["1"]}""", """{"t":"roll","turn":2,"keep":{}}""",
            """{"t":"roll","turn":2,"keep":[0,1,2,3,4,0]}""", """{"t":"score","turn":2,"category":"NOPE"}""", """{"t":"x"}""", "{}").forEach { assertEquals("BAD_MESSAGE", player.game(it), it) }
        assertEquals("BAD_MOVE", player.roll("[5]"))
        assertEquals("BAD_MOVE", player.roll("[-1]"))

        val first = dice
        assertNull(player.roll("[1,3]"))
        assertEquals(listOf(first[1], first[3]), listOf(dice[1], dice[3]))
        assertEquals(listOf(false, true, false, true, false), state.get("dice").toList().map { it.get("isKept").booleanValue() })
        val second = dice
        assertNull(player.roll("[0,1,2,3,4]"))
        assertEquals(second, dice)
        assertEquals("BAD_MOVE", player.roll(), "three rolls")

        assertNull(player.score("CHANCE"))
        assertEquals(second.sum(), player.card().get("scores").get("CHANCE").intValue())
        assertEquals(second.sum(), player.card().get("totalScore").intValue())
        assertEquals("CHANCE", state.get("lastTurn").get("category").stringValue())
        assertEquals(second, state.get("lastTurn").get("dice").toList().map { it.intValue() })
        assertTrue(!state.get("lastTurn").get("byTimer").booleanValue())
        assertEquals(other, current)
        assertEquals(0, state.get("dice").size())
        assertEquals(anna.games("state").last(), state)
    }

    @Test
    fun `a whole match, equal totals share the place`() {
        startMatch(anna, ben, cleo)
        var turns = 0
        while (watcher.phase == "RUNNING") {
            val player = current
            player.roll()
            player.score(YatziCategory.entries.first { player.card().get("scores").get(it.name) == null }.name)
            turns++
        }
        assertEquals(45, turns)
        assertEquals("FINISHED", matchEnd.get("reason").stringValue())
        val totals = matchEnd.get("players").toList().associate { it.get("userId").stringValue() to it.get("totalScore").intValue() }
        assertEquals(totals.filterValues { it == totals.values.max() }.keys, matchEnd.texts("winnerIds").toSet())
        matchEnd.get("standings").toList().forEach { row ->
            val total = totals.getValue(row.get("userId").stringValue())
            assertEquals(1 + totals.values.count { it > total }, row.get("place").intValue())
        }
        assertEquals(matchEnd, watcher.lobby.get("results"))
        assertEquals("ENDED", watcher.phase)
        assertEquals(0, world.runningTimers)
    }

    @Test
    fun `time up - the server scores the best category, after three missed turns the player is skipped`() {
        startMatch(anna, ben, cleo)
        val sleepy = current
        world.pass(60_900)
        assertEquals(sleepy, current)
        world.pass(100)
        val last = state.get("lastTurn")
        val values = last.get("dice").toList().map { it.intValue() }
        assertEquals(5, values.size)
        assertTrue(last.get("byTimer").booleanValue())
        assertEquals(YatziCategory.entries.maxOf { scoreDice(it, values) }, last.get("points").intValue())

        fun othersPlay() = repeat(2) { current.let { it.roll(); it.score(it.freeCategory()) } }
        othersPlay()
        sleepy.roll()
        val rolled = dice
        world.pass(61_000)
        assertEquals(rolled, state.get("lastTurn").get("dice").toList().map { it.intValue() }, "the dice on the table count")
        othersPlay()
        world.pass(61_000)
        assertTrue(!sleepy.card().get("isSkipped").booleanValue(), "the roll started the count again")
        othersPlay()
        world.pass(61_000)
        assertTrue(sleepy.card().get("isSkipped").booleanValue())
        othersPlay()
        assertTrue(current !== sleepy)
        assertEquals("NOT_YOUR_TURN", sleepy.roll())
        sleepy.send("""{"type":"leaveLobby"}""")
        world.pass(600)
        assertEquals("SPECTATOR", sleepy.joinAs, "skipped until the end")
        assertEquals(4, sleepy.card().get("scores").size())
        while (watcher.phase == "RUNNING") current.let { it.roll(); it.score(it.freeCategory()) }
        assertEquals("FINISHED", matchEnd.get("reason").stringValue())
        assertEquals(3, matchEnd.get("standings").size())
    }

    private fun LivePlayer.freeCategory() = YatziCategory.entries.first { card().get("scores").get(it.name) == null }.name

    @Test
    fun `a lost player stays in, the last one who is there wins`() {
        startMatch(anna, ben, cleo)
        ben.disconnect()
        assertEquals(world.time, ben.card().get("goneSince").longValue())
        world.pass(31_000)
        assertEquals("RUNNING", watcher.phase, "two are left")
        ben.connect()
        assertTrue(ben.card().get("goneSince").isNull)
        assertEquals(state, ben.games("state").last())
        ben.disconnect()
        cleo.send("""{"type":"leaveLobby"}""")
        world.pass(600)
        assertEquals("PLAYER", cleo.joinAs)
        world.pass(28_400)
        assertEquals("RUNNING", watcher.phase)
        world.pass(1_000)
        assertEquals("LAST_PLAYER", matchEnd.get("reason").stringValue())
        assertEquals(listOf(anna.hex), matchEnd.texts("winnerIds"))
        assertEquals(anna.hex, matchEnd.get("standings").get(0).get("userId").stringValue())
        assertEquals(2, matchEnd.get("standings").get(1).get("place").intValue())
    }

    @Test
    fun `everybody gone - no winner`() {
        startMatch(anna, ben)
        anna.disconnect()
        ben.disconnect()
        world.pass(30_000)
        assertEquals(0, watcher.games("matchEnd").size)
        assertEquals("MATCH_ABORTED", watcher.last("error").get("code").stringValue())
        assertEquals("LOBBY", watcher.phase)
    }

    // ── Rules: examples, the same as in the app ──

    @Test
    fun `what dice are worth`() {
        fun score(category: YatziCategory, vararg values: Int) = scoreDice(category, values.toList())
        assertEquals(listOf(6, 0), listOf(score(YatziCategory.THREES, 3, 3, 1, 2, 5), score(YatziCategory.SIXES, 1, 2, 3, 4, 5)))
        assertEquals(listOf(10, 0), listOf(score(YatziCategory.ONE_PAIR, 6, 6, 1, 2, 3), score(YatziCategory.ONE_PAIR, 1, 2, 3, 4, 5)))
        assertEquals(listOf(20, 0), listOf(score(YatziCategory.TWO_PAIRS, 1, 1, 2, 2, 5), score(YatziCategory.TWO_PAIRS, 4, 4, 4, 4, 5)))
        assertEquals(listOf(17, 21), listOf(score(YatziCategory.THREE_OF_A_KIND, 4, 4, 4, 2, 3), score(YatziCategory.FOUR_OF_A_KIND, 4, 4, 4, 4, 5)))
        assertEquals(listOf(30, 30, 0), listOf(score(YatziCategory.SMALL_STRAIGHT, 1, 2, 3, 4, 4), score(YatziCategory.SMALL_STRAIGHT, 3, 4, 5, 6, 1), score(YatziCategory.SMALL_STRAIGHT, 1, 2, 3, 5, 6)))
        assertEquals(listOf(40, 0), listOf(score(YatziCategory.LARGE_STRAIGHT, 6, 5, 4, 3, 2), score(YatziCategory.LARGE_STRAIGHT, 1, 2, 3, 4, 6)))
        assertEquals(listOf(25, 0), listOf(score(YatziCategory.FULL_HOUSE, 2, 2, 3, 3, 3), score(YatziCategory.FULL_HOUSE, 3, 3, 3, 3, 3)))
        assertEquals(listOf(80, 0), listOf(score(YatziCategory.YAHTZEE, 6, 6, 6, 6, 6), score(YatziCategory.YAHTZEE, 6, 6, 6, 6, 5)))
    }

    @Test
    fun `bonus and the best category`() {
        val upper = YatziCategory.entries.filter { it.isUpper }
        assertEquals(63 + 35, YatziCard(upper.associateWith { it.face!! * 3 }).totalScore)
        assertEquals(62, YatziCard(upper.associateWith { it.face!! * 3 } + (YatziCategory.ONES to 2)).totalScore)
        val engine = YatziEngine(Random(1))
        val onlyYahtzeeAndOnes = YatziCard((YatziCategory.entries - YatziCategory.YAHTZEE - YatziCategory.ONES).associateWith { 0 })
        val nothing = YatziGame(listOf(onlyYahtzeeAndOnes), rollCount = 1, dice = listOf(2, 3, 4, 5, 6).map { YatziDie(it) })
        assertEquals(YatziCategory.ONES, nothing.bestCategory(), "nothing fits: the cheapest one goes")
        assertNull(engine.score(nothing, YatziCategory.CHANCE))
    }
}
