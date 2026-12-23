package com.lerchenflo.schneaggchatv3server.games.live.chess

enum class ChessEndReason { CHECKMATE, TIME, RESIGNED, STALEMATE, REPETITION, FIFTY_MOVES, MATERIAL, AGREED }

/** [winner] is null for a draw. */
data class ChessResult(val winner: ChessColor?, val reason: ChessEndReason)

/** One game from its first position on, with everything that has happened in it. */
class ChessGame(start: ChessPosition = ChessPosition.start()) {
    var position = start
        private set
    var lastMove: ChessMove? = null
        private set

    /** In the order they were taken. */
    val captured = mutableListOf<ChessPiece>()

    /** How often each position was on the board. */
    private val seen = mutableMapOf(start.repetitionKey() to 1)

    /** [move] has to be one of the legal ones. */
    fun play(move: ChessMove) {
        position.capturedBy(move)?.let(captured::add)
        position = position.after(move)
        lastMove = move
        seen.merge(position.repetitionKey(), 1, Int::plus)
    }

    /** How the game has ended on the board, null while it goes on. Draws need no claim. */
    fun result(): ChessResult? = when {
        position.legalMoves.isEmpty() && position.isInCheck(position.turn) -> ChessResult(position.turn.other, ChessEndReason.CHECKMATE)
        position.legalMoves.isEmpty() -> ChessResult(null, ChessEndReason.STALEMATE)
        ChessColor.entries.none(position::canMate) -> ChessResult(null, ChessEndReason.MATERIAL)
        seen.getValue(position.repetitionKey()) >= MAX_REPETITIONS -> ChessResult(null, ChessEndReason.REPETITION)
        position.quietHalfMoves >= MAX_QUIET_HALF_MOVES -> ChessResult(null, ChessEndReason.FIFTY_MOVES)
        else -> null
    }

    /** The clock of whoever has to move is at 0. */
    fun timeOver(): ChessResult = ChessResult(position.turn.other.takeIf(position::canMate), ChessEndReason.TIME)

    private companion object {
        const val MAX_REPETITIONS = 3

        /** 50 moves of each side. */
        const val MAX_QUIET_HALF_MOVES = 100
    }
}
