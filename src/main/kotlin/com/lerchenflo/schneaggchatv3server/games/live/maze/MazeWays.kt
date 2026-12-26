package com.lerchenflo.schneaggchatv3server.games.live.maze

import com.lerchenflo.schneaggchatv3server.games.live.walk.Spot
import com.lerchenflo.schneaggchatv3server.games.live.walk.Ways
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Along the middle of the ways, and through the tunnel. Only ghosts get into the house. */
class MazeWays(private val isRunner: Boolean) : Ways {

    override fun between(from: Spot, to: Spot): List<Spot>? {
        val target = onLine(to) ?: return null
        return straight(from, target) ?: aroundCorner(from, target)
    }

    override fun distance(from: Spot, to: Spot): Double {
        val across = abs(from.x - to.x) % Maze.COLUMNS
        return hypot(from.y - to.y, minOf(across, Maze.COLUMNS - across))
    }

    /** On the middle line of its way, when it is only a little beside it. */
    private fun onLine(spot: Spot): Spot? {
        if (spot.x !in -1.0..Maze.COLUMNS.toDouble() || spot.y !in 0.0..(Maze.ROWS - 1).toDouble()) return null
        val x = whenClose(spot.x)
        val y = whenClose(spot.y)
        return when {
            !isWhole(x) && !isWhole(y) -> null
            x < LEFT_END -> Spot(x + Maze.COLUMNS, y)
            x > RIGHT_END -> Spot(x - Maze.COLUMNS, y)
            else -> Spot(x, y)
        }
    }

    private fun whenClose(value: Double): Double = value.roundToInt().toDouble().takeIf { abs(value - it) <= BESIDE } ?: value

    private fun straight(from: Spot, to: Spot): List<Spot>? = when {
        from.y == to.y && isWhole(from.y) && abs(from.x - to.x) > Maze.COLUMNS / 2 -> throughTunnel(from, to)
        from.y == to.y && isWhole(from.y) -> listOf(to).takeIf { tilesBetween(from.x, to.x).all { isOpen(from.y.toInt(), it) } }
        from.x == to.x && isWhole(from.x) -> listOf(to).takeIf { tilesBetween(from.y, to.y).all { isOpen(it, from.x.toInt()) } }
        else -> null
    }

    private fun throughTunnel(from: Spot, to: Spot): List<Spot>? {
        val (exit, entrance) = if (from.x < to.x) LEFT_END to RIGHT_END else RIGHT_END to LEFT_END
        val out = straight(from, Spot(exit, from.y)) ?: return null
        val back = straight(Spot(entrance, to.y), to) ?: return null
        return out + Spot(entrance, to.y) + back
    }

    private fun aroundCorner(from: Spot, to: Spot): List<Spot>? = listOf(Spot(to.x, from.y), Spot(from.x, to.y))
        .filter { isWhole(it.x) && isWhole(it.y) }
        .firstNotNullOfOrNull { corner ->
            val first = straight(from, corner)
            val second = straight(corner, to)
            if (first == null || second == null) null else first + second
        }

    private fun tilesBetween(a: Double, b: Double): IntRange = floor(minOf(a, b)).toInt()..ceil(maxOf(a, b)).toInt()

    private fun isOpen(row: Int, column: Int): Boolean =
        Maze.tileAt(row, column.mod(Maze.COLUMNS)).let { Maze.charAt(it) != Maze.WALL && !(isRunner && Maze.isHouse(it)) }

    private fun isWhole(value: Double): Boolean = value == floor(value)

    private companion object {
        /** The tunnel jumps from one to the other, in the middle between the two tiles. */
        const val LEFT_END = -0.5
        const val RIGHT_END = Maze.COLUMNS - 0.5

        /** In tiles, positions come rounded. */
        const val BESIDE = 0.02
    }
}
