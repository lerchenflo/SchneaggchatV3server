package com.lerchenflo.schneaggchatv3server.games.live.racer

import com.lerchenflo.schneaggchatv3server.games.live.engine.Presence
import org.bson.types.ObjectId

/** A driver's car as everybody else on the road sees it. */
class CarOnRoad(val state: CarState, val length: Double)

/** Somebody in the race, as the server knows them. Times in milliseconds since the start of the race. */
class RacerDriver(val id: ObjectId, start: CarState, private val rules: RaceRules) {
    val hex: String = id.toHexString()
    val presence = Presence()

    /** Keeps the place that was asked for last, so every driver has an own one. */
    private val course by lazy { RacerCourse(rules.road, rules.shortcuts.all) }

    /**
     * How far along the road the driver counts for the ranking, the finish, the chasing line and the traffic: their place. Only without rails the nearest place of the
     * road can jump, to another leg of a hairpin, and then this follows as fast as the car could drive at most.
     */
    var progress = start.place
        private set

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

    /** The phone knows where it is since this one. Told again it would jump back to where it was when its old frames came in. */
    var toldEpoch = 0

    private var snapshotPlace = 0.0
    private var snapshotAt: Long? = null

    var model = 0
    var paint = 0
    val values: CarValues get() = carOf(model)

    /** Changes of the car in a free ride. */
    val dresses = PerSecond()

    /** The top speed of the car before the last change, and when that was. */
    var formerTopSpeed = 0.0
        private set
    var changedCarAt = -RacerMatch.AFTER_CAR_CHANGE_MS
        private set

    /**
     * Another car at [millis], in the middle of the ride. The speed of the old one still counts for a while, with its boost, and after several changes the
     * highest one.
     * Keywords: change, car, model, vehicle, free ride, speed
     */
    fun changeCar(model: Int, paint: Int, millis: Long) {
        val own = if (millis < boostUntil + RacerMatch.AFTER_BOOST_MS) values.boostSpeed else values.topSpeed
        formerTopSpeed = if (millis < changedCarAt + RacerMatch.AFTER_CAR_CHANGE_MS) maxOf(own, formerTopSpeed) else own
        changedCarAt = millis
        this.model = model
        this.paint = paint
    }

    var boostFill = 0.0
    var boostUntil = 0L

    /** What the phone may have added to [boostFill] while the server did not hear from it. Counts until [missedFillUntil]. */
    private var missedFill = 0.0
    private var missedFillUntil = 0L

    /**
     * The phone is there again at [millis], after so many seconds of [silence]: its boost may be fuller than the server knows.
     * Keywords: boost, fill, connection, lost, back, silence
     */
    fun missedReports(silence: Double, millis: Long) {
        missedFill = MOST_FILL_PER_SECOND * silence
        missedFillUntil = millis + MISSED_FILL_COUNTS_MS
    }

    /**
     * Uses the boost up when it is full, or may be after a lost connection. False: it is not.
     * Keywords: boost, full, use, start, ready
     */
    fun useBoost(millis: Long): Boolean {
        val fill = boostFill + if (millis < missedFillUntil) missedFill else 0.0
        if (fill < ENOUGH_BOOST) return false
        boostFill = 0.0
        missedFill = 0.0
        boostUntil = millis + BOOST_MS
        return true
    }
    var protectedUntil = 0L
    /** Only for a car the server drives. */
    var hornReadyAt = 0L
    var nextCorrectionLogAt = 0L
    val hornPlan = ArrayDeque<Pair<Long, Boolean>>()

    /** Told to the others, and not that it is over. */
    var isHornOn = false
    val horns = PerSecond()
    val blinks = PerSecond()

    /** Only what the driver switched on. That a phone blinks by itself at a lane change needs no server. */
    var blinker = Blinker.OFF
    var rams = 0
    var closePasses = 0

    private var damage = 0

    /** In the points of the own car. Without any the driver is out. */
    val health: Int get() = (values.health - damage).coerceAtLeast(0)
    var railHitAgainAt = 0L

    /** Before that nobody can make the car slide again. */
    var turnedAgainAt = 0L

    var outAt: Long? = null
    var finishedAt: Long? = null
    val isDriving: Boolean get() = outAt == null && finishedAt == null

