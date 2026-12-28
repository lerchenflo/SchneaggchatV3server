package com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim

import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.FeedEvent
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.FeedType
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.IoTuning

/**
 * Moves all snails by one step and settles what they ran into. All snails move first and deaths are decided on the
 * trails from before the step, so the order of the slots never decides a fight. An enemy on the trail cuts it, also
 * when the trail came to the tile the enemy was already on. Whoever is inside a loop when an enemy closes it dies too.
 */
class Drive(private val world: World, private val lives: Lives, private val zone: ZoneKeeper, private val extras: Extras) {
    private val landClaim = LandClaim(world)

    fun moveAll(now: Long, millis: Long) {
        val alreadyOn = world.snails.filter { it.isAlive }.associateWith(world::tileOf)
        val entered = alreadyOn.keys.associateWith { move(it, millis) }
        settle(findDeaths(alreadyOn, entered, now), now)
        val enclosed = entered.filterKeys { it.isAlive }.mapValues { (snail, tiles) -> tiles.flatMap { enter(snail, it) } }
        settle(findEnclosed(enclosed, now), now)
        extras.collect(entered.filterKeys { it.isAlive }, now)
    }

    private fun settle(hits: Map<Snail, FeedEvent>, now: Long) {
        val (saved, deaths) = hits.entries.partition { (snail, cause) -> cause.type in SAVED_BY_EXTRA_LIFE && extras.saves(snail) }
        saved.forEach { (snail, cause) ->
            world.changes.happened(cause.copy(type = FeedType.EXTRA_SAVED))
            if (cause.type == FeedType.ENCLOSED) world.startTrailUnder(snail)
        }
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

    /** [enclosed]: the tiles inside the loops that each snail closed in this step. */
    private fun findEnclosed(enclosed: Map<Snail, List<Int>>, now: Long): Map<Snail, FeedEvent> {
        val deaths = linkedMapOf<Snail, FeedEvent>()
        enclosed.filterValues { it.isNotEmpty() }.forEach { (snail, tiles) ->
            val inside = tiles.toSet()
            world.snails.filter { it.isAlive && it.team != snail.team && !it.isProtected(now) && world.tileOf(it) in inside }
                .forEach { deaths.putIfAbsent(it, FeedEvent(FeedType.ENCLOSED, slot = it.slot, by = snail.slot)) }
        }
        return deaths
    }

    private fun payForKills(snail: Snail, deaths: List<FeedEvent>) {
        val kills = deaths.count { it.by == snail.slot }
        snail.kills += kills
        snail.points += kills * IoTuning.KILL_POINTS
    }

    /** The tiles inside the loop when this closed one. */
    private fun enter(snail: Snail, index: Int): List<Int> {
        if (world.teamAt(index) == snail.team) return if (snail.trail.isNotEmpty()) landClaim.claim(snail) else emptyList()
        world.extendTrail(snail, index)
        return emptyList()
    }

    private companion object {
        val SAVED_BY_EXTRA_LIFE = setOf(FeedType.TRAIL_CUT, FeedType.ENCLOSED)
    }
}
