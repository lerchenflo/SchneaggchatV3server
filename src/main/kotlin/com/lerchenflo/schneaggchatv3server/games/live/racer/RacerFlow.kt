package com.lerchenflo.schneaggchatv3server.games.live.racer

import com.lerchenflo.schneaggchatv3server.games.live.engine.chance
import kotlin.math.abs
import kotlin.random.Random

/** The names are values of a lobby setting. [gap]: meters between two vehicles of a lane at the start, on average. */
enum class TrafficDensity(val gap: Double) { LIGHT(240.0), NORMAL(145.0), DENSE(75.0) }

/**
 * Only on the server: which vehicles come, and what they do on the way. Times in milliseconds since the start of the race.
 * [isEndless]: a race without a line, which starts with more room and ends in the thick of it.
 */
class RacerFlow(private val averageGap: Double, private val random: Random, private val isEndless: Boolean = false) {

    class News(val added: List<Vehicle>, val changed: List<Vehicle>)

    private class Row(val isOncoming: Boolean, val lane: Int) {
        var nextGap = 0.0
    }

    private val rows = listOf(false, true).flatMap { side -> (0 until LANES_PER_SIDE).map { Row(side, it) } }
    private val all = LinkedHashMap<Int, Vehicle>()
    private val sawHornAt = HashMap<Int, Long>()
    private var lastId = 0
    private var movedAt = 0L
    private var wallsSoughtAt = 0L

    val vehicles: Collection<Vehicle> get() = all.values

    fun find(id: Int): Vehicle? = all[id]

    /** The road before the start. */
    fun fill() {
        for (row in rows) {
            var place = if (row.isOncoming) FIRST_ONCOMING else FIRST_OWN
            while (true) {
                place += gap(row, place)
                if (place > SENT_AHEAD) break
                spawn(row, place, millis = 0, openSeconds = FIRST_OPEN_SECONDS)
            }
            row.nextGap = gap(row, place)
        }
    }

    /** [first] and [last]: places of the drivers. */
    fun advance(millis: Long, first: Double, last: Double, cars: List<CarOnRoad>): News {
        all.values.removeAll { it.placeAt(millis) !in last - KEPT_BEHIND..first + GONE_AHEAD }
        sawHornAt.keys.retainAll(all.keys)
        val added = rows.mapNotNull { row -> comeNext(row, first + SENT_AHEAD, millis) }
        val changed = LinkedHashMap<Int, Vehicle>()
        for (vehicle in all.values.toList()) follow(vehicle, millis, cars)?.let { changed[it.id] = it }
        val seconds = (millis - movedAt) / 1000.0
        movedAt = millis
        for (vehicle in all.values.toList()) {
            if (vehicle.isOncoming || vehicle.id in changed || !random.chance(CHANGES_PER_SECOND * seconds)) continue
            moveOver(vehicle, millis, at = millis + INDICATOR_MS, lasts = LANE_CHANGE_MS, cars) { leavesAWay(vehicle, it, millis) }?.let { changed[it.id] = it }
        }
        if (millis - wallsSoughtAt >= WALLS_EVERY_MS) {
            wallsSoughtAt = millis
            openWalls(millis).forEach { changed[it.id] = it }
        }
        return News(added, changed.values.toList())
    }

    /**
     * Vehicles in front of a driver at the light horn move over where there is room. Whoever saw one looks at the next only after a
     * pause, no matter from whom: hammering the light horn does not clear a lane.
     */
    fun horn(driver: CarState, millis: Long, cars: List<CarOnRoad>): List<Vehicle> = all.values.filter {
        val ahead = it.placeAt(millis) - driver.place
        !it.isOncoming && ahead in 0.0..HORN_REACH && overlap(it.xAt(millis) - driver.x, CAR_WIDTH, it.kind.width) > 0 &&
            millis >= (sawHornAt[it.id] ?: -HORN_PAUSE_MS) + HORN_PAUSE_MS
    }.onEach { sawHornAt[it.id] = millis }.mapNotNull { moveOver(it, millis, at = millis + HORN_REACTION_MS, lasts = QUICK_LANE_CHANGE_MS, cars) }

    // ── New ones ──

    private fun comeNext(row: Row, horizon: Double, millis: Long): Vehicle? {
        val farthest = inLane(row.isOncoming, row.lane, millis).maxOfOrNull { it.placeAt(millis) }
        if (farthest != null && horizon - farthest < row.nextGap) return null
        return spawn(row, horizon, millis)?.also { row.nextGap = gap(row, horizon) }
    }

    /** Denser with the distance, on the other side less than on the own. */
    private fun gap(row: Row, place: Double): Double {
        val average = averageGap * crowding(place) * if (row.isOncoming) ONCOMING_GAP else 1.0
        return maxOf(LEAST_GAP, average * (0.5 + random.nextDouble()))
    }

