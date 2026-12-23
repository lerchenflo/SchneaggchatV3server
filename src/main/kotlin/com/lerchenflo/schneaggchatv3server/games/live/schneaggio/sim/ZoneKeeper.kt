package com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim

import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.FeedEvent
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.FeedType
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.IoTuning

/** Moves the zone over the board and tells when its phases begin. */
class ZoneKeeper(private val world: World, private val plan: ZonePlan) {
    private var warnedPhases = 0
    private var startedPhases = 0
    private var endedPhases = 0

    /** Returns true when a shrink has just ended. */
    fun advance(now: Long): Boolean {
        world.zoneRadius = plan.radiusAt(now)
        world.snails.filter { snail -> snail.trail.any(world::isFrozen) }.forEach(world::clearTrail)
        announcePhases(now)
        return hasPhaseEnded(now)
    }

    fun isOutside(snail: Snail): Boolean = world.map.geometry.middle.distanceTo(snail.pose.point) > world.zoneRadius

    private fun announcePhases(now: Long) {
        plan.phases.getOrNull(warnedPhases)?.takeIf { now >= it.startAt - IoTuning.ZONE_WARNING_MILLIS }?.let {
            warnedPhases++
            world.changes.happened(FeedEvent(FeedType.ZONE_WARNING, phase = it.number))
        }
        plan.phases.getOrNull(startedPhases)?.takeIf { now >= it.startAt }?.let {
            startedPhases++
            world.changes.happened(FeedEvent(FeedType.ZONE_PHASE, phase = it.number))
        }
    }

    private fun hasPhaseEnded(now: Long): Boolean {
        val ended = plan.phases.count { now >= it.endAt }
        return (ended > endedPhases).also { endedPhases = ended }
    }
}
