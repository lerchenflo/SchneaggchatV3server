package com.lerchenflo.schneaggchatv3server.games.live.racer

import com.lerchenflo.schneaggchatv3server.games.live.engine.chance
import kotlin.math.abs
import kotlin.math.floor
import kotlin.random.Random

enum class RacerCharacter {
    /** Stays on the own side. */
    CAREFUL,

    /** Overtakes on the wrong side when nobody comes for long enough, and rams whoever is beside it anyway. */
    RACER,

    /** Goes after somebody and pushes when something is in the way there. */
    RAMMER,
}

/**
 * [pace]: the share of its car's top speed that this one dares. [reactionMillis]: between two looks at the road. [mistakes]: chance at every look to change
 * lanes for no reason. [carelessness]: chance at every look not to see the oncoming traffic for a while.
 */
class RacerSkill(
    val character: RacerCharacter, val pace: Double, val reactionMillis: Long, val sight: Double, val mistakes: Double, val carelessness: Double = 0.0,
) {
    companion object {
        /** Somebody who plays now and then. */
        val MIDDLING = RacerSkill(RacerCharacter.CAREFUL, pace = 0.88, reactionMillis = 350, sight = 170.0, mistakes = 0.03)

        fun random(character: RacerCharacter, random: Random): RacerSkill {
            val isCareful = character == RacerCharacter.CAREFUL
            return RacerSkill(
                character = character,
                pace = if (isCareful) random.nextDouble(0.85, 0.92) else random.nextDouble(0.95, 1.0),
                reactionMillis = random.nextLong(200, 451),
                sight = random.nextDouble(130.0, 230.0),
                mistakes = random.nextDouble(0.0, 0.05),
                carelessness = if (isCareful) 0.0 else random.nextDouble(0.005, 0.03),
            )
        }
    }
}

/** Whom a rammer is after. [isCalm]: it only stays close behind for now. */
class Prey(val car: CarOnRoad, val isCalm: Boolean)

/**
 * A computer driver: looks for the lane with the most room and goes around the other drivers. Lanes as in a [Vehicle], and
 * [WRONG_SIDE] is the one next to the middle on the other side.
 */
class RacerBot(private val skill: RacerSkill, private val random: Random, private val values: CarValues) {
    private val topSpeed = values.topSpeed * skill.pace
    /** A vehicle, or another driver as one. */
    private class InTheWay(val vehicle: Vehicle, val length: Double)

    private var isStarted = false
    private var lane = 0
    private var looksAt = 0L
    private var brakes = false
    private var blindUntil = 0L

    private var ramsUntil = 0L
    private var ramSide = 0.0

    val isRammer: Boolean get() = skill.character == RacerCharacter.RAMMER

    /** Somebody slower is in the own lane, close enough to flash at. */
    var isHeldUp = false
        private set

    fun decide(millis: Long, car: CarState, vehicles: Collection<Vehicle>, others: List<CarOnRoad> = emptyList(), prey: Prey? = null, mayRam: List<CarOnRoad> = emptyList()): Controls {
        val hunted = prey?.takeUnless { it.isCalm }?.car
        if (!isStarted) lane = laneOf(car.x)
        isStarted = true
        if (millis >= looksAt) {
            looksAt = millis + (skill.reactionMillis * random.nextDouble(0.7, 1.5)).toLong()
            look(millis, car, vehicles.map { InTheWay(it, it.kind.length) } + others.map { InTheWay(asVehicle(it.state, millis), it.length) }, hunted?.state)
        }
        val beside = hunted ?: mayRam.takeIf { skill.character == RacerCharacter.RACER }?.minByOrNull { abs(it.state.place - car.place) }
        if (beside != null && millis >= ramsUntil) wantRam(millis, car, beside, vehicles)
        throughJam(millis, car, vehicles, others)?.let { return it }
        val wanted = prey?.let { speedBeside(car, it) } ?: topSpeed
        val isTooFast = prey != null && car.speed > wanted + CATCH_UP_ROOM
        if (millis < ramsUntil) return Controls(ramSide, hasGas = car.speed < wanted, hasBrake = isTooFast)
        val steer = ((laneX(0) + lane * LANE_WIDTH - car.x) / STEER_ROOM).coerceIn(-1.0, 1.0)
        return Controls(steer, hasGas = !brakes && car.speed < wanted, hasBrake = brakes || isTooFast)
    }

