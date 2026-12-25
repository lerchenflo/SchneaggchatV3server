package com.lerchenflo.schneaggchatv3server.games.live.racer

import org.bson.types.ObjectId
import kotlin.math.abs
import kotlin.random.Random

/** Which computer driver is after whom: never two after the same driver, and with a pause after every ram. */
class RacerHunts(private val random: Random) {
    private class Hunt(val hunter: ObjectId, val until: Long)

    private val huntOf = HashMap<ObjectId, Hunt>()
    private val calmUntil = HashMap<ObjectId, Long>()
    private val sparedUntil = HashMap<ObjectId, Long>()

    fun preyOf(hunter: RacerDriver, drivers: List<RacerDriver>, millis: Long): RacerDriver? {
        huntOf.entries.removeAll { (_, hunt) -> millis >= hunt.until }
        val near = drivers.filter { it !== hunter && it.isDriving && abs(it.stateAt(millis).place - hunter.stateAt(millis).place) < REACH }
        near.find { huntOf[it.id]?.hunter == hunter.id }?.let { return it }
        val prey = near.filter { it.id !in huntOf && millis >= (calmUntil[it.id] ?: FIRST_CALM_MS) }
            .minByOrNull { abs(it.stateAt(millis).place - hunter.stateAt(millis).place) } ?: return null
        huntOf.entries.removeAll { (_, hunt) -> hunt.hunter == hunter.id }
        huntOf[prey.id] = Hunt(hunter.id, millis + LONGEST_MS)
        return prey
    }

    fun rammed(prey: RacerDriver, millis: Long) {
        huntOf -= prey.id
        calmUntil[prey.id] = millis + random.nextLong(CALM_LEAST_MS, CALM_MOST_MS)
        sparedUntil[prey.id] = millis + SPARED_MS
    }

    /** A computer driver that touches this one by chance does it no harm: too early, or right after another ram. */
    fun isSpared(driver: RacerDriver, millis: Long): Boolean = millis < (sparedUntil[driver.id] ?: FIRST_CALM_MS)

    companion object {
        const val FIRST_CALM_MS = 5_000L
        const val SPARED_MS = 3_000L
        private const val REACH = 200.0
        private const val LONGEST_MS = 20_000L
        private const val CALM_LEAST_MS = 10_000L
        private const val CALM_MOST_MS = 20_000L
    }
}