    /** Oncoming ones the car has hit already without being out. */
    val grazed = HashSet<Int>()

    /** Trees and logs on shortcuts, each counts once. Not those of the land. */
    val struck = HashSet<Int>()

    /** The smallest gap to every vehicle that is level with the car. */
    private val passing = HashMap<Int, Double>()

    /**
     * Where the car is at this moment, guessed from its last report and never beyond the rails.
     * Keywords: guess, extrapolate, place, state, now, millis
     */
    fun stateAt(millis: Long): CarState = guess(state, (millis - stateAt).coerceIn(0, RacerMatch.SILENT_MS)).let {
        val room = rules.shortcuts.roomAt(it.place, it.x)
        it.copy(x = it.x.coerceIn(room.left, room.right))
    }

    /**
     * Straight on, and the nose turns on as it did. After [LONGEST_GUESS_MS] that would be into the rail in every bend: then along the road, and on the land
     * it stays.
     * Keywords: guess, extrapolate, straight, turn, state, millis, road, stall
     */
    private fun guess(from: CarState, millis: Long): CarState =
        generateSequence(millis) { it - GUESS_STEP_MS }.takeWhile { it > 0 }.fold(from) { before, left ->
            val seconds = minOf(left, GUESS_STEP_MS) / 1000.0
            if (millis - left >= LONGEST_GUESS_MS) return@fold if (isOnLand(before)) before else before.copy(sideways = 0.0).straightOn(seconds, rules.shortcuts).copy(turn = before.turn)
            val next = if (isOnLand(before)) before.straightOnMap(seconds, course, rules.shortcuts) else before.straightOn(seconds, rules.shortcuts)
            next.let { it.copy(turn = wrapped(it.turn + it.turnSpeed * seconds)) }
        }

    /**
     * As [progress], at [millis].
     * Keywords: progress, ranking, finish, line, counted, place
     */
    fun progressAt(millis: Long): Double = countedAt(stateAt(millis), millis)

    private fun countedAt(next: CarState, millis: Long): Double {
        if (rules.hasRails) return next.place
        val most = mostDrivenTo(next, millis)
        return progress + (next.place - progress).coerceIn(-most, most)
    }

    /**
     * So many meters of the road the car can have driven at most from its last place to [next] at [millis].
     * Keywords: most, meters, driven, limit, step, jump, gain
     */
    private fun mostDrivenTo(next: CarState, millis: Long): Double {
        // On a way more than a meter of the road passes in a meter
        val gain = maxOf(1.0, rules.shortcuts.gainAt(state.place, state.x), rules.shortcuts.gainAt(next.place, next.x))
        return values.boostSpeed * gain * (millis - stateAt).coerceAtLeast(0) / 1000.0 + COUNTS_AT_ONCE
    }

    /** When the car drove over the finish, null before that and once it is behind the line again. */
    var overLineAt: Long? = null
        private set

    /**
     * Whether the step to [next] at [millis] is a drive over the [line], call it before [moveTo]. However far [progress] lags behind after a way over the
     * land. A jump of the nearest place over the line is none.
     * Keywords: finish, line, cross, drive, over, step, moment
     */
    fun followLine(line: Double, next: CarState, millis: Long) {
        val step = next.place - state.place
        if (next.place < line) overLineAt = null
        else if (state.place < line && step <= mostDrivenTo(next, millis)) overLineAt = stateAt + ((millis - stateAt) * (line - state.place) / step).toLong()
    }

    fun carAt(millis: Long) = CarOnRoad(stateAt(millis), values.length)

    /**
     * Whether a car at [state] is on the land, neither on the road nor on a way. Never with rails.
     * Keywords: land, off road, beside, outside, ground
     */
    fun isOnLand(state: CarState): Boolean = rules.groundOf(state) == CarGround.LAND

    /** Meters that don't fit the speed, for clocks that don't agree. They come back slowly: many small steps are no shortcut. */
    class Spare {
        private var left = MOST_SPARE

        /** False: more than is left. */
        fun use(metres: Double, seconds: Double): Boolean {
            val spare = minOf(MOST_SPARE, left + SPARE_PER_SECOND * seconds)
            if (metres > spare) return false
            left = spare - metres.coerceAtLeast(0.0)
            return true
        }
    }

    val spareAhead = Spare()

