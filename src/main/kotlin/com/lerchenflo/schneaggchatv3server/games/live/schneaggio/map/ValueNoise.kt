package com.lerchenflo.schneaggchatv3server.games.live.schneaggio.map

import kotlin.math.floor
import kotlin.random.Random

/** Smooth seeded noise between -1 and 1; [scale] is the size of its bumps in tiles. */
class ValueNoise(random: Random, private val scale: Double) {
    private val corners = DoubleArray(GRID * GRID) { random.nextDouble(-1.0, 1.0) }

    fun at(x: Double, y: Double): Double {
        val column = floor(x / scale)
        val row = floor(y / scale)
        val right = smooth(x / scale - column)
        val down = smooth(y / scale - row)
        val top = mix(corner(column, row), corner(column + 1, row), right)
        val bottom = mix(corner(column, row + 1), corner(column + 1, row + 1), right)
        return mix(top, bottom, down)
    }

    private fun corner(column: Double, row: Double): Double =
        corners[row.toInt().mod(GRID) * GRID + column.toInt().mod(GRID)]

    private fun smooth(share: Double) = share * share * (3 - 2 * share)

    private fun mix(from: Double, to: Double, share: Double) = from + (to - from) * share

    private companion object {
        const val GRID = 64
    }
}
