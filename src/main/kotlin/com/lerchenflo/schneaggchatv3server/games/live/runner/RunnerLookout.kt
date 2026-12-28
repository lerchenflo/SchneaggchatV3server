package com.lerchenflo.schneaggchatv3server.games.live.runner

/**
 * Finds the cheapest way through the next [STEPS] short steps of running, for somebody on the ground or on the roofs.
 * Costs: every change, jump or duck a little, coins and items less than nothing, and a crash more than anything else,
 * the sooner the more.
 */
class RunnerLookout(
    private val now: Long,
    private val body: RunnerBody,
    objects: Collection<RunnerObject>,
    private val pace: RunnerPace,
    private val lanes: Int = LANES,
    /** Until then the runner gets through everything but a platform. */
    protectedUntil: Long = 0,
    private val greed: Double = 0.0,
    private val taste: DoubleArray = DoubleArray(lanes),
) {
    private val isSolid = Array(lanes) { BooleanArray(STEPS + LANDING_STEPS) }
    private val isRoof = Array(lanes) { BooleanArray(STEPS + LANDING_STEPS) }

    /** The whole step is over a platform, so that somebody can come over to it from the side. */
    private val isFirmRoof = Array(lanes) { BooleanArray(STEPS + LANDING_STEPS) }
    private val isRamp = Array(lanes) { BooleanArray(STEPS + LANDING_STEPS) }
    private val isBar = Array(lanes) { BooleanArray(STEPS + LANDING_STEPS) }
    private val gains = Array(LEVELS) { Array(lanes) { DoubleArray(STEPS + LANDING_STEPS) } }

    /** By step, lane, level and steps to wait until the next change. */
    private val known = DoubleArray((STEPS + 1) * lanes * LEVELS * (WAIT_STEPS + 1)) { Double.NaN }

    init {
        val distances = DoubleArray(STEPS + LANDING_STEPS + 1) { body.distanceAt(now + it * STEP_MS) }
        val inTheWay = objects.filterNot { body.isStandingOn(it, now, pace) }
        for (thing in inTheWay) for (step in 0 until STEPS + LANDING_STEPS) {
            val millis = now + step * STEP_MS
            val begin = thing.placeAt(millis + STEP_MS, pace) - MARGIN
            val end = thing.placeAt(millis, pace) + (thing.length ?: 0.0) + MARGIN
            if (distances[step + 1] < begin || distances[step] > end) continue
            val isSkyCoin = thing.kind == ObjectKind.COIN && (thing.height ?: 0.0) >= RunnerTrack.SKY_COIN_HEIGHT
            // With the propeller nothing else is in reach or in the way until after the landing
            if (body.isFlying() && millis <= protectedUntil || isSkyCoin) {
                if (body.isFlying() && isSkyCoin) gains[GROUND][thing.lane][step] += COIN_GAIN
                continue
            }
            when (thing.kind) {
                ObjectKind.BLOCK -> if (millis + STEP_MS > protectedUntil) isSolid[thing.lane][step] = true
                ObjectKind.PLATFORM -> {
                    isRoof[thing.lane][step] = true
                    isFirmRoof[thing.lane][step] = begin + 2 * MARGIN <= distances[step] && end - 2 * MARGIN >= distances[step + 1]
                }
                ObjectKind.RAMP -> isRamp[thing.lane][step] = true
                ObjectKind.LOW, ObjectKind.HIGH, ObjectKind.SLIME -> if (millis + STEP_MS > protectedUntil) isBar[thing.lane][step] = true
                ObjectKind.COIN, ObjectKind.ITEM -> {
                    val level = if ((thing.height ?: 0.0) >= PLATFORM_HEIGHT) ROOF else GROUND
                    gains[level][thing.lane][step] += if (thing.kind == ObjectKind.ITEM) ITEM_GAIN else COIN_GAIN
                }
            }
        }
    }

    /** Where to go now. The next change is possible in [waitMillis]. */
    fun bestLane(waitMillis: Long): Int {
        // Whoever just ran off a roof is too low for the next one in a moment
        val level = if (!body.isFlying() && body.isOnRoof(now) && body.isOnRoof(now + SINK_MS)) ROOF else GROUND
        val wait = ((waitMillis + STEP_MS - 1) / STEP_MS).toInt().coerceIn(0, WAIT_STEPS)
        if (wait > 0) return body.lane
        val stay = stayCost(0, body.lane, level, wait)
        val best = neighbors(body.lane).minBy { changeCost(0, body.lane, it, level) }
        return if (changeCost(0, body.lane, best, level) < stay) best else body.lane
    }

    private fun neighbors(lane: Int) = listOf(lane - 1, lane + 1).filter { it in 0 until lanes }

    private fun cost(step: Int, lane: Int, level: Int, wait: Int): Double {
        if (step >= STEPS) return 0.0
        val index = ((step * lanes + lane) * LEVELS + level) * (WAIT_STEPS + 1) + wait
        if (known[index].isNaN()) {
            val stay = stayCost(step, lane, level, wait)
            known[index] = if (wait > 0) stay else minOf(stay, neighbors(lane).minOf { changeCost(step, lane, it, level) })
        }
        return known[index]
    }

    private fun stayCost(step: Int, lane: Int, level: Int, wait: Int): Double {
        val next = (wait - 1).coerceAtLeast(0)
        val here = taste[lane] - gains[level][lane][step] * greed
        if (level == GROUND) {
            if (isRamp[lane][step]) return here + cost(step + 1, lane, ROOF, next)
            if (isSolid[lane][step] || isRoof[lane][step]) return crashCost(step)
            return here + (if (isBar[lane][step]) BAR_COST else 0.0) + cost(step + 1, lane, GROUND, next)
        }
        if (isRoof[lane][step] || isRamp[lane][step]) return here + cost(step + 1, lane, ROOF, next)
        if ((1..GAP_STEPS).any { isRoof[lane][step + it] }) return here + BAR_COST + cost(step + 1, lane, ROOF, next)
        return if (isFreeToLand(lane, step)) here + cost(step + 1, lane, GROUND, next) else crashCost(step)
    }

    private fun changeCost(step: Int, from: Int, lane: Int, level: Int): Double {
        // Half of the way over still counts as the old lane
        if (level == GROUND && !isRamp[from][step] && isBlocked(from, step)) return crashCost(step)
        val isStillUp = level == ROOF && isFirmRoof[lane][step] && isFirmRoof[lane][step + 1]
        val isFree = when {
            isStillUp -> true
            level == ROOF -> isFreeToLand(lane, step)
            isRamp[lane][step] -> true
            else -> !isBlocked(lane, step) && !isBlocked(lane, step + 1)
        }
        if (!isFree) return crashCost(step)
        // The sooner the better: whoever waits for the last moment has no room for a push
        val change = CHANGE_COST * (1 + step * LATE_SHARE)
        return change + cost(step + 1, lane, if (isStillUp) ROOF else GROUND, WAIT_STEPS - 1)
    }

    private fun isBlocked(lane: Int, step: Int): Boolean = isSolid[lane][step] || isBar[lane][step] || isRoof[lane][step] && !isRamp[lane][step]

    private fun isFreeToLand(lane: Int, step: Int): Boolean = (0..LANDING_STEPS).none { step + it < STEPS + LANDING_STEPS && isBlocked(lane, step + it) }

    private fun crashCost(step: Int): Double = CRASH_COST * (2 - step.toDouble() / STEPS)

    companion object {
        const val STEPS = 21
        const val STEP_MS = 150L
        private const val WAIT_STEPS = (RunnerBot.CHANGE_PAUSE_MS / STEP_MS).toInt()
        private const val LANDING_STEPS = 3
        private const val GAP_STEPS = 3

        private const val GROUND = 0
        private const val ROOF = 1
        private const val LEVELS = 2

        private const val SINK_MS = 100L
        private const val MARGIN = 0.4
        private const val CHANGE_COST = 1.0
        private const val LATE_SHARE = 0.02
        private const val BAR_COST = 0.3
        private const val COIN_GAIN = 0.15
        private const val ITEM_GAIN = 1.2
        private const val CRASH_COST = 1_000.0
    }
}
