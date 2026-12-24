package com.lerchenflo.schneaggchatv3server.games.live.salt

import com.lerchenflo.schneaggchatv3server.games.live.walk.Spot
import com.lerchenflo.schneaggchatv3server.games.live.walk.Ways
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Freely over the farm, in any direction, but not into a wall. */
object SaltWays : Ways {
    /** The app walks with 0.35, so small differences in the calculation are no refusal. */
    private const val RADIUS = 0.25
    private const val LINE_STEP = 0.1

    override fun between(from: Spot, to: Spot): List<Spot>? {
        if (!SaltMap.contains(to)) return null
        if (isFree(from, to)) return listOf(to)
        return listOf(Spot(to.x, from.y), Spot(from.x, to.y)).find { isFree(from, it) && isFree(it, to) }?.let { listOf(it, to) }
    }

    override fun distance(from: Spot, to: Spot): Double = hypot(from.x - to.x, from.y - to.y)

    private fun isFree(from: Spot, to: Spot): Boolean {
        val pieces = ceil(distance(from, to) / LINE_STEP).toInt().coerceAtLeast(1)
        return (0..pieces).all { piece ->
            val part = piece.toDouble() / pieces
            isFree(from.x + (to.x - from.x) * part, from.y + (to.y - from.y) * part)
        }
    }

    private fun isFree(x: Double, y: Double): Boolean {
        val rows = (y - RADIUS).roundToInt()..(y + RADIUS).roundToInt()
        val columns = (x - RADIUS).roundToInt()..(x + RADIUS).roundToInt()
        return rows.all { row ->
            columns.all { column -> !SaltMap.isWall(SaltMap.tileAt(row, column)) || hypot(beside(x, column), beside(y, row)) >= RADIUS }
        }
    }

    /** From the edge of a tile. */
    private fun beside(value: Double, tile: Int): Double = (abs(value - tile) - 0.5).coerceAtLeast(0.0)
}
