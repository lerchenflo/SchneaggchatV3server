package com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim

import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.FeedEvent
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.FeedType
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.IoTuning

/**
 * Moves all snails by one step and settles what they ran into. All snails move first and deaths are decided on the
 * trails from before the step, so the order of the slots never decides a fight. An enemy on the trail cuts it, also
 * when the trail came to the tile the enemy was already on. Then the living close their loops, and whoever is inside
 * one dies too.
 */
class Drive(private val world: World, private val lives: Lives, private val zone: ZoneKeeper, private val extras: Extras) {
    private val landClaim = LandClaim(world)

    fun moveAll(now: Long, millis: Long) {
        val alreadyOn = world.snails.filter { it.isAlive }.associateWith(world::tileOf)
        val entered = alreadyOn.keys.associateWith { move(it, millis) }
        settle(findDeaths(alreadyOn, entered, now), now)
        settle(closeLoops(entered.filterKeys { it.isAlive }, now), now)
        extras.collect(entered.filterKeys { it.isAlive }, now)
    }

    /** An extra life saves from an enemy, but not from own mistakes. */
    private fun settle(causes: Map<Snail, FeedEvent>, now: Long) {
        val (saved, deaths) = causes.entries.partition { (snail, cause) -> cause.by != null && extras.saves(snail) }
        saved.forEach { (_, cause) -> world.changes.happened(cause.copy(type = FeedType.EXTRA_SAVED)) }
        world.snails.forEach { snail -> payForKills(snail, deaths.map { it.value }) }
        deaths.forEach { (snail, cause) ->
            lives.kill(snail, cause, now)
            extras.drop(snail, now)
        }
    }

    private fun move(snail: Snail, millis: Long): List<Int> {
        val step = snail.reportedPath.step(world.map, snail.pose, snail.targetAngle, millis, snail.speed)
        snail.pose = step.pose
        return step.entered
    }

    /** At most one cause per snail; being cut counts before own mistakes. */
    private fun findDeaths(alreadyOn: Map<Snail, Int>, entered: Map<Snail, List<Int>>, now: Long): Map<Snail, FeedEvent> {
        val deaths = linkedMapOf<Snail, FeedEvent>()
        entered.forEach { (snail, tiles) ->
            (tiles + alreadyOn.getValue(snail)).flatMap { world.enemyTrailsAt(it, snail.team) }.forEach { victim ->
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

    /** Everybody goes on to the tiles they came into. Tells who is inside a loop that was closed. */
    private fun closeLoops(entered: Map<Snail, List<Int>>, now: Long): Map<Snail, FeedEvent> {
        val deaths = linkedMapOf<Snail, FeedEvent>()
        entered.forEach { (snail, tiles) ->
            tiles.flatMap { enter(snail, it) }.forEach { deaths.putIfAbsent(it, FeedEvent(FeedType.ENCLOSED, slot = it.slot, by = snail.slot)) }
        }
        return deaths.filterKeys { !it.isProtected(now) }
    }

    private fun payForKills(snail: Snail, deaths: List<FeedEvent>) {
        val kills = deaths.count { it.by == snail.slot }
        snail.kills += kills
        snail.points += kills * IoTuning.KILL_POINTS
    }

    /** Closes the loop when the snail is back on its team's land, and tells which enemies are inside. */
    private fun enter(snail: Snail, index: Int): List<Snail> {
        if (world.teamAt(index) != snail.team) {
            world.extendTrail(snail, index)
            return emptyList()
        }
        return if (snail.trail.isEmpty()) emptyList() else landClaim.claim(snail)
    }
}