    private fun crowding(place: Double): Double {
        val share = (place / DENSEST_AT).coerceIn(0.0, 1.0)
        return if (isEndless) ENDLESS_START * (1 - ENDLESS_DENSER * share) else 1 - DENSER * share
    }

    /** Null: there is no room for it now. */
    private fun spawn(row: Row, place: Double, millis: Long, openSeconds: Int = 0): Vehicle? {
        val kind = if (row.lane == 0) VehicleKind.SMALL_CAR else VehicleKind.entries.random(random)
        val range = (if (row.isOncoming) ONCOMING_SPEEDS else OWN_SPEEDS)[row.lane]
        val most = if (kind == VehicleKind.TRUCK || kind == VehicleKind.COACH) minOf(range.endInclusive, HEAVY_SPEED) else range.endInclusive
        val wanted = (range.start + random.nextDouble() * (most - range.start).coerceAtLeast(0.0)) * KMH
        val nearest = inLane(row.isOncoming, row.lane, millis).minByOrNull { place - it.placeAt(millis) }
        // Whoever drives behind the other one must not catch up while somebody sees it
        val speed = if (nearest == null) wanted else ((place - nearest.placeAt(millis)) / MEET_SECONDS).let { room ->
            if (row.isOncoming) minOf(wanted, nearest.speed + room) else maxOf(wanted, nearest.speed - room)
        }
        val vehicle = Vehicle(lastId + 1, kind, row.isOncoming, row.lane, millis, place, speed, change = null, look = random.nextInt(LOOKS))
        if (!row.isOncoming && wallAt(vehicle, row.lane, millis, openSeconds) != null) return null
        lastId++
        return vehicle.also { all[it.id] = it }
    }

    private fun inLane(isOncoming: Boolean, lane: Int, millis: Long): List<Vehicle> =
        all.values.filter { it.isOncoming == isOncoming && lane in it.lanesFrom(millis) }

    /** When all three lanes are closed at the same place with [vehicle] in [lane], within the next [seconds]. Null: never. */
    private fun wallAt(vehicle: Vehicle, lane: Int, millis: Long, seconds: Int): Long? {
        val others = (0 until LANES_PER_SIDE).filter { it != lane }.map { other -> inLane(isOncoming = false, other, millis).filter { it.id != vehicle.id } }
        return (0..seconds * 2).map { millis + it * 500L }.firstOrNull { at ->
            others.all { row -> row.any { it.isBesideAt(at, vehicle) } }
        }
    }

    /** Whoever brakes on the way can close the road later: then the last of the three falls back in time. */
    private fun openWalls(millis: Long): List<Vehicle> {
        val own = all.values.filter { !it.isOncoming }
        val last = own.mapNotNull { vehicle ->
            val at = wallAt(vehicle, vehicle.lanesFrom(millis).last(), millis, WALL_SOON_SECONDS) ?: return@mapNotNull null
            own.filter { it.isBesideAt(at, vehicle) }.minBy { it.placeAt(at) } to at
        }
        return last.sortedBy { (_, at) -> at }.distinctBy { (vehicle, _) -> vehicle.id }.filter { (vehicle, _) -> vehicle.speed > SLOWEST }.map { (vehicle, at) ->
            val less = if (at - millis < URGENT_MS) FALL_BACK_FAST else FALL_BACK
            anchored(vehicle, millis, speed = maxOf(SLOWEST, vehicle.speed - less))
        }
    }

    /** Too close to get through between the two. */
    private fun Vehicle.isBesideAt(at: Long, other: Vehicle): Boolean =
        abs(placeAt(at) - other.placeAt(at)) < WALL_GAP + (kind.length + other.kind.length) / 2

    // ── On the way ──

    /** Brakes behind a slower vehicle or a driver. */
    private fun follow(vehicle: Vehicle, millis: Long, cars: List<CarOnRoad>): Vehicle? {
        val place = vehicle.placeAt(millis)
        val lanes = vehicle.lanesFrom(millis)
        val direction = if (vehicle.isOncoming) -1 else 1
        val slowestVehicle = all.values.filter { other ->
            val ahead = (other.placeAt(millis) - place) * direction
            other.id != vehicle.id && other.isOncoming == vehicle.isOncoming && ahead > 0 && other.lanesFrom(millis).any { it in lanes } &&
                ahead - (other.kind.length + vehicle.kind.length) / 2 < KEPT_GAP + (vehicle.speed - other.speed) * BRAKE_SECONDS
        }.minOfOrNull { it.speed }
        val slowestCar = if (vehicle.isOncoming) null else cars.filter { car ->
            val ahead = car.state.place - place
            ahead > 0 && overlap(car.state.x - vehicle.xAt(millis), CAR_WIDTH, vehicle.kind.width) > -0.3 &&
                ahead - (car.length + vehicle.kind.length) / 2 < KEPT_GAP + (vehicle.speed - car.state.speed) * BRAKE_SECONDS
        }.minOfOrNull { it.state.speed - 1 }
        val most = listOfNotNull(slowestVehicle, slowestCar).minOrNull() ?: return null
        return if (vehicle.speed <= most + 0.1) null else anchored(vehicle, millis, speed = most)
    }

