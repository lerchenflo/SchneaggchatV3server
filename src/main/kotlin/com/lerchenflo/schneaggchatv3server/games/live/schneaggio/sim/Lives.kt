package com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim

import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.FeedEvent
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.FeedType
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.IoTuning
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.RespawnMode

/** Snails dying and coming back. Land always stays with its owner. */
class Lives(private val world: World, private val homes: Homes, private val respawn: RespawnMode) {
    private val map = world.map

    fun kill(snail: Snail, cause: FeedEvent, now: Long) {
        snail.isAlive = false
        snail.respawnAt = if (respawn == RespawnMode.FREE) now + IoTuning.RESPAWN_MILLIS else null
        world.clearTrail(snail)
        world.changes.happened(cause)
        if (!isTeamInGame(snail.team)) world.changes.happened(FeedEvent(FeedType.TEAM_OUT, team = snail.team))
    }

    fun isTeamInGame(team: Int): Boolean = world.snails.any { it.team == team && it.isInGame }

    fun respawnDueSnails(now: Long) {
        world.snails.filter { snail -> snail.respawnAt?.let { now >= it } == true }.forEach { respawn(it, now) }
    }

    private fun respawn(snail: Snail, now: Long) {
        if (!world.hasUsableLand(snail.team)) homes.placeNewHome(snail.team, now)
        val tile = safestHomeTile(snail.team) ?: return
        val start = map.geometry.tileMiddle(tile)
        val towardMiddle = start.angleTo(map.geometry.middle)
        snail.pose = Pose(start.x, start.y, towardMiddle)
        snail.targetAngle = towardMiddle
        snail.reportedPath.reset()
        snail.isAlive = true
        snail.respawnAt = null
        snail.protectedUntil = now + IoTuning.RESPAWN_PROTECTION_MILLIS
        world.changes.happened(FeedEvent(FeedType.RESPAWN, slot = snail.slot))
    }

    /** The team's tile farthest from all enemy heads, away from the zone's edge when possible. */
    private fun safestHomeTile(team: Int): Int? {
        val land = (0 until map.tileCount).filter { world.isUsableLandOf(team, it) }
        val awayFromEdge = land.filter { map.centerDistance(it) < world.zoneRadius - EDGE_GAP }
        return awayFromEdge.ifEmpty { land }.maxByOrNull { distanceToNearestEnemy(it, team) }
    }

    private fun distanceToNearestEnemy(index: Int, team: Int): Double {
        val tile = map.geometry.tileMiddle(index)
        return world.snails.filter { it.isAlive && it.team != team }.minOfOrNull { it.pose.point.distanceTo(tile) } ?: 0.0
    }

    private companion object {
        const val EDGE_GAP = 3.0
    }
}
