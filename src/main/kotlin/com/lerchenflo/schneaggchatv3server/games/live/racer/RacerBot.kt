package com.lerchenflo.schneaggchatv3server.games.live.racer

import com.lerchenflo.schneaggchatv3server.games.live.engine.chance
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sqrt
import kotlin.random.Random

enum class RacerCharacter {
    /** Stays on the own side. */
    CAREFUL,

    /** Overtakes on the wrong side when nobody comes for long enough, and rams whoever is beside it anyway. */
    RACER,

    /** Goes after somebody and pushes when something is in the way there. */
    RAMMER,
}

/** How good the computer drivers are. [pace]: of what the character drives. [reaction], [mistakes]: times that of [MEDIUM]. [brakesLate]: seconds later. */
enum class RacerBotLevel(val pace: Double, val reaction: Double, val mistakes: Double, val brakesLate: Double) {
    EASY(pace = 0.9, reaction = 1.4, mistakes = 1.6, brakesLate = 0.1),
    MEDIUM(pace = 1.0, reaction = 1.0, mistakes = 1.0, brakesLate = 0.0),
    HARD(pace = 1.0, reaction = 0.7, mistakes = 0.35, brakesLate = -0.2),
}

/**
 * [pace]: the share of its car's top speed that this one dares. [reactionMillis]: between two looks at the road. [mistakes]: chance at every look to change
 * lanes for no reason. [carelessness]: chance at every look not to see the oncoming traffic for a while. [distraction]: chance at every look not to look at
 * the road at all for a while. [brakeSeconds]: before the last moment to brake.
 */
