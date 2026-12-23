package com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim

import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.IoTuning
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.map.IoMap
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.map.MapPoint
import kotlin.math.IEEErem
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/** Position in tile units and heading in radians (0 = +x, pi/2 = +y). */
data class Pose(val x: Double, val y: Double, val angle: Double) {
    val point: MapPoint get() = MapPoint(x, y)
}

/** [entered] are the tiles the head came into, in driving order. */
data class Step(val pose: Pose, val entered: List<Int>, val isBlocked: Boolean = false)

object Movement {

    /** One step toward [targetAngle]. In front of a blocking tile the snail only turns. */
    fun step(map: IoMap, pose: Pose, targetAngle: Double, millis: Long): Step {
        val seconds = millis / 1000.0
        val angle = turn(pose.angle, targetAngle, maxTurn = IoTuning.TURN_RATE * seconds)
        val distance = IoTuning.SPEED * seconds
        val moved = Pose(pose.x + cos(angle) * distance, pose.y + sin(angle) * distance, angle)
        val entered = enteredTiles(map.size, pose, moved)
        return if (entered.any(map::isBlocking)) Step(pose.copy(angle = angle), emptyList(), isBlocked = true) else Step(moved, entered)
    }

    /** Signed turn from one heading to another, the short way round. */
    fun angleBetween(from: Double, to: Double): Double = (to - from).IEEErem(2 * PI)

    private fun turn(angle: Double, target: Double, maxTurn: Double): Double =
        (angle + angleBetween(angle, target).coerceIn(-maxTurn, maxTurn)).IEEErem(2 * PI)

    /** Up to two tiles: driving over a corner also enters the tile beside it, so nobody slips through a diagonal trail. */
    private fun enteredTiles(size: Int, from: Pose, to: Pose): List<Int> {
        val fromX = floor(from.x).toInt()
        val fromY = floor(from.y).toInt()
        val toX = floor(to.x).toInt()
        val toY = floor(to.y).toInt()
        val target = toY * size + toX
        if (fromX == toX && fromY == toY) return emptyList()
        if (fromX == toX || fromY == toY) return listOf(target)
        val shareToColumn = abs((maxOf(fromX, toX) - from.x) / (to.x - from.x))
        val shareToRow = abs((maxOf(fromY, toY) - from.y) / (to.y - from.y))
        val beside = if (shareToColumn < shareToRow) fromY * size + toX else toY * size + fromX
        return listOf(beside, target)
    }
}
