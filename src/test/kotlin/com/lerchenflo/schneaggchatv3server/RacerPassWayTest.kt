package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.engine.BotSeat
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameContext
import com.lerchenflo.schneaggchatv3server.games.live.racer.CarState
import com.lerchenflo.schneaggchatv3server.games.live.racer.Controls
import com.lerchenflo.schneaggchatv3server.games.live.racer.CrashImpact
import com.lerchenflo.schneaggchatv3server.games.live.racer.ENTRY_WIDTH
import com.lerchenflo.schneaggchatv3server.games.live.racer.FALL_MS
import com.lerchenflo.schneaggchatv3server.games.live.racer.JUMP_SPEED
import com.lerchenflo.schneaggchatv3server.games.live.racer.KMH
import com.lerchenflo.schneaggchatv3server.games.live.racer.RaceRules
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerCar
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerDriver
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerFlow
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerFrame
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerMatch
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerMode
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerRoad
import com.lerchenflo.schneaggchatv3server.games.live.racer.RoadCurves
import com.lerchenflo.schneaggchatv3server.games.live.racer.Shortcut
import com.lerchenflo.schneaggchatv3server.games.live.racer.ShortcutKind
import com.lerchenflo.schneaggchatv3server.games.live.racer.TrafficDensity
import com.lerchenflo.schneaggchatv3server.games.live.racer.carOf
import com.lerchenflo.schneaggchatv3server.games.live.racer.laneX
import com.lerchenflo.schneaggchatv3server.games.live.racer.wheelFor
import com.lerchenflo.schneaggchatv3server.games.model.ServerScore
import com.lerchenflo.schneaggchatv3server.util.Json
import org.bson.types.ObjectId
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The four kinds of shortcuts on the mountain pass: getting through, jumping, falling off, and what the server does then. */
class RacerPassWayTest {
    private companion object {
        const val FINISH = 5_000.0
        const val ESTATE = 2
        const val UPHILL_SPEED = 38 * KMH
    }

    private val passes = (1L..60).map { RacerRoad(it * 7_919, RoadCurves.EXTREME, FINISH) }
    private fun rulesOf(road: RacerRoad, impact: CrashImpact = CrashImpact.NORMAL) = RaceRules(road = road, impact = impact)

    private fun ways(isWanted: (Shortcut) -> Boolean): List<Pair<RacerRoad, Shortcut>> =
        passes.flatMap { road -> rulesOf(road).shortcuts.all.filter(isWanted).map { road to it } }

    /** The first shortcut of its race, on the right, so that nobody has to cross the oncoming lanes. */
    private fun firstWay(kind: ShortcutKind, hasJump: Boolean = false): Pair<RacerRoad, Shortcut> = generateSequence(1L) { it + 1 }.take(1_000).map { RacerRoad(it * 7_919, RoadCurves.EXTREME, FINISH) }.firstNotNullOf { road ->
        rulesOf(road).shortcuts.all.first().takeIf { it.kind == kind && it.side == 1 && (it.jump != null) == hasJump }?.let { road to it }
    }

    /** Along the middle of the way, past what lies there, or in the lane as long as there is no way. */
    private fun steerThrough(shortcut: Shortcut, rules: RaceRules, state: CarState, speed: Double): Controls {
        val isOnWay = shortcut.isOnWay(state.place, state.x)
        val further = (state.place + state.speed * 0.1).coerceAtMost(shortcut.to)
        val isLeaving = !isOnWay && state.place in shortcut.from..shortcut.to
        val middle = when {
            isOnWay -> pastObstacles(shortcut, state, rules.shortcuts.roomAt(state.place, state.x).let { (it.left + it.right) / 2 })
            isLeaving -> shortcut.side * (shortcut.outerEdgeAt(state.place) - ENTRY_WIDTH / 2)
            else -> laneX(rules.lanes - 1) * shortcut.side
        }
        val along = if (isLeaving) shortcut.side * (shortcut.outerEdgeAt(further) - shortcut.outerEdgeAt(state.place)) / 0.1 else 0.0
        val wheel = wheelFor(state, sideways = along + (middle - state.x) * 1.5, rules.shortcuts.bendAt(state.place, state.x), carOf(ESTATE))
        return Controls(wheel.coerceIn(-1.0, 1.0), hasGas = state.speed < speed, hasBrake = state.speed > speed + 1)
    }

