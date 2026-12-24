package com.lerchenflo.schneaggchatv3server.games.live.chess

import com.lerchenflo.schneaggchatv3server.games.live.engine.chance
import com.lerchenflo.schneaggchatv3server.games.live.engine.gaussian
import kotlin.math.abs
import kotlin.random.Random

/**
 * Plays like somebody who knows the rules and looks at the next answer: takes what is free, sees a mate in one,
 * develops its pieces, but plans nothing. Slow, so it must not run under a lock.
 */
object ChessBot {

    /** Null when there is no legal move. */
    fun choose(position: ChessPosition, random: Random): ChessMove? {
        val ranked = position.legalMoves.shuffled(random)
            .map { it to valueOf(position, it) + random.gaussian() * MISJUDGES }
            .sortedByDescending { it.second }
        val best = ranked.firstOrNull() ?: return null
        val isDistracted = best.second < MATE / 2 && random.chance(DISTRACTED)
        return if (isDistracted) ranked.take(DISTRACTED_CHOICE).random(random).first else best.first
    }

    /** In hundredths of a pawn for [color]. */
    fun material(position: ChessPosition, color: ChessColor): Int =
        position.board.sumOf { piece -> if (piece == null) 0 else if (piece.color == color) VALUES.getValue(piece.kind) else -VALUES.getValue(piece.kind) }

    /** For whoever moves, after the best answer. */
    private fun valueOf(position: ChessPosition, move: ChessMove): Double {
        val next = position.after(move)
        val answers = next.legalMoves
        if (answers.isEmpty()) return if (next.isInCheck(next.turn)) MATE else 0.0
        val worst = answers.maxOf { lossBy(next, it) }
        val gained = VALUES[position.capturedBy(move)?.kind] ?: 0
        val promoted = move.promoteTo?.let { VALUES.getValue(it) - VALUES.getValue(ChessKind.PAWN) } ?: 0
        // Few answers left bring a won game to its end
        return gained + promoted - worst + placeValue(position, move) - answers.size * FREEDOM_COST
    }

    /** What [answer] takes, minus what is taken back for it. */
    private fun lossBy(position: ChessPosition, answer: ChessMove): Double {
        val after = position.after(answer)
        val promoted = answer.promoteTo?.let { VALUES.getValue(it) - VALUES.getValue(ChessKind.PAWN) } ?: 0
        val taken = position.capturedBy(answer)
        if (taken == null && promoted == 0) return if (after.isInCheck(after.turn) && after.legalMoves.isEmpty()) MATE else 0.0
        val taker = checkNotNull(after.board[answer.to])
        val isTakenBack = after.legalMoves.any { it.to == answer.to }
        return (VALUES[taken?.kind] ?: 0) + promoted - (if (isTakenBack) VALUES.getValue(taker.kind) else 0).toDouble()
    }

    private fun placeValue(position: ChessPosition, move: ChessMove): Double {
        val piece = checkNotNull(position.board[move.from])
        val isCastling = piece.kind == ChessKind.KING && abs(move.to - move.from) == 2
        return when (piece.kind) {
            ChessKind.KING -> if (isCastling) CASTLING_VALUE else if (position.board.count { it != null } > ENDGAME_PIECES) -KING_WALK_COST else 0.0
            ChessKind.PAWN -> PAWN_STEP_VALUE + (middle(move.to) - middle(move.from)) * MIDDLE_VALUE
            ChessKind.QUEEN, ChessKind.ROOK -> 0.0
            ChessKind.KNIGHT, ChessKind.BISHOP -> (middle(move.to) - middle(move.from)) * MIDDLE_VALUE + if (isHome(move.from, piece.color)) DEVELOPS_VALUE else 0.0
        }
    }

    private fun isHome(square: Int, color: ChessColor) = square / ChessPosition.SIZE == if (color == ChessColor.WHITE) ChessPosition.SIZE - 1 else 0

    /** 3 on the four squares in the middle, 0 at the edge. */
    private fun middle(square: Int): Int {
        val (row, column) = square / ChessPosition.SIZE to square % ChessPosition.SIZE
        return minOf(row, column, ChessPosition.SIZE - 1 - row, ChessPosition.SIZE - 1 - column)
    }

    private val VALUES = mapOf(
        ChessKind.PAWN to 100, ChessKind.KNIGHT to 300, ChessKind.BISHOP to 320,
        ChessKind.ROOK to 500, ChessKind.QUEEN to 900, ChessKind.KING to 0,
    )
    private const val MATE = 100_000.0
    private const val MISJUDGES = 25.0
    private const val DISTRACTED = 0.1
    private const val DISTRACTED_CHOICE = 6
    private const val FREEDOM_COST = 2.0
    private const val MIDDLE_VALUE = 12.0
    private const val DEVELOPS_VALUE = 25.0
    private const val PAWN_STEP_VALUE = 8.0
    private const val CASTLING_VALUE = 60.0
    private const val KING_WALK_COST = 40.0
    private const val ENDGAME_PIECES = 14
}
