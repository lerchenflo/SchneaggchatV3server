package com.lerchenflo.schneaggchatv3server.games.live.chess

import kotlin.math.abs

enum class ChessColor {
    WHITE, BLACK;

    val other: ChessColor get() = if (this == WHITE) BLACK else WHITE
}

enum class ChessKind { KING, QUEEN, ROOK, BISHOP, KNIGHT, PAWN }

/** [id] stays the same for the whole game, also when a pawn becomes something else. */
data class ChessPiece(val id: Int, val color: ChessColor, val kind: ChessKind)

/** Between squares. Castling is the king's move of two squares. */
data class ChessMove(val from: Int, val to: Int, val promoteTo: ChessKind? = null)

/**
 * The board and all that decides which moves are legal. It never changes, a move makes a new one.
 * Square = row * 8 + column; row 0 is Black's home row, column 0 the a-file.
 *
 * [castlingRooks]: squares of the rooks that may still castle. [enPassant]: the square a pawn has just
 * jumped over. [quietHalfMoves]: since the last capture or pawn move.
 */
class ChessPosition(
    val board: List<ChessPiece?>,
    val turn: ChessColor,
    private val castlingRooks: Set<Int>,
    private val enPassant: Int?,
    val quietHalfMoves: Int,
) {
    /** Of [turn]. */
    val legalMoves: List<ChessMove> by lazy {
        board.indices.filter { board[it]?.color == turn }.flatMap(::movesFrom).filterNot { after(it).isInCheck(turn) }
    }

    fun isInCheck(color: ChessColor): Boolean = isAttacked(board.indexOfFirst { it?.kind == ChessKind.KING && it.color == color }, color.other)

    /** What [move] takes, also en passant. */
    fun capturedBy(move: ChessMove): ChessPiece? = board[captureSquare(move)]

    fun after(move: ChessMove): ChessPosition {
        val piece = checkNotNull(board[move.from])
        val isPawn = piece.kind == ChessKind.PAWN
        val next = board.toMutableList()
        next[captureSquare(move)] = null
        next[move.from] = null
        next[move.to] = piece.copy(kind = move.promoteTo ?: piece.kind)
        if (piece.kind == ChessKind.KING && abs(move.to - move.from) == 2) {
            val rook = if (move.to > move.from) move.from + 3 else move.from - 4
            next[(move.from + move.to) / 2] = next[rook]
            next[rook] = null
        }
        return ChessPosition(
            board = next,
            turn = turn.other,
            castlingRooks = castlingRooks.filterTo(HashSet()) { it != move.from && it != move.to && !(piece.kind == ChessKind.KING && it / SIZE == homeRow(turn)) },
            enPassant = if (isPawn && abs(move.to - move.from) == 2 * SIZE) (move.from + move.to) / 2 else null,
            quietHalfMoves = if (isPawn || capturedBy(move) != null) 0 else quietHalfMoves + 1,
        )
    }

    /** The same for positions with the same moves: [enPassant] only counts when a pawn can really take. */
    fun repetitionKey(): List<Any?> {
        val canTakeEnPassant = legalMoves.any { it.to == enPassant && board[it.from]?.kind == ChessKind.PAWN }
        return listOf(board.map { piece -> piece?.let { it.color to it.kind } }, turn, castlingRooks, enPassant.takeIf { canTakeEnPassant })
    }

    /** Whether [color] could give mate at all, even with the worst moves of the other one. */
    fun canMate(color: ChessColor): Boolean {
        val own = kindsOf(color)
        val others = kindsOf(color.other)
        val all = own + others
        return when {
            own.any { it == ChessKind.PAWN || it == ChessKind.ROOK || it == ChessKind.QUEEN } -> true
            // The other one needs a piece that can stand in the way of their own king
            ChessKind.KNIGHT in own -> own.size > 1 || others.any { it != ChessKind.QUEEN }
            ChessKind.BISHOP in own -> ChessKind.PAWN in all || ChessKind.KNIGHT in all || hasBishopsOnBothColors()
            else -> false
        }
    }

    /** Without the king. */
    private fun kindsOf(color: ChessColor): List<ChessKind> = board.filterNotNull().filter { it.color == color && it.kind != ChessKind.KING }.map { it.kind }

    private fun hasBishopsOnBothColors(): Boolean =
        board.indices.filter { board[it]?.kind == ChessKind.BISHOP }.map { (it / SIZE + it % SIZE) % 2 }.toSet().size == 2

    // ── Moves ──

    private fun captureSquare(move: ChessMove): Int {
        val isEnPassant = move.to == enPassant && board[move.from]?.kind == ChessKind.PAWN
        return if (isEnPassant) move.from / SIZE * SIZE + move.to % SIZE else move.to
    }

    private fun movesFrom(from: Int): List<ChessMove> = when (checkNotNull(board[from]).kind) {
        ChessKind.PAWN -> pawnMoves(from)
        ChessKind.KNIGHT -> KNIGHT_JUMPS.mapNotNull { step(from, it) }.toMoves(from)
        ChessKind.KING -> ALL_LINES.mapNotNull { step(from, it) }.toMoves(from) + castlingMoves(from)
        ChessKind.BISHOP -> DIAGONALS.flatMap { line(from, it) }.toMoves(from)
        ChessKind.ROOK -> STRAIGHTS.flatMap { line(from, it) }.toMoves(from)
        ChessKind.QUEEN -> ALL_LINES.flatMap { line(from, it) }.toMoves(from)
    }

    private fun List<Int>.toMoves(from: Int): List<ChessMove> = filter { board[it]?.color != turn }.map { ChessMove(from, it) }

    private fun pawnMoves(from: Int): List<ChessMove> {
        val ahead = if (turn == ChessColor.WHITE) -1 else 1
        val one = step(from, ahead to 0)?.takeIf { board[it] == null }
        val two = one?.takeIf { from / SIZE == homeRow(turn) + ahead }?.let { step(it, ahead to 0) }?.takeIf { board[it] == null }
        val captures = listOf(-1, 1).mapNotNull { step(from, ahead to it) }.filter { it == enPassant || board[it]?.color == turn.other }
        return (listOfNotNull(one, two) + captures).flatMap { to ->
            if (to / SIZE == homeRow(turn.other)) PROMOTIONS.map { ChessMove(from, to, it) } else listOf(ChessMove(from, to))
        }
    }

    /** Where the king ends up is checked like for every move. */
    private fun castlingMoves(from: Int): List<ChessMove> = castlingRooks.filter { it / SIZE == homeRow(turn) }.mapNotNull { rook ->
        val side = if (rook > from) 1 else -1
        val between = if (side == 1) from + 1 until rook else rook + 1 until from
        val isFree = between.all { board[it] == null } && !isAttacked(from, turn.other) && !isAttacked(from + side, turn.other)
        if (isFree) ChessMove(from, from + 2 * side) else null
    }

    private fun isAttacked(square: Int, by: ChessColor): Boolean {
        fun isThere(from: Int?, vararg kinds: ChessKind): Boolean = from != null && board[from].let { it != null && it.color == by && it.kind in kinds }
        // Pawns take towards the other side, so they come from their own one
        val behind = if (by == ChessColor.WHITE) 1 else -1
        return KNIGHT_JUMPS.any { isThere(step(square, it), ChessKind.KNIGHT) } ||
            STRAIGHTS.any { isThere(line(square, it).lastOrNull(), ChessKind.ROOK, ChessKind.QUEEN) } ||
            DIAGONALS.any { isThere(line(square, it).lastOrNull(), ChessKind.BISHOP, ChessKind.QUEEN) } ||
            ALL_LINES.any { isThere(step(square, it), ChessKind.KING) } ||
            listOf(-1, 1).any { isThere(step(square, behind to it), ChessKind.PAWN) }
    }

    /** All free squares in one direction, and the first one with a piece. */
    private fun line(from: Int, direction: Pair<Int, Int>): List<Int> = buildList {
        var square = step(from, direction)
        while (square != null) {
            add(square)
            if (board[square] != null) return@buildList
            square = step(square, direction)
        }
    }

    private fun step(from: Int, by: Pair<Int, Int>): Int? {
        val row = from / SIZE + by.first
        val column = from % SIZE + by.second
        return if (row in 0 until SIZE && column in 0 until SIZE) row * SIZE + column else null
    }

    companion object {
        const val SIZE = 8

        private val STRAIGHTS = listOf(-1 to 0, 1 to 0, 0 to -1, 0 to 1)
        private val DIAGONALS = listOf(-1 to -1, -1 to 1, 1 to -1, 1 to 1)
        private val ALL_LINES = STRAIGHTS + DIAGONALS
        private val KNIGHT_JUMPS = listOf(-2 to -1, -2 to 1, -1 to -2, -1 to 2, 1 to -2, 1 to 2, 2 to -1, 2 to 1)
        private val PROMOTIONS = listOf(ChessKind.QUEEN, ChessKind.ROOK, ChessKind.BISHOP, ChessKind.KNIGHT)
        private val HOME_ROW =
            listOf(ChessKind.ROOK, ChessKind.KNIGHT, ChessKind.BISHOP, ChessKind.QUEEN, ChessKind.KING, ChessKind.BISHOP, ChessKind.KNIGHT, ChessKind.ROOK)

        /** The squares of all four rooks at the start. */
        val ROOK_HOMES: Set<Int> = setOf(0, 7, 56, 63)

        fun start(): ChessPosition {
            val kinds = HOME_ROW.map { ChessColor.BLACK to it } + List(SIZE) { ChessColor.BLACK to ChessKind.PAWN } +
                List(4 * SIZE) { null } + List(SIZE) { ChessColor.WHITE to ChessKind.PAWN } + HOME_ROW.map { ChessColor.WHITE to it }
            val board = kinds.mapIndexed { square, piece -> piece?.let { (color, kind) -> ChessPiece(square, color, kind) } }
            return ChessPosition(board, ChessColor.WHITE, ROOK_HOMES, enPassant = null, quietHalfMoves = 0)
        }

        private fun homeRow(color: ChessColor): Int = if (color == ChessColor.WHITE) SIZE - 1 else 0
    }
}
