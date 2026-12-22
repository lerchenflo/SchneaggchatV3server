package com.lerchenflo.schneaggchatv3server.games.live.schneaggio.bot

import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.map.MapPoint
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim.Snail
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim.World
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim.ZonePlan

/** What a bot sees: enemies, trails, land and the zone. Shared by all bots of a round. */
class BotSenses(val world: World, private val zone: ZonePlan) {
    val map = world.map
    val paths = PathFinder(map)

    /** An enemy trail the bot could cut: the tile to drive to and how far it is. */
    class Prey(val tile: Int, val distance: Double)

    private fun distanceTo(snail: Snail, index: Int): Double = map.geometry.tileMiddle(index).distanceTo(snail.pose.point)

    /** Where a snail may still drive without the zone catching up with it. */
    fun safeRadius(now: Long): Double = zone.radiusAt(now + ZONE_FORESIGHT_MILLIS) - ZONE_GAP

    fun nextZoneRadius(now: Long): Double = zone.nextRadius(now)

    /** How close the nearest enemy is to the snail's trail. */
    fun nearestThreat(snail: Snail): Double = enemiesOf(snail).minOfOrNull { distanceToTrail(it, snail)?.distance ?: FAR } ?: FAR

    fun nearestEnemyTo(point: MapPoint, snail: Snail): Double =
        enemiesOf(snail).minOfOrNull { it.pose.point.distanceTo(point) } ?: FAR

    /** The enemy trail that is easiest to cut before its owner is home. */
    fun findPrey(hunter: Snail, range: Double, patience: Double, now: Long): Prey? = enemiesOf(hunter)
        .filter { !it.isProtected(now) }
        .mapNotNull { enemy ->
            val prey = distanceToTrail(hunter, enemy)?.takeIf { it.distance <= range } ?: return@mapNotNull null
            val lead = distanceHome(enemy) - prey.distance * patience
            if (lead > 0) prey to lead else null
        }
        .maxByOrNull { (_, lead) -> lead }
        ?.first

    private fun enemiesOf(snail: Snail): List<Snail> = world.snails.filter { it.isAlive && it.team != snail.team }

    private fun distanceToTrail(snail: Snail, owner: Snail): Prey? =
        owner.trail.map { Prey(it, distanceTo(snail, it)) }.minByOrNull { it.distance }

    private fun distanceHome(snail: Snail): Double = (0 until map.tileCount)
        .filter { world.isUsableLandOf(snail.team, it) }
        .minOfOrNull { distanceTo(snail, it) } ?: FAR

    companion object {
        const val FAR = 1_000.0
        private const val ZONE_FORESIGHT_MILLIS = 4_000L
        private const val ZONE_GAP = 1.5
    }
}