    /** Along the emergency lane, slower than on a free road. Null: there is no jam ahead, or no way into the emergency lane. */
    private fun throughJam(millis: Long, car: CarState, vehicles: Collection<Vehicle>, others: List<CarOnRoad>): Controls? {
        val queue = vehicles.filter { !it.isOncoming && it.isQueued && it.placeAt(millis) > car.place - JAM_BESIDE }
        val next = queue.minOfOrNull { it.placeAt(millis) - car.place }?.takeIf { it < JAM_SIGHT } ?: return null
        if (car.x < CAR_WIDTH / 2 && next < JAM_BESIDE) return null
        val off = RacerJams.EMERGENCY_LANE_X - car.x
        val isLinedUp = abs(off) < JAM_LINED_UP
        val wayAhead = vehicles.filter { it.placeAt(millis) > car.place && overlap(it.xAt(millis) - RacerJams.EMERGENCY_LANE_X, CAR_WIDTH, it.kind.width) > 0 }
            .map { it.placeAt(millis) - it.kind.length / 2 to it.velocity } +
            others.filter { it.state.place > car.place && overlap(it.state.x - RacerJams.EMERGENCY_LANE_X, CAR_WIDTH, CAR_WIDTH) > 0 }.map { it.state.place - it.length / 2 to it.state.speed }
        val isBlocked = wayAhead.any { (place, speed) ->
            val closing = (car.speed - speed).coerceAtLeast(0.0)
            place - car.place - values.length / 2 < closing * closing / (2 * BRAKE_FORCE) + closing * CHANGE_SECONDS + BESIDE_ROOM
        }
        val hasToWait = !isLinedUp && next < car.speed * JAM_SECONDS
        lane = 0
        return Controls((off / STEER_ROOM).coerceIn(-1.0, 1.0), hasGas = !isBlocked && !hasToWait && car.speed < topSpeed * JAM_PACE, hasBrake = isBlocked || hasToWait)
    }

    private fun speedBeside(car: CarState, prey: Prey): Double {
        val other = prey.car.state
        val place = if (prey.isCalm) other.place - CALM_BEHIND else other.place
        return other.speed + ((place - car.place) * CATCH_UP).coerceIn(-MOST_SLOWER, MOST_FASTER)
    }

    private fun asVehicle(other: CarState, millis: Long) =
        Vehicle(id = -1, VehicleKind.SMALL_CAR, isOncoming = false, laneOf(other.x), millis, other.place, other.speed, change = null, look = 0)

    // ── Lanes ──

    private fun look(millis: Long, car: CarState, inTheWay: List<InTheWay>, prey: CarState?) {
        if (random.chance(skill.carelessness)) blindUntil = millis + random.nextLong(BLIND_LEAST_MS, BLIND_MOST_MS)
        val seconds = (WRONG_SIDE until LANES_PER_SIDE).associateWith { secondsFree(it, millis, car, inTheWay) }
        fun free(lane: Int) = seconds.getValue(lane)
        val own = laneOf(car.x)
        val isOwnSideFull = (0 until LANES_PER_SIDE).all { free(it) < CALM_SECONDS }
        val dares = own == WRONG_SIDE || skill.character != RacerCharacter.CAREFUL && isOwnSideFull
        val reachable = seconds.keys.filter { to ->
            (to != WRONG_SIDE || dares) && (minOf(own, to)..maxOf(own, to)).all { it == own || isFreeBeside(it, millis, car, inTheWay) }
        }
        val preyLane = prey?.let { laneOf(it.x) }
        fun worth(lane: Int): Double {
            val hunt = if (preyLane != null && lane >= 0 && abs(lane - preyLane) == 1 && free(lane) > HUNT_SECONDS) HUNT_BONUS else 0.0
            return free(lane) + hunt - abs(lane - own) * LANE_COST - if (lane == WRONG_SIDE) WRONG_SIDE_COST else 0.0
        }
        if (free(lane) < CALM_SECONDS || lane !in reachable || lane == WRONG_SIDE || prey != null) lane = reachable.maxByOrNull(::worth) ?: own
        if (random.chance(skill.mistakes)) lane = reachable.filter { it >= 0 }.randomOrNull(random) ?: lane
        isHeldUp = own != WRONG_SIDE && free(own) < FLASH_SECONDS
        brakes = minOf(free(own), free(lane).coerceAtLeast(if (lane == own) 0.0 else CHANGE_SECONDS)) < BRAKE_SECONDS
    }

