package com.lerchenflo.schneaggchatv3server.games.live.racer

import com.lerchenflo.schneaggchatv3server.games.live.engine.chance
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.round
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * The names are values of a lobby setting. [gap]: meters between two vehicles of a lane at the start, on average.
 * [jamEvery]: meters from one traffic jam to the next, null for none. [mostEmpty]: so long the own side may be empty where vehicles come up.
 * NONE: a road without other vehicles, only the wreck of a destroyed driver lies on it.
 */
enum class TrafficDensity(val gap: Double, val jamEvery: Double?, val mostEmpty: Double) {
    NONE(Double.POSITIVE_INFINITY, null, Double.POSITIVE_INFINITY),
    LIGHT(150.0, null, 200.0),
    NORMAL(90.0, 5_000.0, 110.0),
    DENSE(45.0, 2_500.0, 110.0),
    RUSH_HOUR(32.0, 1_500.0, 110.0);

    val hasTraffic: Boolean get() = this != NONE
}

/**
 * Only on the server: which vehicles come, and what they do on the way. Times in milliseconds since the start of the race.
 * [isEndless]: a race without a line, which starts with more room and ends in the thick of it.
 * On a pass, a road with hairpins, all traffic is as slow as the hairpins need it, also between them: like that nobody has to be told of a speed at every one.
 */
