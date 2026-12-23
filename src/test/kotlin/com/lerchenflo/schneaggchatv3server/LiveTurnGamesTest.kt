package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.turnbased.Cell
import com.lerchenflo.schneaggchatv3server.games.live.turnbased.fourinarow.FourInARowConfig
import com.lerchenflo.schneaggchatv3server.games.live.turnbased.fourinarow.FourInARowEngine
import com.lerchenflo.schneaggchatv3server.games.live.turnbased.fourinarow.FourInARowLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.turnbased.fourinarow.FourInARowMove.Drop
import com.lerchenflo.schneaggchatv3server.games.live.turnbased.fourinarow.FourInARowMove.PopOut
import com.lerchenflo.schneaggchatv3server.games.live.turnbased.fourinarow.FourInARowMove.Skip
import com.lerchenflo.schneaggchatv3server.games.live.turnbased.fourinarow.FourInARowRound
import com.lerchenflo.schneaggchatv3server.games.live.turnbased.fourinarow.PowerDisc
import com.lerchenflo.schneaggchatv3server.games.live.turnbased.tictactoe.TicTacToeConfig
import com.lerchenflo.schneaggchatv3server.games.live.turnbased.tictactoe.TicTacToeEngine
import com.lerchenflo.schneaggchatv3server.games.live.turnbased.tictactoe.TicTacToeLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.turnbased.tictactoe.TicTacToeMove.Bomb
import com.lerchenflo.schneaggchatv3server.games.live.turnbased.tictactoe.TicTacToeMove.Place
import com.lerchenflo.schneaggchatv3server.games.live.turnbased.tictactoe.TicTacToeRound
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Tic Tac Toe and Four in a Row over the game socket (docs/live-turn-games-frames.md). */
class LiveTurnGamesTest {

    private val ticTacToeGame = TicTacToeLiveDefinition()
    private val fourInARowGame = FourInARowLiveDefinition()
    private val world = LiveWorld(ticTacToeGame, fourInARowGame).also { world ->
        ticTacToeGame.now = { world.time }
        fourInARowGame.now = { world.time }
    }
    private val anna = world.player("anna")
    private val ben = world.player("ben")
    private val cleo = world.player("cleo")

    private val LivePlayer.state: JsonNode get() = games("state").last()
    private val LivePlayer.matchEnd: JsonNode get() = games("matchEnd").single()
    private val JsonNode.end get() = get("winnerId").let { if (it.isNull) null else it.stringValue() } to get("reason").stringValue()
    private fun JsonNode.int(name: String): Int? = get(name)?.takeUnless { it.isNull }?.intValue()
    private fun JsonNode.isNullAt(name: String) = get(name).isNull
    private fun JsonNode.wins() = get("seats").toList().map { it.get("wins").intValue() }
    private fun JsonNode.goneUntil(seat: Int): Long? = get("seats").get(seat).get("goneUntil").let { if (it.isNull) null else it.longValue() }

    private fun startMatch(gameId: String, settings: String = """{"bestOf":"3"}""") {
        val lobbyId = world.lobby(gameId, anna, ben)
        assertNull(anna.send("""{"type":"setSettings","settings":$settings}"""))
        cleo.send("""{"type":"joinLobby","lobbyId":"$lobbyId"}""")
        world.start(anna, ben)
    }

    private fun current(): LivePlayer = if (anna.state.int("currentSeat") == 0) anna else ben
    private fun waiting(): LivePlayer = if (current() === anna) ben else anna

    private fun LivePlayer.move(fields: String, turn: Int? = state.int("turn"), round: Int? = state.int("round")) =
        game("""{"t":"move","round":$round,"turn":$turn,$fields}""")

    private fun place(row: Int, column: Int) = assertNull(current().move(""""kind":"PLACE","row":$row,"column":$column"""))

    /** The current player gets three in the top row. */
    private fun winRound(): LivePlayer {
        val winner = current()
        listOf(0 to 0, 1 to 0, 0 to 1, 1 to 1, 0 to 2).forEach { (row, column) -> place(row, column) }
        return winner
    }

    private fun drawRound() = listOf(0 to 0, 0 to 1, 0 to 2, 1 to 1, 1 to 0, 1 to 2, 2 to 1, 2 to 0, 2 to 2).forEach { (row, column) -> place(row, column) }

    // ── The match ──

