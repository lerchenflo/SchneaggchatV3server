package com.lerchenflo.schneaggchatv3server.games.live.runner

import com.lerchenflo.schneaggchatv3server.games.live.engine.chance
import kotlin.random.Random
import kotlin.random.asJavaRandom

/**
 * How well somebody plays. [mistakeChance]: overlooks an obstacle. [reactionMs]: from something new, or from being
 * pushed or crashing, to knowing what to do, and from wanting to change the lane to doing it. [timingErrorMs]: too early or too late with a jump or a duck, mostly less.
 */
class RunnerSkill(val mistakeChance: Double, val reactionMs: LongRange, val timingErrorMs: Int) {
    companion object {
        /** Never crashes by itself. */
        val PERFECT = RunnerSkill(mistakeChance = 0.0, reactionMs = 0L..0L, timingErrorMs = 0)

        /** Somebody who plays now and then. */
        val MIDDLING = RunnerSkill(mistakeChance = 0.04, reactionMs = 250L..350L, timingErrorMs = 70)

        /** Around [MIDDLING], so that some computer players are out before such a player and some after. */
        fun random(random: Random): RunnerSkill {
            val reaction = random.nextLong(200, 320)
            return RunnerSkill(mistakeChance = 0.02 + 0.04 * random.nextDouble(), reactionMs = reaction..reaction + 80, timingErrorMs = random.nextInt(50, 91))
        }
    }
}