    fun toldInSnapshot(millis: Long) {
        toldEpoch = epoch
        snapshotPlace = stateAt(millis).place
        snapshotAt = millis
    }

    /**
     * A snapshot has no time: the phone goes on from its place when it arrives, and the server is farther by then. [fastest]: meters of the road the car can
     * get ahead in a second, more than that is no way on from there.
     * Keywords: snapshot, reconnect, place, possible, check, go on
     */
    fun goesOnFromSnapshot(place: Double, millis: Long, fastest: Double): Boolean =
        snapshotAt?.let { millis - it <= SNAPSHOT_COUNTS_MS && place - snapshotPlace in -1.0..MOST_SPARE + fastest * (millis - it).coerceAtLeast(0) / 1000 } == true

    private val surelyInside: Double get() = values.width * (rules.impact.deadlyFrom ?: 0.5)
    private val earlier = ArrayDeque<Pair<CarState, Long>>()

    /** Where the car last was after it had moved by [STUCK_METRES], and since when. It has stayed near there. */
    private var stayedAt = start
    private var stayedSince = 0L
    var backOnRoadAgainAt = 0L

    /** A computer driver that is stuck on the land goes backwards until then. */
    var backsUntil = 0L
    var timesBacked = 0

    /**
     * For how long the car has got less than [STUCK_METRES] away, in milliseconds up to [millis].
     * Keywords: stuck, stand, still, hardly, moved, time
     */
    fun hardlyMovedFor(millis: Long): Long = millis - stayedSince

    /**
     * The car is at [next] since [millis].
     * Keywords: move, place, report, state, history
     */
    fun moveTo(next: CarState, millis: Long) {
        progress = countedAt(next, millis)
        if (rules.metresBetween(next, stayedAt, course) >= STUCK_METRES) {
            stayedAt = next
            stayedSince = millis
        }
        if (earlier.size == MOST_EARLIER) earlier.removeFirst()
        earlier += next to millis
        state = next
        stateAt = millis
    }

    private var toldAir = 0.0
    private var fliesSince: Long? = null

    /** Meters above the ground or the road under the car, also on a ramp truck: what the phone told last, or of the car that the server drives. */
    val air: Double get() = car?.heightAboveRoad ?: toldAir

    /**
     * The phone says how high its car is at [millis], from the land, or with [isAtRamp] from a ramp truck. With rails there is nothing else to jump from. Nobody flies longer than [LONGEST_FLIGHT_MS]: after that it
     * counts as on the ground until it has landed, or a changed app could never be rammed.
     * Keywords: air, height, jump, flight, report, limit, land
     */
    fun flyAt(height: Double, millis: Long, isAtRamp: Boolean = false) {
        val highest = if (!rules.hasRails) HIGHEST else if (isAtRamp) HIGHEST_OFF_RAMP else 0.0
        val possible = if (height.isNaN()) 0.0 else height.coerceIn(0.0, highest)
        fliesSince = if (possible == 0.0) null else fliesSince ?: millis
        toldAir = if (fliesSince?.let { millis - it <= LONGEST_FLIGHT_MS } == true) possible else 0.0
    }

    /** An oncoming vehicle that a phone drove through, [strength] as in [hitStrength]. */
    class DrivenInto(val vehicle: Vehicle, val strength: Double)

    /** Against a flood from one phone. */
    class PerSecond {
        private val at = ArrayDeque<Long>()

        /** False: too many within a second. */
        fun mayGo(millis: Long): Boolean {
            while (at.isNotEmpty() && at.first() <= millis - 1_000) at.removeFirst()
            if (at.size >= MOST_PER_SECOND) return false
            at += millis
            return true
        }
    }

    /**
     * The server drives from [millis] on, if it does not already. A drift goes on and has to run out, see [CarState.driftedOn].
     * Keywords: take over, wheel, server, silent, computer driver
     */
    fun takeWheel(millis: Long): RacerCar = car ?: RacerCar(stateAt(millis), values, millis, rules).also {
        car = it
        moveTo(it.state, millis)
        epoch++
    }

    /** At 0 the driver is out, so [least] is 1 for whoever must not be. */
    fun hurt(points: Int, millis: Long, least: Int) {
        damage += minOf(points, health - least).coerceAtLeast(0)
        if (health == 0) outAt = millis
    }

