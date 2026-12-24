package com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim

import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.IoTuning
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.map.IoMap
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.map.MapPoint
import kotlin.math.cos
import kotlin.math.sin

/**
 * Drives a snail along the positions its app reports, so the server's path is the one the player saw.
 *
 * The app is not trusted. Driving costs time from [spareMillis], which only grows with the clock: nobody gets faster,
 * and every tile on the way is entered. An app that falls [IoTuning.MAX_BEHIND_MILLIS] behind, is silent or stands
 * still is driven by the server again, like one that reports nothing.
 */
class ReportedPath {
    private val waypoints = ArrayDeque<MapPoint>()
    private var hasReports = false

    /** Following, else the server's snail is ahead and waits until the app has caught up. */
    private var isFollowing = false
    private var spareMillis = 0L
    private var millisSinceReport = 0L
    private var millisSinceWait = IoTuning.WAIT_PAUSE_MILLIS

    fun reset() {
        waypoints.clear()
        hasReports = false
        isFollowing = false
        spareMillis = 0
        millisSinceReport = 0
        millisSinceWait = IoTuning.WAIT_PAUSE_MILLIS
    }

    fun report(pose: Pose, point: MapPoint) {
        if (!hasReports) waitForApp()
        hasReports = true
        millisSinceReport = 0
        if (!isFollowing) {
            if (canJoin(pose, point)) {
                isFollowing = true
                waypoints.addLast(point)
            } else if (spareMillis >= IoTuning.MAX_BEHIND_MILLIS && millisSinceWait >= IoTuning.WAIT_PAUSE_MILLIS) {
                waitForApp()
            }
            return
        }
        if ((waypoints.lastOrNull() ?: pose.point).distanceTo(point) > IoTuning.MAX_REPORT_GAP || waypoints.size >= MAX_WAYPOINTS) {
            stopFollowing()
        } else {
            waypoints.addLast(point)
        }
    }

    fun step(map: IoMap, pose: Pose, targetAngle: Double, millis: Long, speed: Double): Step {
        if (!hasReports) return Movement.step(map, pose, targetAngle, millis, speed)
        spareMillis += millis
        millisSinceReport += millis
        millisSinceWait += millis

        val followed = follow(map, pose.copy(angle = Movement.turn(pose.angle, targetAngle, millis)), millis, speed)
        val isInFrontOfRock = millisSinceReport <= IoTuning.FRESH_REPORT_MILLIS && Movement.step(map, followed.pose, targetAngle, millis, speed).isBlocked
        // Sliding along a rock is slower than driving, the time that is left over there is not kept for later
        if (isInFrontOfRock) spareMillis = spareMillis.coerceAtMost(IoTuning.MAX_BEHIND_MILLIS / 2)

        val overdue = spareMillis - IoTuning.MAX_BEHIND_MILLIS
        if (overdue <= 0) return followed
        stopFollowing()
        spareMillis = IoTuning.MAX_BEHIND_MILLIS
        val driven = Movement.step(map, followed.pose.copy(angle = pose.angle), targetAngle, overdue.coerceAtMost(millis), speed)
        return driven.copy(entered = followed.entered + driven.entered)
    }

    private fun follow(map: IoMap, from: Pose, millis: Long, speed: Double): Step {
        val tilesPerMilli = speed / 1000
        val affordable = minOf(spareMillis, millis * IoTuning.CATCH_UP_FACTOR) * tilesPerMilli
        var left = affordable
        var pose = from
        val entered = mutableListOf<Int>()
        while (left > 0 && waypoints.isNotEmpty()) {
            val target = waypoints.first()
            val distance = pose.point.distanceTo(target)
            val length = minOf(distance, left, MAX_STRIDE)
            val share = if (distance == 0.0) 1.0 else length / distance
            val to = pose.copy(x = pose.x + (target.x - pose.x) * share, y = pose.y + (target.y - pose.y) * share)
            val tiles = tilesBetween(map, pose, to)
            if (tiles == null) {
                stopFollowing()
                break
            }
            entered += tiles
            pose = to
            left -= length
            if (length == distance) waypoints.removeFirst()
        }
        spareMillis -= ((affordable - left) / tilesPerMilli).toLong()
        return Step(pose, entered)
    }

    /** Null when a rock is in the way. Two reports around its corner are joined around the corner, not through it. */
    private fun tilesBetween(map: IoMap, from: Pose, to: Pose): List<Int>? =
        Movement.freeStep(map, from, to)?.entered
            ?: listOf(from.copy(x = to.x), from.copy(y = to.y)).firstNotNullOfOrNull { corner ->
                val first = Movement.freeStep(map, from, corner)?.entered
                val second = Movement.freeStep(map, corner, to)?.entered
                if (first == null || second == null) null else first + second
            }

    private fun canJoin(pose: Pose, point: MapPoint): Boolean {
        val isAhead = (point.x - pose.x) * cos(pose.angle) + (point.y - pose.y) * sin(pose.angle) >= 0
        return isAhead && pose.point.distanceTo(point) <= IoTuning.MAX_REPORT_GAP
    }

    private fun waitForApp() {
        spareMillis = 0
        millisSinceWait = 0
    }

    private fun stopFollowing() {
        isFollowing = false
        waypoints.clear()
    }

    private companion object {
        /** In tiles; short enough that a stride never passes a tile unseen. */
        const val MAX_STRIDE = 0.5
        const val MAX_WAYPOINTS = 40
    }
}
