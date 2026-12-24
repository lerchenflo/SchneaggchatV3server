package com.lerchenflo.schneaggchatv3server.games.live.runner

import com.lerchenflo.schneaggchatv3server.games.live.engine.chance
import kotlin.math.abs
import kotlin.random.Random

/** Decides for a computer player, from what everybody can see. With a [mistakeChance] of 0 it never crashes by itself. */
class RunnerBot(private val pace: RunnerPace, private val random: Random, private val mistakeChance: Double = MISTAKE_CHANCE) {

    class Move(val kind: MoveKind, val lane: Int)

    private var changedAt = -CHANGE_PAUSE_MS
    private val seen = HashMap<Int, Boolean>()

    /** [now] since the start of the run. Null: run on. */
    fun decide(now: Long, body: RunnerBody, objects: Collection<RunnerObject>): Move? {
        val view = View(now, body, objects)
        val threat = view.threatIn(body.lane)
        if (threat == null || isOverlooked(threat)) return if (threat == null) stroll(now, body, view) else null
        val seconds = view.secondsTo(threat)
        return when (threat.kind) {
            ObjectKind.LOW, ObjectKind.SLIME -> Move(MoveKind.JUMP, body.lane).takeIf { seconds <= JUMP_AHEAD && !body.isInAir() }
            ObjectKind.HIGH -> Move(MoveKind.DUCK, body.lane).takeIf { seconds <= DUCK_AHEAD && !body.isInAir() && !body.isDucking(now + 200) }
            else -> dodge(now, body, view, threat)
        }
    }

    private fun isOverlooked(threat: RunnerObject): Boolean = seen.getOrPut(threat.id) { random.chance(mistakeChance) }

    private fun dodge(now: Long, body: RunnerBody, view: View, threat: RunnerObject): Move? {
        if (now - changedAt < CHANGE_PAUSE_MS || body.heightAt(now) > LEAVES_PLATFORM_BELOW) return null
        val ways = listOf(-1, 1).mapNotNull { side -> view.changesToOpen(body.lane, side, threat)?.let { side to it } }
        val side = ways.minByOrNull { it.second }?.first ?: return null
        return changeTo(body.lane + side, now)
    }

    private fun changeTo(lane: Int, now: Long): Move {
        changedAt = now
        return Move(MoveKind.LANE, lane)
    }

    /** Nothing in the way: over to a lane with coins or an item. */
    private fun stroll(now: Long, body: RunnerBody, view: View): Move? {
        if (now - changedAt < STROLL_PAUSE_MS || body.isInAir() || body.heightAt(now) > 0 || !random.chance(STROLL_CHANCE)) return null
        val lane = listOf(body.lane - 1, body.lane + 1).filter { it in 0 until LANES && view.isClearBeside(it) && view.threatIn(it) == null }
            .filter { view.hasPickup(it) && !view.hasPickup(body.lane) }.randomOrNull(random) ?: return null
        return changeTo(lane, now)
    }

    private inner class View(private val now: Long, private val body: RunnerBody, private val objects: Collection<RunnerObject>) {
        private val distance = body.distanceAt(now)
        private val speed = pace.speedAt(distance)

        fun secondsTo(thing: RunnerObject): Double = (thing.placeAt(now, pace) - distance) / (speed + (thing.speed ?: 0.0))

        /** The next obstacle in the lane that is near enough to act. */
        fun threatIn(lane: Int): RunnerObject? = objects
            .filter { it.lane == lane && isObstacle(it) && it.placeAt(now, pace) + (it.length ?: 0.0) > distance && secondsTo(it) < LOOKS_AHEAD }
            .minByOrNull { it.placeAt(now, pace) }

        private fun isObstacle(thing: RunnerObject): Boolean = when (thing.kind) {
            ObjectKind.BLOCK, ObjectKind.LOW, ObjectKind.HIGH, ObjectKind.SLIME -> true
            ObjectKind.PLATFORM -> !hasRamp(thing) && !(thing.at <= distance && body.heightAt(now) >= PLATFORM_HEIGHT - EDGE_HELP)
            else -> false
        }

        private fun hasRamp(platform: RunnerObject): Boolean =
            objects.any { it.kind == ObjectKind.RAMP && it.lane == platform.lane && abs(it.at + (it.length ?: 0.0) - platform.at) < 0.1 }

        /** Lane changes to [side] until a lane that is open where the [threat] is, null when something is in the way. */
        fun changesToOpen(from: Int, side: Int, threat: RunnerObject): Int? {
            var lane = from + side
            var changes = 1
            while (lane in 0 until LANES && isClearBeside(lane)) {
                if (isOpenAt(threat, lane)) return changes
                lane += side
                changes++
            }
            return null
        }

        private fun isOpenAt(threat: RunnerObject, lane: Int): Boolean = objects.none {
            it.lane == lane && (it.kind == ObjectKind.BLOCK || it.kind == ObjectKind.PLATFORM && !hasRamp(it)) &&
                it.at < threat.at + (threat.length ?: 0.0).coerceAtMost(3.0) + 1 && it.at + (it.length ?: 0.0) > threat.at - 1
        }

        /** Nothing beside the runner, and time enough there to get out of the way of the next obstacle. */
        fun isClearBeside(lane: Int): Boolean = objects.none {
            val needed = if (it.kind == ObjectKind.BLOCK || it.kind == ObjectKind.PLATFORM && !hasRamp(it)) DODGE_SECONDS else BESIDE_SECONDS
            it.lane == lane && (it.kind == ObjectKind.PLATFORM || isObstacle(it)) && it.placeAt(now, pace) + (it.length ?: 0.0) > distance - 1 && secondsTo(it) < needed
        }

        fun hasPickup(lane: Int): Boolean = objects.any {
            it.lane == lane && (it.kind == ObjectKind.COIN || it.kind == ObjectKind.ITEM) && (it.height ?: 0.0) < PICKUP_HEIGHT && it.at - distance in speed * 0.3..speed * 1.5
        }
    }

    companion object {
        const val MISTAKE_CHANCE = 0.05
        const val CHANGE_PAUSE_MS = 600L
        private const val STROLL_PAUSE_MS = 1_200L
        private const val STROLL_CHANCE = 0.1
        private const val LOOKS_AHEAD = 1.7
        private const val JUMP_AHEAD = 0.28
        private const val DUCK_AHEAD = 0.2
        private const val BESIDE_SECONDS = 0.3
        private const val DODGE_SECONDS = 0.75
        private const val LEAVES_PLATFORM_BELOW = 1.0
    }
}
