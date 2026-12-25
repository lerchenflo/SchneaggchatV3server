package com.lerchenflo.schneaggchatv3server.games.live.runner

import com.lerchenflo.schneaggchatv3server.games.live.engine.chance
import kotlin.random.Random

/** Decides for a computer player, from what everybody can see. With a [mistakeChance] of 0 it never crashes by itself. */
class RunnerBot(private val pace: RunnerPace, private val random: Random, private val mistakeChance: Double = MISTAKE_CHANCE) {

    class Move(val kind: MoveKind, val lane: Int)

    private var changedAt = -CHANGE_PAUSE_MS
    private val overlooked = HashMap<Int, Boolean>()
    private val greed = 0.4 + random.nextDouble()

    /** Lanes the bot likes at the moment, so that not all of them run the same way. */
    private var taste = DoubleArray(LANES)
    private var tasteUntil = 0L

    /** [now] since the start of the run. Null: run on. */
    fun decide(now: Long, body: RunnerBody, objects: Collection<RunnerObject>): Move? {
        val distance = body.distanceAt(now)
        val threat = nextObstacle(now, body, distance, objects)
        if (threat != null && overlooked.getOrPut(threat.id) { random.chance(mistakeChance) }) return null
        if (!body.isInAir()) {
            if (body.isOnRoof(now)) {
                if (isAtGap(now, body, distance, objects)) return Move(MoveKind.JUMP, body.lane)
            } else if (threat != null) {
                val seconds = secondsTo(threat, now, distance)
                if (threat.kind in JUMPED && seconds <= JUMP_AHEAD) return Move(MoveKind.JUMP, body.lane)
                if (threat.kind == ObjectKind.HIGH && seconds <= DUCK_AHEAD && !body.isDucking(now + 200)) return Move(MoveKind.DUCK, body.lane)
            }
        }
        val lane = RunnerLookout(now, body, objects, pace, greed, tasteAt(now)).bestLane(waitMillis = changedAt + CHANGE_PAUSE_MS - now)
        if (lane == body.lane) return null
        changedAt = now
        return Move(MoveKind.LANE, lane)
    }

    private fun tasteAt(now: Long): DoubleArray {
        if (now >= tasteUntil) {
            taste = DoubleArray(LANES) { random.nextDouble() * MOST_TASTE }
            tasteUntil = now + random.nextLong(TASTE_MS, 2 * TASTE_MS)
        }
        return taste
    }

    private fun secondsTo(thing: RunnerObject, now: Long, distance: Double): Double =
        (thing.placeAt(now, pace) - distance) / (pace.speedAt(distance) + (thing.speed ?: 0.0))

    private fun nextObstacle(now: Long, body: RunnerBody, distance: Double, objects: Collection<RunnerObject>): RunnerObject? = objects
        .filter { it.lane == body.lane && it.kind in OBSTACLES && it.placeAt(now, pace) > distance - 1 && secondsTo(it, now, distance) < SEEN_SECONDS }
        .minByOrNull { it.placeAt(now, pace) }

    /** At the end of a roof with the next one right behind it. */
    private fun isAtGap(now: Long, body: RunnerBody, distance: Double, objects: Collection<RunnerObject>): Boolean {
        val speed = pace.speedAt(distance)
        val roofs = objects.filter { it.lane == body.lane && it.kind == ObjectKind.PLATFORM }
        val end = roofs.filter { it.placeAt(now, pace) <= distance }.maxOfOrNull { it.placeAt(now, pace) + (it.length ?: 0.0) } ?: return false
        return end - distance in 0.0..speed * GAP_AHEAD && roofs.any { it.placeAt(now, pace) - end in 0.1..speed * LONGEST_GAP }
    }

    companion object {
        const val MISTAKE_CHANCE = 0.05
        const val CHANGE_PAUSE_MS = 600L
        const val LONGEST_GAP = 0.5
        private const val SEEN_SECONDS = 1.7
        private const val JUMP_AHEAD = 0.28
        private const val DUCK_AHEAD = 0.2
        private const val GAP_AHEAD = 0.13
        private const val TASTE_MS = 4_000L
        private const val MOST_TASTE = 0.03
        private val JUMPED = setOf(ObjectKind.LOW, ObjectKind.SLIME)
        private val OBSTACLES = setOf(ObjectKind.BLOCK, ObjectKind.LOW, ObjectKind.HIGH, ObjectKind.SLIME, ObjectKind.PLATFORM)
    }
}

/** High enough to run on over the platforms. */
fun RunnerBody.isOnRoof(millis: Long): Boolean = heightAt(millis) >= PLATFORM_HEIGHT - EDGE_HELP
