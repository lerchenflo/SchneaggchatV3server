package com.lerchenflo.schneaggchatv3server.games.live.racer

import com.lerchenflo.schneaggchatv3server.games.live.engine.BotSeat
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGame
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameContext
import com.lerchenflo.schneaggchatv3server.games.live.engine.chance
import com.lerchenflo.schneaggchatv3server.games.live.engine.outOrder
import com.lerchenflo.schneaggchatv3server.games.live.engine.ranked
import com.lerchenflo.schneaggchatv3server.games.live.engine.refuseSpectator
import com.lerchenflo.schneaggchatv3server.games.live.protocol.ErrorCode
import com.lerchenflo.schneaggchatv3server.games.live.protocol.FrameFields
import com.lerchenflo.schneaggchatv3server.games.live.protocol.PlayerLook
import com.lerchenflo.schneaggchatv3server.games.live.protocol.refuse
import com.lerchenflo.schneaggchatv3server.util.AppLogger
import org.bson.types.ObjectId
import tools.jackson.databind.JsonNode
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.roundToInt
import kotlin.random.Random

/** One street race (docs/live-racer-frames.md). Every phone drives its own car, the server everything else. */
class RacerMatch(
    private val context: LiveGameContext,
    driverIds: List<ObjectId>,
    /** Chosen in the lobby. */
    private val looks: Map<ObjectId, PlayerLook>,
    private val mode: RacerMode,
    private val finish: Double?,
    private val flow: RacerFlow,
    private val rules: RaceRules,
    private val random: Random,
    private val now: () -> Long,
    private val botLevel: RacerBotLevel = RacerBotLevel.MEDIUM,
) : LiveGame {

    /** A free ride: nothing costs anything, nobody wins, and people come and go. */
    private val isFree = mode == RacerMode.FREE

    /** As far behind the start as a car can be, with a parking lot to its far end. */
    private val hindmost = if (rules.hasLot) RacerCar.BEHIND_LOT else RacerCar.BEHIND_START

    /** Side by side in a row at the start, seen across the road. The parking lot has room for more than the road. */
    private val startColumns = (0 until if (rules.hasLot) maxOf(LOT_COLUMNS, rules.lanes) else rules.lanes).map { laneX(it) }
    private val firstRow = if (rules.hasLot) LOT_START else 0.0

    // On the lot the computer drivers are in front: people may stay there, and those would have to get past them
    private val drivers = (if (rules.hasLot) driverIds.sortedByDescending { context.isBot(it) } else driverIds).mapIndexed { index, id ->
        RacerDriver(id, CarState(startColumns[index % startColumns.size], firstRow - ROW_LENGTH * (index / startColumns.size), if (rules.hasLot) 0.0 else START_SPEED, sideways = 0.0), rules)
    }.toMutableList()

    /** Model and paint of those whose car was taken away in a free ride: they get it back when they return. */
    private val parked = HashMap<ObjectId, Pair<Int, Int>>()
    private val course by lazy(LazyThreadSafetyMode.NONE) { RacerCourse(rules.road, rules.shortcuts.all) }
    private val bots = HashMap<ObjectId, RacerBot>()
    private val chaser = if (mode == RacerMode.LAST_DRIVER) RacerChaser.on(rules.road, rules.hasTraffic) else null
    private val hunts = RacerHunts(random, context::isBot, rules.lanes)

    private val characters by lazy(LazyThreadSafetyMode.NONE, ::dealCharacters)

    /** Server time from which two drivers can ram each other again. */
    private val ramReadyAt = HashMap<Set<ObjectId>, Long>()

    /** Have touched and are not apart yet: until then no new ram counts. */
    private val joined = HashSet<Set<ObjectId>>()

    /** The hay that is gone: the land only tells it for a single id, and a snapshot needs all. */
    private val burst = LinkedHashSet<Int>()

    private var startsAt = 0L
    private var drivenSentAt = 0L

    /** Since when it is over apart from what is still on its way. */
    private var decidedAt: Long? = null

    override val tickMillis = 50L

    override fun start() {
        startsAt = now() + LEAD_MS
        flow.fill()
        val models = CARS.indices.shuffled(random)
        drivers.filter { context.isBot(it.id) }.forEachIndexed { index, it ->
            it.model = models[index % models.size]
            it.paint = random.nextInt(BOT_PAINTS)
        }
        looks.forEach { (userId, look) ->
            driverOf(userId)?.let {
                it.model = look.model
                it.paint = look.paint
            }
        }
        context.broadcast(RacerFrame.Start(startsAt, mode, finish, rules.lanes, rules.impact, frames(), flow.vehicles.toList(), rules.road.seed, rules.road.curves, endsAt().takeUnless { isFree }, chaser, rules.hasDrift, rules.hasTraffic, rules.hasRails, rules.surface))
    }

    private fun millisNow(): Long = now() - startsAt

    private fun frames() = drivers.map { it.toFrame(startsAt, millisNow()) }

    // ── Input ──

    override fun onInput(userId: ObjectId, payload: JsonNode) {
        val driver = driverOf(userId) ?: return context.refuseSpectator(userId)
        val fields = FrameFields(payload)
        val type = fields.string("t")
        if (type == "car") return dress(driver, fields.int("model"), fields.int("paint"))
        // Before the checks that answer with an error: this one is never refused aloud
        if (type == "backOnRoad") return backOnRoad(driver, fields.int("epoch"), fields.at())
        // The phone drives on until it hears of its finish
        if (type == "drive" && driver.finishedAt != null) return
        if (!driver.isDriving) return context.sendError(userId, OUT, "Your race is over")
        if (type == "blinker") return blink(driver, fields.enum<Blinker>("side"))
        if (now() < startsAt) return context.sendError(userId, ErrorCode.NOT_RUNNING.name, "The race has not started")
        when (type) {
            "drive" -> drive(driver, fields)
            "hit" -> if (fields.int("epoch") == driver.epoch) reportHit(driver, fields.enum<HitKind>("kind"), if (fields.has("id")) fields.int("id") else null, fields.at())
            "fell" -> if (fields.int("epoch") == driver.epoch) reportFall(driver, fields.at())
            "horn" -> horn(driver, isOn = !fields.has("isOn") || fields.boolean("isOn"))
            "boost" -> boost(driver)
            else -> refuse(ErrorCode.BAD_MESSAGE, "Unknown game frame")
        }
    }

    /** Since the start of the race. The clock of a phone may be a bit ahead of the server's own. */
    private fun FrameFields.at(): Long = (double("at").toLong() - startsAt).coerceIn(0, millisNow().coerceAtLeast(0))

    private fun dress(driver: RacerDriver, model: Int, paint: Int) {
        val hasStarted = now() >= startsAt
        if (hasStarted && !isFree) return context.sendError(driver.id, ErrorCode.WRONG_PHASE.name, "The race has started")
        if (!PlayerLook.isPossible(model, paint)) refuse(ErrorCode.BAD_MESSAGE, "Unknown look")
        if (hasStarted) {
            if (!driver.dresses.mayGo(millisNow())) return
            driver.changeCar(model, paint, millisNow())
            // Whoever drives for a silent phone starts anew, with the values of the new car
            driver.giveWheelBack()
            bots -= driver.id
        } else {
            driver.model = model
            driver.paint = paint
        }
        context.broadcast(RacerFrame.Car(driver.hex, model, paint))
    }

    // ── Driving ──

    /**
     * What a phone tells about its own car. It counts when it is new and possible, otherwise the phone is told where the car is.
     * Keywords: drive, report, phone, place, controls, drift, check
     */
    private fun drive(driver: RacerDriver, fields: FrameFields) {
        val number = fields.int("number")
        val epoch = fields.int("epoch")
        val at = fields.at()
        val next = CarState(fields.double("x"), fields.double("place"), fields.double("speed"), fields.double("sideways"), fields.doubleOrNull("turn") ?: 0.0, fields.doubleOrNull("turnSpeed") ?: 0.0, fields.drift(), fields.wheelie(driver), fields.trick(driver))
        val controls = Controls(fields.double("steer").coerceIn(-1.0, 1.0), fields.boolean("gas"), fields.boolean("brake"), hasHandbrake = fields.has("handbrake") && fields.boolean("handbrake"))
        if (epoch != driver.epoch) {
            if (driver.toldEpoch != driver.epoch) correct(driver)
            return
        }
        if (number <= driver.lastNumber || at <= driver.stateAt) return
        if (millisNow() - at > MAX_AGE_MS || !isPossible(driver, next, at)) {
            context.sendError(driver.id, BAD_DRIVE, "This is not possible")
            driver.epoch++
            return correct(driver)
        }
        if (driver.car != null) driver.missedReports(silence = (at - driver.phoneDroveAt) / 1000.0, at)
        driver.giveWheelBack()
        driver.lastNumber = number
        driver.phoneDroveAt = at
        driver.controls = controls
        driver.flyAt(fields.doubleOrNull("air") ?: 0.0, at, isAtRamp(next, at))
        go(driver, next, at)
        tellDriven(driver)
    }

    /**
     * Whether a car at [state] can be on a ramp truck, or in the air because of one.
     * Keywords: ramp, truck, near, behind, jump, air
     */
    private fun isAtRamp(state: CarState, millis: Long): Boolean =
        flow.vehicles.any { it.kind == VehicleKind.RAMP_TRUCK && state.place - it.placeAt(millis) in -it.kind.length..RAMP_JUMP }

    /**
     * 1 for a drift to the right, -1 to the left, 0 for none, when it is missing, or when the lobby has switched drifting off.
     * Keywords: drift, side, direction, read, field, setting
     */
    private fun FrameFields.drift(): Int {
        val side = if (has("drift")) int("drift") else 0
        if (side !in -1..1) bad("drift must be -1, 0 or 1")
        return if (rules.hasDrift) side else 0
    }

    /**
     * How far the front wheel of a motorcycle is up, in radians. 0 when it is missing or impossible, and for every car.
     * Keywords: wheelie, front wheel, motorcycle, read, field, angle
     */
    private fun FrameFields.wheelie(driver: RacerDriver): Double =
        doubleOrNull("wheelie")?.takeIf { driver.values.isMotorcycle && it in 0.0..WHEELIE_FLIPS } ?: 0.0

    /**
     * What the rider does in the air, none when it is missing, unknown, or no motorcycle.
     * Keywords: trick, flip, spin, motorcycle, read, field, number
     */
    private fun FrameFields.trick(driver: RacerDriver): Trick =
        (if (driver.values.isMotorcycle && has("trick")) Trick.entries.getOrNull(int("trick")) else null) ?: Trick.NONE

    /**
     * Whether a car can have got from its last place to [next] by then: not too fast, not through a rail, in any direction.
     * Keywords: check, cheat, speed, place, rail, report, valid
     */
    private fun isPossible(driver: RacerDriver, next: CarState, at: Long): Boolean {
        val seconds = (at - driver.stateAt) / 1000.0
        val own = if (driver.stateAt < driver.boostUntil + AFTER_BOOST_MS) driver.values.boostSpeed else driver.values.topSpeed
        val top = PUSH_ROOM + if (driver.stateAt < driver.changedCarAt + AFTER_CAR_CHANGE_MS) maxOf(own, driver.formerTopSpeed) else own
        val from = driver.state
        // First of all: the map is worked out up to the place that is asked for, and a place from nowhere would take all the memory
        if (abs(next.place - from.place) > MOST_PLACE_JUMP + top * MOST_GAIN * seconds) return false
        val room = rules.shortcuts.roomAt(next.place, next.x)
        val fastest = maxOf(abs(from.pace), abs(next.pace))
        val gain = maxOf(rules.shortcuts.gainAt(from.place, from.x), rules.shortcuts.gainAt(next.place, next.x))
        fun goesOnFromSnapshot() = driver.goesOnFromSnapshot(next.place, at, top * maxOf(1.0, gain))
        val isFine = abs(next.pace) <= top + 0.5 && next.x in room.left..room.right && next.place >= hindmost - 1 &&
            abs(next.turn) <= PI + 0.01 && abs(next.turnSpeed) <= MOST_TURN_SPEED
        if (!isFine) return false
        // Off the road, and where the numbers of a way begin without rails, place and x jump: only the map knows how far it is
        val isOverLand = !rules.hasRails && rules.groundOf(from).let { it != rules.groundOf(next) || it == CarGround.LAND }
        if (isOverLand) return goesOnFromSnapshot() || driver.spareAhead.use(rules.metresBetween(from, next, course) - fastest * seconds * 1.03, seconds)
        val way = next.place - from.place
        return abs(next.x - from.x) <= (fastest + MOST_SIDEWAYS) * seconds + 1 &&
            (goesOnFromSnapshot() || driver.spareAhead.use((abs(way) - fastest * seconds * 1.03 * gain) / maxOf(1.0, gain), seconds))
    }

    /**
     * Tells a phone where the server has its car, from where it has to go on.
     * Keywords: correct, put back, place, phone, epoch
     */
    private fun correct(driver: RacerDriver) {
        if (millisNow() >= driver.nextCorrectionLogAt) {
            driver.nextCorrectionLogAt = millisNow() + CORRECTION_LOG_PAUSE_MS
            AppLogger.warn("Street race: a phone was not where it may be and was put to ${driver.stateAt(millisNow()).place.toInt()} m. Its last accepted message is ${millisNow() - driver.phoneDroveAt} ms old", user = driver.id, tag = "racer_corrected")
        }
        tellPlace(driver)
    }

    /**
     * The place of its car, to the phone that has to go on from there.
     * Keywords: tell, place, phone, epoch, corrected, protect
     */
    private fun tellPlace(driver: RacerDriver) = driver.stateAt(millisNow()).let {
        driver.toldEpoch = driver.epoch
        val protectedUntil = driver.protectedUntil.takeIf { until -> until > millisNow() }?.let { until -> startsAt + until }
        context.send(driver.id, RacerFrame.Corrected(driver.epoch, now(), it.x, it.place, it.speed, it.turn, it.turnSpeed, it.drift, it.wheelie, protectedUntil))
    }

    // ── Back on the road ──

    /**
     * Whoever hardly moves off the road may be put back onto it, standing and protected as after a fall. Anything else is ignored without a word:
     * the phone may just not know yet that its car drives again.
     * Keywords: stuck, back, road, land, button, reset, protect
     */
    private fun backOnRoad(driver: RacerDriver, epoch: Int, at: Long) {
        val millis = millisNow()
        val isStuck = driver.isOnLand(driver.state) && driver.hardlyMovedFor(at) >= STUCK_MS
        if (rules.hasRails || millis < 0 || !driver.isDriving || epoch != driver.epoch || driver.isFalling(millis) || millis < driver.backOnRoadAgainAt || !isStuck) return
        driver.backOnRoadAgainAt = millis + BACK_ON_ROAD_PAUSE_MS
        driver.controls = Controls()
        driver.standAgainAt(freeSpotFor(driver, millis), millis)
        tellPlace(driver)
        tellDriven(driver)
    }

    /**
     * Where [driver] can stand on the road: in the outer lane level with the car, or as far behind that as it takes to have a car's length to everybody else.
     * In a traffic jam that lane is full, then in the emergency lane, or in any other one: before a ramp truck some may wait. On the parking lot in a row as at the start.
     * Keywords: free, room, place, lane, gap, stand, nearest, jam, lot
     */
    private fun freeSpotFor(driver: RacerDriver, millis: Long): CarState {
        val isAtLot = rules.hasLot && driver.state.place < 0
        val lanes = if (isAtLot) startColumns.reversed() else listOf(laneX(rules.lanes - 1), RacerJams.emergencyLaneX(rules.lanes)) + (rules.lanes - 2 downTo 0).map { laneX(it) }
        val x = lanes.find { freePlaceIn(it, driver, millis) != null } ?: lanes.first()
        return CarState(x, freePlaceIn(x, driver, millis) ?: driver.state.place, speed = 0.0, sideways = 0.0)
    }

    /**
     * The nearest free place at [x] for a standing car, in meters along the road, level with [driver] or up to [FREE_PLACE_WITHIN] behind. Null: there is none.
     * Keywords: free, room, place, gap, behind, nearest
     */
    private fun freePlaceIn(x: Double, driver: RacerDriver, millis: Long): Double? {
        val length = driver.values.length
        val inTheWay = drivers.filter { it !== driver && it.isDriving }.map { it.stateAt(millis) to it.values }.filterNot { driver.isOnLand(it.first) }
            .filter { (state, values) -> overlap(state.x - x, state.widthOf(values), driver.values.width) > 0 }.map { (state, values) -> state.place to state.lengthOf(values) } +
            flow.vehicles.filter { gapTo(x, it, millis) < 0 }.map { it.placeAt(millis) to it.lengthAt(millis) }
        return (0..FREE_PLACE_WITHIN).map { (driver.state.place - it).coerceAtLeast(hindmost) }
            .find { place -> inTheWay.all { (other, itsLength) -> overlap(other - place, itsLength, length) <= -length } }
    }

    /** The car is at [next] now, and what that means: the line, or an oncoming vehicle on the way there. */
    private fun go(driver: RacerDriver, next: CarState, at: Long) {
        val counted = driver.progress
        val beforeAt = driver.stateAt
        val met = driver.follow(next, at, flow.vehicles, isLate = driver.car == null && millisNow() - at > LATE_FROM_MS)
        if (finish != null) driver.followLine(finish, next, at)
        driver.moveTo(next, at)
        if (met != null && driver.car == null) return hit(driver, HitKind.HEAD_ON, met.vehicle.id, at, met.strength)
        val overLineAt = driver.overLineAt
        if (finish == null || overLineAt == null && driver.progress < finish) return
        val share = ((finish - counted) / (driver.progress - counted)).coerceIn(0.0, 1.0)
        val time = overLineAt ?: (beforeAt + ((at - beforeAt) * share).toLong())
        driver.finishedAt = time
        context.broadcast(RacerFrame.Finished(driver.hex, startsAt + time, drivers.count { other -> other.finishedAt.let { it != null && it < time } } + 1, endsAt()))
    }

    /**
     * Where a car is and what its driver does, to everybody else, and also to its own phone while the server drives.
     * Keywords: tell, send, broadcast, driven, place, controls
     */
    private fun tellDriven(driver: RacerDriver) {
        val state = driver.state
        val isOwnPhoneDriving = driver.car == null
        val driven = RacerFrame.Driven(
            driver.hex, startsAt + driver.stateAt, state.x, state.place, state.speed, state.sideways, driver.controls.steer, driver.controls.hasGas, driver.controls.hasBrake,
            driver.controls.hasHandbrake, state.turn, state.turnSpeed, state.drift, state.wheelie, driver.air, state.trick.ordinal,
        )
        context.broadcastTo(driven) { it != driver.id || !isOwnPhoneDriving }
    }

    // ── Hits ──

    /** Unknown and far ones are ignored. */
    private fun reportHit(driver: RacerDriver, kind: HitKind, id: Int?, at: Long) {
        if (millisNow() - at > MAX_AGE_MS) return
        if (kind == HitKind.RAIL) {
            if (at < driver.railHitAgainAt) return
            driver.railHitAgainAt = at + RacerCar.RAIL_PAUSE_MS
            return hit(driver, kind, id = null, at, railStrength(driver.stateBefore(at), driver.values, rules.shortcuts))
        }
        if (kind.isObstacle) return reportObstacle(driver, kind, id ?: return, at)
        val vehicle = id?.let(flow::find) ?: return
        val state = driver.stateAt(at)
        val isNear = overlap(state.place - vehicle.placeAt(at), driver.values.length, vehicle.lengthAt(at)) > -NEAR_ALONG && gapTo(state.x, vehicle, at) < NEAR_BESIDE
        if (!isNear || kind == HitKind.REAR && at < driver.protectedUntil) return
        hit(driver, kind, vehicle.id, at, hitStrength(kind, driver.stateBefore(at), vehicle, at, driver.values.width))
    }

    /** Something on a shortcut or on the land, not a vehicle. */
    private val HitKind.isObstacle: Boolean get() = this == HitKind.TREE || this == HitKind.LOG || this == HitKind.HAY

    /** What a phone calls it: all that is solid is a tree. Null for mud, which is no hit. */
    private val ObstacleKind.reportedAs: HitKind? get() = when (this) {
        ObstacleKind.TREE, ObstacleKind.HOUSE, ObstacleKind.TRACTOR -> HitKind.TREE
        ObstacleKind.LOG -> HitKind.LOG
        ObstacleKind.HAY, ObstacleKind.HAY_CART -> HitKind.HAY
        ObstacleKind.MUD -> null
    }

    /**
     * A phone says that its car hit the obstacle with this [id]. Ignored when there is none, or it is too far away.
     * Keywords: report, hit, obstacle, tree, log, hay, house, check
     */
    private fun reportObstacle(driver: RacerDriver, kind: HitKind, id: Int, at: Long) {
        val state = driver.stateAt(at)
        val obstacles = if (driver.isOnLand(state)) treesNear(state, course, rules.land) else rules.shortcuts.at(state.place)?.obstacles.orEmpty()
        val obstacle = obstacles.find { it.id == id && it.kind.reportedAs == kind } ?: return
        val isNear = overlap((state.place - obstacle.place) / wayGainAt(state), driver.values.length, 2 * obstacle.kind.halfLength) > -NEAR_ALONG &&
            overlap(state.x - obstacle.x, driver.values.width, 2 * obstacle.kind.halfWidth) > -NEAR_BESIDE
        // Hay costs no health, so it counts for a protected car too
        if (isNear && (kind == HitKind.HAY || at >= driver.protectedUntil) && id !in driver.struck) hit(driver, kind, id, at, obstacleStrength(driver.stateBefore(at), driver.values, obstacle))
    }

    /** [id]: of the vehicle, or of the obstacle on a shortcut. */
    private fun hit(driver: RacerDriver, kind: HitKind, id: Int?, at: Long, strength: Double) {
        val isObstacle = kind.isObstacle
        // Those of the land stay solid, there only the protection after a hit is the limit
        if (isObstacle && checkNotNull(id) < FIRST_TREE && !driver.struck.add(id)) return
        // Gone for everybody: a second hit on it finds nothing
        if (kind == HitKind.HAY) {
            rules.land.burst(checkNotNull(id))
            burst += id
        }
        val isSpared = at < driver.protectedUntil && (kind != HitKind.HEAD_ON || driver.stateBefore(at).isThrownAround)
        if (kind == HitKind.HEAD_ON && !driver.grazed.add(checkNotNull(id))) return
        if (!isSpared) suffer(driver, damageOf(driver, kind, at, strength), at, if (isDeadly(kind, strength, rules.impact)) 0 else leastHealth(driver, at))
        if (kind == HitKind.REAR || kind == HitKind.TREE) driver.protectedUntil = at + protectedMillis(strength)
        // Thrown off a motorcycle: the phone protects the rider until they sit on it again
        if (kind != HitKind.HAY && driver.values.isMotorcycle && strength >= RacerCar.THROWN_OFF_FROM) driver.protectedUntil = maxOf(driver.protectedUntil, at + RacerCar.GETS_BACK_ON_MS + PROTECTED_MS)
        if (kind == HitKind.REAR) flow.pushWreck(checkNotNull(id), driver.stateBefore(at).speed, millisNow())
        // The traffic can't go back in time far enough for a report from a stall
        val crashAt = at.coerceAtLeast(millisNow() - LATE_FROM_MS)
        val slid = id?.takeUnless { isObstacle || !isFree && isDeadly(kind, strength, rules.impact) }?.let {
            flow.crash(it, driver.hex, strikerOf(driver.stateBefore(at), driver.values), crashAt) ?: if (kind == HitKind.HEAD_ON) flow.stopAfterCrash(it, crashAt) else null
        }
        val protectedUntil = driver.protectedUntil.takeIf { it > at }?.let { startsAt + it }
        val wreckId = leaveWreck(driver)
        context.broadcast(
            RacerFrame.Hit(driver.hex, startsAt + at, kind, id, protectedUntil, (strength * 100).roundToInt() / 100.0, driver.health, isOut = driver.outAt != null, wreckId),
        )
        if (slid != null) context.broadcast(RacerFrame.Changed(listOf(slid)))
    }

    /**
     * A phone says that its car fell. It has sent nothing since, however late this comes. Where nobody can fall it is put back to its last place.
     * Keywords: fall, report, check, bridge, edge, jump, phone
     */
    private fun reportFall(driver: RacerDriver, at: Long) {
        val state = driver.stateAt(at)
        val shortcut = rules.shortcuts.at(state.place)?.takeIf { mayFallFrom(it, state) }
        if (shortcut != null) return fall(driver, shortcut, at)
        driver.epoch++
        correct(driver)
    }

    /**
     * Whether a car can fall a moment after this [state]: near the edge of a bridge, or in the gap of a jump.
     * Keywords: fall, bridge, edge, jump, gap, near
     */
    private fun mayFallFrom(shortcut: Shortcut, state: CarState): Boolean {
        if (!shortcut.isOnWay(state.place, state.x)) return false
        val along = shortcut.alongAt(state.place)
        fun isWithin(from: Double, to: Double) = along in from - NEAR_FALL..to + NEAR_FALL
        val room = rules.shortcuts.roomAt(state.place, state.x)
        val isNearEdge = minOf(state.x - room.left, room.right - state.x) <= NEAR_EDGE
        return isNearEdge && shortcut.bridge?.let { isWithin(it.start, it.endInclusive) } == true || shortcut.jump?.let { isWithin(it.from, it.to) } == true
    }

    /**
     * Off the [shortcut]: back on the road where it began, standing still in the outer lane, with some damage. With HARD crashes the driver is out, and no wreck lies on the road.
     * Keywords: fall, bridge, slope, shortcut, back, reset, out, damage
     */
    private fun fall(driver: RacerDriver, shortcut: Shortcut, at: Long) {
        suffer(driver, fallDamageOf(rules.impact), at, if (rules.impact == CrashImpact.HARD) 0 else leastHealth(driver, at))
        val isOut = driver.outAt != null
        if (!isOut) driver.fallBackTo(CarState(laneX(rules.lanes - 1), shortcut.from, speed = 0.0, sideways = 0.0), at)
        val state = driver.state
        val protectedUntil = if (isOut) null else startsAt + driver.protectedUntil
        context.broadcast(RacerFrame.Fell(driver.hex, startsAt + at, driver.epoch, state.x, state.place, protectedUntil, driver.health, isOut))
    }

    /**
     * In the points of the car, what this hit costs. At the rail the speed into it counts.
     * Keywords: damage, health, hit, rail, points, strength
     */
    private fun damageOf(driver: RacerDriver, kind: HitKind, at: Long, strength: Double): Int =
        if (kind == HitKind.RAIL) railDamageOf(speedIntoRail(driver.stateBefore(at), driver.values, rules.shortcuts), rules.impact) else damageOf(kind, strength, rules.impact)

    /** The phones get it before the frame that says who it was. Null: still driving, or no room for one. */
    private fun leaveWreck(driver: RacerDriver): Int? {
        if (driver.outAt == null || driver.isOnLand(driver.stateAt(millisNow()))) return null
        val wreck = flow.leaveWreck(driver.hex, driver.stateAt(millisNow()), millisNow()) ?: return null
        context.broadcast(RacerFrame.Traffic(listOf(wreck)))
        return wreck.id
    }

    /**
     * As [RacerDriver.hurt], but a free ride costs nothing.
     * Keywords: damage, health, hurt, free ride
     */
    private fun suffer(driver: RacerDriver, points: Int, millis: Long, least: Int) {
        if (!isFree) driver.hurt(points, millis, least)
    }

    /** Nobody comes back from a tunnel to a lost race. */
    private fun leastHealth(driver: RacerDriver, millis: Long): Int =
        if (driver.car != null && !context.isBot(driver.id) && millis - driver.phoneDroveAt < LAST_HEALTH_KEPT_MS) 1 else 0

    // ── Light horn, blinkers and boost ──

    /** Comes again and again while somebody holds the button. The end of it is never dropped. */
    private fun horn(driver: RacerDriver, isOn: Boolean) {
        val millis = millisNow()
        if (if (isOn) !driver.horns.mayGo(millis) else !driver.isHornOn) return
        driver.isHornOn = isOn
        context.broadcast(RacerFrame.Horn(driver.hex, now(), isOn))
        if (!isOn) return
        val state = driver.stateAt(millis)
        if (driver.isOnLand(state)) return
        val moved = flow.horn(driver.hex, state, millis, cars(millis))
        if (moved.isNotEmpty()) context.broadcast(RacerFrame.Changed(moved))
    }

    private fun blink(driver: RacerDriver, side: Blinker) {
        if (side == driver.blinker || !driver.blinks.mayGo(millisNow())) return
        driver.blinker = side
        context.broadcast(RacerFrame.Blink(driver.hex, side))
    }

    private fun boost(driver: RacerDriver) {
        if (!driver.useBoost(millisNow())) return context.sendError(driver.id, NOT_READY, "The boost is not full")
        context.broadcast(RacerFrame.Boost(driver.hex, now(), startsAt + driver.boostUntil))
    }

    // ── Ramming ──

    /**
     * The cars the traffic sees: those on the road or on a way.
     * Keywords: cars, traffic, road, driving, land
     */
    private fun cars(millis: Long): List<CarOnRoad> = drivers.filter { it.isDriving }.map { it.carAt(millis) }.filterNot { isOnLand(it.state) }

    private fun isOnLand(state: CarState): Boolean = rules.groundOf(state) == CarGround.LAND

    private fun ramEachOther(millis: Long) {
        val driving = drivers.filter { it.isDriving && !it.isFalling(millis) && isPlaceKnown(it, millis) }
        for ((index, one) in driving.withIndex()) for (other in driving.drop(index + 1)) {
            if (!one.isDriving || !other.isDriving) continue
            val pair = setOf(one.id, other.id)
            val isApart = isApart(one, other, millis)
            if (isApart) joined -= pair
            if (isApart || millis < (ramReadyAt[pair] ?: 0)) continue
            if (pair in joined || !ram(one, other, millis) && !ram(other, one, millis)) separate(one, other, millis)
        }
        leanOnEachOther(drivers.filter { it.isDriving && !it.isFalling(millis) && isPlaceKnown(it, millis) }, millis)
    }

    private fun ram(from: RacerDriver, to: RacerDriver, millis: Long): Boolean {
        val own = from.stateAt(millis)
        val other = to.stateAt(millis)
        val there = seen(own, other)
        val push = ram(own, there, from.values, to.values, wayGainAt(own)) ?: return false
        if (from.car != null && hunts.isSpared(to, millis)) return false
        hunts.rammed(to, millis)
        val counts = abs(push.pushedSideways) + push.pushedForward >= REAL_RAM
        if (counts) from.rams++
        val turning = if (millis < to.turnedAgainAt) 0.0 else turningBy(own, there, from.values, to.values, rules.impact, wayGainAt(own))
        if (turning != 0.0) {
            to.turnedAgainAt = millis + TURNED_PAUSE_MS
            to.protectedUntil = maxOf(to.protectedUntil, millis + PROTECTED_MS)
        }
        val told = turnedFor(push, own, own, other)
        move(from, to, told, turning)
        push(from, to, told, millis, turning, counts, damageOf(push, !isOnLand(other) && flow.isInJam(other, millis), rules.impact), ownDamageOf(push, rules.impact))
        return true
    }

    /** On every tick, so that a computer driver gives way evenly. Phones do it for their own car. */
    private fun leanOnEachOther(driving: List<RacerDriver>, millis: Long) {
        if (joined.isEmpty() || driving.none { it.car != null }) return
        val (onLand, onRoad) = joined.partition { pair -> driving.any { it.id in pair && isOnLand(it.stateAt(millis)) } }
        val cars = driving.associate { it.id to leaning(it, millis) }
        val touching = onRoad.map { pair -> pair.mapNotNull(cars::get) }.filter { it.size == 2 }.map { (one, other) -> one to other }
        val pushes = leanOnEachOther(cars.values.toList(), touching, tickMillis / 1000.0)
        for (driver in driving) driver.car?.pushed(pushes.getValue(cars.getValue(driver.id)), forward = 0.0)
        for (pair in onLand) driving.filter { it.id in pair }.takeIf { it.size == 2 }?.let { (one, other) -> leanOnTheLand(one, other, millis) }
    }

    /**
     * Two that lean on each other off the road, as seen from the first one.
     * Keywords: lean, land, push, two, cars, map
     */
    private fun leanOnTheLand(one: RacerDriver, other: RacerDriver, millis: Long) {
        val own = one.stateAt(millis)
        val there = other.stateAt(millis)
        val first = leaning(one, millis)
        val second = leaningCar(seen(own, there), other.values, flow.vehicles, rules, millis)
        val pushes = leanOnEachOther(listOf(first, second), listOf(first to second), tickMillis / 1000.0)
        val push = Ram(pushedSideways = pushes.getValue(second), pushedForward = 0.0, ownSideways = pushes.getValue(first), ownForward = 0.0)
        move(one, other, turnedFor(push, own, own, there))
    }

    /**
     * [other] in the numbers of [own], see [RaceRules.seenFrom].
     * Keywords: seen, other, car, numbers, map
     */
    private fun seen(own: CarState, other: CarState): CarState = rules.seenFrom(own, other, course)

    /**
     * [push] was worked out with the directions of the road at [frame]. Off the road the road points elsewhere at another car, so each side of it is turned
     * for the car that gets it: [own] the one that pushes, [pushed] the other.
     * Keywords: push, turn, rotate, land, direction, ram
     */
    private fun turnedFor(push: Ram, frame: CarState, own: CarState, pushed: CarState): Ram {
        if (!isOnLand(own) && !isOnLand(pushed)) return push
        fun headingAt(state: CarState): Double = course.toMap(state.place, state.x).let { course.heading }
        val from = headingAt(frame)
        fun turned(state: CarState, sideways: Double, forward: Double): Pair<Double, Double> {
            val by = headingAt(state) - from
            return sideways * cos(by) - forward * sin(by) to forward * cos(by) + sideways * sin(by)
        }
        val (ownSideways, ownForward) = turned(own, push.ownSideways, push.ownForward)
        val (pushedSideways, pushedForward) = turned(pushed, push.pushedSideways, push.pushedForward)
        return Ram(pushedSideways = pushedSideways, pushedForward = pushedForward, ownSideways = ownSideways, ownForward = ownForward)
    }

    private fun leaning(driver: RacerDriver, millis: Long): LeaningCar =
        leaningCar(driver.stateAt(millis), driver.values, flow.vehicles, rules, millis)

    private fun move(from: RacerDriver, to: RacerDriver, push: Ram, turning: Double = 0.0) {
        from.car?.pushed(push.ownSideways, push.ownForward)
        to.car?.pushed(push.pushedSideways, push.pushedForward, turning)
    }

    /**
     * Whether two cars don't touch: beside or behind each other with some room, or one flies above the other.
     * Keywords: apart, gap, touch, above, air, cars
     */
    private fun isApart(one: RacerDriver, other: RacerDriver, millis: Long): Boolean {
        if (abs(one.air - other.air) > FLIES_ABOVE) return true
        val a = one.stateAt(millis)
        val b = seen(a, other.stateAt(millis))
        return -sidewaysOverlap(one, a, other, b) >= APART_GAP || -alongOverlap(one, a, other, b) >= APART_GAP
    }

    private fun sidewaysOverlap(one: RacerDriver, a: CarState, other: RacerDriver, b: CarState): Double = overlap(a.x - b.x, a.widthOf(one.values), b.widthOf(other.values))

    /**
     * As [RacerShortcuts.wayGainAt], for a car.
     * Keywords: gain, way, shortcut, distance, scale
     */
    private fun wayGainAt(state: CarState): Double = rules.shortcuts.wayGainAt(state.place, state.x)

    /**
     * How far two cars overlap along the road or the way, in meters, below 0 the gap between them.
     * Keywords: overlap, along, gap, distance, cars, length
     */
    private fun alongOverlap(one: RacerDriver, a: CarState, other: RacerDriver, b: CarState): Double = overlap((a.place - b.place) / wayGainAt(a), a.lengthOf(one.values), b.lengthOf(other.values))

    /**
     * Two cars in the same place without a ram that counts: they get away from each other, the shorter way. Sideways [leanOnEachOther] moves those the
     * server drives, but not next to a car that is turned.
     * Keywords: separate, apart, overlap, push, cars, inside
     */
    private fun separate(one: RacerDriver, other: RacerDriver, millis: Long) {
        val a = one.stateAt(millis)
        val there = other.stateAt(millis)
        val b = seen(a, there)
        val sideways = sidewaysOverlap(one, a, other, b)
        val along = alongOverlap(one, a, other, b)
        if (sideways <= 0 || along <= 0) return
        if (sideways <= along) {
            val away = sideOf(b.x, a.x) * APART
            val apart = turnedFor(Ram(pushedSideways = away, pushedForward = 0.0, ownSideways = -away, ownForward = 0.0), a, a, there)
            if (leaning(one, millis).isTurned || leaning(other, millis).isTurned) move(one, other, apart)
            return push(one, other, apart, millis)
        }
        val (behind, front) = if (a.place < b.place) one to other else other to one
        val apart = turnedFor(Ram(pushedSideways = 0.0, pushedForward = APART, ownSideways = 0.0, ownForward = -APART), a, behind.stateAt(millis), front.stateAt(millis))
        move(behind, front, apart)
        push(behind, front, apart, millis)
    }

    /** Tells everybody, and what it costs. */
    private fun push(from: RacerDriver, to: RacerDriver, push: Ram, millis: Long, turning: Double = 0.0, counts: Boolean = false, damage: Int = 0, ownDamage: Int = 0) {
        ramReadyAt[setOf(from.id, to.id)] = millis + RAM_PAUSE_MS
        joined += setOf(from.id, to.id)
        suffer(to, damage, millis, leastHealth(to, millis))
        suffer(from, ownDamage, millis, least = 1)
        val wreckId = leaveWreck(to)
        context.broadcast(
            RacerFrame.Ram(
                from.hex, to.hex, now(), push.pushedSideways, push.pushedForward, push.ownSideways, push.ownForward, counts,
                fromHealth = from.health, toHealth = to.health, isOut = to.outAt != null, wreckId, turning,
            ),
        )
    }

    // ── Connections ──

    override fun onDisconnect(userId: ObjectId) {
        driverOf(userId)?.presence?.lost(now())
    }

    override fun onLeave(userId: ObjectId) {
        val driver = driverOf(userId) ?: return
        if (isFree) takeAway(driver) else driver.presence.left(now())
    }

    override fun onArrive(userId: ObjectId) {
        if (userId in parked && giveCar(userId)) tellJoined(userId)
        val driver = driverOf(userId)
        val goneSince = driver?.presence?.goneSince
        // The phone goes on from the snapshot, so its driver sees the car jump back a bit
        if (goneSince != null && driver.isDriving && millisNow() > 0) {
            AppLogger.info("Street race: a phone is connected again after ${now() - goneSince} ms and goes on at ${driver.stateAt(millisNow()).place.toInt()} m", user = userId, tag = "racer_reconnected")
        }
        driver?.presence?.back()
        driver?.toldInSnapshot(millisNow())
        context.send(userId, RacerFrame.Snapshot(startsAt, mode, finish, rules.lanes, rules.impact, frames(), flow.vehicles.toList(), driver?.epoch ?: 0, rules.road.seed, rules.road.curves, endsAt().takeUnless { isFree }, chaser, rules.hasDrift, rules.hasTraffic, rules.hasRails, rules.surface, burst.toList()))
    }

    override fun isOut(userId: ObjectId): Boolean = driverOf(userId)?.isDriving == false

    // ── Coming and going in a free ride ──

    /** A free ride can be joined as long as there is room for a car, a computer driver makes some. A race never. */
    override val botSeats: List<BotSeat> get() =
        if (isFree && (drivers.size < MOST_DRIVERS || drivers.any { context.isBot(it.id) })) listOf(BotSeat { giveCar(it) }) else emptyList()

    /** The others get a `joined`, only the new one needs everything. */
    override val isStateForAllAfterTakeover = false

    override fun onSeatTaken(userId: ObjectId) = tellJoined(userId)

    /**
     * A car for somebody who joins or comes back: standing beside a person who drives, or in the first row of the start without one. In a full field a computer driver
     * makes room. False: there is no room.
     * Keywords: join, add, driver, seat, free ride, spot, bot
     */
    private fun giveCar(userId: ObjectId): Boolean {
        if (driverOf(userId) != null) return false
        if (drivers.size >= MOST_DRIVERS) takeAway(drivers.find { context.isBot(it.id) } ?: return false)
        val millis = millisNow().coerceAtLeast(0)
        val beside = drivers.find { !context.isBot(it.id) }?.stateAt(millis)
        val driver = RacerDriver(userId, CarState(laneX(rules.lanes - 1), beside?.place ?: firstRow, speed = 0.0, sideways = 0.0), rules)
        parked.remove(userId)?.let { (model, paint) ->
            driver.model = model
            driver.paint = paint
        }
        driver.standAgainAt(freeSpotFor(driver, millis), millis)
        drivers += driver
        return true
    }

    /**
     * Tells everybody else about the car of [userId].
     * Keywords: tell, joined, new, driver, frame
     */
    private fun tellJoined(userId: ObjectId) {
        val driver = driverOf(userId) ?: return
        context.broadcastTo(RacerFrame.Joined(driver.toFrame(startsAt, millisNow().coerceAtLeast(0)))) { it != userId }
    }

    /**
     * The car leaves a free ride, and everybody is told. A person gets it back when they return.
     * Keywords: remove, leave, gone, driver, free ride
     */
    private fun takeAway(driver: RacerDriver) {
        drivers -= driver
        bots -= driver.id
        joined.removeAll { driver.id in it }
        ramReadyAt.keys.removeAll { driver.id in it }
        if (!context.isBot(driver.id)) parked[driver.id] = driver.model to driver.paint
        context.broadcast(RacerFrame.Left(driver.hex))
    }

    // ── Time ──

    override fun tick(nowMillis: Long) {
        if (nowMillis < startsAt) return
        val millis = nowMillis - startsAt
        val isTimeToTell = nowMillis - drivenSentAt >= DRIVEN_EVERY_MS
        if (isTimeToTell) drivenSentAt = nowMillis
        drivers.filter { it.isDriving }.forEach { driver ->
            if (!driver.isFalling(millis) && isDrivenByServer(driver, nowMillis)) {
                steer(driver, millis)
                if (isTimeToTell) tellDriven(driver)
            }
            if (driver.isDriving && driver.presence.isGoneForGood(nowMillis)) {
                if (isFree) return@forEach takeAway(driver)
                driver.putOut(millis)
                context.broadcast(RacerFrame.Hit(driver.hex, nowMillis, HitKind.RAIL, id = null, protectedUntil = null, strength = 1.0, driver.health, isOut = true, wreckId = null))
            }
        }
        ramEachOther(millis)
        chase(millis)
        // Computer drivers that are far ahead in a free ride get no traffic of their own
        val places = drivers.filter { it.isDriving && !(isFree && context.isBot(it.id)) }.map { it.progressAt(millis) }
        if (places.isNotEmpty()) {
            val news = flow.advance(millis, places.max(), places.min(), cars(millis))
            news.jams.forEach { context.broadcast(RacerFrame.JamAhead(nowMillis, it.from, it.to, it.isOncoming)) }
            if (news.added.isNotEmpty()) context.broadcast(RacerFrame.Traffic(news.added))
            if (news.changed.isNotEmpty()) context.broadcast(RacerFrame.Changed(news.changed))
        }
        if (isDecided(millis)) end()
    }

    /**
     * Whoever the [RacerChaser] has caught by now is out, and everybody is told.
     * Keywords: chase, line, caught, last driver, out, end
     */
    private fun chase(millis: Long) {
        val line = chaser?.placeAt(millis) ?: return
        drivers.filter { it.isDriving && isPlaceKnown(it, millis) && it.progressAt(millis) < line }.forEach {
            it.putOut(millis)
            context.broadcast(RacerFrame.Caught(it.hex, startsAt + millis))
        }
    }

    /**
     * Whether the server drives this car: a computer driver, or somebody whose phone has said nothing for too long. Once it has the wheel, until the phone
     * drives again. Without a connection sooner: the phone goes on from a snapshot then anyway.
     * Keywords: server, drives, silent, stall, take over, wheel, bot
     */
    private fun isDrivenByServer(driver: RacerDriver, time: Long): Boolean {
        val longestSilence = if (driver.presence.goneSince == null) SILENT_MS else GONE_MS
        return context.isBot(driver.id) || driver.car != null || time - startsAt - driver.stateAt > longestSilence || !driver.presence.isAwaited(time)
    }

    /**
     * False while a phone is silent and still has the wheel: its place is only a guess then, its reports may all come at once in a moment. Nobody is rammed
     * or caught by a guess.
     * Keywords: known, place, guess, silent, stall, network, ram, chase
     */
    private fun isPlaceKnown(driver: RacerDriver, millis: Long): Boolean = driver.car != null || millis - driver.stateAt <= LATE_FROM_MS

    /**
     * The server's own hand: a computer driver, or straight on for somebody whose phone is silent. Neither drifts, so a drift that the phone began gets no gas
     * and runs out.
     * Keywords: steer, computer driver, silent, server, tick, drift, end
     */
    private fun steer(driver: RacerDriver, millis: Long) {
        val car = driver.takeWheel(maxOf(driver.stateAt, millis - tickMillis))
        val isPlayed = context.isBot(driver.id) || !driver.presence.isAwaited(startsAt + millis)
        if (driver.isOnLand(car.state)) {
            // A silent phone's car rolls out and stands, a computer driver comes back
            car.controls = if (context.isBot(driver.id)) towardsRoad(driver, car.state, millis) else Controls()
            flashHorn(driver, millis)
        } else if (isPlayed) play(driver, car, millis) else car.controls = alongRoad(car.state, rules, driver.values)
        if (car.state.isDrifting) car.controls = car.controls.copy(hasGas = false)
        if (isFree && context.isBot(driver.id) && !driver.isOnLand(car.state)) car.controls = waitingForPeople(car.state, car.controls, millis)
        driver.controls = car.controls
        val events = car.advance(millis, flow.vehicles)
        go(driver, car.state, millis)
        events.hits.forEach { if (driver.isDriving) hit(driver, it.kind, it.id, it.at, it.strength) }
        val shortcut = rules.shortcuts.at(car.state.place)
        events.fellAt?.let { if (driver.isDriving && shortcut != null) fall(driver, shortcut, it) }
    }

    /**
     * In a free ride a computer driver that is far ahead of everybody rolls on slowly, and even farther ahead stands, until somebody is near again. Or it
     * would be gone for good.
     * Keywords: bot, wait, ahead, slow, free ride, controls
     */
    private fun waitingForPeople(state: CarState, controls: Controls, millis: Long): Controls {
        val ahead = aheadOfPeople(state, millis)
        if (ahead <= BOTS_WAIT_AHEAD) return controls
        val speed = if (ahead <= BOTS_STAND_AHEAD) BOTS_WAIT_SPEED else 0.0
        // It still brakes for whoever is in front of it, others wait there too. But no brake on a car that stands: that would be the reverse gear
        val isTooFast = controls.hasBrake || state.speed > if (speed > 0) speed + 1 else ROLLS_ON
        return controls.copy(hasGas = controls.hasGas && state.speed < speed, hasBrake = isTooFast && state.speed > ROLLS_ON, hasHandbrake = false)
    }

    /**
     * So many meters [state] is ahead of the foremost person, 0 without anybody.
     * Keywords: ahead, foremost, person, distance, bot, free ride
     */
    private fun aheadOfPeople(state: CarState, millis: Long): Double =
        drivers.filterNot { context.isBot(it.id) }.maxOfOrNull { it.stateAt(millis).place }?.let { state.place - it } ?: 0.0

    /**
     * What a computer driver has planned with its light horn by now.
     * Keywords: horn, flash, plan, computer driver
     */
    private fun flashHorn(driver: RacerDriver, millis: Long) {
        while (driver.hornPlan.isNotEmpty() && driver.hornPlan.first().first <= millis) horn(driver, driver.hornPlan.removeFirst().second)
    }

    /**
     * A computer driver that got onto the land turns back to the road, not too fast. Straight to it: stuck against a tree or a house it goes backwards for a
     * moment and then past it, twice on the one side, then twice on the other.
     * Keywords: bot, land, back, road, steer, controls, stuck, tree
     */
    private fun towardsRoad(driver: RacerDriver, state: CarState, millis: Long): Controls {
        // Only after it has tried to get past, or it would go backwards for good with something behind it too
        if (driver.hardlyMovedFor(millis) >= BOT_STUCK_MS && millis >= driver.backsUntil + BOT_GOES_PAST_MS) {
            driver.backsUntil = millis + BOT_BACKS_MS
            driver.timesBacked++
        }
        val isGoingPast = driver.timesBacked > 0 && millis < driver.backsUntil + BOT_GOES_PAST_MS
        val angle = if (!isGoingPast) BACK_TO_ROAD_ANGLE else if (driver.timesBacked % 4 in 1..2) 0.0 else PI - BACK_TO_ROAD_ANGLE
        val steer = wrapped(-sideOf(state.x, 0.0) * angle - state.turn).coerceIn(-1.0, 1.0)
        // The brake on a standing car is the reverse gear
        if (millis < driver.backsUntil) return Controls(-steer, hasBrake = true)
        return Controls(steer, hasGas = state.forward < BACK_TO_ROAD_SPEED, hasBrake = state.forward > BACK_TO_ROAD_SPEED + 3)
    }

    private fun play(driver: RacerDriver, car: RacerCar, millis: Long) {
        val bot = bots.getOrPut(driver.id) { RacerBot(RacerSkill.random(characterFor(driver), random, botLevel), random, driver.values, rules) }
        val others = drivers.filter { it !== driver && it.isDriving && it.stateAt(millis).isOnRoad(rules.lanes) }
        val prey = if (bot.isRammer) hunts.preyOf(driver, drivers, millis) else null
        car.controls = bot.decide(
            millis, car.state, flow.vehicles, others.map { it.carAt(millis) }, prey,
            mayRam = others.filter { hunts.mayBeRammed(it, millis) }.map { it.carAt(millis) },
        )
        if (bot.isHeldUp && context.isBot(driver.id) && millis >= driver.hornReadyAt && random.chance(BOT_HORNS_PER_TICK)) {
            driver.hornReadyAt = millis + BOT_HORN_PAUSE_MS
            for (flash in 0..if (random.chance(BOT_FLASHES_TWICE)) 1 else 0) {
                driver.hornPlan += millis + flash * 2 * BOT_FLASH_MS to true
                driver.hornPlan += millis + (flash * 2 + 1) * BOT_FLASH_MS to false
            }
        }
        flashHorn(driver, millis)
        val isWaiting = isFree && context.isBot(driver.id) && aheadOfPeople(car.state, millis) > BOTS_WAIT_AHEAD
        if (!isWaiting && car.boost()) {
            driver.boostUntil = car.boostUntil
            context.broadcast(RacerFrame.Boost(driver.hex, now(), startsAt + car.boostUntil))
        }
    }

    /** Whoever drives for a person takes no risks. */
    private fun characterFor(driver: RacerDriver): RacerCharacter =
        if (context.isBot(driver.id)) characters.getValue(driver.id) else RacerCharacter.CAREFUL

    /** Every race has all of them, and the heavy cars go to those who ram. */
    private fun dealCharacters(): Map<ObjectId, RacerCharacter> {
        val bots = drivers.filter { context.isBot(it.id) }.sortedBy { it.values.weight }
        val shuffled = RacerCharacter.entries.filter { it != RacerCharacter.RAMMER }.shuffled(random)
        return bots.withIndex().associate { (index, bot) ->
            bot.id to if (bots.size - index <= (bots.size + 1) / RacerCharacter.entries.size) RacerCharacter.RAMMER else shuffled[index % shuffled.size]
        }
    }

    // ── End ──

    /**
     * Nobody has to arrive, so there is a longest time, and a shorter one as soon as somebody has.
     * Keywords: end, longest, time, finish, limit, millis
     */
    private fun lastMoment(): Long {
        val longest = if (finish == null) LONGEST_MS else FINISH_LEAST_MS + (finish * FINISH_MS_PER_METRE).toLong()
        return minOf(longest, drivers.mapNotNull { it.finishedAt }.minOrNull()?.plus(AFTER_FIRST_MS) ?: longest)
    }

    /**
     * As [lastMoment], in server time.
     * Keywords: end, server, time, finish, limit
     */
    private fun endsAt(): Long = startsAt + lastMoment()

    /** Nobody has to watch computer drivers drive on. */
    private fun isDecided(millis: Long): Boolean {
        val driving = drivers.filter { it.isDriving }
        val isOver = driving.none { !context.isBot(it.id) } || when (mode) {
            RacerMode.FINISH -> millis >= lastMoment()
            RacerMode.LAST_DRIVER -> drivers.size > 1 && driving.size <= 1 || millis >= lastMoment()
            RacerMode.FREE -> false
        }
        if (!isOver) return false.also { decidedAt = null }
        val since = decidedAt ?: millis.also { decidedAt = it }
        return millis - since >= LATE_MS
    }

    private fun end() {
        val standings = drivers.filterNot { isFree }.ranked(order()) { driver, place ->
            RacerFrame.Standing(driver.hex, place, metresOf(driver).toInt().coerceAtLeast(0), driver.finishedAt, driver.rams, driver.closePasses, isOut = driver.outAt != null)
        }
        val matchEnd = RacerFrame.MatchEnd(standings.filter { it.place == 1 }.map { it.userId }, standings)
        context.finish(matchEnd, matchEnd.winnerIds)
    }

    private fun metresOf(driver: RacerDriver): Double = if (finish != null && driver.finishedAt != null) finish else driver.progress.coerceAtMost(finish ?: Double.MAX_VALUE)

    private fun order(): Comparator<RacerDriver> {
        if (mode == RacerMode.LAST_DRIVER) {
            val outOrder = drivers.outOrder(SAME_MOMENT_MS) { it.outAt }
            return compareByDescending<RacerDriver> { outOrder.getValue(it) }.thenByDescending { metresOf(it) }
        }
        return compareBy<RacerDriver> { it.finishedAt ?: Long.MAX_VALUE }.thenBy { it.outAt != null }.thenByDescending { metresOf(it) }
    }

    /**
     * Null for a spectator. Not private, so that a test can put a car where no phone gets it yet.
     * Keywords: find, driver, user, id
     */
    internal fun driverOf(userId: ObjectId): RacerDriver? = drivers.find { it.id == userId }

    companion object {
        const val LEAD_MS = 4_000L

        /** In a free ride: meters a computer driver may be ahead of the foremost person, how fast it goes on then, and from where on it stands. */
        const val BOTS_WAIT_AHEAD = 300.0
        const val BOTS_STAND_AHEAD = 500.0

        /** In meters a second: a bot that should stand brakes down to this. */
        private const val ROLLS_ON = 0.2
        const val BOTS_WAIT_SPEED = 30 * KMH

        /** A computer driver on the land: in radians from the direction of the road to where it heads, and how fast. */
        const val BACK_TO_ROAD_ANGLE = 1.0
        const val BACK_TO_ROAD_SPEED = 50 * KMH
        private const val BOT_STUCK_MS = 2_000L
        private const val BOT_BACKS_MS = 1_500L
        private const val BOT_GOES_PAST_MS = 4_000L

        /** Cars on the road at once, computer drivers too. */
        const val MOST_DRIVERS = 8

        /** Not longer: a phone that stays silent on purpose would never be out. */
        const val LAST_HEALTH_KEPT_MS = 30_000L
        const val ROW_LENGTH = 9.0

        /** So many in a row on the parking lot at least, so that eight cars need only two rows with a single lane too. */
        private const val LOT_COLUMNS = 4
        const val DRIVEN_EVERY_MS = 100L

        /** Reports so old still count: after a stall of the network they all come at once (user 2026-12-30). */
        const val MAX_AGE_MS = 2_000L

        /** From this age on a report is one from a stall. */
        const val LATE_FROM_MS = 600L

        /** Without a word for so long the server drives on: as long as reports count, or a stall would cost the phone its wheel. [GONE_MS]: without a connection. */
        const val SILENT_MS = MAX_AGE_MS
        const val GONE_MS = 1_000L

        const val AFTER_FIRST_MS = 60_000L

        /** The button comes after 3 s, but the last reports of a phone may still be on their way. */
        const val STUCK_MS = 2_500L
        const val BACK_ON_ROAD_PAUSE_MS = 3_000L

        /** In whole meters. */
        private const val FREE_PLACE_WITHIN = 60

        /** In meters: between two legs of a pass the nearest place of the road jumps, but never by more. And at most so many of them pass for a meter that is driven. */
        private const val MOST_PLACE_JUMP = 1_500.0
        private const val MOST_GAIN = 10.0

        /** By then the [RacerChaser] has caught everybody. */
        const val LONGEST_MS = 10 * 60_000L
        const val FINISH_LEAST_MS = 2 * 60_000L
        const val FINISH_MS_PER_METRE = 90
        private const val LATE_MS = 1_000L
        private const val SAME_MOMENT_MS = 300L
        private const val RAM_PAUSE_MS = 400L

        /** Softer ones don't count in the standings. */
        private const val REAL_RAM = 2.5
        private const val APART = 3.0
        private const val APART_GAP = CAR_WIDTH / 2

        /** In meters: with more than this between their heights one car is above the other (user 2026-12-30). */
        private const val FLIES_ABOVE = 1.8

        /** In meters: so far behind a ramp truck a car may still be in the air. */
        const val RAMP_JUMP = 120.0

        const val AFTER_BOOST_MS = 5_000L

        /** From the boost of the fastest car down to the top speed of the slowest one it takes about 6 s. */
        const val AFTER_CAR_CHANGE_MS = 8_000L

        /** A push from behind makes faster than the gas can, see [RacerCar.pushed]. */
        private const val PUSH_ROOM = BOOST_EXTRA
        /** From the last place a phone told to the edge its car fell over, in meters across the way and along it. */
        const val NEAR_EDGE = 1.5
        const val NEAR_FALL = 2.0

        /** Drifting out of a sharp bend with the wheel turned the same way, or into a shortcut at full speed. */
        private const val MOST_SIDEWAYS = 45.0

        /** Radians per second: the hardest hit and the wheel together stay far below it. */
        private const val MOST_TURN_SPEED = 10.0
        private const val NEAR_ALONG = 14.0
        private const val NEAR_BESIDE = 1.5

        private const val BOT_PAINTS = 12
        private const val BOT_HORNS_PER_TICK = 0.03
        private const val BOT_HORN_PAUSE_MS = 4_000L
        private const val BOT_FLASH_MS = 250L
        private const val CORRECTION_LOG_PAUSE_MS = 10_000L
        private const val BOT_FLASHES_TWICE = 0.3

        const val BAD_DRIVE = "BAD_DRIVE"
        const val NOT_READY = "NOT_READY"
        const val OUT = "OUT"
    }
}