    private fun moveOver(vehicle: Vehicle, millis: Long, at: Long, lasts: Long, cars: List<CarOnRoad>, isAllowed: (LaneChange) -> Boolean = { true }): Vehicle? {
        val lanes = vehicle.lanesFrom(millis)
        if (vehicle.isOncoming || lanes.size > 1) return null
        val lane = lanes.single()
        val change = listOf(lane + 1, lane - 1).filter { it in 0 until LANES_PER_SIDE }.map { LaneChange(at, it, lasts) }.firstOrNull { hasRoom(vehicle, it, millis, cars) && isAllowed(it) }
        return change?.let { anchored(vehicle, millis, change = it) }
    }

    private fun hasRoom(vehicle: Vehicle, change: LaneChange, millis: Long, cars: List<CarOnRoad>): Boolean {
        val lane = change.to
        val end = change.endsAt
        val isFree = inLane(vehicle.isOncoming, lane, millis).all { other ->
            val room = (other.kind.length + vehicle.kind.length) / 2 + KEPT_GAP
            val before = other.placeAt(millis) - vehicle.placeAt(millis)
            val after = other.placeAt(end) - vehicle.placeAt(end)
            before * after > 0 && abs(before) > room && abs(after) > room
        }
        val isDriverBeside = cars.any { car ->
            abs(car.state.x - laneX(lane)) < LANE_WIDTH && abs(car.state.place - vehicle.placeAt(millis)) < CAR_BESIDE + (car.length + vehicle.kind.length) / 2
        }
        return isFree && !isDriverBeside && wallAt(vehicle, lane, millis, WALL_SOON_SECONDS) == null
    }

    /** It needs two lanes while it changes, so nobody may be beside it in the third one. The light horn doesn't ask, it would hardly clear a lane. */
    private fun leavesAWay(vehicle: Vehicle, change: LaneChange, millis: Long): Boolean {
        val others = (0 until LANES_PER_SIDE).filter { it != change.to && it !in vehicle.lanesFrom(millis) }.flatMap { inLane(isOncoming = false, it, millis) }
        return (change.at..change.endsAt step 500).none { at -> others.any { it.isBesideAt(at, vehicle) } }
    }

    private fun anchored(vehicle: Vehicle, millis: Long, speed: Double = vehicle.speed, change: LaneChange? = vehicle.change): Vehicle {
        val isOver = vehicle.change?.let { millis >= it.endsAt } == true
        val lane = if (isOver) vehicle.change!!.to else vehicle.lane
        val kept = change.takeUnless { isOver && it == vehicle.change }
        return vehicle.copy(lane = lane, at = millis, place = vehicle.placeAt(millis), speed = speed, change = kept).also { all[it.id] = it }
    }

    companion object {
        const val SENT_AHEAD = 900.0
        private const val KEPT_BEHIND = 150.0
        private const val GONE_AHEAD = 1_400.0
        private const val FIRST_OWN = 60.0
        private const val FIRST_ONCOMING = 250.0

        private const val DENSER = 0.4
        private const val ENDLESS_START = 1.6
        private const val ENDLESS_DENSER = 0.7
        private const val DENSEST_AT = 8_000.0
        private const val ONCOMING_GAP = 1.5
        private const val LEAST_GAP = 24.0

        /** Kilometers per hour by lane, from the middle of the road. */
        private val OWN_SPEEDS = listOf(85.0..110.0, 70.0..95.0, 50.0..75.0)
        private val ONCOMING_SPEEDS = listOf(90.0..110.0, 80.0..100.0, 70.0..85.0)
        private const val HEAVY_SPEED = 85.0
        private const val MEET_SECONDS = 25.0

        const val WALL_GAP = 18.0
        private const val WALL_SOON_SECONDS = 8

        /** Right after the start nobody falls back in time. */
        private const val FIRST_OPEN_SECONDS = 12
        private const val WALLS_EVERY_MS = 500L
        private const val FALL_BACK = 3.0
        private const val FALL_BACK_FAST = 8.0
        private const val URGENT_MS = 3_000L
        private const val SLOWEST = 40 * KMH

        private const val KEPT_GAP = 10.0
        private const val BRAKE_SECONDS = 1.0
        private const val CAR_BESIDE = 12.0
        private const val CHANGES_PER_SECOND = 0.03
        private const val HORN_REACTION_MS = 400L
        private const val HORN_PAUSE_MS = 4_000L
        private const val LOOKS = 12
    }
}
