package com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim

import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.FeedEvent
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.FeedType
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.IoTuning
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.map.MapPoint

/** Gives land to snails that start or whose team lost everything. */
class Homes(private val world: World, private val zone: ZonePlan) {
    private val map = world.map

    /** Since when each team has no usable land. */
    private val landlessSince = arrayOfNulls<Long>(world.teamCount)

    fun placeStartHomes() {
        world.snails.forEach { snail ->
            val spawn = map.spawnPoint(snail.slice)
            tilesNear(spawn, IoTuning.HOME_RADIUS).forEach { world.claimTile(it, snail.slot) }
        }
    }

    /** New homes for teams without usable land: at once when a shrink took it ([isPhaseEnd]), else after a while. */
    fun replaceLostHomes(now: Long, isPhaseEnd: Boolean) {
        for (team in 0 until world.teamCount) {
            if (world.hasUsableLand(team)) {
                landlessSince[team] = null
                continue
            }
            val since = landlessSince[team] ?: now.also { landlessSince[team] = it }
            if (isPhaseEnd || now - since >= IoTuning.LANDLESS_MILLIS) placeNewHome(team, now)
        }
    }

    /** On the slice of the team's first snail that is still in the game; nothing for a team that is out. */
    fun placeNewHome(team: Int, now: Long) {
        val snail = world.snails.firstOrNull { it.team == team && it.isInGame } ?: return
        val middle = freeTileNear(wantedHome(snail, now)) ?: return
        squareAround(middle).forEach { world.claimTile(it, snail.slot) }
        landlessSince[team] = null
        world.changes.happened(FeedEvent(FeedType.NEW_HOME, slot = snail.slot, team = team))
    }

    private fun wantedHome(snail: Snail, now: Long): MapPoint {
        if (world.zoneRadius.isInfinite()) return map.spawnPoint(snail.slice)
        val distance = zone.nextRadius(now).coerceAtMost(world.zoneRadius) - IoTuning.NEW_HOME_ZONE_GAP
        return map.geometry.onCenterLine(snail.slice, distance.coerceAtLeast(0.0))
    }

    private fun freeTileNear(point: MapPoint): Int? = (0 until map.tileCount)
        .filter { !map.isBlocking(it) && !world.isFrozen(it) }
        .minByOrNull { distance(it, point) }

    private fun squareAround(index: Int): List<Int> {
        val reach = -IoTuning.NEW_HOME_REACH..IoTuning.NEW_HOME_REACH
        return reach.flatMap { down -> reach.map { right -> index + down * map.size + right } }.filter { it in 0 until map.tileCount }
    }

    private fun tilesNear(point: MapPoint, radius: Double): List<Int> =
        (0 until map.tileCount).filter { distance(it, point) <= radius }

    private fun distance(index: Int, point: MapPoint): Double = map.geometry.tileMiddle(index).distanceTo(point)
}
