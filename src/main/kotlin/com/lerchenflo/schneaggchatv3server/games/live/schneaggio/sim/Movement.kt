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

/** [entered] are the tiles the head came into, in driving order. [isBlocked]: something was in the way, the snail slid along it or stands. */
data class Step(val pose: Pose, val entered: List<Int>, val isBlocked: Boolean = false)

object Movement {

    /**
     * One step toward [targetAngle]. At a blocking tile the snail slides along it: only the longer one of the two
     * directions counts (x when equal), else only the other one, else it just turns. The app predicts the same.
     */
    fun step(map: IoMap, pose: Pose, targetAngle: Double, millis: Long, speed: Double = IoTuning.SPEED): Step {
        val seconds = millis / 1000.0
        val angle = turn(pose.angle, targetAngle, millis)
        val distance = speed * seconds
        val turned = pose.copy(angle = angle)
        val x = pose.x + cos(angle) * distance
        val y = pose.y + sin(angle) * distance
        freeStep(map, pose, turned.copy(x = x, y = y))?.let { return it }

        val alongX = turned.copy(x = x)
        val alongY = turned.copy(y = y)
        val slides = if (abs(x - pose.x) >= abs(y - pose.y)) listOf(alongX, alongY) else listOf(alongY, alongX)
        val step = slides.firstNotNullOfOrNull { freeStep(map, pose, it) } ?: Step(turned, emptyList())
        return step.copy(isBlocked = true)
    }

    /** Null when a blocking tile is in the way. */
    fun freeStep(map: IoMap, from: Pose, to: Pose): Step? =
        enteredTiles(map.size, from, to).takeIf { it.none(map::isBlocking) }?.let { Step(to, it) }

    /** Signed turn from one heading to another, the short way round. */
    fun angleBetween(from: Double, to: Double): Double = (to - from).IEEErem(2 * PI)

    /** As far toward [target] as a snail turns in [millis]. */
    fun turn(angle: Double, target: Double, millis: Long): Double {
        val maxTurn = IoTuning.TURN_RATE * millis / 1000.0
        return (angle + angleBetween(angle, target).coerceIn(-maxTurn, maxTurn)).IEEErem(2 * PI)
    }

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