    @Test
    fun `a best of three, the loser starts, spectators see everything`() {
        startMatch("TIC_TAC_TOE_LIVE")
        val first = anna.state
        assertEquals(listOf(1, 3, 1), listOf(first.int("round"), first.int("bestOf"), first.int("turn")))
        assertEquals(world.time + 30_000, first.get("turnEndsAt").longValue())
        assertTrue(first.isNullAt("roundOver"))
        assertEquals(listOf(3, 3, 0), first.get("board").let { listOf(it.int("size"), it.int("winLength"), it.get("marks").size()) })

        val winner = winRound()
        val loser = if (winner === anna) ben else anna
        val over = cleo.state
        assertEquals(anna.state, over)
        assertTrue(over.isNullAt("currentSeat") && over.isNullAt("turnEndsAt"))
        assertEquals(if (winner === anna) 0 else 1, over.get("roundOver").int("winnerSeat"))
        assertEquals(world.time + 6_000, over.get("roundOver").get("nextAt").longValue())
        assertEquals(3, over.get("board").get("winLine").size())
        assertEquals("WRONG_ROUND", loser.move(""""kind":"PLACE","row":2,"column":2"""))

        world.pass(5_900)
        assertEquals(1, anna.state.int("round"))
        world.pass(100)
        assertEquals(2, anna.state.int("round"))
        assertSame(loser, current())
        winRound()
        assertEquals(listOf(1, 1), anna.state.wins())

        assertNull(anna.game("""{"t":"continue","round":2}"""))
        assertEquals(2, anna.state.int("round"))
        assertNull(ben.game("""{"t":"continue","round":2}"""))
        assertEquals(3, anna.state.int("round"))
        val champion = winRound()
        assertTrue(cleo.state.get("roundOver").isNullAt("nextAt"))
        assertEquals(champion.hex to "WINS", cleo.matchEnd.end)
        assertEquals("ENDED", cleo.phase)
        assertEquals(cleo.matchEnd, cleo.lobby.get("results"))
        assertEquals(0, world.runningTimers)
    }

    @Test
    fun `wrong moves are refused and change nothing`() {
        startMatch("TIC_TAC_TOE_LIVE")
        val before = anna.state
        val square = """"kind":"PLACE","row":1,"column":1"""
        assertEquals("NOT_PLAYER", cleo.move(square, turn = 1, round = 1))
        assertEquals("NOT_YOUR_TURN", waiting().move(square))
        assertEquals("NOT_YOUR_TURN", current().move(square, turn = 2))
        assertEquals("WRONG_ROUND", current().move(square, round = 2))
        assertEquals("WRONG_ROUND", current().game("""{"t":"continue","round":1}"""))
        assertEquals("BAD_MOVE", current().move(""""kind":"PLACE","row":3,"column":0"""))
        assertEquals("BAD_MOVE", current().move(""""kind":"PLACE","row":-1,"column":0"""))
        assertEquals("BAD_MOVE", current().move(""""kind":"BOMB","row":1,"column":1"""), "bombs are off")
        listOf(""""kind":"DROP","row":1,"column":1""", """"kind":"PLACE","row":1""", """"kind":"PLACE","row":"1","column":1""", """"row":1,"column":1""")
            .forEach { assertEquals("BAD_MESSAGE", current().move(it), it) }
        listOf("""{"t":"move"}""", """{"t":"jump"}""", "{}").forEach { assertEquals("BAD_MESSAGE", current().game(it), it) }
        assertEquals(before, anna.state)

        val mover = current()
        assertNull(mover.move(square, turn = 1))
        assertEquals("NOT_YOUR_TURN", mover.move(""""kind":"PLACE","row":0,"column":0""", turn = 1), "a double tap plays once")
        assertEquals("BAD_MOVE", current().move(square), "taken")
    }

    @Test
    fun `draws count for nobody and the match ends as a draw`() {
        startMatch("TIC_TAC_TOE_LIVE", """{"bestOf":"1"}""")
        val starters = mutableListOf<LivePlayer>()
        repeat(3) {
            starters += current()
            drawRound()
            world.pass(6_000)
        }
        assertNotEquals(starters[0], starters[1])
        assertSame(starters[0], starters[2])
        assertEquals(null to "DRAW", anna.matchEnd.end)
        assertEquals(listOf(0, 0), anna.matchEnd.wins())
    }

    @Test
    fun `time up passes the turn, three missed turns lose the match`() {
        startMatch("TIC_TAC_TOE_LIVE", """{"moveSeconds":"10"}""")
        val sleepy = current()
        val awake = waiting()
        world.pass(10_900)
        assertSame(sleepy, current(), "a late move still arrives")
        world.pass(100)
        assertSame(awake, current())
        assertEquals(0, anna.state.get("board").get("marks").size())
        place(0, 0)
        world.pass(11_000)
        place(1, 1)
        assertNull(sleepy.move(""""kind":"PLACE","row":2,"column":2"""), "a move starts the count again")
        place(0, 1)
        world.pass(11_000)
        place(1, 2)
        world.pass(11_000)
        place(2, 0)
        assertTrue(anna.games("matchEnd").isEmpty())
        world.pass(11_000)
        assertEquals(awake.hex to "TIME", cleo.matchEnd.end)
    }

