package com.lerchenflo.schneaggchatv3server.games.live.racer

import kotlin.math.exp

data class CarState(val x: Double, val place: Double, val speed: Double, val sideways: Double)

/** What the driver does. [steer] from -1 (left) to 1 (right). */
data class Controls(val steer: Double = 0.0, val hasGas: Boolean = false, val hasBrake: Boolean = false)

/** What happened while driving on. */
class DriveEvents {
    val hits = mutableListOf<Hit>()
    val closePasses = mutableListOf<ClosePass>()
}

/** One car: the own one on a phone, or one of a computer driver on the server. */
class RacerCar(start: CarState, startAt: Long = 0) {
    var state = start
        private set

    /** [advance] has come this far. */
    var time = startAt
        private set
    var controls = Controls()

    /** 0 to 1. */
    var boostFill = 0.0
        private set
    var boostUntil = 0L
        private set
    var spinUntil = 0L
        private set
    var protectedUntil = 0L
        private set

    /** From rams and scrapes, on top of the steering. */
    private var push = 0.0

    /** The vehicles the car is inside of, and until when that is no new hit. */
    private val touching = HashMap<Int, Long>()

    /** The smallest gap to every vehicle that is level with the car. */
    private val passing = HashMap<Int, Double>()
    private var isAtRail = false

    fun isBoosting(millis: Long): Boolean = millis < boostUntil
    fun isSpinning(millis: Long): Boolean = millis < spinUntil
    fun isProtected(millis: Long): Boolean = millis < protectedUntil

    /** False: not full yet. */
    fun boost(): Boolean {
        if (boostFill < 1) return false
        boostFill = 0.0
        boostUntil = time + BOOST_MS
        return true
    }

    fun pushed(sideways: Double, forward: Double) {
        push += sideways
        state = state.copy(speed = (state.speed + forward).coerceIn(MIN_SPEED, BOOST_SPEED))
    }

    /** Drives on to [until] through the [vehicles]. A HEAD_ON ends it at once. */
    fun advance(until: Long, vehicles: Collection<Vehicle>): DriveEvents {
        val events = DriveEvents()
        while (time < until && events.hits.none { it.kind == HitKind.HEAD_ON }) {
            val millis = minOf(STEP_MS, until - time)
            val before = state
            move(millis / 1000.0)
            time += millis
            meetRail(events)
            for (vehicle in vehicles) meet(vehicle, before, time - millis, events)
        }
        return events
    }

    private fun move(seconds: Double) {
        val isSpinning = isSpinning(time)
        val hasGas = controls.hasGas && !isSpinning
        val speed = speedAfter(state.speed, seconds, hasGas, controls.hasBrake, isBoosting(time))
        val wanted = sidewaysFor(controls.steer, speed) * if (isSpinning) SPIN_CONTROL else 1.0
        val steered = wanted + (state.sideways - push - wanted) * exp(-seconds / STEER_DELAY)
        push *= exp(-seconds / PUSH_FADE)
        val sideways = steered + push
        if (state.x < 0 && speed >= CLOSE_PASS_SPEED) fill(WRONG_SIDE_FILL * seconds)
        state = CarState(state.x + sideways * seconds, state.place + (state.speed + speed) / 2 * seconds, speed, sideways)
    }

    private fun meetRail(events: DriveEvents) {
        val limit = RAIL_X - CAR_WIDTH / 2
        val isOver = state.x > limit || state.x < -limit
        if (isOver) {
            if (!isAtRail) events.hits += Hit(time, HitKind.RAIL, vehicle = null)
            push = 0.0
            val speed = (state.speed - RAIL_BRAKE * STEP_MS / 1000.0).coerceAtLeast(MIN_SPEED)
            state = state.copy(x = state.x.coerceIn(-limit, limit), sideways = 0.0, speed = speed)
        }
        isAtRail = isOver
    }

    private fun meet(vehicle: Vehicle, before: CarState, beforeAt: Long, events: DriveEvents) {
        if (!isLevel(state.place, vehicle, time)) {
            touching -= vehicle.id
            val gap = passing.remove(vehicle.id) ?: return
            if (gap !in 0.0..CLOSE_PASS_GAP || state.speed < CLOSE_PASS_SPEED) return
            events.closePasses += ClosePass(time, vehicle, gap)
            fill(if (vehicle.isOncoming) CLOSE_ONCOMING_FILL else CLOSE_PASS_FILL)
            return
        }
        val gap = gapTo(state.x, vehicle, time)
        passing[vehicle.id] = minOf(gap, passing[vehicle.id] ?: gap)
        if (gap >= 0) {
            touching -= vehicle.id
            return
        }
        if (isProtected(time) && !vehicle.isOncoming) touching[vehicle.id] = protectedUntil + PROTECTED_INSIDE_MS
        val kind = hitKind(state.x, vehicle, time, wasBeside = isLevel(before.place, vehicle, beforeAt))
        val isKnown = time < (touching[vehicle.id] ?: 0)
        if (isKnown && kind != HitKind.HEAD_ON) return
        events.hits += Hit(time, kind, vehicle)
        touching[vehicle.id] = if (kind == HitKind.REAR) time + PROTECTED_MS + PROTECTED_INSIDE_MS else Long.MAX_VALUE
        when (kind) {
            HitKind.REAR -> crash()
            HitKind.SCRAPE -> scrape(vehicle)
            HitKind.HEAD_ON, HitKind.RAIL -> Unit
        }
    }

    private fun crash() {
        state = state.copy(speed = MIN_SPEED)
        boostUntil = time
        spinUntil = time + SPIN_MS
        protectedUntil = time + PROTECTED_MS
    }

    private fun scrape(vehicle: Vehicle) {
        // On top of a ram: a strong one still shoves the car in
        push += sideOf(state.x, vehicle.xAt(time)) * SCRAPE_PUSH
        state = state.copy(speed = maxOf(MIN_SPEED, state.speed * SCRAPE_SPEED))
    }

    private fun fill(share: Double) {
        if (!isBoosting(time)) boostFill = minOf(1.0, boostFill + share)
    }

    companion object {
        /** At the highest speed against an oncoming car about a meter. */
        const val STEP_MS = 10L
        const val SCRAPE_PUSH = 5.0
        const val SCRAPE_SPEED = 0.85
    }
}
