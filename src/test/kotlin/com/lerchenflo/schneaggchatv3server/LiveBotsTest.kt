package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.engine.BotIds
import com.lerchenflo.schneaggchatv3server.games.live.oddoneout.OddOneOutLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.tower.TowerLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.turnbased.fourinarow.FourInARowLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.turnbased.tictactoe.TicTacToeConfig
import com.lerchenflo.schneaggchatv3server.games.live.turnbased.tictactoe.TicTacToeLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.turnbased.tictactoe.TicTacToeEngine
import com.lerchenflo.schneaggchatv3server.games.live.turnbased.tictactoe.TicTacToeMove
import com.lerchenflo.schneaggchatv3server.games.live.turnbased.tictactoe.TicTacToeRules
import com.lerchenflo.schneaggchatv3server.games.live.turnbased.tictactoe.TicTacToeRound
import com.lerchenflo.schneaggchatv3server.games.live.turnbased.Cell
import com.lerchenflo.schneaggchatv3server.games.live.wordle.WordleLiveDefinition
import org.bson.types.ObjectId
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Computer players in normal seats: lobby numbers, whole matches against them, how well they play. */
class LiveBotsTest {

    private val ticTacToe = TicTacToeLiveDefinition()
    private val fourInARow = FourInARowLiveDefinition()
    private val tower = TowerLiveDefinition()
    private val oddOneOut = OddOneOutLiveDefinition()
    private val wordle = WordleLiveDefinition()
    private val world = LiveWorld(ticTacToe, fourInARow, tower, oddOneOut, wordle).also { world ->
        ticTacToe.now = { world.time }
        fourInARow.now = { world.time }
        tower.now = { world.time }
        oddOneOut.now = { world.time }
        wordle.now = { world.time }
    }
    private val anna = world.player("anna")
    private val ben = world.player("ben")

    private fun LivePlayer.set(settings: String) = assertNull(send("""{"type":"setSettings","settings":$settings}"""))
    private fun JsonNode.texts(name: String) = get(name).toList().map { it.stringValue() }
    private fun bot(number: Int) = BotIds.of(number).toHexString()
    private fun numbers() = listOf("botCount", "minPlayers", "maxPlayers").map { anna.lobby.get(it).intValue() }

    /** Anna starts alone against bots and does nothing. */
    private fun matchOfBots(gameId: String, bots: Int, settings: String = "", millis: Long = 1_200_000): JsonNode {
        world.lobby(gameId, anna)
        anna.set("""{"botCount":"$bots"$settings}""")
        world.start(anna)
        var passed = 0L
        while (anna.games("matchEnd").isEmpty() && passed < millis) {
            world.pass(5_000)
            passed += 5_000
        }
        return anna.games("matchEnd").single()
    }

    @Test
    fun `bot ids are no ids of real users`() {
        assertEquals(listOf("000000000000000000000001", "000000000000000000000031"), listOf(1, 49).map(::bot))
        assertTrue(BotIds.isBot(BotIds.of(49)))
        assertFalse(BotIds.isBot(ObjectId.get()))
    }

    @Test
    fun `whoever joins takes the seat of a bot, and alone only bots make a match`() {
        val lobbyId = world.lobby("TOWER_LIVE", anna)
        assertEquals(listOf(0, 2, 10), numbers())
        anna.send("""{"type":"setReady","ready":true}""")
        assertEquals("TOO_FEW_PLAYERS", anna.send("""{"type":"start"}"""))
        anna.set("""{"botCount":"9"}""")
        assertEquals(listOf(9, 1, 10), numbers())
        ben.send("""{"type":"joinLobby","lobbyId":"$lobbyId"}""")
        assertEquals(listOf(8, 1, 10), numbers())
        assertEquals("BAD_SETTINGS", anna.send("""{"type":"setSettings","settings":{"botCount":"10"}}"""))

        world.start(anna, ben)
        val order = anna.games("towerStart").single().texts("order")
        assertEquals((1..8).map(::bot).toSet() + anna.hex + ben.hex, order.toSet())
    }