    fun putOut(millis: Long) = hurt(DEADLY, millis, least = 0)

    /** The car right before [millis]: what the phone tells with a hit is already the car after it. */
    fun stateBefore(millis: Long): CarState {
        val (state, at) = earlier.lastOrNull { it.second < millis } ?: earlier.firstOrNull() ?: (state to stateAt)
        return guess(state, (millis - at).coerceIn(0, LONGEST_GUESS_MS))
    }

    /** So long everybody sees the car fall. Nobody drives it, and nothing touches it. */
    private var fallsUntil = 0L

    fun isFalling(millis: Long): Boolean = millis < fallsUntil

    /**
     * Fell at [millis] and goes on at [next] after [FALL_MS], protected for a while, whoever drives. What the phone sent before counts no more.
     * Keywords: put, place, reset, fall, back, epoch, protect
     */
    fun fallBackTo(next: CarState, millis: Long) {
        fallsUntil = millis + FALL_MS
        standAgainAt(next, fallsUntil)
    }

    /**
     * Goes on at [next] from [millis] on, protected for a while, whoever drives. What the phone sent before counts no more.
     * Keywords: put, place, reset, back, road, epoch, protect
     */
    fun standAgainAt(next: CarState, millis: Long) {
        protectedUntil = millis + protectedMillis(strength = 1.0)
        car?.putTo(next, millis, protectedUntil = protectedUntil)
        flyAt(0.0, millis)
        passing.clear()
        moveTo(next, millis)
        stayedSince = millis
        epoch++
        toldEpoch = epoch
    }

    fun giveWheelBack() {
        car = null
    }

    /**
     * What happened on the way to [next], from what the phone tells: close passes, the road and drifting for the boost, and an oncoming vehicle it drove
     * through. Between two reports the car went straight. [isLate]: the traffic may have changed since then, so only the phone knows what it met.
     * Keywords: follow, way, report, close pass, drift, boost, fill, head-on, late
     */
    fun follow(next: CarState, millis: Long, vehicles: Collection<Vehicle>, isLate: Boolean = false): DrivenInto? {
        val from = state
        val isSpared = from.isThrownAround && millis < protectedUntil
        // Gas and brake change the speed a lot between two reports, and the phone counts in smaller steps: in doubt for the driver
        val fastest = maxOf(from.speed, next.speed)
        val steps = ((millis - stateAt) / LOOK_MS).toInt().coerceAtLeast(1)
        // Off the road there is no traffic. And between two legs of a pass the nearest place jumps, the way between would cross the road
        if (isOnLand(from) || isOnLand(next) || air > 0) mayFlyAt = millis
        // Who has jumped off the land or a ramp truck may be above the traffic. Only the phone knows, and it tells what it hits
        val isOverTraffic = mayFlyAt?.let { millis - it <= LONGEST_JUMP_MS } == true
        for (step in 1..if (isOverTraffic) 0 else steps) {
            val share = step.toDouble() / steps
            val at = stateAt + ((millis - stateAt) * share).toLong()
            val x = from.x + (next.x - from.x) * share
            val place = from.place + (next.place - from.place) * share
            for (vehicle in vehicles) {
                if (!isLevel(place, values.length, vehicle, at)) {
                    passing.remove(vehicle.id)?.let { passed(vehicle, it, fastest) }
                    continue
                }
                val gap = gapTo(x, vehicle, at, values.width)
                passing[vehicle.id] = minOf(gap, passing[vehicle.id] ?: gap)
                if (!isLate && !isSpared && vehicle.comesTowards(from, at) && -gap > surelyInside && vehicle.id !in grazed) return DrivenInto(vehicle, sureStrength(from.copy(x = x, place = place), vehicle, at))
            }
        }
        fill(roadFillFor(next.isOnWrongSide(rules.lanes), fastest, rules.hasTraffic) * (millis - stateAt) / 1000.0)
        if (next.isDrifting && fastest >= DRIFT_FILL_FROM) fill(DRIFT_FILL * (millis - stateAt) / 1000.0)
        // As the phone does while it drives, or the server would refuse the boost of a rider
        if (from.isInWheelie && next.isInWheelie) fill(WHEELIE_FILL * (millis - stateAt) / 1000.0)
        fillByTrick(next, millis - stateAt)
        return null
    }

