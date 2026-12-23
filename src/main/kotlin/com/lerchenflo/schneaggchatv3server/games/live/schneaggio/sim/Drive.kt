package com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim

import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.FeedEvent
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.FeedType
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.IoTuning

/**
 * Moves all snails by one step and settles what they ran into. All snails move first and deaths are decided on the
 * trails from before the step, so the order of the slots never decides a fight.
 */
class Drive(private val world: World, private val lives: Lives, private val zone: ZoneKeeper) {
    private val landClaim = LandClaim(world)

    fun moveAll(now: Long, millis: Long) {
        val entered = world.snails.filter { it.isAlive }.associateWith { move(it, millis) }
        val deaths = findDeaths(entered, now)
        entered.keys.forEach { payForKills(it, deaths) }
        deaths.forEach { (snail, cause) -> lives.kill(snail, cause, now) }
        entered.filterKeys { it.isAlive }.forEach { (snail, tiles) -> tiles.forEach { enter(snail, it) } }
    }

    private fun move(snail: Snail, millis: Long): List<Int> {
        val step = Movement.step(world.map, snail.pose, snail.targetAngle, millis)
        snail.pose = step.pose
        return step.entered
    }

    /** At most one cause per snail; being cut counts before own mistakes. */
    private fun findDeaths(entered: Map<Snail, List<Int>>, now: Long): Map<Snail, FeedEvent> {
        val deaths = linkedMapOf<Snail, FeedEvent>()
        entered.forEach { (snail, tiles) ->
            tiles.flatMap { world.enemyTrailsAt(it, snail.team) }.forEach { victim ->
                deaths.putIfAbsent(victim, FeedEvent(FeedType.TRAIL_CUT, slot = victim.slot, by = snail.slot))
            }
        }
        entered.forEach { (snail, tiles) ->
            val hasSelfCrashed = tiles.any { world.isOwnTrailDeadly(snail, it) }
            if (hasSelfCrashed) deaths.putIfAbsent(snail, FeedEvent(FeedType.SELF_CRASH, slot = snail.slot))
            if (zone.isOutside(snail)) deaths.putIfAbsent(snail, FeedEvent(FeedType.ZONE_DEATH, slot = snail.slot))
        }
        return deaths.filterKeys { !it.isProtected(now) }
    }

    private fun payForKills(snail: Snail, deaths: Map<Snail, FeedEvent>) {
        val kills = deaths.values.count { it.by == snail.slot }
        snail.kills += kills
        snail.points += kills * IoTuning.KILL_POINTS
    }

    private fun enter(snail: Snail, index: Int) {
        when {
            world.teamAt(index) != snail.team -> world.extendTrail(snail, index)
            snail.trail.isNotEmpty() -> landClaim.claim(snail)
        }
    }
}