    @Test
    fun `tic tac toe and four in a row against a bot, also the rematch`() {
        for (gameId in listOf("TIC_TAC_TOE_LIVE", "FOUR_IN_A_ROW_LIVE")) {
            val end = matchOfBots(gameId, bots = 1, settings = ""","bestOf":"3","moveSeconds":"10"""")
            assertEquals(bot(1), end.get("winnerId").stringValue(), gameId)
            assertNull(anna.send("""{"type":"rematch"}"""))
            world.pass(4_000)
            assertEquals("RUNNING", anna.phase)
            anna.send("""{"type":"leaveLobby"}""")
            anna.received.clear()
        }
        assertEquals(0, world.runningTimers, "nobody but a bot is left")
    }

    @Test
    fun `a bot plays with every twist`() {
        listOf(
            "TIC_TAC_TOE_LIVE" to ""","vanishing":true,"gravity":true,"bombs":true,"chaos":true""",
            "FOUR_IN_A_ROW_LIVE" to ""","powerDiscs":true,"boardTwist":true,"popOut":true""",
        ).forEach { (gameId, twists) ->
            assertEquals(bot(1), matchOfBots(gameId, bots = 1, settings = twists).get("winnerId").stringValue())
            anna.send("""{"type":"leaveLobby"}""")
            anna.received.clear()
        }
    }

    @Test
    fun `bots build a tower, make mistakes and don't miss all the time`() {
        val end = matchOfBots("TOWER_LIVE", bots = 4, settings = ""","towers":"5"""")
        val blocks = end.get("standings").toList().filter { it.get("userId").stringValue() != anna.hex }
        assertEquals(4, blocks.size)
        val heights = end.get("towers").toList().map { it.get("height").intValue() }
        assertTrue(heights.average() > 2 && heights.max() < 200, "$heights")
        val placed = anna.games("placed").map { it.get("block") }.filter { it.get("userId").stringValue() != anna.hex }
        assertTrue(placed.any { it.get("isPerfect").booleanValue() } && placed.any { !it.get("isPerfect").booleanValue() })
    }

    @Test
    fun `bots find the odd tile, but not always and in human time`() {
        matchOfBots("ODD_ONE_OUT_LIVE", bots = 5)
        val taps = anna.games("roundEnd").flatMap { it.get("taps").toList() }
        val right = taps.filter { it.get("isRight").booleanValue() }
        // Nobody has to look any more once the first one has found it
        val found = anna.games("roundEnd").count { !it.get("winnerId").isNull }
        assertTrue(found in 12..20 && right.size < 90, "$found rounds, ${right.size} of 100")
        assertTrue(taps.size > right.size, "nobody ever tapped a wrong tile")
        val times = right.map { it.get("reactionMillis").longValue() }
        assertTrue(times.average() in 1_000.0..2_800.0 && times.min() > 400, "${times.average()} ${times.min()}")
    }

    @Test
    fun `bots find most words, not at once and never with more than they can know`() {
        matchOfBots("WORDLE_LIVE", bots = 6, settings = ""","rounds":"5"""")
        val results = anna.games("roundEnd").flatMap { it.get("results").toList() }.filter { it.get("userId").stringValue() != anna.hex }
        val tries = results.mapNotNull { it.get("tries").takeUnless(JsonNode::isNull)?.intValue() }
        assertEquals(30, results.size)
        assertTrue(tries.size >= 12 && tries.average() > 2.3, "${tries.size} solved with ${tries.average()} tries")
    }

    @Test
    fun `the tic tac toe bot takes a win, mostly blocks and can be beaten`() {
        val engine = TicTacToeEngine()
        val config = TicTacToeConfig(playerCount = 2)
        val rules = TicTacToeRules(config, engine)
        fun after(vararg cells: Pair<Int, Int>) = cells.fold(engine.newRound(config, 0)) { round, (row, column) -> engine.apply(round, TicTacToeMove.Place(Cell(row, column))) }
        fun answers(round: TicTacToeRound) =
            (1..300).map { seed -> rules.botMove(round, Random(seed))!!.let { it["row"] to it["column"] } }

        assertEquals(setOf<Pair<Any?, Any?>>(0 to 2), answers(after(0 to 0, 1 to 0, 0 to 1, 1 to 1)).toSet())
        val blocked = answers(after(0 to 0, 1 to 1, 0 to 1)).count { it == (0 to 2) }
        assertTrue(blocked in 230..299, "$blocked of 300")
    }
}