class RacerSkill(
    val character: RacerCharacter, val pace: Double, val reactionMillis: Long, val sight: Double, val mistakes: Double, val carelessness: Double = 0.0,
    val distraction: Double = 0.0, val brakeSeconds: Double = 0.6,
) {
    companion object {
        /** Somebody who plays now and then. */
        val MIDDLING = RacerSkill(RacerCharacter.CAREFUL, pace = 0.88, reactionMillis = 350, sight = 170.0, mistakes = 0.03)

        fun random(character: RacerCharacter, random: Random, level: RacerBotLevel = RacerBotLevel.MEDIUM): RacerSkill {
            val isCareful = character == RacerCharacter.CAREFUL
            return RacerSkill(
                character = character,
                pace = level.pace * if (isCareful) random.nextDouble(0.85, 0.92) else random.nextDouble(0.95, 1.0),
                reactionMillis = (level.reaction * random.nextLong(200, 451)).toLong(),
                sight = random.nextDouble(130.0, 230.0),
                mistakes = level.mistakes * random.nextDouble(0.0, 0.05),
                carelessness = if (isCareful) 0.0 else level.mistakes * random.nextDouble(0.005, 0.03),
                distraction = level.mistakes * random.nextDouble(0.008, 0.025),
                brakeSeconds = random.nextDouble(-0.1, 0.3) - level.brakesLate,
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
private const val BEND_AHEAD_SECONDS = 0.1

/** Of the speed at which a car already drifts to the outside of a bend, this share is steered back too. */
private const val DRIFT_BACK = 0.5

/** How far the wheel has to be turned so that the car stays where it is across its lane, also on the way into a shortcut and back. Nothing does that by itself. */
internal fun wheelForBend(car: CarState, rules: RaceRules, values: CarValues): Double {
    val ahead = car.speed * BEND_AHEAD_SECONDS
    val direction = rules.shortcuts.directionAt(car.place, car.x)
    val turnsAway = rules.shortcuts.directionAt(car.place + ahead, car.x + car.sideways * BEND_AHEAD_SECONDS) - direction
    val outwards = outwardsIn(rules.shortcuts.bendAt(car.place, car.x) + turnsAway / ahead, car.speed)
    val drift = (car.sideways - car.speed * direction).takeIf { it * outwards > 0 } ?: 0.0
    return -(outwards + drift * DRIFT_BACK) / sidewaysFor(1.0, car.speed, values)
}

class RacerBot(private val skill: RacerSkill, private val random: Random, private val values: CarValues, private val rules: RaceRules = RaceRules()) {
    private val lanes = rules.lanes
    private val emergencyLane = RacerJams.emergencyLaneX(lanes)
    private val isPass = rules.road.hairpins.isNotEmpty()
    private val slowJam = RacerJams.fastestInJam(isPass)
    private val bendStep = if (isPass) HAIRPIN_STEP else BEND_STEP

    /** Slower than this it does not get past anybody. */
    private val slow = if (isPass) SLOW_ON_PASS else START_SPEED
    private val underwaySpeed = if (isPass) UNDERWAY_ON_PASS else START_SPEED
    private val topSpeed = values.topSpeed * skill.pace
    /** A vehicle, or another driver as one. */
    private class InTheWay(val vehicle: Vehicle, val length: Double)

    private var isStarted = false
    private var lane = 0
    private var looksAt = 0L
    private var brakes = false

    /** Right behind somebody who is not faster. */
    private var isClose = false
    private var blindUntil = 0L
    private var distractedUntil = 0L
    private var slidesSince: Long? = null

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
            look(millis, car, vehicles.map { InTheWay(it, it.lengthAt(millis)) } + others.map { InTheWay(asVehicle(it.state, millis), it.length) }, hunted?.state)
        }
        if (car.isSliding) return catch(millis, car)
        slidesSince = null
        if (!car.isOnRoad(lanes)) return alongShortcut(car)
        if (millis < distractedUntil) {
            val straightOn = Controls(hasGas = car.speed < topSpeed)
            // Nobody overlooks a hairpin, only how close it is
            return withBend(car, if (isPass) slowerForBends(car, straightOn, brake = LATE_BEND_BRAKE) else straightOn)
        }
        val beside = hunted ?: mayRam.takeIf { skill.character == RacerCharacter.RACER }?.minByOrNull { abs(it.state.place - car.place) }
        if (beside != null && millis >= ramsUntil) wantRam(millis, car, beside, vehicles)
        return withBend(car, slowerForBends(car, wantedControls(millis, car, vehicles, others, prey)))
    }

    private fun wantedControls(millis: Long, car: CarState, vehicles: Collection<Vehicle>, others: List<CarOnRoad>, prey: Prey?): Controls {
        throughJam(millis, car, vehicles, others)?.let { return it }
        val wanted = prey?.let { speedBeside(car, it) } ?: topSpeed
        val isTooFast = prey != null && car.speed > wanted + CATCH_UP_ROOM
        if (millis < ramsUntil) return Controls(ramSide, hasGas = car.speed < wanted, hasBrake = isTooFast)
        // With a single lane everybody who makes room goes to the shoulder, a jam on the other side too: this is the way past
        val middle = when {
            lanes > 1 -> laneX(0) + lane * LANE_WIDTH
            lane == WRONG_SIDE -> -emergencyLane
            else -> emergencyLane
        }
        val steer = ((middle - car.x) / STEER_ROOM).coerceIn(-1.0, 1.0)
        return Controls(steer, hasGas = !brakes && !isClose && car.speed < wanted, hasBrake = brakes || isTooFast)
    }

    /** Slow enough for every bend that it can't wait to brake for. */
    private fun slowerForBends(car: CarState, controls: Controls, brake: Double = BEND_BRAKE): Controls {
        val farthest = (car.speed * car.speed / (2 * brake)).toInt()
        val isTooFast = (0..farthest step bendStep).any { metres ->
            val speed = sqrt((car.speed * car.speed - 2 * brake * metres).coerceAtLeast(0.0))
            abs(outwardsIn(rules.road.bendAt(car.place + metres), speed)) > sidewaysFor(BEND_STEER, speed, values)
        }
        return if (isTooFast) controls.copy(hasGas = false, hasBrake = true) else controls
    }

    /** Turns the wheel as far as the bend needs it, on top of everything else. */
    private fun withBend(car: CarState, controls: Controls): Controls =
        controls.copy(steer = (controls.steer + wheelForBend(car, rules, values)).coerceIn(-1.0, 1.0))

    /** Takes none by itself, but may get the wheel of somebody who is on one: in the middle and slowly, whatever is in the way. */
    private fun alongShortcut(car: CarState): Controls {
        val shortcut = rules.shortcuts.at(car.place)
        val middle = if (shortcut == null || shortcut.isOnWay(car.place, car.x)) rules.shortcuts.roomAt(car.place, car.x).let { (it.left + it.right) / 2 }
        else shortcut.side * (shortcut.outerEdgeAt(car.place) - ENTRY_WIDTH / 2)
        val steer = ((middle - car.x) / STEER_ROOM).coerceIn(-1.0, 1.0)
        return withBend(car, Controls(steer, hasGas = car.speed < SHORTCUT_SPEED))
    }

    /** Steers against the slide as soon as the driver has understood it. */
    private fun catch(millis: Long, car: CarState): Controls {
        val since = slidesSince ?: millis.also { slidesSince = it }
        return Controls(steer = if (millis - since < skill.reactionMillis) 0.0 else -sideOf(car.turn, 0.0))
    }

    /** Along the emergency lane, slower than on a free road. Null: there is no jam ahead, or no way into the emergency lane. */
    private fun throughJam(millis: Long, car: CarState, vehicles: Collection<Vehicle>, others: List<CarOnRoad>): Controls? {
        val queue = vehicles.filter { !it.isOncoming && it.isQueued && (lanes > 1 || it.speed < slowJam) && it.placeAt(millis) > car.place - JAM_BESIDE }
        val next = queue.minOfOrNull { it.placeAt(millis) - car.place }?.takeIf { it < JAM_SIGHT } ?: return null
        if (car.x < CAR_WIDTH / 2 && next < JAM_BESIDE) return null
        val off = emergencyLane - car.x
        val isLinedUp = abs(off) < JAM_LINED_UP
        val wayAhead = vehicles.filter { it.placeAt(millis) > car.place && overlap(it.xAt(millis) - emergencyLane, CAR_WIDTH, it.widthAt(millis)) > 0 }
            .map { it.placeAt(millis) - it.lengthAt(millis) / 2 to it.velocityAt(millis) } +
            others.filter { it.state.place > car.place && overlap(it.state.x - emergencyLane, CAR_WIDTH, CAR_WIDTH) > 0 }.map { it.state.place - it.length / 2 to it.state.speed }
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
        if (random.chance(skill.distraction)) distractedUntil = millis + random.nextLong(DISTRACTED_LEAST_MS, DISTRACTED_MOST_MS)
        if (millis < distractedUntil) return
        if (random.chance(skill.carelessness)) blindUntil = millis + random.nextLong(BLIND_LEAST_MS, BLIND_MOST_MS)
        // Whoever is as slow as the one in front would never want to get past
        val underway = car.copy(speed = maxOf(car.speed, underwaySpeed))
        val seconds = (WRONG_SIDE until lanes).associateWith { secondsFree(it, millis, underway, inTheWay) }
        fun free(lane: Int) = seconds.getValue(lane)
        fun freeNow(lane: Int) = secondsFree(lane, millis, car, inTheWay)
        val own = laneOf(car.x)
        val isOwnSideFull = (0 until lanes).all { free(it) < CALM_SECONDS }
        val dares = own == WRONG_SIDE || !isHairpinNear(car) && (skill.character != RacerCharacter.CAREFUL || lanes == 1) && isOwnSideFull
        val reachable = seconds.keys.filter { to ->
            (to != WRONG_SIDE || dares && (lanes > 1 || own == WRONG_SIDE || free(to) > secondsToPass(millis, car, inTheWay))) && (minOf(own, to)..maxOf(own, to)).all { it == own || isFreeBeside(it, millis, car, inTheWay) }
        }
        val preyLane = prey?.let { laneOf(it.x) }
        fun worth(lane: Int): Double {
            val hunt = if (preyLane != null && lane >= 0 && abs(lane - preyLane) == 1 && free(lane) > HUNT_SECONDS) HUNT_BONUS else 0.0
            return free(lane) + hunt - abs(lane - own) * LANE_COST - if (lane == WRONG_SIDE) WRONG_SIDE_COST else 0.0
        }
        if (free(lane) < CALM_SECONDS || lane !in reachable || lane == WRONG_SIDE || prey != null) lane = reachable.maxByOrNull(::worth) ?: own
        if (random.chance(skill.mistakes)) lane = reachable.filter { it >= 0 }.randomOrNull(random) ?: lane
        // As slow as the others around it, it falls back behind whoever is between it and a better lane
        val best = seconds.keys.filter { it >= 0 || dares && lanes > 1 }.maxBy(::worth)
        val fallsBack = prey == null && car.speed < slow && best !in reachable && worth(best) > worth(own) + WORTH_FALLING_BACK
        isHeldUp = own != WRONG_SIDE && free(own) < FLASH_SECONDS
        // With a single lane it is as slow as the others after braking, and would never get past them
        brakes = fallsBack || !(lanes == 1 && own == WRONG_SIDE) && minOf(freeNow(own), freeNow(lane).coerceAtLeast(if (lane == own) 0.0 else CHANGE_SECONDS)) < skill.brakeSeconds
        isClose = roomAhead(own, millis, car, inTheWay) < KEPT_GAP
    }

    private fun isHairpinNear(car: CarState): Boolean = rules.road.hairpins.any { it.to > car.place && it.from < car.place + ROOM_BEFORE_HAIRPIN }

    /** Along the next one in the only lane and back in front of it. */
    private fun secondsToPass(millis: Long, car: CarState, inTheWay: List<InTheWay>): Double {
        val next = inTheWay.filter { !it.vehicle.isHeadOn && 0 in it.vehicle.roadLanes(millis) && it.vehicle.placeAt(millis) > car.place }.minByOrNull { it.vehicle.placeAt(millis) } ?: return 0.0
        val way = next.vehicle.placeAt(millis) - car.place + (values.length + next.length) / 2 + BESIDE_ROOM
        val faster = car.speed - next.vehicle.velocityAt(millis)
        val seconds = (sqrt((faster * faster + 2 * PASSING_FORCE * way).coerceAtLeast(0.0)) - faster) / PASSING_FORCE
        // Whoever comes towards it is closer by then than at the speed of now
        return seconds * PASSING_RESERVE + CHANGE_SECONDS
    }

    /** Until the car has to brake for something in this lane, or has to be out of the way of somebody oncoming. */
    private fun secondsFree(lane: Int, millis: Long, car: CarState, inTheWay: List<InTheWay>): Double = inTheWay.mapNotNull {
        val room = it.vehicle.placeAt(millis) - car.place - (values.length + it.length) / 2
        val closing = car.speed - it.vehicle.velocityAt(millis)
        when {
            lane !in it.vehicle.roadLanes(millis) || room < -values.length || closing <= 0 -> null
            it.vehicle.isHeadOn -> if (millis < blindUntil) null else room / closing - ONCOMING_RESERVE
            room < skill.sight -> room / closing - closing / (2 * BRAKE_FORCE)
            else -> null
        }
    }.minOrNull() ?: FREE_SECONDS

    private fun roomAhead(lane: Int, millis: Long, car: CarState, inTheWay: List<InTheWay>): Double = inTheWay
        .filter { lane in it.vehicle.roadLanes(millis) && it.vehicle.placeAt(millis) > car.place && it.vehicle.velocityAt(millis) < car.speed + CLOSE_FASTER }
        .minOfOrNull { it.vehicle.placeAt(millis) - car.place - (values.length + it.length) / 2 } ?: Double.MAX_VALUE

    /** Also of somebody who comes up from behind. */
    private fun isFreeBeside(lane: Int, millis: Long, car: CarState, inTheWay: List<InTheWay>): Boolean = inTheWay.none {
        val ahead = it.vehicle.placeAt(millis) - car.place
        val closing = (car.speed - it.vehicle.velocityAt(millis)) * if (ahead < 0 && !it.vehicle.isHeadOn) -1 else 1
        lane in it.vehicle.roadLanes(millis) && abs(ahead) - (values.length + it.length) / 2 < maxOf(BESIDE_ROOM, closing * CHANGE_SECONDS)
    }

    private fun Vehicle.roadLanes(millis: Long): List<Int> = when {
        lanes == 1 && isQueued && (aside?.metresAt(millis) ?: 0.0) > OUT_OF_THE_WAY -> emptyList()
        slide == null -> lanesFrom(millis).map { if (isOncoming) WRONG_SIDE - it else it }
        else -> (WRONG_SIDE until lanes).filter { overlap(laneX(0) + it * LANE_WIDTH - xAt(millis), CAR_WIDTH, widthAt(millis)) > 0 }
    }

    private fun laneOf(x: Double): Int = floor(x / LANE_WIDTH).toInt().coerceIn(WRONG_SIDE, lanes - 1)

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
            overlap(it.xAt(millis) - shovedTo, CAR_WIDTH, it.widthAt(millis)) > 0 && room > 0 && room / maxOf(1.0, prey.speed - it.velocityAt(millis)) < DANGER_SECONDS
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
        const val DISTRACTED_LEAST_MS = 800L
        const val DISTRACTED_MOST_MS = 2_000L

        /** In meters, and how hard it means to brake for a bend. */
        const val BEND_STEP = 15
        const val HAIRPIN_STEP = 3
        const val BEND_BRAKE = 9.0
        const val LATE_BEND_BRAKE = 11.5

        const val SLOW_ON_PASS = 30 * KMH
        const val UNDERWAY_ON_PASS = 60 * KMH

        /** Of straight road, to get past somebody on the wrong side and back. */
        const val ROOM_BEFORE_HAIRPIN = 110.0

        /** Of the wheel at most for a bend, the rest is for the lanes. */
        const val BEND_STEER = 0.7
        const val SHORTCUT_SPEED = 90 * KMH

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

        /** With a single lane. */
        const val OUT_OF_THE_WAY = 1.0
        const val PASSING_FORCE = 5.0
        const val PASSING_RESERVE = 1.25
        const val LANE_COST = 0.4
        const val CALM_SECONDS = 1.9
        const val CHANGE_SECONDS = 0.7
        const val KEPT_GAP = 6.0
        const val WORTH_FALLING_BACK = 2.0
        const val CLOSE_FASTER = 1.0
        const val FREE_SECONDS = 12.0
        const val BESIDE_ROOM = 3.0
    }
}
