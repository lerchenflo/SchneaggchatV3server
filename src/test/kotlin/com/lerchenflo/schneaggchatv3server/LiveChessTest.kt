package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.chess.ChessLiveDefinition
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Chess over the game socket (docs/live-chess-frames.md). The rules themselves are in ChessRulesTest. */
class LiveChessTest {

    private val definition = ChessLiveDefinition()
    private val world = LiveWorld(definition).also { world -> definition.now = { world.time } }
    private val anna = world.player("anna")
    private val ben = world.player("ben")
    private val watcher = world.player("watcher")

    private val state: JsonNode get() = watcher.games("state").last()
    private val matchEnd: JsonNode get() = watcher.games("matchEnd").single()
    private fun JsonNode.text(name: String): String? = get(name).takeUnless { it.isNull }?.stringValue()
    private fun JsonNode.int(name: String): Int? = get(name).takeUnless { it.isNull }?.intValue()
    private fun JsonNode.clocks() = get("seats").toList().map { it.get("clockMillis").longValue() }
    private fun JsonNode.wins() = get("seats").toList().map { it.get("wins").intValue() }
    private fun JsonNode.end() = get("roundOver").let { it.int("winnerSeat") to it.text("reason") }

    private fun player(seat: Int) = if (state.get("seats").get(seat).text("userId") == anna.hex) anna else ben
    private val white: LivePlayer get() = player(whiteSeat)
    private val black: LivePlayer get() = player(1 - whiteSeat)
    private val whiteSeat: Int get() = state.get("seats").toList().first { it.text("color") == "WHITE" }.int("seat")!!

    private fun cell(name: String) = """{"row":${8 - name[1].digitToInt()},"column":${name[0] - 'a'}}"""
    private fun LivePlayer.move(text: String, turn: Int? = state.int("turn"), round: Int? = state.int("round"), more: String = "") =
        game("""{"t":"move","round":$round,"turn":$turn,"from":${cell(text.take(2))},"to":${cell(text.drop(2))}$more}""")
    private fun LivePlayer.draw(type: String, turn: Int? = state.int("turn")) = game("""{"t":"$type","round":${state.int("round")},"turn":$turn}""")
    private fun LivePlayer.resign(round: Int? = state.int("round")) = game("""{"t":"resign","round":$round}""")

    private fun startMatch(settings: String = """"clock":"3"""") {
        val lobbyId = world.lobby("CHESS_LIVE", anna, ben)
        assertNull(anna.send("""{"type":"setSettings","settings":{$settings}}"""))
        watcher.send("""{"type":"joinLobby","lobbyId":"$lobbyId","asSpectator":true}""")
        world.start(anna, ben)
    }

    private fun play(moves: String) = moves.split(" ").forEach { assertNull(player(state.int("currentSeat")!!).move(it), it) }

    @Test
    fun `first state`() {
        startMatch()
        assertEquals(listOf(1, 1, 1), listOf("round", "bestOf", "turn").map { state.int(it) })
        assertEquals(whiteSeat, state.int("currentSeat"))
        assertEquals(32, state.get("pieces").toList().map { it.int("id") }.toSet().size)
        assertEquals(20, state.get("moves").size())
        assertEquals(listOf(180_000L, 180_000L), state.clocks())
        assertEquals(world.time + 180_000, state.get("turnEndsAt").longValue())
        assertTrue(listOf("lastMove", "checkedSeat", "drawOfferedBy", "roundOver").all { state.get(it).isNull })
        val whitePawns = state.get("pieces").toList().filter { it.text("kind") == "PAWN" && it.text("color") == "WHITE" }
        assertTrue(whitePawns.all { it.int("row") == 6 })
        assertEquals(anna.games("state"), ben.games("state"))
    }

    @Test
    fun `a whole game to mate`() {
        startMatch()
        play("e2e4 e7e5 f1c4 b8c6 d1h5 g8f6 h5f7")
        assertEquals(whiteSeat to "CHECKMATE", state.end())
        assertEquals(1 - whiteSeat, state.int("checkedSeat"))
        assertEquals(listOf("BLACK" to "PAWN"), state.get("captured").toList().map { it.text("color") to it.text("kind") })
        assertEquals(1 to 5, state.get("lastMove").get("to").let { it.int("row") to it.int("column") })
        assertTrue(state.get("moves").isEmpty && state.get("currentSeat").isNull && state.get("turnEndsAt").isNull && state.get("roundOver").get("nextAt").isNull)
        assertEquals(listOf(white.hex, "WINS", "CHECKMATE"), listOf("winnerId", "reason", "roundReason").map { matchEnd.text(it) })
        assertEquals(matchEnd, watcher.lobby.get("results"))
        assertEquals(0, world.runningTimers)
    }