    /** Until the car has to brake for something in this lane, or has to be out of the way of somebody oncoming. */
    private fun secondsFree(lane: Int, millis: Long, car: CarState, inTheWay: List<InTheWay>): Double = inTheWay.mapNotNull {
        val room = it.vehicle.placeAt(millis) - car.place - (values.length + it.length) / 2
        val closing = car.speed - it.vehicle.velocity
        when {
            lane !in it.vehicle.roadLanes(millis) || room < -values.length || closing <= 0 -> null
            it.vehicle.isOncoming -> if (millis < blindUntil) null else room / closing - ONCOMING_RESERVE
            room < skill.sight -> room / closing - closing / (2 * BRAKE_FORCE)
            else -> null
        }
    }.minOrNull() ?: FREE_SECONDS

    private fun isFreeBeside(lane: Int, millis: Long, car: CarState, inTheWay: List<InTheWay>): Boolean = inTheWay.none {
        val room = abs(it.vehicle.placeAt(millis) - car.place) - (values.length + it.length) / 2
        lane in it.vehicle.roadLanes(millis) && room < maxOf(BESIDE_ROOM, (car.speed - it.vehicle.velocity) * CHANGE_SECONDS)
    }

    private fun Vehicle.roadLanes(millis: Long): List<Int> = lanesFrom(millis).map { if (isOncoming) WRONG_SIDE - it else it }

    private fun laneOf(x: Double): Int = floor(x / LANE_WIDTH).toInt().coerceIn(WRONG_SIDE, LANES_PER_SIDE - 1)

    // ── Ramming ──

    /** Level with the prey in the next lane, and something comes on its other side. Without that only now and then, just to push. */
    private fun wantRam(millis: Long, car: CarState, other: CarOnRoad, vehicles: Collection<Vehicle>) {
        val prey = other.state
        val isLevel = abs(car.place - prey.place) < (values.length + other.length) / 2 * 0.7
        val gap = abs(car.x - prey.x) - CAR_WIDTH
        if (!isLevel || gap !in 0.0..LANE_WIDTH) return
        val side = sideOf(prey.x, car.x)
        val shovedTo = prey.x + side * LANE_WIDTH * 0.8
        val isDangerous = vehicles.any {
            val room = it.placeAt(millis) - prey.place
            overlap(it.xAt(millis) - shovedTo, CAR_WIDTH, it.kind.width) > 0 && room > 0 && room / maxOf(1.0, prey.speed - it.velocity) < DANGER_SECONDS
        }
        if (!isDangerous && !random.chance(HARMLESS_PUSH)) return
        ramSide = side
        ramsUntil = millis + RAM_MS
    }

    private companion object {
        const val WRONG_SIDE = -1
        const val WRONG_SIDE_COST = 1.0

        /** To get back to the own side in time. */
        const val ONCOMING_RESERVE = 1.6
        const val BLIND_LEAST_MS = 800L
        const val BLIND_MOST_MS = 2_200L

        const val FLASH_SECONDS = 4.0
        const val HUNT_SECONDS = 0.8
        const val HUNT_BONUS = 9.0

        /** Meters per second faster for every meter the prey is ahead. */
        const val CATCH_UP = 0.6
        const val CALM_BEHIND = 15.0
        const val MOST_FASTER = 30.0
        const val MOST_SLOWER = 20.0
        const val CATCH_UP_ROOM = 2.0
        const val DANGER_SECONDS = 4.0

        /** At every tick beside the prey. */
        const val HARMLESS_PUSH = 0.08
        const val RAM_MS = 700L

        const val JAM_SIGHT = 190.0
        const val JAM_BESIDE = 9.0
        const val JAM_LINED_UP = 0.5
        const val JAM_SECONDS = 1.5
        const val JAM_PACE = 0.8

        const val STEER_ROOM = 1.6
        const val LANE_COST = 0.4
        const val CALM_SECONDS = 1.9
        const val BRAKE_SECONDS = 0.6
        const val CHANGE_SECONDS = 0.7
        const val FREE_SECONDS = 12.0
        const val BESIDE_ROOM = 3.0
    }
}