    private fun pastObstacles(shortcut: Shortcut, state: CarState, middle: Double): Double {
        val next = shortcut.obstacles.firstOrNull { it.place > state.place - 3 * shortcut.gain } ?: return middle
        val room = next.kind.halfWidth + 1.4
        return if (abs(middle - next.x) >= room) middle else next.x + if (middle > next.x) room else -room
    }

    /** From the start of the way until it is on the road again, falls or needs a minute. */
    private fun driveThrough(road: RacerRoad, shortcut: Shortcut, speed: Double = UPHILL_SPEED): Pair<RacerCar, Boolean> {
        val rules = rulesOf(road)
        val car = RacerCar(CarState(shortcut.side * (shortcut.rail - ENTRY_WIDTH / 2), shortcut.from, speed, 0.0), carOf(ESTATE), rules = rules)
        var hasFallen = false
        while (car.state.place < shortcut.to && !hasFallen && car.time < 60_000) {
            car.controls = steerThrough(shortcut, rules, car.state, speed)
            hasFallen = car.advance(car.time + 50, emptyList()).fellAt != null
        }
        return car to hasFallen
    }

    @Test
    fun `there is a way of every kind, never at two hairpins in a row, and each saves a lot of road`() {
        for (road in passes) road.passWays.zipWithNext { one, next -> assertTrue(road.hairpins.count { it.from > one.hairpin.from && it.from < next.hairpin.from } >= 1) }
        for (kind in listOf(ShortcutKind.GRAVEL, ShortcutKind.FOREST, ShortcutKind.BRIDGE, ShortcutKind.DARK_TUNNEL)) {
            val all = ways { it.kind == kind }.map { it.second }
            println("RACER pass way $kind: ${all.size} in ${passes.size} races, ${all.minOf { it.length }.toInt()} to ${all.maxOf { it.length }.toInt()} m instead of ${all.maxOf { it.joins - it.leaves }.toInt()} m, jumps in ${all.count { it.jump != null }}, up to ${(all.maxOf { way -> (0..way.length.toInt()).maxOf { way.slopeAt(it.toDouble()) ?: 0.0 } } * 100).toInt()} % steep")
            assertTrue(all.size >= 20 && all.all { it.gain > 2 })
        }
    }

    @Test
    fun `whoever drives carefully gets through every kind of way, also over the jumps`() {
        for (kind in ShortcutKind.entries.filter { it.isOnPass }) {
            val tries = ways { it.kind == kind }.take(20).map { (road, shortcut) -> driveThrough(road, shortcut).let { (car, hasFallen) -> !hasFallen && car.state.place >= shortcut.to } }
            println("RACER pass way $kind: ${tries.count { it }} of ${tries.size} get through at ${(UPHILL_SPEED / KMH).toInt()} km/h")
            assertTrue(tries.count { it } >= tries.size * 0.9, "$kind")
        }
    }

    @Test
    fun `fast enough a jump carries over the gap, too slow it ends in it, and in the air no pedal counts`() {
        val (road, shortcut) = ways { it.jump != null }.first()
        val jump = assertNotNull(shortcut.jump)
        fun over(speed: Double, controls: Controls): Pair<RacerCar, Long?> {
            val rules = rulesOf(road)
            val place = shortcut.leaves + (jump.from + 0.1) * shortcut.gain
            val middle = rules.shortcuts.roomAt(place, shortcut.middle).let { (it.left + it.right) / 2 }
            val car = RacerCar(CarState(middle, place, speed, 0.0), carOf(ESTATE), rules = rules)
            car.controls = controls
            return car to car.advance((8 / speed * 1_000).toLong(), emptyList()).fellAt
        }
        assertNull(over(JUMP_SPEED + 1, Controls()).second)
        assertNotNull(over(JUMP_SPEED - 2, Controls()).second)
        val (gas, brake) = listOf(Controls(hasGas = true), Controls(hasBrake = true)).map { over(JUMP_SPEED - 2, it) }
        assertEquals(gas.second, brake.second)
        assertEquals(gas.first.state, brake.first.state)
        val before = gas.first.state
        gas.first.advance(60_000, emptyList())
        assertEquals(before, gas.first.state, "nothing moves it any more")
    }