/** Decides for a computer player, from what everybody can see. */
class RunnerBot(
    private val pace: RunnerPace,
    private val random: Random,
    private val skill: RunnerSkill = RunnerSkill.MIDDLING,
    private val lanes: Int = LANES,
) {

    class Move(val kind: MoveKind, val lane: Int)

    private var changedAt = -CHANGE_PAUSE_MS

    /** Decided, but the hand is not that fast. */
    private var nextChange: Move? = null
    private var nextChangeAt = 0L
    private val greed = 0.4 + random.nextDouble()

    /** By obstacle: from when on the bot reckons with it. Never for an overlooked one. */
    private val knownFrom = HashMap<Int, Long>()
    private val timingErrors = HashMap<Int, Double>()

    /** What the bot expects of its own body; anything else is a push or a crash. */
    private var expectedLane: Int? = null
    private var lastStumble: Long? = null
    private var confusedUntil = 0L

    /** Lanes the bot likes at the moment, so that not all of them run the same way. */
    private var taste = DoubleArray(lanes)
    private var tasteUntil = 0L

    fun hasOverlooked(thing: RunnerObject): Boolean = knownFrom[thing.id] == NEVER

    /** [now] and [protectedUntil] since the start of the run. Null: run on. */
    fun decide(now: Long, body: RunnerBody, objects: Collection<RunnerObject>, protectedUntil: Long = 0): Move? {
        if (isConfused(now, body)) return null.also { nextChange = null }
        val distance = body.distanceAt(now)
        val known = objects.filter { it.kind !in OBSTACLES || isKnown(it, now, distance) }
        val move = jumpOrDuck(now, body, distance, known) ?: change(now, body, known, protectedUntil)
        expectedLane = move?.lane ?: body.lane
        return move
    }

    private fun isConfused(now: Long, body: RunnerBody): Boolean {
        val stumble = body.stumbles.lastOrNull()
        if (expectedLane.let { it != null && it != body.lane } || stumble != lastStumble) confusedUntil = now + skill.reactionMs.random(random)
        expectedLane = body.lane
        lastStumble = stumble
        return now < confusedUntil
    }

    private fun isKnown(thing: RunnerObject, now: Long, distance: Double): Boolean {
        if (thing.id !in knownFrom && secondsTo(thing, now, distance) > SIGHT_SECONDS) return false
        return now >= knownFrom.getOrPut(thing.id) { if (random.chance(skill.mistakeChance)) NEVER else now + skill.reactionMs.random(random) }
    }

    private fun jumpOrDuck(now: Long, body: RunnerBody, distance: Double, objects: List<RunnerObject>): Move? {
        if (body.isInAir()) return null
        if (body.isOnRoof(now)) return if (isAtGap(now, body, distance, objects)) Move(MoveKind.JUMP, body.lane) else null
        val next = nextObstacle(now, body, distance, objects) ?: return null
        val seconds = secondsTo(next, now, distance) + timingError(next)
        return when {
            next.kind in JUMPED && seconds <= JUMP_AHEAD -> Move(MoveKind.JUMP, body.lane)
            next.kind == ObjectKind.HIGH && seconds <= DUCK_AHEAD && !body.isDucking(now + 200) -> Move(MoveKind.DUCK, body.lane)
            else -> null
        }
    }

    private fun timingError(thing: RunnerObject): Double =
        timingErrors.getOrPut(thing.id) { random.asJavaRandom().nextGaussian() * skill.timingErrorMs / 1000 }

    private fun change(now: Long, body: RunnerBody, objects: List<RunnerObject>, protectedUntil: Long): Move? {
        if (nextChange == null) nextChange = wantedChange(now, body, objects, protectedUntil)?.also { nextChangeAt = now + skill.reactionMs.random(random) }
        if (nextChange == null || now < nextChangeAt) return null
        changedAt = now
        return nextChange.also { nextChange = null }
    }

    private fun wantedChange(now: Long, body: RunnerBody, objects: List<RunnerObject>, protectedUntil: Long): Move? {
        val lane = RunnerLookout(now, body, objects, pace, lanes, protectedUntil, greed, tasteAt(now)).bestLane(waitMillis = changedAt + CHANGE_PAUSE_MS - now)
        return Move(MoveKind.LANE, lane).takeIf { lane != body.lane }
    }

    private fun tasteAt(now: Long): DoubleArray {
        if (now >= tasteUntil) {
            taste = DoubleArray(lanes) { random.nextDouble() * MOST_TASTE }
            tasteUntil = now + random.nextLong(TASTE_MS, 2 * TASTE_MS)
        }
        return taste
    }

    private fun secondsTo(thing: RunnerObject, now: Long, distance: Double): Double =
        (thing.placeAt(now, pace) - distance) / (pace.speedAt(distance) + (thing.speed ?: 0.0))

    /**
     * The nearest obstacle in the lane of the [body], as far as somebody looks ahead, null: none. One they stand on is in nobody's way.
     * Keywords: next, obstacle, ahead, nearest, lane, see
     */
    private fun nextObstacle(now: Long, body: RunnerBody, distance: Double, objects: Collection<RunnerObject>): RunnerObject? = objects
        .filter { it.lane == body.lane && it.kind in OBSTACLES && !body.isStandingOn(it, now, pace) && it.placeAt(now, pace) > distance - 1 && secondsTo(it, now, distance) < SEEN_SECONDS }
        .minByOrNull { it.placeAt(now, pace) }

    /** At the end of a roof with the next one right behind it. */
    private fun isAtGap(now: Long, body: RunnerBody, distance: Double, objects: Collection<RunnerObject>): Boolean {
        val speed = pace.speedAt(distance)
        val roofs = objects.filter { it.lane == body.lane && it.kind == ObjectKind.PLATFORM }
        val end = roofs.filter { it.placeAt(now, pace) <= distance }.maxOfOrNull { it.placeAt(now, pace) + (it.length ?: 0.0) } ?: return false
        val next = roofs.find { it.placeAt(now, pace) - end in 0.1..speed * LONGEST_GAP } ?: return false
        return end - distance in 0.0..speed * (GAP_AHEAD - timingError(next))
    }

    companion object {
        const val CHANGE_PAUSE_MS = 600L
        const val LONGEST_GAP = 0.5
        private const val NEVER = Long.MAX_VALUE
        private const val SIGHT_SECONDS = 3.0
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

/**
 * Whether they came down on this obstacle from above and run over it now. Not for a platform, see [isOnRoof].
 * Keywords: stand, land, top, obstacle, above, height
 */
fun RunnerBody.isStandingOn(thing: RunnerObject, millis: Long, pace: RunnerPace): Boolean {
    val behindStart = distanceAt(millis) - thing.placeAt(millis, pace)
    val isObstacle = thing.kind == ObjectKind.BLOCK || thing.kind == ObjectKind.LOW || thing.kind == ObjectKind.HIGH
    return isObstacle && !isInAir() && heightAt(millis) >= LOW_HEIGHT && thing.lane == laneAt(millis) && behindStart in 0.0..(thing.length ?: 0.0)
}

/** Nothing stands in [lane] that somebody who lands there now had no time to get around. */
fun RunnerBody.hasRoom(lane: Int, millis: Long, objects: Collection<RunnerObject>, pace: RunnerPace): Boolean {
    val isOnRoof = isOnRoof(millis)
    return objects.none {
        val isWall = it.kind == ObjectKind.BLOCK || it.kind == ObjectKind.HIGH || it.kind == ObjectKind.PLATFORM && !isOnRoof
        val isAhead = it.placeAt(millis + ROOM_MS, pace) <= distanceAt(millis + ROOM_MS)
        it.lane == lane && isWall && isAhead && it.placeAt(millis, pace) + (it.length ?: 0.0) >= distanceAt(millis)
    }
}

/** To see where a push went and to get out of there. */
private const val ROOM_MS = 1_000L