    /** Whether the car was in the air at the last report. */
    private var wasInAir = false

    /**
     * The boost for a trick on the way to [next], [millis] after the last report. A trick may begin and end between two reports: in doubt for the driver. After a
     * stall only as much as one trick is worth. Several in a row look like one long one, so there is no limit for all of them together but the flight itself.
     * Keywords: trick, boost, fill, air, motorcycle, jump
     */
    private fun fillByTrick(next: CarState, millis: Long) {
        val isInAir = air > 0 || rules.shortcuts.isInAir(next.place, next.x)
        if (wasInAir && state.trick != Trick.NONE || isInAir && next.trick != Trick.NONE) fill(TRICK_FILL * minOf(millis, TRICK_MS) / 1000.0)
        wasInAir = isInAir
    }

    /** On the land or in the air at last. */
    private var mayFlyAt: Long? = null

    /** The phone knows better how fast and how far aside it was, so a hit that is only just deadly is not. */
    private fun sureStrength(state: CarState, vehicle: Vehicle, millis: Long): Double {
        val strength = hitStrength(HitKind.HEAD_ON, state, vehicle, millis, values.width)
        val deadlyFrom = rules.impact.deadlyFrom ?: return strength
        return if (strength < deadlyFrom || strength >= deadlyFrom + SURELY_DEADLY) strength else deadlyFrom - 0.01
    }

    private fun passed(vehicle: Vehicle, gap: Double, speed: Double) {
        if (gap !in -PASS_TOLERANCE..CLOSE_PASS_GAP + PASS_TOLERANCE || speed < CLOSE_PASS_SPEED) return
        closePasses++
        fill(closePassFill(vehicle))
    }

    private fun fill(share: Double) {
        if (stateAt >= boostUntil) boostFill = minOf(1.0, boostFill + share)
    }

    /**
     * This driver in `start` and `snapshot`, with server times: [startsAt] is the one of the start.
     * Keywords: frame, snapshot, start, driver, convert
     */
    fun toFrame(startsAt: Long, millis: Long) = stateAt(millis).let {
        RacerFrame.Driver(
            userId = hex, x = it.x, place = it.place, speed = it.speed, sideways = it.sideways, model = model, paint = paint,
            boostUntil = boostUntil.takeIf { it > millis }?.let { until -> startsAt + until },
            protectedUntil = protectedUntil.takeIf { it > millis }?.let { until -> startsAt + until },
            health = health, outAt = outAt?.let { at -> startsAt + at }, finishedAt = finishedAt?.let { at -> startsAt + at }, lastNumber = lastNumber,
            blinker = if (isDriving) blinker else Blinker.OFF, turn = it.turn, turnSpeed = it.turnSpeed, drift = it.drift, wheelie = it.wheelie, air = air,
        )
    }

    private companion object {
        const val SURELY_DEADLY = 0.1
        const val STUCK_METRES = 3.0

        /** From a ramp of the land over the road, downhill too. */
        const val LONGEST_JUMP_MS = 2_000L

        /** Off a hill of the land, in milliseconds and in meters. */
        const val LONGEST_FLIGHT_MS = 5_000L
        const val HIGHEST = 30.0
        const val HIGHEST_OFF_RAMP = 6.0

        /** In meters, for two clocks that don't agree. */
        const val COUNTS_AT_ONCE = 0.5

        /** The phone and the server don't count quite the same. */
        const val ENOUGH_BOOST = 0.8

        /** A close pass of an oncoming vehicle every second, on the wrong side and in a drift all the time. */
        const val MOST_FILL_PER_SECOND = CLOSE_ONCOMING_FILL + WRONG_SIDE_FILL + DRIFT_FILL
        const val MISSED_FILL_COUNTS_MS = 30_000L
        const val LONGEST_GUESS_MS = 600L
        const val GUESS_STEP_MS = 50L

        /** A hit may be told 500 ms late, and there are 12 to 20 places a second. */
        const val MOST_EARLIER = 16
        const val SNAPSHOT_COUNTS_MS = 1_000L
        const val MOST_PER_SECOND = 5
        const val LOOK_MS = 20L
        const val MOST_SPARE = 6.0
        const val SPARE_PER_SECOND = 1.0

        /** The phone and the server don't see quite the same place. */
        const val PASS_TOLERANCE = 0.15
    }
}