    /** One phone alone on the pass, against a real match. */
    private inner class Race(road: RacerRoad, private val shortcut: Shortcut, impact: CrashImpact = CrashImpact.NORMAL) : LiveGameContext {
        val person = ObjectId()
        val falls = mutableListOf<RacerFrame.Fell>()
        val corrections = mutableListOf<RacerFrame.Corrected>()
        val errors = mutableListOf<String>()
        private lateinit var snapshot: RacerFrame.Snapshot
        private var time = 1_000_000L
        private val startsAt = time + RacerMatch.LEAD_MS
        private val rules = rulesOf(road, impact)
        private val random = Random(road.seed)
        private val match = RacerMatch(this, listOf(person), emptyMap(), RacerMode.FINISH, FINISH, RacerFlow(TrafficDensity.LIGHT, random), rules, random, now = { time })
        val car: RacerCar
        val fullHealth: Int
        private var number = 0
        var epoch = 0

        init {
            match.start()
            match.onArrive(person)
            val mine = snapshot.drivers.single()
            fullHealth = mine.health
            car = RacerCar(CarState(mine.x, mine.place, mine.speed, 0.0), carOf(mine.model), 0, rules)
            time = startsAt
        }

        private fun send(json: String) = match.onInput(person, Json.mapper.readTree(json))
        fun tellFall(at: Long) = send("""{"t":"fell","epoch":$epoch,"at":${startsAt + at}}""")

        /** As long as [goesOn], and never longer than four minutes. Null: it did not fall. */
        fun drive(controls: (CarState) -> Controls = { steerThrough(shortcut, rules, it, UPHILL_SPEED) }, goesOn: (CarState) -> Boolean): Long? {
            while (goesOn(car.state) && time < startsAt + 240_000) {
                time += 50
                car.controls = controls(car.state)
                car.advance(time - startsAt, emptyList()).fellAt?.let { return it }
                val now = car.state
                if ((time - startsAt) % 100 == 0L) send("""{"t":"drive","number":${++number},"epoch":$epoch,"at":$time,"x":${now.x},"place":${now.place},"speed":${now.speed},"sideways":${now.sideways},"steer":${car.controls.steer},"gas":false,"brake":false,"turn":${now.turn},"turnSpeed":${now.turnSpeed}}""")
                match.tick(time)
            }
            return null
        }

        fun waitFor(millis: Long) = repeat((millis / 50).toInt()) {
            time += 50
            match.tick(time)
        }

        fun millis(): Long = time - startsAt

        override fun broadcast(payload: Any) { if (payload is RacerFrame.Fell) falls += payload }
        override fun broadcastTo(payload: Any, isFor: (ObjectId) -> Boolean) = Unit
        override fun send(userId: ObjectId, payload: Any) {
            if (payload is RacerFrame.Corrected) corrections += payload
            if (payload is RacerFrame.Snapshot) snapshot = payload
        }
        override fun sendError(userId: ObjectId, code: String, message: String) { errors += code }
        override fun botSeats(bestFirst: List<ObjectId>): List<BotSeat> = emptyList()
        override fun seatOf(userId: ObjectId) = userId
        override fun isBot(userId: ObjectId) = false
        override fun isHost(userId: ObjectId) = true
        override fun <T> runInBackground(work: () -> T, then: (T) -> Unit) = then(work())
        override fun finish(matchEnd: Any, winnerIds: List<String>, scores: List<ServerScore>, summary: Any) = Unit
        override fun abort(code: String, message: String) = error(message)
    }

    @Test
    fun `the server believes an honest phone on every kind of way`() {
        for ((kind, hasJump) in listOf(ShortcutKind.GRAVEL to false, ShortcutKind.FOREST to false, ShortcutKind.FOREST to true, ShortcutKind.BRIDGE to false, ShortcutKind.BRIDGE to true, ShortcutKind.DARK_TUNNEL to false)) {
            val (road, shortcut) = firstWay(kind, hasJump)
            val race = Race(road, shortcut)
            var wasOnWay = false
            assertNull(race.drive { state -> wasOnWay = wasOnWay || shortcut.isOnWay(state.place, state.x); state.place < shortcut.to + 50 }, "$kind")
            assertTrue(wasOnWay, "$kind")
            assertEquals(emptyList(), race.errors, "$kind, jump: $hasJump")
            assertEquals(0, race.corrections.size, "$kind")
        }
    }

