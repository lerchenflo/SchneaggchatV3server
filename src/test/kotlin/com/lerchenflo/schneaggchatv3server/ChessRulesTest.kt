package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.chess.ChessColor
import com.lerchenflo.schneaggchatv3server.games.live.chess.ChessColor.BLACK
import com.lerchenflo.schneaggchatv3server.games.live.chess.ChessColor.WHITE
import com.lerchenflo.schneaggchatv3server.games.live.chess.ChessEndReason
import com.lerchenflo.schneaggchatv3server.games.live.chess.ChessGame
import com.lerchenflo.schneaggchatv3server.games.live.chess.ChessKind
import com.lerchenflo.schneaggchatv3server.games.live.chess.ChessMove
import com.lerchenflo.schneaggchatv3server.games.live.chess.ChessPiece
import com.lerchenflo.schneaggchatv3server.games.live.chess.ChessPosition
import com.lerchenflo.schneaggchatv3server.games.live.chess.ChessResult
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The rules of chess. The numbers of positions are the known ones that every chess program is checked against. */
class ChessRulesTest {

    private val letters = mapOf('k' to ChessKind.KING, 'q' to ChessKind.QUEEN, 'r' to ChessKind.ROOK, 'b' to ChessKind.BISHOP, 'n' to ChessKind.KNIGHT, 'p' to ChessKind.PAWN)

    private fun square(name: String) = (8 - name[1].digitToInt()) * 8 + (name[0] - 'a')

    /** "e2e4", "e7e8q" */
    private fun move(text: String) = ChessMove(square(text.take(2)), square(text.substring(2, 4)), text.getOrNull(4)?.let(letters::getValue))

    /** The usual text form of a position. */
    private fun position(fen: String): ChessPosition {
        val parts = fen.split(" ")
        val squares = parts[0].replace("/", "").flatMap { if (it.isDigit()) List(it.digitToInt()) { null } else listOf(it) }
        val board = squares.mapIndexed { square, letter -> letter?.let { ChessPiece(square, if (it.isUpperCase()) WHITE else BLACK, letters.getValue(it.lowercaseChar())) } }
        val rooks = mapOf('K' to 63, 'Q' to 56, 'k' to 7, 'q' to 0)
        return ChessPosition(
            board, if (parts[1] == "w") WHITE else BLACK, parts[2].mapNotNull(rooks::get).toSet(),
            parts[3].takeIf { it != "-" }?.let(::square), parts.getOrNull(4)?.toInt() ?: 0,
        )
    }

    private fun ChessGame.playAll(moves: String) = moves.split(" ").forEach { text ->
        assertNull(result(), "over before $text")
        val move = move(text)
        assertTrue(move in position.legalMoves, "$text is not legal")
        play(move)
    }

    private fun count(position: ChessPosition, depth: Int): Int =
        if (depth == 1) position.legalMoves.size else position.legalMoves.sumOf { count(position.after(it), depth - 1) }

    private fun checkCounts(fen: String, vararg expected: Int) {
        val position = position(fen)
        assertEquals(expected.toList(), expected.indices.map { count(position, it + 1) }, fen)
    }

    private fun result(fen: String): ChessResult? = ChessGame(position(fen)).result()

    // ── Moves ──

    @Test
    fun `all positions after 1 to 4 half moves`() {
        assertEquals(listOf(20, 400, 8_902, 197_281), (1..4).map { count(ChessPosition.start(), it) })
    }

    @Test
    fun `all positions of the known hard cases`() {
        checkCounts("r3k2r/p1ppqpb1/bn2pnp1/3PN3/1p2P3/2N2Q1p/PPPBBPPP/R3K2R w KQkq -", 48, 2_039, 97_862)
        checkCounts("8/2p5/3p4/KP5r/1R3p1k/8/4P1P1/8 w - -", 14, 191, 2_812, 43_238)
        checkCounts("r3k2r/Pppp1ppp/1b3nbN/nP6/BBP1P3/q4N2/Pp1P2PP/R2Q1RK1 w kq -", 6, 264, 9_467)
        checkCounts("rnbq1k1r/pp1Pbppp/2p5/8/2B5/8/PPP1NnPP/RNBQK2R w KQ -", 44, 1_486, 62_379)
    }