    @Test
    fun `resign loses at once, spectators can't`() {
        startMatch("FOUR_IN_A_ROW_LIVE")
        assertEquals("NOT_PLAYER", cleo.game("""{"t":"resign"}"""))
        assertNull(ben.game("""{"t":"resign"}"""))
        assertEquals(anna.hex to "RESIGNED", cleo.matchEnd.end)
    }

    // ── Lost connections ──

    @Test
    fun `whoever is back within 30 seconds plays on`() {
        startMatch("TIC_TAC_TOE_LIVE", """{"moveSeconds":"60"}""")
        place(1, 1)
        ben.disconnect()
        assertEquals(world.time + 30_000, anna.state.goneUntil(1))
        world.pass(29_000)
        ben.received.clear()
        ben.connect()
        assertEquals(anna.state, ben.state)
        assertNull(ben.state.goneUntil(1))
        assertEquals(1, ben.state.get("board").get("marks").size())
        world.pass(2_000)
        assertTrue(anna.games("matchEnd").isEmpty())

        ben.disconnect()
        world.pass(30_000)
        assertEquals(anna.hex to "FORFEIT", cleo.matchEnd.end)
    }

    @Test
    fun `leaving the lobby counts like a lost connection`() {
        startMatch("TIC_TAC_TOE_LIVE", """{"moveSeconds":"60"}""")
        anna.send("""{"type":"leaveLobby"}""")
        assertNotNull(ben.state.goneUntil(0))
        assertEquals("NOT_MEMBER", anna.move(""""kind":"PLACE","row":0,"column":0"""))
        world.pass(30_000)
        assertEquals(ben.hex to "FORFEIT", cleo.matchEnd.end)
    }

    @Test
    fun `both gone - the first one back in time wins`() {
        startMatch("TIC_TAC_TOE_LIVE", """{"moveSeconds":"60"}""")
        anna.disconnect()
        world.pass(10_000)
        ben.disconnect()
        world.pass(25_000)
        assertTrue(cleo.games("matchEnd").isEmpty(), "anna is late, but ben may still come back")
        ben.connect()
        world.pass(100)
        assertEquals(ben.hex to "FORFEIT", cleo.matchEnd.end)
    }

    @Test
    fun `both gone and nobody back - no winner`() {
        startMatch("TIC_TAC_TOE_LIVE", """{"moveSeconds":"60"}""")
        anna.disconnect()
        ben.disconnect()
        world.pass(30_100)
        assertTrue(cleo.games("matchEnd").isEmpty())
        assertEquals("MATCH_ABORTED", cleo.last("error").get("code").stringValue())
        assertEquals("LOBBY", cleo.phase)
    }

    // ── Four in a Row frames ──