    @Test
    fun `refused frames`() {
        startMatch("\"bestOf\":\"3\"")
        assertEquals("NOT_YOUR_TURN", black.move("e7e5"))
        assertEquals("NOT_YOUR_TURN", white.move("e2e4", turn = 2))
        assertEquals("WRONG_ROUND", white.move("e2e4", round = 2))
        assertEquals("NOT_PLAYER", watcher.move("e2e4"))
        listOf("e2e5", "e1e2", "e7e5", "e4e5").forEach { assertEquals("BAD_MOVE", white.move(it), it) }
        assertEquals("BAD_MOVE", white.move("e2e4", more = ""","promoteTo":"QUEEN""""))
        assertEquals("BAD_MESSAGE", white.move("e2e4", more = ""","promoteTo":"JOKER""""))
        assertEquals("BAD_MOVE", white.game("""{"t":"move","round":1,"turn":1,"from":{"row":-1,"column":60},"to":{"row":4,"column":4}}"""))
        listOf("""{"t":"move","round":1,"turn":1,"from":5,"to":6}""", """{"t":"castle"}""", """{"t":"resign"}""").forEach { assertEquals("BAD_MESSAGE", white.game(it), it) }
        assertEquals("WRONG_ROUND", white.game("""{"t":"continue","round":1}"""))
        assertEquals(1, watcher.games("state").size, "nothing has changed")
        assertNull(white.resign())
        assertEquals("WRONG_ROUND", white.resign())
        assertEquals("WRONG_ROUND", white.draw("offerDraw"))
    }

    @Test
    fun `a pawn at the end needs a kind`() {
        startMatch()
        play("a2a4 b7b5 a4b5 a7a6 b5a6 c8b7 a6b7 h7h6")
        val promotions = state.get("moves").toList().filter { it.get("promotes").booleanValue() }
        assertEquals(1, promotions.size, "one entry for all four kinds")
        val pawn = state.get("pieces").toList().first { it.int("row") == 1 && it.int("column") == 1 }.int("id")
        assertEquals("BAD_MOVE", white.move("b7a8"))
        assertEquals("BAD_MOVE", white.move("b7a8", more = ""","promoteTo":"KING""""))
        assertNull(white.move("b7a8", more = ""","promoteTo":"KNIGHT""""))
        assertEquals("KNIGHT", state.get("pieces").toList().single { it.int("id") == pawn }.text("kind"))
    }

    // ── Clock ──

    @Test
    fun `only the player to move loses time`() {
        startMatch()
        world.pass(5_000)
        play("e2e4")
        val expected = if (whiteSeat == 0) listOf(175_000L, 180_000L) else listOf(180_000L, 175_000L)
        assertEquals(expected, state.clocks())
        world.pass(2_000)
        watcher.disconnect(); watcher.connect()
        assertEquals(178_000L, state.clocks()[1 - whiteSeat], "the time when it was sent")
        assertEquals(world.time + 178_000, state.get("turnEndsAt").longValue())
        world.pass(177_900)
        assertTrue(state.get("roundOver").isNull)
        world.pass(100)
        assertEquals(whiteSeat to "TIME", state.end())
        assertEquals(0L, state.clocks()[1 - whiteSeat])
    }

    @Test
    fun `a move at 0 is too late`() {
        startMatch("\"clock\":\"3\",\"bestOf\":\"3\"")
        world.time += 180_000
        // No tick has seen it yet
        assertEquals("WRONG_ROUND", white.move("e2e4"))
        assertEquals(1 - whiteSeat to "TIME", state.end())
        assertTrue(state.get("lastMove").isNull)
    }

    @Test
    fun `a lost connection only costs time, leaving costs the match`() {
        startMatch("\"clock\":\"3\",\"bestOf\":\"5\"")
        val gone = black
        gone.disconnect()
        assertEquals(world.time, state.get("seats").get(1 - whiteSeat).get("goneSince").longValue())
        world.pass(60_000)
        gone.connect()
        assertTrue(state.get("seats").toList().all { it.get("goneSince").isNull })
        assertTrue(state.get("roundOver").isNull)
        gone.send("""{"type":"leaveLobby"}""")
        assertEquals(listOf(if (gone === anna) ben.hex else anna.hex, "FORFEIT", null), listOf("winnerId", "reason", "roundReason").map { matchEnd.text(it) })
        assertEquals(0, world.runningTimers)
    }

    // ── Draws and the series ──

    @Test
    fun `draw offers`() {
        startMatch()
        val (first, second) = white to black
        assertEquals("BAD_OFFER", first.draw("acceptDraw"))
        assertNull(first.draw("offerDraw"))
        assertEquals(whiteSeat, state.int("drawOfferedBy"))
        assertEquals("BAD_OFFER", first.draw("acceptDraw"), "not the own one")
        assertEquals("BAD_OFFER", second.draw("offerDraw"), "there is one already")
        play("e2e4")
        assertEquals(whiteSeat, state.int("drawOfferedBy"), "the own move keeps it")
        assertEquals("WRONG_TURN", second.draw("acceptDraw", turn = 1))
        assertNull(second.draw("declineDraw"))
        assertNull(state.int("drawOfferedBy"))
        assertEquals("BAD_OFFER", first.draw("offerDraw"), "one for each own turn")
        play("e7e5")
        assertNull(first.draw("offerDraw"))
        play("g1f3 b8c6")
        assertNull(state.int("drawOfferedBy"), "the other one has moved")
        assertNull(second.draw("offerDraw"), "also when it is not one's turn")
        assertNull(first.draw("acceptDraw"))
        assertEquals(null to "AGREED", state.end())
        assertEquals(listOf(null, "DRAW", "AGREED"), listOf("winnerId", "reason", "roundReason").map { matchEnd.text(it) })
    }

    @Test
    fun `colours swap every game, two wins of three are enough`() {
        startMatch("\"bestOf\":\"3\"")
        val first = white
        assertNull(black.resign())
        assertEquals(whiteSeat to "RESIGNED", state.end())
        assertEquals(world.time + 6_000, state.get("roundOver").get("nextAt").longValue())
        anna.game("""{"t":"continue","round":1}""")
        assertEquals(1, state.int("round"))
        ben.game("""{"t":"continue","round":1}""")
        assertEquals(2, state.int("round"))
        assertNotEquals(first, white)
        assertEquals(listOf(600_000L, 600_000L), state.clocks())
        assertEquals(20, state.get("moves").size())
        white.resign()
        assertEquals(2, state.wins().max())
        assertEquals(first.hex to "WINS", matchEnd.text("winnerId") to matchEnd.text("reason"))
    }

    @Test
    fun `a series ends after its last game, also with draws`() {
        startMatch("\"bestOf\":\"3\"")
        repeat(3) { index ->
            assertEquals(index + 1, state.int("round"))
            white.draw("offerDraw")
            black.draw("acceptDraw")
            world.pass(6_000)
        }
        assertEquals("DRAW", matchEnd.text("reason"))
        assertEquals(listOf(0, 0), matchEnd.wins())
    }

    @Test
    fun `random games always end, with every piece where it belongs`() {
        for (seed in 1..15) LiveChessTest().playRandomGame(Random(seed))
    }

    private fun playRandomGame(random: Random) {
        startMatch("\"clock\":\"30\"")
        var moves = 0
        while (state.get("roundOver").isNull && moves++ < 2_000) {
            val move = state.get("moves").toList().random(random)
            val promoteTo = if (move.get("promotes").booleanValue()) ""","promoteTo":"${listOf("QUEEN", "ROOK", "BISHOP", "KNIGHT").random(random)}"""" else ""
            assertNull(player(state.int("currentSeat")!!).game("""{"t":"move","round":1,"turn":${state.int("turn")},"from":${move.get("from")},"to":${move.get("to")}$promoteTo}"""))
            assertEquals(32, state.get("pieces").size() + state.get("captured").size())
            assertEquals(state.get("pieces").size(), state.get("pieces").toList().map { it.int("row") to it.int("column") }.toSet().size)
        }
        assertEquals(1, watcher.games("matchEnd").size)
    }

    @Test
    fun `no frame of a client ends the match of the others`() {
        val round: Pair<String, (JsonNode) -> List<Any?>> = "round" to { listOf(it.get("round")) }
        val turn: Pair<String, (JsonNode) -> List<Any?>> = "turn" to { listOf(it.get("turn")) }
        world.surviveHostileInput(
            "CHESS_LIVE", listOf(anna, ben), watcher, "state", settings = """{"bestOf":"5","clock":"30"}""",
            HostileFrame("move", round, turn, "from" to { listOf(it.get("moves").firstOrNull()?.get("from") ?: "{}") }, "to" to { listOf(it.get("moves").firstOrNull()?.get("to") ?: "{}") }),
            HostileFrame("offerDraw", round, turn),
            HostileFrame("declineDraw", round, turn),
            HostileFrame("continue", round),
        )
    }
}