class RacerFlow(
    private val density: TrafficDensity, private val random: Random, private val isEndless: Boolean = false, private val lanes: Int = NORMAL_LANES,
    private val rules: RaceRules = RaceRules(lanes = lanes),
) {

    class News(val added: List<Vehicle>, val changed: List<Vehicle>, val jams: List<Jam>)

    private class Row(val isOncoming: Boolean, val lane: Int) {
        var nextGap = 0.0
    }

    /** What a vehicle does about somebody's light horn. It makes up its mind once: hammering the button changes nothing. */
    private enum class Mood { MAKES_ROOM, STAYS, GRUMPY }

    private class RollingWreck(val speed: Double, val from: Long)

    private class Wish(val flasher: String, val until: Long)

    /** The lane in front of somebody who flashed: for a while nobody pulls into it. */
    private class ClearedLane(val lane: Int, private val driver: CarState, private val at: Long) {
        fun reaches(place: Double, millis: Long): Boolean {
            val ahead = place - (driver.place + driver.speed * (millis - at) / 1000)
            return millis <= at + CLEARED_MS && ahead in 0.0..maxOf(HORN_REACH, driver.speed * HORN_SECONDS)
        }
    }

    /** None without traffic, so nobody ever comes. */
    private val rows = if (density.hasTraffic) listOf(false, true).flatMap { side -> (0 until lanes).map { Row(side, it) } } else emptyList()
    private val all = LinkedHashMap<Int, Vehicle>()

    /** By vehicle and by who flashed. */
    private val moods = HashMap<Pair<Int, String>, Mood>()
    private val clearedLanes = HashMap<String, ClearedLane>()
    private val cutInAt = HashMap<String, Long>()

    /** Vehicles that indicate and look for room. */
    private val wishes = HashMap<Int, Wish>()
    private val jams = RacerJams(density.jamEvery.takeIf { rules.road.curves != RoadCurves.EXTREME }, random)
    private val stretches = RacerStretches(random)
    private val accidents = RacerAccidents(lanes, random)
    private val rampTrucks = RacerRampTrucks(lanes, density.hasTraffic, rules)
    private val isPass = rules.road.curves == RoadCurves.EXTREME

    /** Oncoming ones that drive close to the edge of the road, so that it is no safe place. */
    private val edgeDrivers = HashSet<Int>()

    /** Cars of an accident that nobody has pushed away yet. */
    private val accidentCars = HashSet<Int>()

    /** An edge driver has an [Vehicle.aside] too, but is in no jam. */
    val Vehicle.isQueued: Boolean get() = aside != null && kind != VehicleKind.WRECK && id !in edgeDrivers
    private val jamSpeed = RacerJams.fastestInJam(isPass)
    private val slowest = if (isPass) SLOWEST_ON_PASS else SLOWEST

    /** Changed, and not told yet. */
    private val untold = LinkedHashMap<Int, Vehicle>()
    private var toldAt = 0L
    private var joinedAt = 0L

    /** What each one drives on a free road, less for somebody who had to fall back. */
    private val wantedSpeeds = HashMap<Int, Double>()
    private val rollingWrecks = HashMap<Int, RollingWreck>()

    /** After a crash that did not throw them off the road. */
    private val standsUntil = HashMap<Int, Long>()

    /** With a single lane: on the shoulder for a light horn, until then. */
    private val pulledOver = HashMap<Int, Long>()

    /** Who ran into which vehicle, and when that counts again. */
    private val crashedUntil = HashMap<Pair<String, Int>, Long>()
    private var lastId = 0
    private var movedAt = 0L
    private var followedAt = 0L
    private var wallsSoughtAt = 0L

    val vehicles: Collection<Vehicle> get() = all.values

    fun find(id: Int): Vehicle? = all[id]

    fun isInJam(car: CarState, millis: Long): Boolean =
        car.x > 0 && car.isOnRoad(lanes) && all.values.any { it.isQueued && !it.isOncoming && abs(it.placeAt(millis) - car.place) < BESIDE_QUEUE }

    /** The road before the start. */
    fun fill() {
        if (!density.hasTraffic) return
        for (row in rows) {
            var place = if (row.isOncoming) FIRST_ONCOMING else FIRST_OWN
            while (true) {
                place += gap(row, place)
                if (place > SENT_AHEAD) break
                spawn(row, place, millis = 0, openSeconds = FIRST_OPEN_SECONDS)
            }
            row.nextGap = gap(row, place)
        }
        val own = all.values.filter { !it.isOncoming }.map { it.place }.sorted()
        for ((one, next) in (listOf(FIRST_OWN) + own + SENT_AHEAD).zipWithNext()) {
            val pieces = ceil((next - one) / density.mostEmpty).toInt()
            for (piece in 1 until pieces) spawn(rows[random.nextInt(lanes)], one + (next - one) * piece / pieces, millis = 0, openSeconds = FIRST_OPEN_SECONDS)
        }
    }

    /** [first] and [last]: places of the drivers. */
    fun advance(millis: Long, first: Double, last: Double, cars: List<CarOnRoad>): News {
        // The parking lot has no traffic: there the oncoming one is gone at the start
        val from = if (rules.hasLot) maxOf(0.0, last - KEPT_BEHIND) else last - KEPT_BEHIND
        // A ramp truck waits also when the foremost driver has left: no other one would come there
        all.values.removeAll { it.placeAt(millis) !in from..if (it.isRampTruck) Double.POSITIVE_INFINITY else first + GONE_AHEAD }
        wantedSpeeds.keys.retainAll(all.keys)
        moods.keys.retainAll { (id, _) -> id in all }
        wishes.keys.retainAll(all.keys)
        edgeDrivers.retainAll(all.keys)
        accidentCars.retainAll(all.keys)
        standsUntil.keys.retainAll(all.keys)
        val horizon = first + SENT_AHEAD
        val newJams = jams.comeUp(horizon, isHeld = all.values.any { it.isRampTruck && horizon in it.place - JAM_ENDS_BEFORE_RAMP..it.place + FREE_AFTER_RAMP })
        // Only with drivers many kilometers apart, all between them stays
        val isFull = all.size >= MOST_VEHICLES
        val standing = if (isFull) emptyList() else comeAccident(horizon, millis) + listOfNotNull(comeRampTruck(horizon, millis))
        val added = standing + if (isFull) emptyList() else rows.mapNotNull { row -> comeNext(row, horizon, millis) }
        val changed = untold
        rollOut(millis).forEach { changed[it.id] = it }
        if (millis >= joinedAt + JOIN_EVERY_MS) {
            joinedAt = millis
            joinJams(millis).forEach { changed[it.id] = it }
        }
        slideInto(millis).forEach { changed[it.id] = it }
        clearRoad(millis).forEach { changed[it.id] = it }
        comeBack(millis, cars).forEach { changed[it.id] = it }
        leaveTheEdge(millis).forEach { changed[it.id] = it }
        goAroundWrecks(millis, cars).forEach { changed[it.id] = it }
        val inFront = inFront(millis)
        for (vehicle in all.values.toList()) if (vehicle.isDriven) follow(vehicle, inFront[vehicle.id].orEmpty(), millis, cars)?.let { changed[it.id] = it }
        for (id in wishes.keys.toList()) lookForRoom(all.getValue(id), millis, cars)?.let { changed[it.id] = it }
        followedAt = millis
        // Before the slow changes of lane: whoever falls back afterwards could close the way that was just found free
        if (millis - wallsSoughtAt >= WALLS_EVERY_MS) {
            wallsSoughtAt = millis
            openWalls(millis).forEach { changed[it.id] = it }
        }
        val seconds = (millis - movedAt) / 1000.0
        movedAt = millis
        for (vehicle in all.values.toList()) {
            if (vehicle.isOncoming || vehicle.isQueued || !vehicle.isDriven || vehicle.id in changed || vehicle.id in wishes || !random.chance(CHANGES_PER_SECOND * seconds)) continue
            moveOver(vehicle, millis, CALM_CHANGE, cars) { leavesAWay(vehicle, it, millis) }?.let { changed[it.id] = it }
        }
        return News(added, tellChanges(millis, added), newJams)
    }

    /** Only now and then, and of each vehicle only the last change: phones play over mobile data. */
    private fun tellChanges(millis: Long, added: List<Vehicle>): List<Vehicle> {
        untold.keys.retainAll(all.keys)
        if (millis < toldAt + TELL_EVERY_MS) return emptyList()
        toldAt = millis
        return untold.keys.map { all.getValue(it) }.minus(added.toSet()).also { untold.clear() }
    }

    // ── Light horn ──

    /** Most vehicles in the lane of [driver] make room, and nobody pulls into it, except for a few grumpy ones. */
    fun horn(flasher: String, driver: CarState, millis: Long, cars: List<CarOnRoad>): List<Vehicle> {
        if (driver.x < 0 || !driver.isOnRoad(lanes)) return emptyList()
        val lane = floor(driver.x / LANE_WIDTH).toInt().coerceAtMost(lanes - 1)
        val cleared = ClearedLane(lane, driver, millis)
        clearedLanes[flasher] = cleared
        val ahead = all.values.filter {
            val isTooLate = it.placeAt(millis) - driver.place < (driver.speed - it.speed) * LAST_REACTION_SECONDS
            !it.isOncoming && !it.isQueued && it.isDriven && !isTooLate && cleared.reaches(it.placeAt(millis), millis)
        }
        return ahead.sortedBy { it.placeAt(millis) }.mapNotNull { vehicle ->
            val goesTo = vehicle.change?.takeIf { millis < it.at && vehicle.id !in wishes }?.to
            val mood = moods.getOrPut(vehicle.id to flasher) { moodOf(vehicle) }
            when {
                goesTo == lane && mood != Mood.GRUMPY -> anchored(vehicle, millis, change = null)
                goesTo != null -> null
                vehicle.laneAt(millis) != lane -> if (mood == Mood.GRUMPY) cutIn(vehicle, lane, flasher, millis, cars) else null
                mood == Mood.GRUMPY -> if (vehicle.grumpy) null else show(vehicle.copy(grumpy = true))
                mood == Mood.MAKES_ROOM -> makeRoom(vehicle, flasher, millis, cars)
                else -> null
            }
        }
    }

    private fun moodOf(vehicle: Vehicle): Mood {
        val isHeavy = vehicle.kind == VehicleKind.TRUCK || vehicle.kind == VehicleKind.COACH || vehicle.kind == VehicleKind.CAR_WITH_TRAILER
        return when {
            random.chance(GRUMPY) -> Mood.GRUMPY
            random.chance(if (isHeavy) HEAVY_MAKES_ROOM else MAKES_ROOM) -> Mood.MAKES_ROOM
            else -> Mood.STAYS
        }
    }

    private fun makeRoom(vehicle: Vehicle, flasher: String, millis: Long, cars: List<CarOnRoad>): Vehicle? {
        if (vehicle.id in wishes || vehicle.lanesFrom(millis).size > 1) return null
        if (lanes == 1) return pullOver(vehicle, millis)
        moveOver(vehicle, millis, Haste(random.nextLong(FIRST_REACTION_MS, LAST_REACTION_MS), QUICK_LANE_CHANGE_MS, QUICK_GAP, QUICK_WALL_SECONDS), cars)?.let {
            moods[vehicle.id to flasher] = Mood.STAYS
            return it
        }
        val lane = vehicle.laneAt(millis)
        val (to, blocker) = lanesBeside(lane).filter { !isCleared(it, vehicle, millis) }.map { to -> to to inLane(false, to, millis).minByOrNull { abs(it.placeAt(millis) - vehicle.placeAt(millis)) } }
            .maxByOrNull { (_, blocker) -> blocker?.let { abs(it.placeAt(millis) - vehicle.placeAt(millis)) } ?: Double.MAX_VALUE } ?: return null
        wishes[vehicle.id] = Wish(flasher, millis + LOOKS_FOR_ROOM_MS)
        val isBlockerBehind = blocker != null && blocker.placeAt(millis) < vehicle.placeAt(millis)
        val speed = if (isBlockerBehind) vehicle.speed + ROOM_SPEED else maxOf(slowest * paceAt(vehicle.placeAt(millis)), vehicle.speed - ROOM_SPEED)
        return anchored(vehicle, millis, speed, LaneChange(millis + INDICATOR_MS, to, QUICK_LANE_CHANGE_MS))
    }

    /** With a single lane the shoulder is the only place to go to, for a while. */
    private fun pullOver(vehicle: Vehicle, millis: Long): Vehicle {
        pulledOver[vehicle.id] = millis + PULLED_OVER_MS
        return show(anchored(vehicle, millis).copy(aside = Aside(millis, from = 0.0, to = RacerJams.asideIn(vehicle.lane, vehicle.kind, lanes))))
    }

    /** Back into the lane when no driver is beside or right behind, unless it is in a jam by now. */
    private fun comeBack(millis: Long, cars: List<CarOnRoad>): List<Vehicle> {
        pulledOver.keys.retainAll(all.keys)
        return pulledOver.filterValues { millis >= it }.keys.mapNotNull { id ->
            val vehicle = all.getValue(id)
            val aside = vehicle.aside
            if (aside == null || vehicle.speed < jamSpeed) return@mapNotNull null.also { pulledOver -= id }
            if (aside.to == 0.0) {
                pulledOver -= id
                return@mapNotNull show(anchored(vehicle, millis).copy(aside = null))
            }
            if (cars.any { vehicle.placeAt(millis) - it.state.place in -CAR_BESIDE - it.length..PASSED_SOON }) return@mapNotNull null
            pulledOver[id] = millis + ASIDE_MS
            show(anchored(vehicle, millis).copy(aside = Aside(millis, from = aside.to, to = 0.0)))
        }
    }

    /** It indicates all the time, so its change is planned and put off again until there is room. */
    private fun lookForRoom(vehicle: Vehicle, millis: Long, cars: List<CarOnRoad>): Vehicle? {
        val planned = vehicle.change
        val wish = wishes.getValue(vehicle.id)
        if (planned == null || millis > wish.until) {
            wishes -= vehicle.id
            return anchored(vehicle, millis, change = null)
        }
        val haste = Haste(ROOM_SEEN_MS, QUICK_LANE_CHANGE_MS, QUICK_GAP, QUICK_WALL_SECONDS)
        if (!isCleared(planned.to, vehicle, millis) && hasRoom(vehicle, planned.to, millis, haste, cars)) {
            wishes -= vehicle.id
            moods[vehicle.id to wish.flasher] = Mood.STAYS
            return anchored(vehicle, millis, change = LaneChange(millis + haste.delay, planned.to, haste.lasts))
        }
        return if (planned.at - millis > PUT_OFF_MS) null else anchored(vehicle, millis, change = planned.copy(at = millis + INDICATOR_MS))
    }

    /** On purpose, but with enough time to react. */
    private fun cutIn(vehicle: Vehicle, lane: Int, flasher: String, millis: Long, cars: List<CarOnRoad>): Vehicle? {
        val isTooSoon = cutInAt[flasher]?.let { millis < it + CUT_IN_PAUSE_MS } == true
        val isBeside = abs(vehicle.laneAt(millis) - lane) == 1 && vehicle.lanesFrom(millis).size == 1
        val haste = Haste(CUT_IN_DELAY_MS, QUICK_LANE_CHANGE_MS, KEPT_GAP, WALL_SOON_SECONDS)
        if (isTooSoon || !isBeside || !hasRoom(vehicle, lane, millis, haste, cars)) return null
        cutInAt[flasher] = millis
        return show(anchored(vehicle, millis, change = LaneChange(millis + haste.delay, lane, haste.lasts)).copy(grumpy = true))
    }

    private fun show(vehicle: Vehicle): Vehicle = vehicle.also { all[it.id] = it }

    private fun isCleared(lane: Int, vehicle: Vehicle, millis: Long): Boolean =
        clearedLanes.values.any { it.lane == lane && it.reaches(vehicle.placeAt(millis), millis) }

    // ── Wrecks ──

    /**
     * The destroyed car of a driver rolls out for a moment and stays as an obstacle: mostly in its lane, on the shoulder when there would
     * be no way through any more. Null: in a jam or at a ramp truck there is no room for one, and on a shortcut it would block the way.
     * Keywords: wreck, destroyed, driver, obstacle, roll out, shoulder
     */
    fun leaveWreck(driverId: String, car: CarState, millis: Long): Vehicle? {
        val isNearJam = all.values.any { it.isQueued && abs(it.placeAt(millis) - car.place) < NO_WRECK_NEAR_JAM }
        val isNearRamp = car.x > 0 && all.values.any { it.isRampTruck && car.place - it.place in -NEXT_WRECK..LANDS_WITHIN }
        if (isNearJam || isNearRamp || !car.isOnRoad(lanes)) return null
        val slidesBack = car.x < 0 && random.chance(SLIDES_BACK)
        val isOncoming = car.x < 0 && !slidesBack
        val lane = if (slidesBack) 0 else floor(abs(car.x) / LANE_WIDTH).toInt().coerceAtMost(lanes - 1)
        val isTight = all.values.any { it.kind == VehicleKind.WRECK && it.isOncoming == isOncoming && abs(it.placeAt(millis) - car.place) < NEXT_WRECK }
        val isOnShoulder = lanes == 1 || isTight || random.chance(TO_SHOULDER)
        val restsIn = if (isOnShoulder) lanes - 1 else lane
        val x = if (isOncoming) -car.x else car.x
        val aside = Aside(millis, from = x - laneX(restsIn), to = if (isOnShoulder) SHOULDER_ASIDE else 0.0)
        val speed = if (isOncoming) THROWN_BACK else minOf(car.speed, WRECK_FASTEST) * WRECK_KEEPS
        val wreck = Vehicle(++lastId, VehicleKind.WRECK, isOncoming, restsIn, millis, car.place, speed, change = null, look = 0, hasHazards = true, driverId = driverId, aside = aside)
        rollingWrecks[wreck.id] = RollingWreck(speed, millis)
        return show(wreck)
    }

    /** Somebody drove into it. */
    fun pushWreck(id: Int, speed: Double, millis: Long) {
        if (all[id]?.kind == VehicleKind.WRECK) rollingWrecks[id] = RollingWreck(speed * PUSHED_WITH, millis)
    }

    private fun rollOut(millis: Long): List<Vehicle> {
        rollingWrecks.keys.retainAll(all.keys)
        return rollingWrecks.toList().mapNotNull { (id, rolling) ->
            val wreck = all.getValue(id)
            if (millis < wreck.at + ROLL_STEP_MS) return@mapNotNull null
            val left = (1 - (millis - rolling.from).toDouble() / ROLL_OUT_MS).coerceAtLeast(0.0)
            if (left == 0.0) rollingWrecks -= id
            anchored(wreck, millis, speed = rolling.speed * left)
        }
    }

    private val Vehicle.isOnShoulder: Boolean get() = kind == VehicleKind.WRECK && (aside?.to ?: 0.0) >= SHOULDER_ASIDE

    /**
     * Everybody who comes up to a wreck or a ramp truck in their lane looks for another lane, also on the other side of the road.
     * Keywords: around, wreck, ramp, truck, obstacle, lane, change, traffic
     */
    private fun goAroundWrecks(millis: Long, cars: List<CarOnRoad>): List<Vehicle> {
        val wrecks = all.values.filter { !it.isDriven && !it.isOnShoulder }
        if (wrecks.isEmpty()) return emptyList()
        return all.values.filter { it.isDriven && !it.isQueued && it.id !in wishes }.mapNotNull { vehicle ->
            val direction = if (vehicle.isOncoming) -1 else 1
            val inTheWay = wrecks.filter {
                it.blocks(vehicle.isOncoming, vehicle.laneAt(millis), millis) && (it.placeAt(millis) - vehicle.placeAt(millis)) * direction in 0.0..if (it.isRampTruck) SEES_RAMP else SEES_WRECK
            }
            if (inTheWay.isEmpty()) null else moveOver(vehicle, millis, if (inTheWay.all { it.isRampTruck }) AROUND_RAMP else AROUND_WRECK, cars)
        }
    }

    // ── Out of control ──

    /** Wrecks, ramp trucks and whoever slid have no driver. */
    private val Vehicle.isDriven: Boolean get() = kind != VehicleKind.WRECK && !isRampTruck && slide == null

    /** Parked, nothing moves it. */
    private val Vehicle.isRampTruck: Boolean get() = kind == VehicleKind.RAMP_TRUCK

    /**
     * [striker] with the name [by] ran into the vehicle. Null: its driver keeps control, or the two are still at the same crash.
     * Keywords: crash, hit, slide, control, vehicle, striker
     */
    fun crash(id: Int, by: String, striker: Striker, millis: Long): Vehicle? {
        val vehicle = all[id]?.takeUnless { it.isRampTruck } ?: return null
        if (millis < (crashedUntil[by to id] ?: 0) || millis < vehicle.at && vehicle.slide != null) return null
        crashedUntil[by to id] = millis + SAME_CRASH_MS
        return slideAfter(vehicle, striker, millis, lanes)?.let(::slides)
    }

    /** Too heavy to be thrown off the road, but it doesn't push the car along either. Drives on after a while. */
    fun stopAfterCrash(id: Int, millis: Long): Vehicle? {
        val vehicle = all[id]?.takeIf { it.isDriven } ?: return null
        val at = maxOf(millis, vehicle.at)
        standsUntil[id] = at + STANDS_AFTER_CRASH_MS
        return show(anchored(vehicle, at, speed = 0.0).copy(hasHazards = true))
    }

    private fun slides(vehicle: Vehicle): Vehicle {
        wishes -= vehicle.id
        pulledOver -= vehicle.id
        wantedSpeeds -= vehicle.id
        accidentCars -= vehicle.id
        val slide = vehicle.slide!!
        return show(vehicle.copy(place = vehicle.place.rounded(), speed = vehicle.speed.rounded(), slide = slide.copy(fromX = slide.fromX.rounded(), toX = slide.toX.rounded(), fromTurns = slide.fromTurns.rounded(), toTurns = slide.toTurns.rounded())))
    }

    /** Whoever slides into others takes them along, and so does whoever cannot stop in time. */
    private fun slideInto(millis: Long): List<Vehicle> {
        crashedUntil.values.removeAll { it < millis }
        return all.values.filter { it.slide != null }.flatMap { sliding ->
            all.values.filter { it.id != sliding.id && abs(it.placeAt(millis) - sliding.placeAt(millis)) < LONGEST_VEHICLE && touch(it, sliding, millis) }.flatMap { other ->
                val (one, two) = strikerOf(sliding, millis) to strikerOf(other, millis)
                listOfNotNull(crash(other.id, "${sliding.id}", one, millis), crash(sliding.id, "${other.id}", two, millis))
            }
        }
    }

    private fun touch(one: Vehicle, other: Vehicle, millis: Long): Boolean =
        overlap(one.xAt(millis) - other.xAt(millis), one.widthAt(millis), other.widthAt(millis)) > PASSES_WITH &&
            overlap(one.placeAt(millis) - other.placeAt(millis), one.lengthAt(millis), other.lengthAt(millis)) > 0

    /** Where cars that slid leave no lane open they are moved to the edge of the road after a while, one after the other. */
    private fun clearRoad(millis: Long): List<Vehicle> {
        val standing = all.values.filter { vehicle -> vehicle.id !in accidentCars && vehicle.slide?.let { millis > it.endsAt + STANDS_MS } == true }
        return standing.mapNotNull { vehicle ->
            val isOncoming = vehicle.xAt(millis) < 0
            val beside = all.values.filter { !it.isDriven && abs(it.placeAt(millis) - vehicle.placeAt(millis)) < WALL_GAP + LONGEST_VEHICLE }
            val isClosed = (0 until lanes).all { lane -> beside.any { it.blocks(isOncoming, lane, millis) } }
            val edge = railX(lanes) - vehicle.kind.width / 2
            val isAside = abs(vehicle.xAt(millis)) > edge - 0.1 && vehicle.widthAt(millis) < vehicle.kind.width + 0.1
            if (!isClosed || isAside) return@mapNotNull null
            val turns = vehicle.slide!!.toTurns
            show(vehicle.copy(at = millis, place = vehicle.placeAt(millis).rounded(), speed = 0.0, slide = Slide(millis, vehicle.xAt(millis), if (isOncoming) -edge else edge, turns, round(turns * 2) / 2, MOVED_AWAY_MS)))
        }
    }

    // ── New ones ──

    private fun comeNext(row: Row, horizon: Double, millis: Long): Vehicle? {
        val farthest = inLane(row.isOncoming, row.lane, millis).maxOfOrNull { it.placeAt(millis) }
        jams.at(row.isOncoming, horizon)?.let { return queueUp(row, it, horizon, farthest, millis) }
        if (farthest != null && horizon - farthest < row.nextGap && !(isEmptyAt(horizon, millis) && !row.isOncoming)) return null
        return spawn(row, horizon, millis)?.also { row.nextGap = gap(row, horizon) }
    }

    private fun comeAccident(place: Double, millis: Long): List<Vehicle> {
        if (!density.hasTraffic) return emptyList()
        val accident = accidents.comeUp(place) { isFreeForAccident(place, millis) } ?: return emptyList()
        return accident.cars.map { car ->
            val x = car.x.rounded()
            val slide = Slide(millis, fromX = x, toX = x, fromTurns = car.turns, toTurns = car.turns, lasts = 1)
            show(Vehicle(++lastId, car.kind, isOncoming = true, car.lane.coerceAtMost(lanes - 1), millis, (place + car.ahead).rounded(), speed = 0.0, change = null, random.nextInt(LOOKS), hasHazards = true, slide = slide))
        }.onEach { accidentCars += it.id }
    }

    /**
     * A ramp truck that comes into sight, if one does. It stands on the road before the traffic comes that far, so its lane is empty and all others see it early.
     * Keywords: ramp, truck, spawn, parked, jump, horizon
     */
    private fun comeRampTruck(horizon: Double, millis: Long): Vehicle? {
        val place = rampTrucks.comeUp(horizon + RAMP_SENT_AHEAD) { isFreeForRamp(it, millis) } ?: return null
        return show(Vehicle(++lastId, VehicleKind.RAMP_TRUCK, isOncoming = false, lanes - 1, millis, place.rounded(), speed = 0.0, change = null, look = place.toInt() % LOOKS, hasHazards = true))
    }

    /**
     * Not in front of a jam, which would come up to it, not beside an accident or a wreck, and nobody is in the way there.
     * Keywords: free, ramp, truck, jam, accident, wreck, room
     */
    private fun isFreeForRamp(place: Double, millis: Long): Boolean =
        place - jams.lastEnd > JAM_ENDS_BEFORE_RAMP && all.values.none { abs(it.placeAt(millis) - place) < if (it.isDriven) LONGEST_VEHICLE + KEPT_GAP else FREE_FOR_RAMP }

    /**
     * Not where a shortcut leaves the road on that side or a hairpin is, and not into a jam, somebody or next to a ramp truck.
     * Keywords: free, accident, shortcut, jam, hairpin, ramp, room
     */
    private fun isFreeForAccident(place: Double, millis: Long): Boolean {
        val isAtShortcut = rules.shortcuts.all.any { it.side < 0 && place in it.from - FREE_FOR_ACCIDENT..it.to + FREE_FOR_ACCIDENT }
        val isTaken = all.values.any { it.isOncoming && place - it.placeAt(millis) < if (it.isQueued) ACCIDENT_BEHIND_JAM else FREE_FOR_ACCIDENT }
        val isAtRamp = all.values.any { it.isRampTruck && abs(it.place - place) < FREE_FOR_RAMP }
        return !isAtShortcut && !isTaken && !isAtRamp && jams.at(isOncoming = true, place) == null && !isAtHairpin(place, place)
    }

    private fun isAtHairpin(from: Double, to: Double): Boolean =
        rules.road.hairpins.any { it.from - BEFORE_HAIRPIN < maxOf(from, to) && it.to + BEFORE_HAIRPIN > minOf(from, to) }

    /** Nobody drives alone on the own side for long. */
    private fun isEmptyAt(horizon: Double, millis: Long): Boolean = all.values.none { !it.isOncoming && it.placeAt(millis) > horizon - density.mostEmpty }

    /** One more in the jam, which already has its emergency lane. */
    private fun queueUp(row: Row, jam: Jam, horizon: Double, farthest: Double?, millis: Long): Vehicle? {
        if (farthest != null && horizon - farthest < row.nextGap) {
            row.nextGap = minOf(row.nextGap, FIRST_IN_JAM_GAP)
            return null
        }
        val kind = kindFor(row.lane, horizon)
        row.nextGap = kind.length / 2 + ROLLING.maxOf { it.length } / 2 + random.nextDouble(JAM_LEAST_GAP, JAM_MOST_GAP)
        val aside = RacerJams.asideIn(row.lane, kind, lanes).let { Aside(millis - ASIDE_MS, from = it, to = it) }
        val hasHazards = horizon - jam.from < HAZARDS_AT_END || random.chance(HAZARDS_INSIDE)
        return show(Vehicle(++lastId, kind, row.isOncoming, row.lane, millis, horizon.rounded(), jam.speed.rounded(), change = null, random.nextInt(LOOKS), hasHazards = hasHazards, aside = aside))
    }

    /**
     * Whoever comes up behind a jam opens the emergency lane before the queue closes, and switches the hazard lights on. So does one right ahead
     * of it that never gets faster than the jam: it would stay in the emergency lane all the way.
     * Keywords: jam, queue, join, emergency lane, hazard lights, aside, slow
     */
    private fun joinJams(millis: Long): List<Vehicle> = listOf(false, true).flatMap { isOncoming ->
        val direction = if (isOncoming) -1 else 1
        val (queued, coming) = all.values.filter { it.isOncoming == isOncoming }.filter { it.isDriven }.partition { it.isQueued }
        // Not behind one that is still on its way to the jam, or all traffic would line up one after the other
        val places = queued.filter { it.speed < jamSpeed }.map { it.placeAt(millis) }
        coming.filter { vehicle ->
            val ahead = places.map { (it - vehicle.placeAt(millis)) * direction }
            // Between two parts of a jam it would block the emergency lane until it has come up to the next one
            val isInGap = ahead.any { it in -LONGEST_GAP_IN_JAM..0.0 } && ahead.any { it in 0.0..LONGEST_GAP_IN_JAM }
            val staysWithJam = (wantedSpeeds[vehicle.id] ?: 0.0) <= jamSpeed && ahead.any { it in -JOINS_AHEAD..0.0 }
            isInGap || staysWithJam || ahead.any { it in 0.0..JOINS_AHEAD }
        }.map { vehicle ->
            wishes -= vehicle.id
            edgeDrivers -= vehicle.id
            // Whoever is between two lanes goes on from there, or it would stand in the emergency lane until its change is over
            val lane = vehicle.change?.takeIf { millis >= it.at }?.to ?: vehicle.lane
            val from = (vehicle.xAt(millis) * direction - laneX(lane)).rounded()
            show(anchored(vehicle, millis, change = null).copy(lane = lane, hasHazards = true, aside = Aside(millis, from, to = RacerJams.asideIn(lane, vehicle.kind, lanes))))
        }
    }

    /** Denser with the distance and by the stretch, on the other side less than on the own. */
    private fun gap(row: Row, place: Double): Double {
        val average = density.gap * crowding(place) * stretches.gapAt(place) * if (row.isOncoming) ONCOMING_GAP else 1.0
        val gap = maxOf(LEAST_GAP, average * (0.5 + random.nextDouble()))
        // With a single lane the only way past is the oncoming one
        return if (lanes > 1) gap else if (row.isOncoming) gap + ROOM_TO_OVERTAKE else gap * SINGLE_LANE_GAP
    }

    private fun crowding(place: Double): Double {
        val share = (place / DENSEST_AT).coerceIn(0.0, 1.0)
        return if (isEndless) ENDLESS_START * (1 - ENDLESS_DENSER * share) else 1 - DENSER * share
    }

    /** Only small cars next to the middle of the road. */
    private fun kindFor(lane: Int, place: Double): VehicleKind = when {
        lane == 0 && lanes > 1 -> VehicleKind.SMALL_CAR
        stretches.kindAt(place) == StretchKind.TRUCKS && random.chance(TRUCKS_AMONG_TRUCKS) -> VehicleKind.TRUCK
        random.chance(WITH_TRAILER) -> VehicleKind.CAR_WITH_TRAILER
        else -> ROLLING.random(random)
    }

    /**
     * Kilometers per hour in this lane, the slowest one is always the outer one.
     * Keywords: speed, lane, range, traffic, oncoming, pass
     */
    private fun speedsIn(row: Row): ClosedFloatingPointRange<Double> = when {
        lanes == 1 -> if (isPass) SINGLE_SPEEDS_ON_PASS else if (row.isOncoming) SINGLE_ONCOMING_SPEEDS else SINGLE_OWN_SPEEDS
        else -> (if (isPass) SPEEDS_ON_PASS else if (row.isOncoming) ONCOMING_SPEEDS else OWN_SPEEDS)[round(row.lane * 2.0 / (lanes - 1)).toInt()]
    }

    /**
     * A new vehicle at [place], as fast as its lane and its kind allow. Null: there is no room for it now.
     * Keywords: spawn, new, vehicle, traffic, speed, truck, trailer
     */
    private fun spawn(row: Row, place: Double, millis: Long, openSeconds: Int = 0): Vehicle? {
        val kind = kindFor(row.lane, place)
        val range = speedsIn(row)
        val most = when (kind) {
            VehicleKind.TRUCK, VehicleKind.COACH -> minOf(range.endInclusive, if (row.isOncoming) ONCOMING_HEAVY_SPEED else HEAVY_SPEED)
            VehicleKind.CAR_WITH_TRAILER -> minOf(range.endInclusive, if (row.isOncoming) ONCOMING_TRAILER_SPEED else TRAILER_SPEED)
            else -> range.endInclusive
        }
        val wanted = (range.start + random.nextDouble() * (most - range.start).coerceAtLeast(0.0)) * KMH * paceAt(place)
        val nearest = inLane(row.isOncoming, row.lane, millis).filter { it.placeAt(millis) <= place }.minByOrNull { place - it.placeAt(millis) }
        // Whoever drives behind the other one must not catch up while somebody sees it
        val speed = if (nearest == null) wanted else ((place - nearest.placeAt(millis)) / MEET_SECONDS).let { room ->
            when {
                !row.isOncoming -> maxOf(wanted, nearest.speed - room)
                nearest.isQueued -> wanted
                else -> minOf(wanted, nearest.speed + room)
            }
        }
        val vehicle = Vehicle(lastId + 1, kind, row.isOncoming, row.lane, millis, place.rounded(), speed.rounded(), change = null, look = random.nextInt(LOOKS))
        if (!row.isOncoming && wallAt(vehicle, row.lane, millis, openSeconds) != null) return null
        lastId++
        wantedSpeeds[vehicle.id] = speed / paceAt(place)
        return show(if (row.isOncoming && row.lane == lanes - 1 && random.chance(AT_THE_EDGE)) toTheEdge(vehicle, millis) else vehicle)
    }

    private fun toTheEdge(vehicle: Vehicle, millis: Long): Vehicle {
        val farthest = railX(lanes) - EDGE_ROOM - vehicle.kind.width / 2 - laneX(vehicle.lane)
        val aside = (farthest * random.nextDouble(LEAST_TO_EDGE, 1.0)).rounded()
        edgeDrivers += vehicle.id
        return vehicle.copy(aside = Aside(millis - ASIDE_MS, from = aside, to = aside))
    }

    private fun inLane(isOncoming: Boolean, lane: Int, millis: Long): List<Vehicle> =
        all.values.filter { it.blocks(isOncoming, lane, millis) }

    /** Whoever slid blocks what it stands on, on both sides of the road. */
    private fun Vehicle.blocks(isOncoming: Boolean, lane: Int, millis: Long): Boolean = when (val slide = slide) {
        null -> this.isOncoming == isOncoming && uses(lane, millis)
        else -> listOf(xAt(millis), slide.toX).any { overlap(it - laneX(lane, isOncoming), widthAt(maxOf(millis, slide.endsAt)), LANE_CORE) > 0 }
    }

    private fun Vehicle.laneAt(millis: Long): Int = if (id in wishes) lane else change?.to ?: lane

    /** Whoever only looks for room does not need the other lane yet. */
    private fun Vehicle.uses(lane: Int, millis: Long): Boolean = when {
        isOnShoulder -> false
        laneAt(millis) == lane -> true
        else -> this.lane == lane && isChanging(millis)
    }

    private fun Vehicle.isChanging(millis: Long): Boolean = id !in wishes && change?.let { millis < it.endsAt } == true

    /**
     * Around the emergency lane of a jam there are no walls, and a ramp truck is none: it is a way itself. When all three lanes are closed at the same place with [vehicle] in [lane], within the next [seconds]. Null: never.
     * Keywords: wall, closed, lanes, beside, way, through, block
     */
    private fun wallAt(vehicle: Vehicle, lane: Int, millis: Long, seconds: Int): Long? {
        if (vehicle.isQueued || lanes == 1) return null
        val place = vehicle.placeAt(millis)
        val reach = WALL_GAP + LONGEST_VEHICLE + MOST_FASTER * seconds
        val near = all.values.filter { (!it.isOncoming || it.slide != null) && !it.isQueued && !it.isRampTruck && it.id != vehicle.id && abs(it.placeAt(millis) - place) < reach }
        val isInTwoLanes = lane != vehicle.lane && vehicle.isChanging(millis)
        val others = (0 until lanes).filter { it != lane && !(isInTwoLanes && it == vehicle.lane) }.map { other -> near.filter { it.blocks(false, other, millis) } }
        if (others.any { it.isEmpty() }) return null
        return (0..seconds * 2).map { millis + it * 500L }.firstOrNull { at ->
            others.all { row -> row.any { it.isBesideAt(at, vehicle) } }
        }
    }

    /** Whoever brakes on the way can close the road later: then the last of the three falls back in time. */
    private fun openWalls(millis: Long): List<Vehicle> {
        val own = all.values.filter { !it.isOncoming && !it.isQueued && !it.isOnShoulder && !it.isRampTruck }
        val last = own.mapNotNull { vehicle ->
            val at = wallAt(vehicle, vehicle.laneAt(millis), millis, WALL_SOON_SECONDS) ?: return@mapNotNull null
            (own.filter { it.isBesideAt(at, vehicle) && it.isDriven }.minByOrNull { it.placeAt(at) } ?: return@mapNotNull null) to at
        }
        return last.sortedBy { (_, at) -> at }.distinctBy { (vehicle, _) -> vehicle.id }.filter { (vehicle, _) -> vehicle.speed > FALLS_BACK_TO }.map { (vehicle, at) ->
            val less = if (at - millis < URGENT_MS) FALL_BACK_FAST else FALL_BACK
            val speed = maxOf(FALLS_BACK_TO, vehicle.speed - less)
            val pace = paceAt(vehicle.placeAt(millis))
            // Kept as on asphalt. Not yet slowed for dirt it must not come out as a faster one
            val onAsphalt = if (pace == 1.0) speed else minOf(speed / pace, wantedSpeeds[vehicle.id] ?: (speed / pace))
            wantedSpeeds[vehicle.id] = maxOf(slowest, onAsphalt)
            anchored(vehicle, millis, speed)
        }
    }

    /** Too close to get through between the two. */
    private fun Vehicle.isBesideAt(at: Long, other: Vehicle): Boolean =
        abs(placeAt(at) - other.placeAt(at)) < WALL_GAP + (kind.length + other.kind.length) / 2

    // ── On the way ──

    /** The next one ahead of everybody in each lane they use. */
    private fun inFront(millis: Long): Map<Int, List<Vehicle>> {
        val next = HashMap<Int, MutableList<Vehicle>>()
        for (row in rows) {
            val direction = if (row.isOncoming) -1 else 1
            inLane(row.isOncoming, row.lane, millis).sortedBy { it.placeAt(millis) * direction }.zipWithNext()
                .forEach { (one, other) -> next.getOrPut(one.id) { mutableListOf() } += other }
        }
        return next
    }

    /** Brakes behind a slower vehicle or a driver, and drives on once the road is free again. */
    private fun follow(vehicle: Vehicle, inFront: List<Vehicle>, millis: Long, cars: List<CarOnRoad>): Vehicle? {
        val place = vehicle.placeAt(millis)
        val direction = if (vehicle.isOncoming) -1 else 1
        val vehiclesAhead = inFront.map { other ->
            val room = (other.placeAt(millis) - place) * direction - (other.lengthAt(millis) + vehicle.kind.length) / 2 - KEPT_GAP
            val speed = (other.velocityAt(millis) * direction).coerceAtLeast(0.0)
            // Nobody stops at once for somebody who suddenly slides into the lane
            InFront(speed, room, least = if (other.slide == null) 0.0 else vehicle.speed - HARD_BRAKE * (millis - followedAt) / 1000)
        }
        // A little slower than the driver, so that the gap grows again
        val carsAhead = if (vehicle.isOncoming) emptyList() else cars.filter { car ->
            car.state.place > place && overlap(car.state.x - vehicle.xAt(millis), extentOf(CAR_WIDTH, car.length, car.state.turn), vehicle.kind.width) > -0.3
        }.map { car -> InFront(speed = (car.state.speed - 1).coerceAtLeast(0.0), room = car.state.place - place - (car.length + vehicle.kind.length) / 2 - KEPT_GAP, least = 0.0) }
        val ahead = vehiclesAhead + carsAhead
        // In steps, so that not every moment of braking is a message
        val slowestVehicle = ahead.filter { it.speed < vehicle.speed && vehicle.speed > it.most + if (it.room > 0) BRAKE_STEP else 0.0 }.minOfOrNull { maxOf(it.speed, it.most - BRAKE_STEP, it.least) }
        val most = listOfNotNull(slowestVehicle, slowedByDirt(vehicle, millis)).minOrNull() ?: return speedUp(vehicle, millis, ahead)
        // Closer than it should be not even a bit faster: in a long jam that would add up to a crash
        val isTooClose = ahead.any { it.room < 0 && it.speed < vehicle.speed }
        return if (vehicle.speed <= most + if (isTooClose) 0.0 else 0.1) null else anchored(vehicle, millis, speed = most)
    }

    /** [least]: slower than this it cannot be yet. */
    private class InFront(val speed: Double, val room: Double, val least: Double) {
        /** So fast it can be and still brake calmly in time. */
        val most: Double = speed + sqrt(2 * CALM_BRAKE * room.coerceAtLeast(0.0))
    }

    private fun speedUp(vehicle: Vehicle, millis: Long, ahead: List<InFront>): Vehicle? {
        val wanted = wantedAt(vehicle, millis) ?: return null
        val next = minOf(wanted, vehicle.speed + SPEED_UP_STEP)
        val isFree = ahead.all { next <= it.most } && millis >= (standsUntil[vehicle.id] ?: 0)
        return if (vehicle.isQueued || next < vehicle.speed + 0.5 || millis < vehicle.at + SPEED_UP_EVERY_MS || !isFree) null else anchored(vehicle, millis, speed = next)
    }

    /**
     * How much of its speed on asphalt the traffic drives at this [place].
     * Keywords: pace, dirt, surface, slower, traffic, share
     */
    private fun paceAt(place: Double): Double = if (rules.isDirtAt(place)) PACE_ON_DIRT else 1.0

    /**
     * What [vehicle] drives on a free road where it is now, in meters a second. Null: it has no speed of its own, as one that came up in a jam.
     * Keywords: wanted, speed, dirt, traffic, free road
     */
    private fun wantedAt(vehicle: Vehicle, millis: Long): Double? = wantedSpeeds[vehicle.id]?.let { it * paceAt(vehicle.placeAt(millis)) }

    /**
     * The next step down for one that has come onto dirt too fast, as calm as speeding up. Null: nothing to do, also while it looks for room.
     * Keywords: dirt, brake, slow down, traffic, speed
     */
    private fun slowedByDirt(vehicle: Vehicle, millis: Long): Double? {
        if (vehicle.isQueued || vehicle.id in wishes || millis < vehicle.at + SPEED_UP_EVERY_MS || !rules.isDirtAt(vehicle.placeAt(millis))) return null
        val wanted = wantedAt(vehicle, millis) ?: return null
        return if (vehicle.speed > wanted + 0.5) maxOf(wanted, vehicle.speed - SPEED_UP_STEP) else null
    }

    /** How a vehicle changes the lane: after [delay] ms within [lasts] ms, with [gap] meters to the others and no wall for [wallSeconds]. */
    private class Haste(val delay: Long, val lasts: Long, val gap: Double, val wallSeconds: Int)

    private fun lanesBeside(lane: Int): List<Int> = listOf(lane + 1, lane - 1).filter { it in 0 until lanes }

    private fun moveOver(vehicle: Vehicle, millis: Long, haste: Haste, cars: List<CarOnRoad>, isAllowed: (LaneChange) -> Boolean = { true }): Vehicle? {
        if (vehicle.lanesFrom(millis).size > 1 || isJamAhead(vehicle, millis)) return null
        val change = lanesBeside(vehicle.laneAt(millis)).filter { vehicle.isOncoming || !isCleared(it, vehicle, millis) }
            .map { LaneChange(millis + haste.delay, it, haste.lasts) }.firstOrNull { hasRoom(vehicle, it.to, millis, haste, cars) && isAllowed(it) }
        return change?.let { anchored(vehicle, millis, change = it) }?.let { if (it.id in edgeDrivers) fromTheEdge(it, millis) else it }
    }

    private fun fromTheEdge(vehicle: Vehicle, millis: Long): Vehicle =
        show(anchored(vehicle, millis).copy(aside = vehicle.aside?.let { Aside(millis, from = it.metresAt(millis).rounded(), to = 0.0) }))

    /** Back into the middle of the lane before something stands at the edge. */
    private fun leaveTheEdge(millis: Long): List<Vehicle> {
        val standing = all.values.filter { !it.isDriven && it.xAt(millis) < 0 }.map { it.placeAt(millis) }
        return edgeDrivers.toList().map(all::getValue).mapNotNull { vehicle ->
            val aside = vehicle.aside
            when {
                aside == null || !vehicle.isDriven -> null.also { edgeDrivers -= vehicle.id }
                aside.to == 0.0 -> {
                    if (millis - aside.at >= ASIDE_MS) {
                        edgeDrivers -= vehicle.id
                        show(vehicle.copy(aside = null))
                    }
                    null
                }
                standing.any { vehicle.placeAt(millis) - it in 0.0..SEES_WRECK } -> fromTheEdge(vehicle, millis)
                else -> null
            }
        }
    }

    /** It needs two lanes while it changes, so nobody may be beside it in the third one. Whoever is in a hurry doesn't ask, or hardly a lane would be cleared. */
    private fun leavesAWay(vehicle: Vehicle, change: LaneChange, millis: Long): Boolean {
        val others = (0 until lanes).filter { it != change.to && it != vehicle.laneAt(millis) }.flatMap { inLane(isOncoming = false, it, millis) }
        return (change.at..change.endsAt step 500).none { at -> others.any { it.isBesideAt(at, vehicle) } }
    }

    /** Nobody changes lanes in front of a jam. */
    private fun isJamAhead(vehicle: Vehicle, millis: Long): Boolean =
        all.values.any { it.isQueued && it.isOncoming == vehicle.isOncoming && (it.placeAt(millis) - vehicle.placeAt(millis)) * (if (it.isOncoming) -1 else 1) in 0.0..NO_CHANGES_AHEAD }

    private fun hasRoom(vehicle: Vehicle, lane: Int, millis: Long, haste: Haste, cars: List<CarOnRoad>): Boolean {
        val end = millis + haste.delay + haste.lasts
        // In a hairpin everybody needs the lane that is free now
        if (haste !== AROUND_WRECK && isAtHairpin(vehicle.placeAt(millis), vehicle.placeAt(end))) return false
        // Or it would have to get out of there again at once
        if (!vehicle.isOncoming && inLane(false, lane, millis).any { it.isRampTruck && it.place - vehicle.placeAt(millis) in 0.0..if (haste === AROUND_WRECK) PAST_WRECK else SEES_RAMP }) return false
        val isFree = inLane(vehicle.isOncoming, lane, millis).all { other ->
            val room = (other.kind.length + vehicle.kind.length) / 2 + haste.gap
            val before = other.placeAt(millis) - vehicle.placeAt(millis)
            val after = other.placeAt(end) - vehicle.placeAt(end)
            before * after > 0 && abs(before) > room && abs(after) > room
        }
        val changeSeconds = (end - millis) / 1000.0
        val isInTheWay = cars.any { car ->
            val ahead = vehicle.placeAt(millis) - car.state.place
            val room = CAR_BESIDE + (car.length + vehicle.kind.length) / 2
            abs(car.state.x - laneX(lane, vehicle.isOncoming)) < LANE_WIDTH * NEAR_LANE && ahead > -room && ahead < room + (car.state.speed - vehicle.velocityAt(millis)).coerceAtLeast(0.0) * (changeSeconds + TIME_TO_REACT)
        }
        return isFree && !isInTheWay && (vehicle.isOncoming || wallAt(vehicle, lane, millis, haste.wallSeconds) == null)
    }

    private fun anchored(vehicle: Vehicle, millis: Long, speed: Double = vehicle.speed, change: LaneChange? = vehicle.change): Vehicle {
        if (vehicle.slide != null) return vehicle
        val isOver = vehicle.change?.let { millis >= it.endsAt } == true
        val lane = if (isOver) vehicle.change.to else vehicle.lane
        val kept = change.takeUnless { isOver && it == vehicle.change }
        return vehicle.copy(lane = lane, at = millis, place = vehicle.placeAt(millis).rounded(), speed = speed.rounded(), change = kept).also { all[it.id] = it }
    }

    /** Two digits are enough for everybody, and the messages stay short. */
    private fun Double.rounded(): Double = round(this * 100) / 100

    companion object {
        const val SENT_AHEAD = 900.0

        /** Then no new ones come until some are left behind: every phone has all of them, and every snapshot. */
        const val MOST_VEHICLES = 1_000
        private val ROLLING = listOf(VehicleKind.SMALL_CAR, VehicleKind.VAN, VehicleKind.TRUCK, VehicleKind.COACH)
        private const val KEPT_BEHIND = 150.0
        private const val GONE_AHEAD = 1_400.0
        private const val FIRST_OWN = 60.0
        private const val FIRST_ONCOMING = 250.0

        private const val DENSER = 0.4
        private const val ENDLESS_START = 1.6
        private const val ENDLESS_DENSER = 0.7
        private const val DENSEST_AT = 8_000.0
        private const val ONCOMING_GAP = 1.5
        private const val LEAST_GAP = 20.0
        private const val TRUCKS_AMONG_TRUCKS = 0.7
        private const val TELL_EVERY_MS = 200L

        /** Kilometers per hour by lane, from the middle of the road. The own side is only about 40 slower than the drivers (user 2026-12-29). */
        private val OWN_SPEEDS = listOf(115.0..140.0, 100.0..125.0, 80.0..105.0)
        private val ONCOMING_SPEEDS = listOf(90.0..110.0, 80.0..100.0, 70.0..85.0)
        private val SINGLE_OWN_SPEEDS = 112.0..125.0
        private val SINGLE_ONCOMING_SPEEDS = 82.0..95.0

        /** What the tires of the drivers hold in a hairpin too, so nobody is run over there. Above [RacerJams.fastestInJam]. */
        private val SPEEDS_ON_PASS = listOf(37.0..42.0, 35.0..40.0, 32.0..37.0)
        private val SINGLE_SPEEDS_ON_PASS = 33.0..38.0
        private const val HEAVY_SPEED = 110.0
        private const val TRAILER_SPEED = 105.0
        private const val ONCOMING_HEAVY_SPEED = 85.0
        private const val ONCOMING_TRAILER_SPEED = 80.0

        /** Of those outside of the lane next to the middle, about 1 in 12 of all. */
        private const val WITH_TRAILER = 0.22
        private const val MEET_SECONDS = 25.0

        const val WALL_GAP = 18.0
        private const val LONGEST_VEHICLE = 12.5

        /** One vehicle than another. */
        private const val MOST_FASTER = 35.0
        private const val WALL_SOON_SECONDS = 8

        /** Right after the start nobody falls back in time. */
        private const val FIRST_OPEN_SECONDS = 12
        private const val WALLS_EVERY_MS = 500L
        private const val FALL_BACK = 3.0
        private const val FALL_BACK_FAST = 8.0
        private const val URGENT_MS = 3_000L
        private const val SLOWEST = 40 * KMH
        private const val SLOWEST_ON_PASS = 28 * KMH

        /** Below [SLOWEST] for a moment, or three at that speed would stay beside each other. */
        private const val FALLS_BACK_TO = 22 * KMH

        private const val KEPT_GAP = 10.0
        private const val CALM_BRAKE = 5.0
        private const val BRAKE_STEP = 1.2

        private const val FIRST_IN_JAM_GAP = 30.0
        private const val JAM_LEAST_GAP = 1.0
        private const val JAM_MOST_GAP = 5.0
        private const val BESIDE_QUEUE = 15.0
        private const val JOIN_EVERY_MS = 200L
        private const val JOINS_AHEAD = 120.0
        private const val LONGEST_GAP_IN_JAM = 240.0
        private const val NO_CHANGES_AHEAD = 250.0
        private const val HAZARDS_AT_END = 60.0
        private const val HAZARDS_INSIDE = 0.25
        private const val CAR_BESIDE = 12.0
        private const val CHANGES_PER_SECOND = 0.03

        /** Whoever comes from behind in the other lane has this many seconds left when a change is over. */
        private const val TIME_TO_REACT = 1.5
        private const val NEAR_LANE = 0.9

        /** The light horn is seen this far ahead, at the driver's own speed. */
        private const val HORN_SECONDS = 5.0
        private const val CLEARED_MS = 4_000L
        private const val GRUMPY = 1 / 15.0
        private const val MAKES_ROOM = 0.95
        private const val HEAVY_MAKES_ROOM = 0.75
        private const val FIRST_REACTION_MS = 150L
        private const val LAST_REACTION_MS = 800L

        /** Somebody this close may already be on the way around it. */
        private const val LAST_REACTION_SECONDS = 1.0
        private const val QUICK_GAP = 5.0
        private const val QUICK_WALL_SECONDS = 3

        private const val LOOKS_FOR_ROOM_MS = 3_000L
        private const val ROOM_SEEN_MS = 100L
        private const val PUT_OFF_MS = 500L
        private const val ROOM_SPEED = 4.0

        private const val CUT_IN_DELAY_MS = 1_000L
        private const val CUT_IN_PAUSE_MS = 8_000L
        private const val SPEED_UP_STEP = 2.0

        /** On dirt, of the speed on asphalt. */
        private const val PACE_ON_DIRT = 0.7
        private const val STANDS_AFTER_CRASH_MS = 2_500L
        private const val SPEED_UP_EVERY_MS = 600L

        /** Of the wrecks from the wrong side, so that they matter now and then. */
        private const val SLIDES_BACK = 0.4
        private const val TO_SHOULDER = 0.25
        private const val SHOULDER_ASIDE = 2.1
        private const val NEXT_WRECK = 80.0
        private const val NO_WRECK_NEAR_JAM = 90.0
        private const val WRECK_FASTEST = 120 * KMH
        private const val WRECK_KEEPS = 0.7
        private const val THROWN_BACK = 5.0
        private const val PUSHED_WITH = 0.2
        private const val ROLL_OUT_MS = 2_000L
        private const val ROLL_STEP_MS = 200L
        private const val SEES_WRECK = 250.0

        /** Of ramp trucks, in meters. They are seen from far away, so that no queue stands on the way to the jump. */
        private const val SEES_RAMP = 1_000.0

        /** So far before a ramp truck its lane still helps to get around something else. */
        private const val PAST_WRECK = 100.0
        private const val RAMP_SENT_AHEAD = 400.0
        private const val FREE_FOR_RAMP = 150.0

        /** Behind a ramp truck, the slow ones land after a few meters. */
        private const val LANDS_WITHIN = 100.0

        /** A jam rolls on, so it has to end far before one, or begin behind it. */
        private const val JAM_ENDS_BEFORE_RAMP = 400.0
        private const val FREE_AFTER_RAMP = 250.0
        private val AROUND_WRECK = Haste(500, QUICK_LANE_CHANGE_MS, QUICK_GAP, QUICK_WALL_SECONDS)

        /** It is seen early enough to wait for the end of a hairpin. */
        private val AROUND_RAMP = Haste(500, QUICK_LANE_CHANGE_MS, QUICK_GAP, QUICK_WALL_SECONDS)
        private val CALM_CHANGE = Haste(INDICATOR_MS, LANE_CHANGE_MS, KEPT_GAP, WALL_SOON_SECONDS)
        private const val LOOKS = 12

        /** Meters of a lane that nobody may stand on for a car to get through. */
        private const val LANE_CORE = 1.2
        /** Beside one that stands at the edge of the road the others still get through. */
        private const val PASSES_WITH = 0.7
        private const val ROOM_TO_OVERTAKE = 120.0
        private const val SINGLE_LANE_GAP = 1.6
        private const val PULLED_OVER_MS = 5_000L
        private const val PASSED_SOON = 60.0
        private const val HARD_BRAKE = 10.0

        /** Of the outermost oncoming lane, and how far they go at least of what there is room for. */
        private const val AT_THE_EDGE = 0.3
        private const val LEAST_TO_EDGE = 0.6
        private const val EDGE_ROOM = 0.1
        private const val FREE_FOR_ACCIDENT = 60.0
        private const val ACCIDENT_BEHIND_JAM = 300.0
        private const val BEFORE_HAIRPIN = 30.0
        private const val SAME_CRASH_MS = 1_000L
        private const val STANDS_MS = 3_000L
        private const val MOVED_AWAY_MS = 2_500L
    }
}
