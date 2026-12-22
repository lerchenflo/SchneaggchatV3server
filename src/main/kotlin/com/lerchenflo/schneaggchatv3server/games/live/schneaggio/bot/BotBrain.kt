package com.lerchenflo.schneaggchatv3server.games.live.schneaggio.bot

import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim.Snail
import kotlin.random.Random

/**
 * Steers one snail: drives loops to win land, cuts trails it can reach in time and runs home when somebody comes for
 * its own. It thinks only a few times per second, aims a bit wrong and sometimes doesn't look around.
 */
class BotBrain(private val senses: BotSenses, private val snail: Snail, private val skill: BotSkill, private val random: Random) {
    private val world = senses.world
    private val map = senses.map
    private val planner = ExcursionPlanner(senses, snail, skill, random)
    private val guard = SteeringGuard(world, snail)

    /** Corners of the excursion that are still ahead. */
    private val corners = ArrayDeque<Int>()
    private var isGoingHome = false
    private var isCareless = false
    private var path: List<Int> = emptyList()
    private var aimError = 0.0
    private var thinkAgainAt = 0L

    fun steer(now: Long): Double {
        if (now >= thinkAgainAt) {
            path = choosePath(now)
            aimError = random.nextDouble(-skill.aimError, skill.aimError)
            thinkAgainAt = now + skill.thinkMillis.random(random)
        }
        return guard.correct(aim(now) + aimError)
    }

    /** What to do next, most urgent first. */
    private fun choosePath(now: Long): List<Int> {
        if (snail.trail.isEmpty()) isGoingHome = false
        return fleeFromZone(now) ?: hunt(now) ?: goHome(now) ?: followExcursion(now) ?: escape(now)
    }

    private fun fleeFromZone(now: Long): List<Int>? {
        val safeRadius = senses.safeRadius(now)
        val here = map.centerDistance(position())
        if (here < safeRadius) return null
        corners.clear()
        return senses.paths.findPath(
            start = position(),
            isOpen = { map.centerDistance(it) <= here + 1 && !world.isOwnTrailDeadly(snail, it) },
            isGoal = { map.centerDistance(it) < safeRadius - ZONE_REFUGE },
        )
    }

    /** Only when the bot gets there before somebody gets to its own trail. */
    private fun hunt(now: Long): List<Int>? {
        if (isCareless) return null
        val prey = senses.findPrey(snail, skill.huntRange, skill.huntPatience, now) ?: return null
        if (snail.trail.isNotEmpty() && prey.distance > senses.nearestThreat(snail) - skill.caution) return null
        return pathTo(now) { it == prey.tile }
    }

    /** Null when there is no reason to go home or no way. */
    private fun goHome(now: Long): List<Int>? {
        if (snail.trail.isEmpty()) return null
        val wayHome = pathTo(now) { world.teamAt(it) == snail.team } ?: return null
        val isThreatened = !isCareless && senses.nearestThreat(snail) < wayHome.size + skill.caution
        if (isThreatened || corners.isEmpty()) isGoingHome = true
        if (!isGoingHome) return null
        corners.clear()
        return wayHome
    }

    private fun followExcursion(now: Long): List<Int>? {
        if (corners.isEmpty()) startExcursion(now)
        while (corners.isNotEmpty()) {
            val way = pathTo(now) { it == corners.first() }
            if (way != null && way.size > CORNER_REACHED) return way
            corners.removeFirst()
            if (corners.isEmpty() && random.nextDouble() < skill.greed) planner.extraCorner(now)?.let(corners::add)
        }
        return null
    }

    private fun startExcursion(now: Long) {
        corners.addAll(planner.plan(now))
        isCareless = random.nextDouble() < skill.carelessness
    }

    /** Without a goal: toward the most space, so the bot doesn't lock itself in. */
    private fun escape(now: Long): List<Int> = senses.paths.findLongestPath(position()) { isOpen(it, senses.safeRadius(now)) }

    private fun pathTo(now: Long, isGoal: (Int) -> Boolean): List<Int>? {
        val safeRadius = senses.safeRadius(now)
        return senses.paths.findPath(position(), isOpen = { isOpen(it, safeRadius) }, isGoal)
    }

    private fun isOpen(index: Int, safeRadius: Double): Boolean = map.centerDistance(index) < safeRadius && !world.isOwnTrailDeadly(snail, index)

    /** Toward the farthest tile of the path that lies in a straight line ahead. */
    private fun aim(now: Long): Double {
        val from = snail.pose.point
        val safeRadius = senses.safeRadius(now)
        val ahead = path.drop(path.indexOf(position()) + 1).take(LOOK_AHEAD)
        val target = ahead.lastOrNull { isStraightWayOpen(it, safeRadius) } ?: ahead.firstOrNull() ?: return snail.pose.angle
        return from.angleTo(map.geometry.tileMiddle(target))
    }

    private fun isStraightWayOpen(index: Int, safeRadius: Double): Boolean {
        val from = snail.pose.point
        val to = map.geometry.tileMiddle(index)
        val angle = from.angleTo(to)
        val samples = (from.distanceTo(to) / SIGHT_STEP).toInt()
        return (1..samples).map { map.geometry.indexAt(from.moved(angle, it * SIGHT_STEP)) }.distinct()
            .all { !map.isBlocking(it) && isOpen(it, safeRadius) }
    }

    private fun position(): Int = map.geometry.indexAt(snail.pose.point)

    private companion object {
        const val LOOK_AHEAD = 7
        const val SIGHT_STEP = 0.2
        const val CORNER_REACHED = 1
        const val ZONE_REFUGE = 1.5
    }
}