    @Test
    fun `four in a row with power discs over the socket`() {
        startMatch("FOUR_IN_A_ROW_LIVE", """{"powerDiscs":true,"popOut":true,"boardTwist":true}""")
        fun drop(column: Int, more: String = "") = current().move(""""kind":"DROP","column":$column$more""")
        assertEquals(listOf(6, 7, 6), anna.state.get("board").let { listOf(it.int("rows"), it.int("columns"), it.int("turnsUntilTwist")) })
        assertEquals("BAD_MOVE", drop(7))
        assertEquals("BAD_MESSAGE", drop(1, ""","power":"NUKE""""))
        val seat = anna.state.int("currentSeat")
        assertNull(drop(3, ""","power":"JOKER""""))
        val board = anna.state.get("board")
        assertEquals("""[{"id":0,"seat":$seat,"row":5,"column":3,"joker":true}]""", board.get("discs").toString())
        assertEquals("""[{"seat":$seat,"power":"JOKER"}]""", board.get("usedPowers").toString())
        assertEquals("BAD_MOVE", current().move(""""kind":"POP_OUT","column":3"""), "a joker belongs to nobody")
        assertNull(drop(2))
        assertEquals("BAD_MOVE", drop(3, ""","power":"JOKER""""), "once per round")
        assertNull(drop(2, ""","power":"BOMB""""))
        assertEquals("""{"row":4,"column":2}""", anna.state.get("board").get("lastBlast").toString())
        assertEquals(0, anna.state.get("board").get("discs").size())
        repeat(3) { assertNull(drop(it)) }
        assertNotNull(anna.state.get("board").get("lastTwist").get("kind"), "after six turns")
    }

    // ── Rules: example games, the same as in the app ──

    private fun ticTacToe(config: TicTacToeConfig, vararg cells: Pair<Int, Int>, engine: TicTacToeEngine = TicTacToeEngine(Random(1))): TicTacToeRound =
        cells.fold(engine.newRound(config, 0)) { round, (row, column) -> engine.apply(round, Place(Cell(row, column))) }

    @Test
    fun `tic tac toe - vanishing, gravity, bombs, chaos, skip`() {
        val vanishing = ticTacToe(TicTacToeConfig(2, vanishing = true), 0 to 0, 1 to 0, 0 to 1, 1 to 1, 2 to 2, 2 to 0)
        assertEquals(Cell(0, 0), vanishing.nextToVanish(0)?.cell)
        val refilled = TicTacToeEngine().apply(vanishing, Place(Cell(0, 2)))
        assertNull(refilled.markAt(Cell(0, 0)))
        assertNull(refilled.winner, "the oldest mark of the line is gone")

        val falling = ticTacToe(TicTacToeConfig(2, gravity = true), 0 to 1, 0 to 1)
        assertEquals(listOf(Cell(2, 1), Cell(1, 1)), falling.marks.map { it.cell })

        val engine = TicTacToeEngine()
        val withBombs = ticTacToe(TicTacToeConfig(2, bombs = true), 0 to 0)
        val bombed = engine.apply(withBombs, Bomb(Cell(0, 0)))
        assertEquals(emptyList(), bombed.marks)
        assertEquals(setOf(1), bombed.bombsUsed)
        assertSame(bombed, engine.apply(bombed, Bomb(Cell(1, 1))), "nothing there")

        val beforeShift = ticTacToe(TicTacToeConfig(2, chaos = true), 0 to 0, 1 to 0, 0 to 1, 2 to 1, 1 to 2)
        assertEquals(1, beforeShift.turnsUntilShift)
        assertNotNull(engine.apply(beforeShift, Place(Cell(2, 2))).lastShift)

        val skipped = engine.skip(beforeShift)
        assertEquals(beforeShift.marks, skipped.marks)
        assertEquals(0, skipped.currentPlayer)
        assertEquals(1, skipped.turnsUntilShift)
    }

    private fun fourInARow(config: FourInARowConfig, vararg columns: Int, engine: FourInARowEngine = FourInARowEngine(Random(1))): FourInARowRound =
        columns.fold(engine.newRound(config, 0)) { round, column -> engine.apply(round, Drop(column)) }

    @Test
    fun `four in a row - lines, pop-out, anvil, joker, twist, skip`() {
        val engine = FourInARowEngine(Random(1))
        val plain = FourInARowConfig(2)
        assertEquals(0, fourInARow(plain, 0, 1, 0, 1, 0, 1, 0).winnerSide)
        assertEquals(1, fourInARow(plain, 0, 1, 0, 2, 0, 3, 6, 4).winnerSide)
        assertEquals(0, fourInARow(plain, 0, 1, 1, 2, 2, 3, 2, 3, 3, 6, 3).winnerSide, "diagonal")
        val full = fourInARow(plain, 0, 0, 0, 0, 0, 0)
        assertSame(full, engine.apply(full, Drop(0)))

        val popped = fourInARow(FourInARowConfig(2, popOut = true), 0, 0).let { engine.apply(it, PopOut(0)) }
        assertEquals(listOf(Cell(5, 0) to 1), popped.discs.map { it.cell to it.owner })
        assertSame(popped, engine.apply(popped, PopOut(1)))

        val powers = FourInARowConfig(2, powerDiscs = true)
        val anvil = engine.apply(fourInARow(powers, 0, 0, 0, 0, 0, 0), Drop(0, PowerDisc.ANVIL))
        assertEquals(1, anvil.discs.size)
        assertEquals(0, anvil.lastAnvilColumn)
        val joker = fourInARow(powers, 0, 6, 1, 6, 2).let { engine.apply(it, Drop(3, PowerDisc.JOKER)) }
        assertEquals(0, joker.winnerSide, "the joker of the other player completes the line")

        val twisted = fourInARow(FourInARowConfig(2, boardTwist = true), 0, 1, 2, 3, 4, 5)
        assertNotNull(twisted.lastTwist)
        val skipped = engine.apply(fourInARow(plain, 0), Skip)
        assertEquals(1, skipped.lastSkippedPlayer)
        assertEquals(0, skipped.currentPlayer)
    }
}
