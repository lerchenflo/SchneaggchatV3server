package com.lerchenflo.schneaggchatv3server.games.live.racer

import com.lerchenflo.schneaggchatv3server.games.live.engine.chance
import kotlin.math.abs
import kotlin.random.Random

/** [topSpeed]: more this one doesn't dare. [reactionMillis]: between two looks at the road. */
class RacerSkill(val topSpeed: Double, val reactionMillis: Long, val sight: Double, val mistakes: Double) {
    companion object {
        /** Somebody who plays now and then. */
        val MIDDLING = RacerSkill(topSpeed = 200 * KMH, reactionMillis = 350, sight = 170.0, mistakes = 0.03)

        fun random(random: Random) = RacerSkill(
            topSpeed = random.nextInt(160, 231) * KMH, reactionMillis = random.nextLong(200, 451), sight = random.nextDouble(130.0, 230.0), mistakes = random.nextDouble(0.0, 0.05),
        )
    }
}

/** A computer driver: stays on the own side, looks for the lane with the most room and goes around the other drivers. */
class RacerBot(private val skill: RacerSkill, private val random: Random) {
    private var lane = -1
    private var looksAt = 0L
    private var brakes = false

    fun decide(millis: Long, car: CarState, vehicles: Collection<Vehicle>, others: List<CarState> = emptyList()): Controls {
        if (lane < 0) lane = laneOf(car.x)
        if (millis >= looksAt) {
            looksAt = millis + (skill.reactionMillis * random.nextDouble(0.7, 1.5)).toLong()
            look(millis, car, vehicles + others.filter { it.x > 0 }.map { asVehicle(it, millis) })
        }
        val steer = ((laneX(lane) - car.x) / STEER_ROOM).coerceIn(-1.0, 1.0)
        return Controls(steer, hasGas = !brakes && car.speed < skill.topSpeed, hasBrake = brakes)
    }

    private fun asVehicle(other: CarState, millis: Long) =
        Vehicle(id = -1, VehicleKind.SMALL_CAR, isOncoming = false, laneOf(other.x), millis, other.place, other.speed, change = null, look = 0)

    private fun look(millis: Long, car: CarState, vehicles: Collection<Vehicle>) {
        val seconds = (0 until LANES_PER_SIDE).map { secondsFree(it, millis, car, vehicles) }
        val own = laneOf(car.x)
        val reachable = (0 until LANES_PER_SIDE).filter { to -> (minOf(own, to)..maxOf(own, to)).all { it == own || isFreeBeside(it, millis, car, vehicles) } }
        val best = reachable.maxBy { seconds[it] - abs(it - own) * LANE_COST }
        if (seconds[lane] < CALM_SECONDS || lane !in reachable) lane = best
        if (random.chance(skill.mistakes)) lane = reachable.random(random)
        brakes = minOf(seconds[own], seconds[lane].coerceAtLeast(if (lane == own) 0.0 else CHANGE_SECONDS)) < BRAKE_SECONDS
    }

    /** Until the car has to brake for something in this lane. */
    private fun secondsFree(lane: Int, millis: Long, car: CarState, vehicles: Collection<Vehicle>): Double = vehicles.mapNotNull {
        val room = it.placeAt(millis) - car.place - (CAR_LENGTH + it.kind.length) / 2
        val isAhead = room > -CAR_LENGTH && room < skill.sight
        if (it.isOncoming || lane !in it.lanesFrom(millis) || !isAhead || car.speed <= it.speed) null else (car.speed - it.speed).let { faster -> room / faster - faster / (2 * BRAKE_FORCE) }
    }.minOrNull() ?: FREE_SECONDS

    private fun isFreeBeside(lane: Int, millis: Long, car: CarState, vehicles: Collection<Vehicle>): Boolean = vehicles.none {
        val room = abs(it.placeAt(millis) - car.place) - (CAR_LENGTH + it.kind.length) / 2
        !it.isOncoming && lane in it.lanesFrom(millis) && room < maxOf(BESIDE_ROOM, (car.speed - it.speed) * CHANGE_SECONDS)
    }

    private fun laneOf(x: Double): Int = (x / LANE_WIDTH).toInt().coerceIn(0, LANES_PER_SIDE - 1)

    private companion object {
        const val STEER_ROOM = 1.6
        const val LANE_COST = 0.4
        const val CALM_SECONDS = 1.9
        const val BRAKE_SECONDS = 0.6
        const val CHANGE_SECONDS = 0.7
        const val FREE_SECONDS = 12.0
        const val BESIDE_ROOM = 3.0
    }
}
