package com.lerchenflo.schneaggchatv3server.games.live.schneaggio.bot

import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.IoTuning
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim.Movement
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim.Pose
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim.Snail
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim.World
import kotlin.math.PI

/** The reflex of a bot: turns away when the wanted heading would crash it within the next moments. */
class SteeringGuard(private val world: World, private val snail: Snail) {

    /** The heading nearest to [wanted] that stays safe, or the one that gets the farthest. */
    fun correct(wanted: Double): Double {
        val nearSide = if (Movement.angleBetween(wanted, snail.pose.angle) >= 0) 1 else -1
        val headings = listOf(wanted) + DETOURS.flatMap { listOf(wanted + nearSide * it, wanted - nearSide * it) }
        return headings.firstOrNull { openSteps(it) == FORESIGHT_STEPS } ?: headings.maxBy(::openSteps)
    }

    /** How many of the next steps really move the snail before something would happen to it. */
    private fun openSteps(angle: Double): Int {
        var pose = snail.pose
        var openSteps = 0
        repeat(FORESIGHT_STEPS) {
            val step = Movement.step(world.map, pose, angle, IoTuning.TICK_MILLIS, snail.speed)
            if (isOutsideZone(step.pose) || step.entered.any { world.isOwnTrailDeadly(snail, it) }) return openSteps
            if (step.entered.any { world.teamAt(it) == snail.team }) return FORESIGHT_STEPS
            if (!step.isBlocked) openSteps++
            pose = step.pose
        }
        return openSteps
    }

    private fun isOutsideZone(pose: Pose): Boolean = pose.point.distanceTo(world.map.geometry.middle) > world.zoneRadius

    private companion object {
        const val FORESIGHT_STEPS = 9
        /** To both sides, nearest first. */
        val DETOURS = (1..8).map { it * PI / 8 }
    }
}
