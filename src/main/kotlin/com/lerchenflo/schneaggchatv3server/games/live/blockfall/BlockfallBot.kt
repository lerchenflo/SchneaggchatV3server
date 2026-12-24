package com.lerchenflo.schneaggchatv3server.games.live.blockfall

import com.lerchenflo.schneaggchatv3server.games.live.engine.gaussian
import kotlin.math.abs
import kotlin.random.Random

/** Looks only at the piece that falls now, and doesn't always see the best place for it. */
object BlockfallBot {

    /** Null when the piece only fits straight down. */
    fun choose(board: BlockfallBoard, piece: Piece, random: Random): Placement? =
        (0 until piece.rotationCount).flatMap { rotation -> (0 until BlockfallBoard.COLUMNS).map { Placement(piece, rotation, Placement.SPAWN_ROW, it) } }
            .filter(board::fits)
            .map(board::dropped)
            .maxByOrNull { valueOf(board, it) + random.gaussian() * MISJUDGES }

    private fun valueOf(board: BlockfallBoard, placement: Placement): Double {
        val after = board.copy()
        val cleared = after.lock(placement)
        val heights = after.heights()
        val bumps = heights.zipWithNext { left, right -> abs(left - right) }.sum()
        return cleared * LINE_VALUE - heights.sum() * HEIGHT_COST - after.holes() * HOLE_COST - bumps * BUMP_COST
    }

    private const val LINE_VALUE = 0.76
    private const val HEIGHT_COST = 0.51
    private const val HOLE_COST = 0.36
    private const val BUMP_COST = 0.18
    private const val MISJUDGES = 0.5
}