    @Test
    fun `castling moves the rook, and never out of, through or into check`() {
        val free = position("r3k2r/8/8/8/8/8/8/R3K2R w KQkq -")
        val short = free.after(move("e1g1"))
        assertEquals(listOf(ChessKind.ROOK, ChessKind.KING), listOf("f1", "g1").map { short.board[square(it)]?.kind })
        assertNull(short.board[square("h1")])
        val long = free.after(move("e1c1"))
        assertEquals(listOf(ChessKind.KING, ChessKind.ROOK), listOf("c1", "d1").map { long.board[square(it)]?.kind })
        fun castles(fen: String) = position(fen).legalMoves.filter { it == move("e1g1") || it == move("e1c1") }
        assertEquals(2, castles("4k3/8/8/8/8/8/8/R3K2R w KQ -").size)
        assertEquals(0, castles("4k3/8/8/8/4r3/8/8/R3K2R w KQ -").size, "in check")
        assertEquals(listOf(move("e1c1")), castles("4k3/8/8/8/5r2/8/8/R3K2R w KQ -"), "through check")
        assertEquals(listOf(move("e1c1")), castles("4k3/8/8/8/6r1/8/8/R3K2R w KQ -"), "into check")
        assertEquals(2, castles("4k3/8/8/8/1r6/8/8/R3K2R w KQ -").size, "only the rook passes b1")
        assertEquals(listOf(move("e1g1")), castles("4k3/8/8/8/8/8/8/RN2K2R w KQ -"), "a piece between")
    }

    @Test
    fun `no castling after the king or the rook has moved or the rook was taken`() {
        val start = "r3k2r/8/8/8/8/8/8/R3K2R w KQkq -"
        fun after(moves: String) = ChessGame(position(start)).also { it.playAll(moves) }.position.legalMoves
        assertTrue(after("e1e2 a8b8 e2e1 b8a8").none { it == move("e1g1") || it == move("e1c1") })
        assertTrue(after("h1g1 a8b8 g1h1 b8a8").let { move("e1g1") !in it && move("e1c1") in it })
        assertTrue(after("h1h8 e8e7 h8a8 e7e6").none { it == move("e1g1") }, "that rook is gone")
    }

    @Test
    fun `en passant only right after the jump, and the pawn is taken`() {
        val game = ChessGame()
        game.playAll("e2e4 a7a6 e4e5 d7d5")
        val pawn = game.position.board[square("d5")]
        val later = ChessGame(game.position).also { it.playAll("h2h3 h7h6") }
        assertTrue(move("e5d6") !in later.position.legalMoves)
        game.playAll("e5d6")
        assertEquals(listOf(pawn), game.captured)
        assertNull(game.position.board[square("d5")])
    }

    @Test
    fun `a pawn becomes what the player wants and keeps its id`() {
        val position = position("1r2k3/P7/8/8/8/8/8/4K3 w - -")
        val pawn = position.board[square("a7")]!!
        val moves = position.legalMoves.filter { it.from == square("a7") }
        assertEquals(8, moves.size, "straight on or taking, four kinds each")
        assertTrue(moves.none { it.promoteTo == null })
        assertEquals(pawn.copy(kind = ChessKind.KNIGHT), position.after(move("a7b8n")).board[square("b8")])
    }

    // ── Endings ──

