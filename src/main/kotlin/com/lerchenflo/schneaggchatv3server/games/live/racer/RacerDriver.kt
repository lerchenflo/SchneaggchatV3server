package com.lerchenflo.schneaggchatv3server.games.live.racer

import com.lerchenflo.schneaggchatv3server.games.live.engine.Presence
import org.bson.types.ObjectId

/** Somebody in the race, as the server knows them. Times in milliseconds since the start of the race. */
class RacerDriver(val id: ObjectId, start: CarState, private val isPaceRising: Boolean, lives: Int?) {
    val hex: String = id.toHexString()
    val presence = Presence()

    /** The last accepted place, at [stateAt]. */
    var state = start
        private set
    var stateAt = 0L
        private set
    var controls = Controls()

    /** Only while the server drives: computer drivers, and people whose phone is silent. */
    var car: RacerCar? = null
        private set

    var lastNumber = 0

    /** When the phone last drove itself. */
    var phoneDroveAt = 0L
    /** Higher after everything the phone did not do itself: what it sent before counts no more. */
    var epoch = 0

    var model = 0
    var paint = 0

    var boostFill = 0.0
    var boostUntil = 0L
    var protectedUntil = 0L
    var hornReadyAt = 0L
    var rams = 0
    var closePasses = 0

    /** Null in a race with a line, where a crash only costs time. */
    var lives = lives
        private set

    var outAt: Long? = null
    var finishedAt: Long? = null
    val isDriving: Boolean get() = outAt == null && finishedAt == null

    /** The smallest gap to every vehicle that is level with the car. */
    private val passing = HashMap<Int, Double>()

    fun stateAt(millis: Long): CarState = ((millis - stateAt).coerceIn(0, LONGEST_GUESS_MS) / 1000.0).let {
        state.copy(x = (state.x + state.sideways * it).coerceIn(-RAIL_X, RAIL_X), place = state.place + state.speed * it)
    }

    /** Meters that don't fit the speed, for clocks that don't agree. They come back slowly: many small steps are no shortcut. */
    class Spare(private val most: Double) {
        private var left = most

        /** False: more than is left. */
        fun use(metres: Double, seconds: Double): Boolean {
            val spare = minOf(most, left + SPARE_PER_SECOND * seconds)
            if (metres > spare) return false
            left = spare - metres.coerceAtLeast(0.0)
            return true
        }
    }

    val spareAhead = Spare(MOST_AHEAD)

    /** Nobody can stand still or drive back, or a race would never end. */
    val spareBehind = Spare(MOST_BEHIND)

    fun moveTo(next: CarState, millis: Long) {
        state = next
        stateAt = millis
    }

    fun takeWheel(millis: Long): RacerCar = car ?: RacerCar(stateAt(millis), millis, isPaceRising).also {
        car = it
        moveTo(it.state, millis)
        epoch++
    }

    /** For somebody whose phone is silent the last life stays: nobody comes back from a tunnel to a lost race. */
    fun loseLife(millis: Long, keepsLast: Boolean) {
        val left = lives ?: return
        lives = (left - 1).coerceAtLeast(if (keepsLast) 1 else 0)
        if (lives == 0) outAt = millis
    }

    fun giveWheelBack() {
        car = null
    }

    /**
     * What happened on the way to [next], from what the phone tells: close passes for the boost, and an oncoming vehicle it drove
     * through. Between two reports the car went straight.
     */
    fun follow(next: CarState, millis: Long, vehicles: Collection<Vehicle>): Vehicle? {
        val from = state
        val steps = ((millis - stateAt) / LOOK_MS).toInt().coerceAtLeast(1)
        for (step in 1..steps) {
            val share = step.toDouble() / steps
            val at = stateAt + ((millis - stateAt) * share).toLong()
            val x = from.x + (next.x - from.x) * share
            val place = from.place + (next.place - from.place) * share
            for (vehicle in vehicles) {
                if (!isLevel(place, vehicle, at)) {
                    passing.remove(vehicle.id)?.let { passed(vehicle, it, next.speed) }
                    continue
                }
                val gap = gapTo(x, vehicle, at)
                passing[vehicle.id] = minOf(gap, passing[vehicle.id] ?: gap)
                if (vehicle.isOncoming && -gap > SURELY_INSIDE) return vehicle
            }
        }
        if (next.x < 0 && next.speed >= CLOSE_PASS_SPEED) fill(WRONG_SIDE_FILL * (millis - stateAt) / 1000.0)
        return null
    }

    private fun passed(vehicle: Vehicle, gap: Double, speed: Double) {
        if (gap !in -PASS_TOLERANCE..CLOSE_PASS_GAP + PASS_TOLERANCE || speed < CLOSE_PASS_SPEED) return
        closePasses++
        fill(if (vehicle.isOncoming) CLOSE_ONCOMING_FILL else CLOSE_PASS_FILL)
    }

    private fun fill(share: Double) {
        if (stateAt >= boostUntil) boostFill = minOf(1.0, boostFill + share)
    }

    fun toFrame(startsAt: Long, millis: Long) = stateAt(millis).let {
        RacerFrame.Driver(
            userId = hex, x = it.x, place = it.place, speed = it.speed, sideways = it.sideways, model = model, paint = paint,
            boostUntil = boostUntil.takeIf { it > millis }?.let { until -> startsAt + until },
            protectedUntil = protectedUntil.takeIf { it > millis }?.let { until -> startsAt + until },
            lives = lives, outAt = outAt?.let { at -> startsAt + at }, finishedAt = finishedAt?.let { at -> startsAt + at }, lastNumber = lastNumber,
        )
    }

    private companion object {
        const val LONGEST_GUESS_MS = 600L
        const val LOOK_MS = 20L
        const val MOST_AHEAD = 6.0

        /** After a lost connection the phone goes on from a place that is as old as the way of the frame took: at full speed up to 16 m. */
        const val MOST_BEHIND = 20.0
        const val SPARE_PER_SECOND = 1.0

        /** The phone and the server don't see quite the same place. */
        const val PASS_TOLERANCE = 0.15
        const val SURELY_INSIDE = 0.9
    }
}