    /** Onto the bridge, and there over its edge. */
    private fun fallOffBridge(impact: CrashImpact): Triple<Race, Shortcut, Long> {
        val (road, shortcut) = firstWay(ShortcutKind.BRIDGE)
        val race = Race(road, shortcut, impact)
        val bridge = assertNotNull(shortcut.bridge)
        fun isOnBridge(state: CarState) = shortcut.isOnWay(state.place, state.x) && shortcut.alongAt(state.place) in bridge.start + 3..bridge.endInclusive
        assertNull(race.drive { !isOnBridge(it) })
        // The way turns to the right there
        val at = assertNotNull(race.drive({ Controls(steer = -1.0) }) { true })
        race.tellFall(at)
        return Triple(race, shortcut, at)
    }

    @Test
    fun `whoever falls off a bridge stands where the way began, with some damage and protected, and drives on`() {
        val (race, shortcut, at) = fallOffBridge(CrashImpact.NORMAL)
        val fall = race.falls.single()
        assertEquals(listOf(shortcut.from, laneX(2)), listOf(fall.place, fall.x))
        assertFalse(fall.isOut)
        assertTrue(fall.health in race.fullHealth - 30 until race.fullHealth)
        assertTrue(assertNotNull(fall.protectedUntil) > fall.at + FALL_MS)
        race.tellFall(at)
        assertEquals(1, race.falls.size, "told again it is the old epoch")
        race.waitFor(FALL_MS + 100)
        race.epoch = fall.epoch
        race.car.putTo(CarState(fall.x, fall.place, 0.0, 0.0), race.millis())
        assertNull(race.drive({ steerThrough(shortcut, rulesOf(firstWay(ShortcutKind.BRIDGE).first), it, UPHILL_SPEED) }) { it.place < shortcut.from + 40 })
        assertEquals(0, race.corrections.size)
        assertEquals(emptyList(), race.errors)
    }

    @Test
    fun `whoever is too slow for a jump falls into the gap, and the server believes it for every kind that has one`() {
        for (kind in listOf(ShortcutKind.FOREST, ShortcutKind.BRIDGE)) {
            val (road, shortcut) = firstWay(kind, hasJump = true)
            val race = Race(road, shortcut)
            val ramp = assertNotNull(shortcut.jump).rampFrom
            fun isNearRamp(state: CarState) = shortcut.isOnWay(state.place, state.x) && shortcut.alongAt(state.place) > ramp - 8
            val at = assertNotNull(race.drive({ steerThrough(shortcut, rulesOf(road), it, if (isNearRamp(it)) 20 * KMH else UPHILL_SPEED) }) { it.place < shortcut.to }, "$kind")
            race.tellFall(at)
            assertEquals(shortcut.from, race.falls.single().place, "$kind")
            assertEquals(0, race.corrections.size, "$kind")
        }
    }

    @Test
    fun `with hard crashes a fall is the end, and without any it costs no health`() {
        val hard = fallOffBridge(CrashImpact.HARD).first.falls.single()
        assertTrue(hard.isOut && hard.health == 0 && hard.protectedUntil == null)
        val (race, _, _) = fallOffBridge(CrashImpact.NONE)
        assertEquals(race.fullHealth, race.falls.single().health)
    }

    @Test
    fun `nobody falls off the road, whoever says so is put back`() {
        val (road, shortcut) = firstWay(ShortcutKind.GRAVEL)
        val race = Race(road, shortcut)
        race.drive { it.place < 200 }
        race.tellFall(race.millis())
        assertTrue(race.falls.isEmpty())
        assertEquals(race.car.state.place, race.corrections.single().place, 5.0)
    }

    @Test
    fun `after a lost connection the boost may be fuller than the server knows, but only once and not for long`() {
        fun driver() = RacerDriver(ObjectId(), CarState(laneX(0), 0.0, 0.0, 0.0), rulesOf(passes.first()))
        assertFalse(driver().useBoost(5_000))
        assertFalse(driver().apply { missedReports(silence = 1.0, millis = 5_000) }.useBoost(5_000), "too short for a full one")
        val back = driver().apply { missedReports(silence = 5.0, millis = 5_000) }
        assertTrue(back.useBoost(20_000))
        assertFalse(back.useBoost(21_000))
        assertFalse(driver().apply { missedReports(silence = 5.0, millis = 5_000) }.useBoost(40_000))
    }
}
