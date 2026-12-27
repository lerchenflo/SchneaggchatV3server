package com.lerchenflo.schneaggchatv3server.games.live.schneaggio.bot

import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.RespawnMode
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.map.MapPoint
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim.Snail
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim.World
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim.ZonePlan

/** What a bot sees: enemies, trails, land and the zone. Shared by all bots of a round. */
class BotSenses(val world: World, private val zone: ZonePlan, private val respawn: RespawnMode) {
    val map = world.map
    val paths = PathFinder(map)

    /** An enemy trail the bot could cut: the tile to drive to and how far it is. */
    class Prey(val tile: Int, val distance: Double)

    /** How many tiles earlier than an enemy the bot wants to be home; it dares more when it comes back after a death. */
    fun cautionOf(skill: BotSkill): Double = if (respawn == RespawnMode.FREE) skill.caution * CAUTION_WITH_RESPAWN else skill.caution

    /** Where a snail may still drive without the zone catching up with it. */
    fun safeRadius(now: Long): Double = zone.radiusAt(now + ZONE_FORESIGHT_MILLIS) - ZONE_GAP

    fun nextZoneRadius(now: Long): Double = zone.nextRadius(now)

    /** How close the nearest enemy is to the snail's trail. */
    fun nearestThreat(snail: Snail): Double = enemiesOf(snail).minOfOrNull { distanceToTrail(it, snail)?.distance ?: FAR } ?: FAR

    fun nearestEnemyTo(point: MapPoint, snail: Snail): Double =
        enemiesOf(snail).minOfOrNull { it.pose.point.distanceTo(point) } ?: FAR

    /** The enemy trail that is easiest to cut before its owner is home. */
    fun findPrey(hunter: Snail, range: Double, now: Long): Prey? = enemiesOf(hunter)
        .filter { !it.isProtected(now) }
        .mapNotNull { enemy ->
            val prey = distanceToTrail(hunter, enemy)?.takeIf { it.distance <= range } ?: return@mapNotNull null
            val lead = distanceHome(enemy) - prey.distance
            if (lead > 0) prey to lead else null
        }
        .maxByOrNull { (_, lead) -> lead }
        ?.first

    private fun enemiesOf(snail: Snail): List<Snail> = world.snails.filter { it.isAlive && it.team != snail.team }

    /** Nobody gets to the part outside of the zone alive. */
    private fun distanceToTrail(snail: Snail, owner: Snail): Prey? =
        owner.trail.filterNot(world::isFrozen).map { Prey(it, distanceTo(snail, it)) }.minByOrNull { it.distance }

    private fun distanceHome(snail: Snail): Double =
        world.usableLandOf(snail.team).mapToDouble { distanceTo(snail, it) }.min().orElse(FAR)

    private fun distanceTo(snail: Snail, index: Int): Double = map.geometry.tileMiddle(index).distanceTo(snail.pose.point)

    companion object {
        const val FAR = 1_000.0
        private const val ZONE_FORESIGHT_MILLIS = 4_000L
        private const val ZONE_GAP = 1.5
        private const val CAUTION_WITH_RESPAWN = 0.65
    }
}
