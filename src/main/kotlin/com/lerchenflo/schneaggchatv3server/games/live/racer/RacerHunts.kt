package com.lerchenflo.schneaggchatv3server.games.live.racer

import org.bson.types.ObjectId
import kotlin.math.abs
import kotlin.random.Random

/** Which computer driver is after whom, people first: never two after the same driver, and with a pause after every ram. */
class RacerHunts(private val random: Random, private val isBot: (ObjectId) -> Boolean) {
    private class Hunt(val hunter: ObjectId, val until: Long)

    private val huntOf = HashMap<ObjectId, Hunt>()
    private val calmUntil = HashMap<ObjectId, Long>()
    private val sparedUntil = HashMap<ObjectId, Long>()

    /** Null: nobody is near enough. */
    fun preyOf(hunter: RacerDriver, drivers: List<RacerDriver>, millis: Long): Prey? {
        huntOf.entries.removeAll { (_, hunt) -> millis >= hunt.until }
        fun distance(other: RacerDriver) = abs(other.stateAt(millis).place - hunter.stateAt(millis).place)
        val near = drivers.filter { it !== hunter && it.isDriving && distance(it) < REACH }.sortedWith(compareBy<RacerDriver> { isBot(it.id) }.thenBy { distance(it) })
        val prey = near.find { huntOf[it.id]?.hunter == hunter.id } ?: near.find { it.id !in huntOf && millis >= (calmUntil[it.id] ?: FIRST_CALM_MS) }
        if (prey == null) return near.firstOrNull { !isBot(it.id) }?.let { Prey(it.stateAt(millis), isCalm = true) }
        if (huntOf[prey.id] == null) {
            if (distance(prey) > HUNT_FROM) return Prey(prey.stateAt(millis), isCalm = true)
            huntOf[prey.id] = Hunt(hunter.id, millis + LONGEST_MS)
        }
        return Prey(prey.stateAt(millis), isCalm = false)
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
        private const val REACH = 400.0

        /** From farther away a rammer first comes closer, and keeps nobody else from the hunt. */
        private const val HUNT_FROM = 60.0
        private const val LONGEST_MS = 15_000L
        private const val CALM_LEAST_MS = 7_000L
        private const val CALM_MOST_MS = 14_000L
    }
}
