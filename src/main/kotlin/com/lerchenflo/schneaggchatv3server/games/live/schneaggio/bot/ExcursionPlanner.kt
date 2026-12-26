package com.lerchenflo.schneaggchatv3server.games.live.schneaggio.bot

import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.map.MapPoint
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim.Snail
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim.World
import java.util.stream.IntStream
import kotlin.math.PI
import kotlin.random.Random

/** Finds loops worth driving: out over the border, sideways and back home. */
class ExcursionPlanner(
    private val senses: BotSenses,
    private val snail: Snail,
    private val skill: BotSkill,
    private val random: Random,
) {
    private val world = senses.world
    private val map = senses.map
    private val geometry = senses.map.geometry

    /** Tiles to visit one after the other, starting on own land; empty when it is better to stay at home. */
    fun plan(now: Long): List<Int> {
        val border = borderTiles(senses.safeRadius(now))
        if (border.isEmpty()) return emptyList()
        val isBold = random.nextDouble() < skill.boldness
        val loops = List(skill.ideas) { imagineLoop(border.random(random), now) }.filterNotNull().filter { isBold || !isRisky(it) }
        return loops.maxByOrNull { valueOf(it, now) }?.corners?.map(geometry::indexAt).orEmpty()
    }

    /** Somewhere on own land, to wait for a better moment. */
    fun waitingTile(now: Long): Int? {
        val safeRadius = senses.safeRadius(now)
        return ownLand(safeRadius).toArray().randomOrNull(random)
    }

    /** One more corner somewhere ahead, for bots that can't get enough. */
    fun extraCorner(now: Long): Int? {
        val direction = snail.pose.angle + random.nextDouble(-PI / 2, PI / 2)
        return cornerFrom(snail.pose.point, direction, now)?.let(geometry::indexAt)
    }

    /** From the [exit] on own land over two corners. */
    private class Loop(val exit: MapPoint, val first: MapPoint, val second: MapPoint) {
        val corners = listOf(exit, first, second)
        val depth = exit.distanceTo(first)
        val width = first.distanceTo(second)

        /** Points spread evenly over the area between the corners. */
        val samples: List<MapPoint> = (0 until SAMPLES * SAMPLES).map { sample ->
            val far = (sample / SAMPLES + 0.5) / SAMPLES
            val wide = (sample % SAMPLES + 0.5) / SAMPLES
            MapPoint(
                exit.x + (first.x - exit.x) * far + (second.x - first.x) * wide,
                exit.y + (first.y - exit.y) * far + (second.y - first.y) * wide,
            )
        }
    }

    private fun imagineLoop(exit: Int, now: Long): Loop? {
        val start = geometry.tileMiddle(exit)
        val outward = start.angleTo(geometry.tileMiddle(foreignNeighbours(exit).random(random))) +
            random.nextDouble(-OUTWARD_SPREAD, OUTWARD_SPREAD)
        val sideways = outward + if (random.nextBoolean()) PI / 2 else -PI / 2
        val first = cornerFrom(start, outward, now) ?: return null
        val second = cornerFrom(first, sideways, now) ?: return null
        return Loop(start, first, second)
    }

    /** A point the bot can drive to, at most its reach away; null when there is none far enough. */
    private fun cornerFrom(from: MapPoint, angle: Double, now: Long): MapPoint? {
        val safeRadius = minOf(senses.safeRadius(now), map.radius)
        val length = random.nextInt(MIN_SIDE, skill.reach + 1)
        return (length downTo MIN_SIDE).map { from.moved(angle, it.toDouble()) }
            .firstOrNull { it.distanceTo(geometry.middle) < safeRadius && !map.isBlocking(geometry.indexAt(it)) }
    }

    private fun ownLand(safeRadius: Double): IntStream = world.usableLandOf(snail.team).filter { map.centerDistance(it) < safeRadius }

    private fun borderTiles(safeRadius: Double): IntArray = ownLand(safeRadius)
        .filter { isForeign(it - 1) || isForeign(it + 1) || isForeign(it - map.size) || isForeign(it + map.size) }
        .toArray()

    private fun foreignNeighbours(index: Int): List<Int> =
        listOf(index - 1, index + 1, index - map.size, index + map.size).filter(::isForeign)

    private fun isForeign(index: Int): Boolean = !map.isBlocking(index) && world.teamAt(index) != snail.team

    /** An enemy could be at the far side before the bot is back home. */
    private fun isRisky(loop: Loop): Boolean =
        loop.corners.any { senses.nearestEnemyTo(it, snail) < loop.depth + senses.cautionOf(skill) }

    /** Worth of the land inside per tile driven. */
    private fun valueOf(loop: Loop, now: Long): Double {
        val nextZoneRadius = senses.nextZoneRadius(now)
        val valuePerTile = loop.samples.filter(geometry::isOnGrid).sumOf { tileValue(it, nextZoneRadius) } / loop.samples.size
        val driven = snail.pose.point.distanceTo(loop.exit) + 2 * (loop.depth + loop.width)
        return valuePerTile * loop.depth * loop.width / (driven + LOOP_OVERHEAD)
    }

    private fun tileValue(point: MapPoint, nextZoneRadius: Double): Double {
        val index = geometry.indexAt(point)
        if (map.isBlocking(index) || world.isFrozen(index) || world.teamAt(index) == snail.team) return 0.0
        val stolen = if (world.ownerAt(index) == World.NOBODY) 1.0 else STOLEN_LAND_VALUE
        val lasting = if (map.centerDistance(index) <= nextZoneRadius) 1.0 else SOON_FROZEN_VALUE
        return stolen * lasting * (1 + REGION_POINT_VALUE * map.regions[map.regionOf(index)].points)
    }

    private companion object {
        const val MIN_SIDE = 3
        const val SAMPLES = 6
        const val OUTWARD_SPREAD = 0.4
        const val LOOP_OVERHEAD = 6.0
        const val STOLEN_LAND_VALUE = 1.4
        const val SOON_FROZEN_VALUE = 0.5
        const val REGION_POINT_VALUE = 0.3
    }
}