    @Test
    fun `checkmate and stalemate`() {
        val game = ChessGame()
        game.playAll("f2f3 e7e5 g2g4 d8h4")
        assertEquals(ChessResult(BLACK, ChessEndReason.CHECKMATE), game.result())
        assertEquals(ChessResult(null, ChessEndReason.STALEMATE), result("7k/5Q2/6K1/8/8/8/8/8 b - -"))
        assertNull(result("7k/5Q2/6K1/8/8/8/8/8 w - -"))
    }

    @Test
    fun `the third time the same position`() {
        val game = ChessGame()
        game.playAll("g1f3 g8f6 f3g1 f6g8 g1f3 g8f6 f3g1 f6g8")
        assertEquals(ChessResult(null, ChessEndReason.REPETITION), game.result())
    }

    @Test
    fun `the same pieces with other rights are another position`() {
        // The rook move takes away a right to castle: the position before it does not count
        val game = ChessGame(position("r3k3/8/8/8/8/8/8/4K2R w K -"))
        game.playAll("h1g1 a8b8 g1h1 b8a8 h1g1 a8b8 g1h1 b8a8")
        assertNull(game.result())
        game.playAll("h1g1")
        assertEquals(ChessEndReason.REPETITION, game.result()?.reason)

        // The jump of the pawn only counts when a pawn could take it
        val jump = ChessGame()
        jump.playAll("e2e4 g8f6 g1f3 f6g8 f3g1 g8f6 g1f3 f6g8 f3g1")
        assertEquals(ChessEndReason.REPETITION, jump.result()?.reason)
    }

    @Test
    fun `fifty moves without a capture or a pawn, but mate comes first`() {
        assertNull(result("4k3/8/8/8/8/8/4P3/R3K3 w - - 99"))
        val game = ChessGame(position("4k3/8/8/8/8/8/4P3/R3K3 w - - 99"))
        val pawn = ChessGame(game.position).also { it.playAll("e2e3") }
        assertNull(pawn.result())
        game.playAll("a1a2")
        assertEquals(ChessResult(null, ChessEndReason.FIFTY_MOVES), game.result())
        val mate = ChessGame(position("7k/8/6K1/8/8/8/8/R7 w - - 99")).also { it.playAll("a1a8") }
        assertEquals(ChessResult(WHITE, ChessEndReason.CHECKMATE), mate.result())
    }

    @Test
    fun `too little material`() {
        val draw = ChessResult(null, ChessEndReason.MATERIAL)
        listOf("4k3/8/8/8/8/8/8/4K3", "4k3/8/8/8/8/8/8/4KB2", "4k3/8/8/8/8/8/8/4KN2", "2b1k3/8/8/8/8/8/8/4KB2").forEach { assertEquals(draw, result("$it w - -"), it) }
        listOf("4k3/8/8/8/8/8/8/4KNN1", "4k3/8/8/8/8/8/8/4KBN1", "4kb2/8/8/8/8/8/8/4KB2", "4kn2/8/8/8/8/8/8/4KN2", "4k3/8/8/8/8/8/P7/4K3", "4k3/8/8/8/8/8/8/R3K3")
            .forEach { assertNull(result("$it w - -"), it) }
    }

    @Test
    fun `time over is a draw when the other one can't mate`() {
        fun timeOver(board: String, turn: String): ChessColor? = ChessGame(position("$board $turn - -")).timeOver().also { assertEquals(ChessEndReason.TIME, it.reason) }.winner
        assertEquals(BLACK, timeOver("4k3/p7/8/8/8/8/8/Q3K3", "w"))
        assertNull(timeOver("4k3/p7/8/8/8/8/8/4K3", "b"), "only the king")
        assertNull(timeOver("4kq2/8/8/8/8/8/8/4KN2", "b"))
        assertEquals(WHITE, timeOver("4kr2/8/8/8/8/8/8/4KN2", "b"), "possible with the worst moves")
        assertNull(timeOver("4kr2/8/8/8/8/8/8/4KB2", "b"))
        assertEquals(WHITE, timeOver("4k3/p7/8/8/8/8/8/4KB2", "b"))
    }
}
