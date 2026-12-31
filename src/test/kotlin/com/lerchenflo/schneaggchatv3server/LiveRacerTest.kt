package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.racer.isDirtAt
import com.lerchenflo.schneaggchatv3server.games.live.racer.RoadSurface
import com.lerchenflo.schneaggchatv3server.games.live.racer.ram
import com.lerchenflo.schneaggchatv3server.games.live.racer.strikerOf
import com.lerchenflo.schneaggchatv3server.games.live.racer.isQueued
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerJams
import com.lerchenflo.schneaggchatv3server.games.live.racer.railX
import com.lerchenflo.schneaggchatv3server.games.live.racer.INDICATOR_MS
import com.lerchenflo.schneaggchatv3server.games.live.racer.NORMAL_LANES
import com.lerchenflo.schneaggchatv3server.games.live.racer.Controls
import com.lerchenflo.schneaggchatv3server.games.live.racer.CrashImpact
import com.lerchenflo.schneaggchatv3server.games.live.racer.RaceRules
import com.lerchenflo.schneaggchatv3server.games.live.racer.ASIDE_MS
import com.lerchenflo.schneaggchatv3server.games.live.racer.CAR_WIDTH
import com.lerchenflo.schneaggchatv3server.games.live.racer.CarOnRoad
import com.lerchenflo.schneaggchatv3server.games.live.racer.CarState
import com.lerchenflo.schneaggchatv3server.games.live.racer.DRIFT_FILL_FROM
import com.lerchenflo.schneaggchatv3server.games.live.racer.HitKind
import com.lerchenflo.schneaggchatv3server.games.live.racer.KMH
import com.lerchenflo.schneaggchatv3server.games.live.racer.LANE_WIDTH
import com.lerchenflo.schneaggchatv3server.games.live.racer.LANE_CHANGE_MS
import com.lerchenflo.schneaggchatv3server.games.live.racer.START_SPEED
import com.lerchenflo.schneaggchatv3server.games.live.racer.QUICK_LANE_CHANGE_MS
import com.lerchenflo.schneaggchatv3server.games.live.racer.Ram
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerBot
import com.lerchenflo.schneaggchatv3server.games.live.racer.MOST_LANES
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerCar
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerChaser
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerFlow
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerRoad
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerSkill
import com.lerchenflo.schneaggchatv3server.games.live.racer.RoadCurves
import com.lerchenflo.schneaggchatv3server.games.live.racer.TrafficDensity
import com.lerchenflo.schneaggchatv3server.games.live.racer.Vehicle
import com.lerchenflo.schneaggchatv3server.games.live.racer.VehicleKind
import com.lerchenflo.schneaggchatv3server.games.live.racer.carOf
import com.lerchenflo.schneaggchatv3server.games.live.racer.damageOf
import com.lerchenflo.schneaggchatv3server.games.live.racer.gapTo
import com.lerchenflo.schneaggchatv3server.games.live.racer.isDeadly
import com.lerchenflo.schneaggchatv3server.games.live.racer.laneX
import com.lerchenflo.schneaggchatv3server.util.Json
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The street race (docs/live-racer-frames.md): traffic, and whole races with phones that only know the frames. */
private const val CREEPS = 20 * KMH

class LiveRacerTest {

    private companion object {
        const val ESTATE = 2
        val STILL_IN_WITH_NORMAL_TRAFFIC = 0.6..0.85
        const val RACES = 40
    }

    private class Drive(val seconds: Double, val metres: Double, val hits: List<HitKind>)

    /** A middling driver alone, for five kilometers or until an oncoming car. */
    private fun driveAlone(seed: Int, density: TrafficDensity, lanes: Int = NORMAL_LANES, curves: RoadCurves = RoadCurves.NONE, look: (Long, RacerFlow, CarState) -> Unit = { _, _, _ -> }): Drive {
        val random = Random(seed)
        val rules = RaceRules(lanes = lanes, road = RacerRoad(seed * 7_919L, curves, finish = 5_000.0, lanes))
        val flow = RacerFlow(density, random, lanes = lanes, rules = rules).also { it.fill() }
        val car = RacerCar(CarState(laneX(if (lanes == 1) 0 else 1), 0.0, START_SPEED, 0.0), carOf(ESTATE), rules = rules)
        val driver = RacerBot(RacerSkill.MIDDLING, random, carOf(ESTATE), rules)
        val hits = mutableListOf<HitKind>()
        var millis = 0L
        while (car.state.place < 5_000 && HitKind.HEAD_ON !in hits && millis < 900_000) {
            millis += 50
            car.controls = driver.decide(millis, car.state, flow.vehicles)
            if (lanes == 1 && driver.isHeldUp && millis % 4_000 == 0L) flow.horn("driver", car.state, millis, emptyList())
            hits += car.advance(millis, flow.vehicles).hits.map { it.kind }
            flow.advance(millis, car.state.place, car.state.place, listOf(CarOnRoad(car.state, carOf(ESTATE).length)))
            look(millis, flow, car.state)
        }
        return Drive(millis / 1000.0, car.state.place, hits)
    }

    @Test
    fun `a middling driver gets through the traffic, slower the denser it is`() {
        val middle = (TrafficDensity.entries - TrafficDensity.NONE).associateWith { density ->
            val drives = (1..100).map { driveAlone(it, density) }
            val rear = drives.sumOf { drive -> drive.hits.count { it == HitKind.REAR } } / 100.0
            val out = drives.count { HitKind.HEAD_ON in it.hits }
            println("RACER $density: 5 km in ${drives.map { it.seconds }.sorted()[50]} s, $rear crashes into the own side, $out of 100 out, best ${drives.minOf { it.seconds }} s")
            assertTrue(drives.count { it.metres >= 5_000 } >= 95, "$density")
            drives.map { it.seconds }.sorted()[50]
        }
        assertTrue(middle.getValue(TrafficDensity.LIGHT) in 90.0..115.0, "$middle")
        assertTrue(middle.getValue(TrafficDensity.NORMAL) in 102.0..135.0, "$middle")
        assertTrue(middle.getValue(TrafficDensity.DENSE) in 117.0..160.0, "$middle")
        assertTrue(middle.getValue(TrafficDensity.RUSH_HOUR) in 110.0..150.0, "$middle")
    }

    @Test
    fun `the road is seldom closed, and vehicles don't drive into each other`() {
        val closed = HashMap<Pair<Int, Int>, MutableList<Long>>()
        for (seed in 1..60) driveAlone(seed, TrafficDensity.DENSE) { millis, flow, car ->
            val near = flow.vehicles.filter { abs(it.placeAt(millis) - car.place) < 600 }
            for ((_, lane) in near.groupBy { it.isOncoming to if (it.change?.let { change -> millis < change.at } == true) it.lane else it.lanesFrom(millis).last() }) {
                lane.sortedBy { it.placeAt(millis) }.zipWithNext { one, next ->
                    val room = next.placeAt(millis) - one.placeAt(millis) - (one.kind.length + next.kind.length) / 2
                    assertTrue(room > 0, "seed $seed at $millis: $one $next")
                }
            }
            val own = near.filter { !it.isOncoming && it.aside == null && it.placeAt(millis) - car.place in 0.0..150.0 }
            for (first in own.filter { it.lane == 0 }) {
                fun isBeside(lane: Int) = own.any { it.lane == lane && it.kind != VehicleKind.RAMP_TRUCK && it.change == null && abs(it.placeAt(millis) - first.placeAt(millis)) < 8 + (it.kind.length + first.kind.length) / 2 }
                if (first.change == null && isBeside(1) && isBeside(2)) closed.getOrPut(seed to first.id) { mutableListOf() } += millis
            }
        }
        println("RACER closed for a moment in 60 dense races: ${closed.values.map { it.size * 50 }} ms")
        // Now and then somebody has to brake behind three beside each other, that is wanted
        assertTrue(closed.filterValues { it.size * 50 >= 1_000 }.keys.map { (seed, _) -> seed }.toSet().size <= 3, "${closed.mapValues { it.value.size * 50 }}")
    }

    @Test
    fun `a slow change of lane starts only where a way stays free, and the light horn makes it quicker`() {
        val seen = HashSet<Pair<Int, Long>>()
        for (seed in 1..20) driveAlone(seed, TrafficDensity.DENSE) { millis, flow, _ ->
            val own = flow.vehicles.filter { !it.isOncoming }
            for (vehicle in own) {
                val change = vehicle.change ?: continue
                if (vehicle.at != millis || !seen.add(seed * 100_000 + vehicle.id to change.at) || change.at < millis) continue
                if (own.any { it.kind == VehicleKind.RAMP_TRUCK && it.lane == vehicle.lane && it.place > vehicle.placeAt(millis) } && change.lasts == QUICK_LANE_CHANGE_MS) continue
                assertEquals(LANE_CHANGE_MS, change.lasts, "seed $seed at $millis: $vehicle, ramp trucks ${own.filter { it.kind == VehicleKind.RAMP_TRUCK }}")
                val third = own.filter { other -> other.lanesFrom(millis).none { it == vehicle.lane || it == change.to } }
                if (change.at == millis + INDICATOR_MS) assertTrue(third.none { abs(it.placeAt(change.at) - vehicle.placeAt(change.at)) < 18 }, "seed $seed at $millis: $vehicle, beside ${third.filter { abs(it.placeAt(change.at) - vehicle.placeAt(change.at)) < 18 }}")
            }
        }
        assertTrue(seen.size > 100, "${seen.size}")

        val moved = (1..20).flatMap { seed ->
            val flow = RacerFlow(TrafficDensity.LIGHT, Random(seed)).also { it.fill() }
            val slow = flow.vehicles.filter { !it.isOncoming }.minBy { it.place }
            flow.horn("anna", CarState(laneX(slow.lane), slow.place - 40, 50.0, 0.0), 0, emptyList())
        }
        // Without a change: a grumpy one, or one that stays out of the lane it was about to take
        val changing = moved.filter { it.change != null }
        assertTrue(changing.isNotEmpty() && changing.all { it.change!!.lasts == QUICK_LANE_CHANGE_MS }, "$moved")
        assertEquals(QUICK_LANE_CHANGE_MS, Json.mapper.valueToTree<JsonNode>(changing.first()).get("change").get("lasts").longValue())
    }

    @Test
    fun `every jam has an open emergency lane from one end to the other`() {
        for (density in listOf(TrafficDensity.NORMAL, TrafficDensity.DENSE, TrafficDensity.RUSH_HOUR)) {
            val seen = HashSet<Pair<Int, Boolean>>()
            val lengths = mutableListOf<Double>()
            var narrowest = Double.MAX_VALUE
            // Whoever comes into the jam from the lane beside it joins within 200 ms
            val inTheWaySince = HashMap<Pair<Int, Int>, Long>()
            for (seed in 1..40) driveAlone(seed, density) { millis, flow, car ->
                for (isOncoming in listOf(false, true)) {
                    // Farther away a jam may still be opening its emergency lane
                    val side = flow.vehicles.filter { it.isOncoming == isOncoming && it.placeAt(millis) - car.place in 0.0..400.0 }
                    val queue = side.filter { with(flow) { it.isQueued } && it.speed < 40 * KMH }.map { it.placeAt(millis) }
                    if (queue.size < 10) continue
                    seen += seed to isOncoming
                    lengths += queue.max() - queue.min()
                    val inside = side.filter { it.placeAt(millis) in queue.min()..queue.max() }
                    val middle = if (isOncoming) -LANE_WIDTH else LANE_WIDTH
                    // Whoever has just come up to the end of the jam is still moving aside, for 2 s
                    val next = inside.filter { millis - (it.aside?.at ?: 0) >= ASIDE_MS && (it.aside != null || millis - inTheWaySince.getOrPut(seed to it.id) { millis } > 200) }.minByOrNull { gapTo(middle, it, millis) } ?: continue
                    if (gapTo(middle, next, millis) <= 0.5) println("RACER in the emergency lane: seed $seed at $millis, driver ${car.place.toInt()}, queue ${queue.min().toInt()} to ${queue.max().toInt()}: $next")
                    narrowest = minOf(narrowest, gapTo(middle, next, millis))
                }
            }
            println("RACER $density: ${seen.count { !it.second }} own jams and ${seen.count { it.second }} oncoming ones in 40 races, up to ${lengths.maxOrNull()?.toInt()} m, $narrowest m beside a car in the emergency lane")
            assertTrue(seen.size >= 20 && narrowest > 0.5, "$density")
        }
    }

    private val game = RacerLiveDefinition()
    private val world = LiveWorld(game).also { game.now = { it.time } }

    /** Knows only what arrives in frames, and drives with the shared files as the app does. */
    private class Phone(val player: LivePlayer, private val world: LiveWorld, private val seed: Int, private val hasDelay: Boolean = false) {
        private class Sent(val arrivesAt: Long, val payload: String)

        private val delays = Random(seed)
        private val onTheWay = ArrayDeque<Sent>()
        private val receivedUntil = ArrayDeque<Pair<Long, Int>>()
        private val vehicles = HashMap<Int, Vehicle>()
        private lateinit var driver: RacerBot
        private var car: RacerCar? = null
        private var read = 0
        private var number = 0
        private var epoch = 0
        private var startsAt = 0L
        private var model = 0
        private var rules = RaceRules()
        private var isOver = false
        val refusals = mutableListOf<String>()
        var corrections = 0

        /** By a head-on crash that this phone calls deadly. */
        var outAt: Long? = null

        fun step() {
            deliver()
            val frames = player.received.take(arrivedFrames())
            frames.drop(read).filter { it.get("type").stringValue() == "game" }.forEach { take(it.get("payload")) }
            read = maxOf(read, frames.size)
            val own = car ?: return
            val millis = world.time - startsAt
            if (millis <= 0 || isOver) return
            own.controls = driver.decide(millis, own.state, vehicles.values)
            val events = own.advance(millis, vehicles.values)
            val state = own.state
            tell("""{"t":"drive","number":${++number},"epoch":$epoch,"at":${startsAt + own.time},"x":${state.x},"place":${state.place},"speed":${state.speed},"sideways":${state.sideways},"steer":${own.controls.steer},"gas":${own.controls.hasGas},"brake":${own.controls.hasBrake},"turn":${state.turn},"turnSpeed":${state.turnSpeed},"air":${own.heightAboveRoad}}""")
            events.hits.forEach { tell("""{"t":"hit","epoch":$epoch,"at":${startsAt + it.at},"kind":"${it.kind}","id":${it.vehicle?.id}}""") }
            if (own.boost()) tell("""{"t":"boost","at":${world.time}}""")
            // As the app does it: such a hit is the end at once, whatever the server makes of it
            events.hits.find { isDeadly(it.kind, it.strength, rules.impact) }?.let {
                isOver = true
                outAt = startsAt + it.at
            }
        }

        /** 100 to 200 ms late when the phone has a delay. */
        private fun arrivedFrames(): Int {
            if (!hasDelay) return player.received.size
            receivedUntil += world.time to player.received.size
            while (receivedUntil.size > 1 && receivedUntil[1].first <= world.time - 100 * delays.nextInt(1, 3)) receivedUntil.removeFirst()
            return receivedUntil.first().let { (at, count) -> if (at <= world.time - 100) count else read }
        }

        private fun tell(payload: String) {
            if (isOver) return
            if (!hasDelay) return arrive(payload)
            val arrivesAt = maxOf(onTheWay.lastOrNull()?.arrivesAt ?: 0, world.time + 100 * delays.nextInt(1, 3))
            onTheWay += Sent(arrivesAt, payload)
        }

        private fun deliver() {
            while (onTheWay.isNotEmpty() && onTheWay.first().arrivesAt <= world.time) arrive(onTheWay.removeFirst().payload)
        }

        private fun arrive(payload: String) {
            // Out by what it told just before: a phone gets to know that a moment later
            player.game(payload)?.let { if (it == "OUT") isOver = true else refusals += "$it for $payload" }
        }

        fun loseConnection() {
            onTheWay.clear()
            player.disconnect()
        }

        private fun take(frame: JsonNode) {
            fun isOwn(name: String) = frame.get(name).stringValue() == player.hex
            when (frame.get("t").stringValue()) {
                "start", "snapshot" -> {
                    startsAt = frame.get("startsAt").longValue()
                    vehicles.clear()
                    frame.get("vehicles").forEach(::keep)
                    frame.get("epoch")?.let { epoch = it.intValue() }
                    val me = frame.get("drivers").toList().find { it.get("userId").stringValue() == player.hex } ?: return
                    number = me.get("lastNumber").intValue()
                    model = me.get("model").intValue()
                    rules = rules.copy(hasTraffic = frame.get("hasTraffic").booleanValue(), lanes = frame.get("lanes").intValue(), impact = CrashImpact.valueOf(frame.get("impact").stringValue()), road = roadOf(frame))
                    if (!::driver.isInitialized) driver = RacerBot(RacerSkill.MIDDLING, Random(seed), carOf(model), rules)
                    place(me, maxOf(0, world.time - startsAt))
                }
                "traffic", "changed" -> frame.get("vehicles").forEach(::keep)
                "corrected" -> {
                    corrections++
                    epoch = frame.get("epoch").intValue()
                    place(frame, frame.get("at").longValue() - startsAt)
                }
                "ram" -> {
                    if (isOwn("toId") && frame.get("isOut").booleanValue()) isOver = true
                    if (isOwn("toId")) car?.pushed(frame.get("sideways").doubleValue(), frame.get("forward").doubleValue(), frame.get("turning").doubleValue())
                    if (isOwn("fromId")) car?.pushed(frame.get("ownSideways").doubleValue(), frame.get("ownForward").doubleValue())
                }
                "hit" -> if (isOwn("userId") && frame.get("isOut").booleanValue()) isOver = true
                "finished" -> if (isOwn("userId")) isOver = true
            }
        }

        private fun roadOf(start: JsonNode) =
            RacerRoad(start.get("road").longValue(), RoadCurves.valueOf(start.get("curves").stringValue()), start.get("finish")?.takeIf { it.isNumber }?.doubleValue(), start.get("lanes").intValue())

        private fun place(at: JsonNode, millis: Long) {
            val state = CarState(at.get("x").doubleValue(), at.get("place").doubleValue(), at.get("speed").doubleValue(), 0.0, at.get("turn").doubleValue(), at.get("turnSpeed").doubleValue())
            car?.putTo(state, millis) ?: run { car = RacerCar(state, carOf(model), millis, rules) }
        }

        private fun keep(node: JsonNode) {
            val vehicle = Json.mapper.treeToValue(node, Vehicle::class.java)
            vehicles[vehicle.id] = vehicle
        }
    }

    @Test
    fun `everybody starts with the car they chose in the lobby`() {
        val (anna, ben, viewer) = listOf("anna", "ben", "viewer").map { world.player(it) }
        val lobbyId = world.lobby("RACER_LIVE", anna, ben)
        anna.send("""{"type":"setSettings","settings":{"botCount":"0"}}""")
        viewer.send("""{"type":"joinLobby","lobbyId":"$lobbyId","asSpectator":true}""")
        listOf(ben, viewer).forEach { assertNull(it.send("""{"type":"setLook","model":4,"paint":12}""")) }
        world.start(anna, ben)
        val cars = viewer.games("start").single().get("drivers").toList().associate { it.get("userId").stringValue() to (it.get("model").intValue() to it.get("paint").intValue()) }
        assertEquals(mapOf(anna.hex to (0 to 0), ben.hex to (4 to 12)), cars)
        assertNull(anna.game("""{"t":"car","model":2,"paint":3}"""))
        assertEquals(2, viewer.games("car").single().get("model").intValue())
    }

    @Test
    fun `the traffic is slower on the dirt stretches of a mixed road, and fast again after them`() {
        val speeds = mutableMapOf(true to mutableListOf<Double>(), false to mutableListOf<Double>())
        for (seed in 1..6) {
            val rules = RaceRules(road = RacerRoad(seed * 31L, RoadCurves.NONE, finish = 5_000.0, NORMAL_LANES), surface = RoadSurface.MIXED)
            val flow = RacerFlow(TrafficDensity.LIGHT, Random(seed), rules = rules).also { it.fill() }
            for (millis in 50L..200_000L step 50) {
                val place = millis * 0.02
                flow.advance(millis, place, place, emptyList())
                if (millis % 5_000 != 0L) continue
                // Only those that have been on their ground for a while
                for (vehicle in flow.vehicles.filter { !it.isOncoming && it.speed > 0 }) {
                    val at = vehicle.placeAt(millis)
                    val isDirt = rules.isDirtAt(at)
                    if (at > 1_000 && rules.isDirtAt(at - 100) == isDirt) speeds.getValue(isDirt) += vehicle.speed
                }
            }
        }
        val share = speeds.getValue(true).average() / speeds.getValue(false).average()
        assertTrue(share in 0.62..0.8, "$share of ${speeds.mapValues { it.value.size }}")
    }

    @Test
    fun `a vehicle brakes behind a van earlier than behind a tractor`() {
        val flow = RacerFlow(TrafficDensity.LIGHT, Random(1)).also { it.fill() }
        val vehicle = flow.vehicles.filter { !it.isOncoming && it.lane == 2 }.minBy { it.place }
        // 12.3 m to a car of middle length, where a vehicle that is 5 m/s faster begins to brake
        val ahead = CarState(laneX(2), vehicle.place + 12.3 + (4.75 + vehicle.kind.length) / 2, vehicle.speed - 5, 0.0)
        fun brakes(model: Int): Boolean {
            val road = RacerFlow(TrafficDensity.LIGHT, Random(1)).also { it.fill() }
            road.advance(0, 0.0, 0.0, listOf(CarOnRoad(ahead, carOf(model).length)))
            return road.find(vehicle.id)!!.speed < vehicle.speed
        }
        assertEquals(true to false, brakes(5) to brakes(6))
    }

    /** Eight of the same car, all with silent phones: they roll on side by side and behind each other. */
    @Test
    fun `eight vans fit the start and none touches another`() {
        val people = (1..8).map { world.player("p$it") }
        world.lobby("RACER_LIVE", *people.toTypedArray())
        people.first().send("""{"type":"setSettings","settings":{"botCount":"0"}}""")
        people.forEach { assertNull(it.send("""{"type":"setLook","model":5,"paint":8}""")) }
        world.start(*people.toTypedArray())
        val drivers = people.first().games("start").single().get("drivers").toList()
        assertEquals(setOf(5 to 8), drivers.map { it.get("model").intValue() to it.get("paint").intValue() }.toSet())
        for ((_, row) in drivers.groupBy { it.get("x").doubleValue() }) {
            row.map { it.get("place").doubleValue() }.sorted().zipWithNext { one, next -> assertTrue(next - one - carOf(5).length >= 2.5, "$one $next") }
        }
        world.pass(7_000)
        assertEquals(emptyList(), people.first().games("ram"))
        val places = people.first().games("start").single().get("vehicles").toList().filter { !it.get("isOncoming").booleanValue() }.map { it.get("place").doubleValue() }
        assertTrue(places.min() > 60, "$places")
    }

    @Test
    fun `the server rams two drivers by the length of their cars`() {
        fun ramsWith(model: Int): Int {
            val game = RacerLiveDefinition()
            val world = LiveWorld(game).also { game.now = { it.time } }
            val people = (1..4).map { world.player("p$it") }
            world.lobby("RACER_LIVE", *people.toTypedArray())
            people.first().send("""{"type":"setSettings","settings":{"botCount":"0"}}""")
            people.forEach { assertNull(it.send("""{"type":"setLook","model":$model,"paint":0}""")) }
            world.start(*people.toTypedArray())
            val start = people.first().games("start").single()
            world.pass(start.get("startsAt").longValue() + 100 - world.time)
            // The first and the fourth on the grid start in the same lane
            val grid = start.get("drivers").toList().map { driver -> people.single { it.hex == driver.get("userId").stringValue() } }
            val (front, behind) = grid.first() to grid.last()
            for (number in 1..14) {
                val place = number * START_SPEED * 0.1
                assertNull(front.drive(number, place, at = world.time))
                // Comes closer, up to 5 m from middle to middle
                val distance = maxOf(5.0, 9.0 - number * 0.4)
                assertNull(behind.drive(number, place - distance, speed = START_SPEED + 4, at = world.time))
                world.pass(100)
            }
            return front.games("ram").count { ram -> setOf(front.hex, behind.hex) == listOf("fromId", "toId").map { ram.get(it).stringValue() }.toSet() }
        }
        assertTrue(ramsWith(5) > 0, "vans touch at 6 m")
        assertEquals(0, ramsWith(6), "tractors only at 3.5 m")
    }

    @Test
    fun `one, two and four lanes can be driven too, with jams, and the traffic keeps to the road`() {
        for (lanes in listOf(1, 2, 4)) for (density in listOf(TrafficDensity.LIGHT, TrafficDensity.NORMAL, TrafficDensity.DENSE)) {
            var narrowest = Double.MAX_VALUE
            val drives = (1..20).map { seed ->
                driveAlone(seed, density, lanes) { millis, flow, car ->
                    val near = flow.vehicles.filter { it.placeAt(millis) - car.place in 0.0..300.0 }
                    // A corner of whoever slides and turns around may reach over the rail
                    near.filter { it.slide == null }.forEach { assertTrue(abs(it.xAt(millis)) + it.widthAt(millis) / 2 <= railX(lanes) + 0.01, "$lanes lanes: $it") }
                    near.filter { it.isQueued && !it.isOncoming && it.aside!!.to != 0.0 && millis - it.aside!!.at >= ASIDE_MS }
                        .forEach { narrowest = minOf(narrowest, gapTo(RacerJams.emergencyLaneX(lanes), it, millis)) }
                }
            }
            val times = drives.filter { it.metres >= 5_000 }.map { it.seconds }.sorted()
            println("RACER $lanes lanes $density: ${times.size} of 20 through, 5 km in ${times.getOrNull(times.size / 2)} s, ${drives.sumOf { it.hits.size } / 20.0} hits, emergency lane $narrowest m")
            assertTrue(times.size >= if (lanes == 1) 12 else 17, "$lanes $density ${drives.map { it.metres.toInt() }}")
            assertTrue(times[times.size / 2] < 230 && narrowest > 0.15, "$lanes $density")
        }
    }

    @Test
    fun `the traffic of a pass is as slow as its hairpins, and there is a way through with any number of lanes`() {
        for (lanes in 1..MOST_LANES) for (density in TrafficDensity.entries - TrafficDensity.NONE) {
            // With one lane every second one meets an oncoming car, so it takes more of them to tell
            val tries = if (lanes == 1) 36 else 12
            val drives = (1..tries).map { seed ->
                driveAlone(seed, density, lanes, RoadCurves.EXTREME) { millis, flow, car ->
                    val near = flow.vehicles.filter { abs(it.placeAt(millis) - car.place) < 300 }
                    near.filter { !it.isOncoming && it.placeAt(millis) > car.place }.forEach { assertTrue(it.speed <= 57 * KMH, "$lanes lanes at $millis: $it") }
                }
            }
            val times = drives.filter { it.metres >= 5_000 }.map { it.seconds }.sorted()
            println("RACER pass, $lanes lanes $density: ${times.size} of $tries through, 5 km in ${times.getOrNull(times.size / 2)} s, hits a drive ${drives.flatMap { it.hits }.groupingBy { it }.eachCount().mapValues { it.value / tries.toDouble() }}")
            assertTrue(times.size >= (if (lanes == 1) tries / 3.0 else 10.0), "$lanes $density ${drives.map { it.metres.toInt() }}")
        }
    }

    @Test
    fun `with one lane whoever is flashed at pulls over to the shoulder and comes back`() {
        var over = 0
        for (seed in 1..30) {
            val flow = RacerFlow(TrafficDensity.NORMAL, Random(seed), lanes = 1).also { it.fill() }
            val slow = flow.vehicles.filter { !it.isOncoming }.minBy { it.place }
            val driver = CarState(laneX(0), slow.place - 60, 40.0, 0.0)
            if (flow.horn("anna", driver, 0, emptyList()).none { it.id == slow.id && it.aside != null }) continue
            over++
            assertTrue(gapTo(RacerJams.emergencyLaneX(1), flow.find(slow.id)!!, ASIDE_MS) > 0.15)
            for (millis in 50L..9_000L step 50) flow.advance(millis, 0.0, 0.0, emptyList())
            assertNull(flow.find(slow.id)!!.aside, "seed $seed")
        }
        assertTrue(over > 15, "$over")
    }

    @Test
    fun `a rammed car slides, takes others along, and the road does not stay closed`() {
        for (lanes in listOf(1, 3)) {
            var slid = 0
            var pileUps = 0
            for (seed in 1..200) {
                val flow = RacerFlow(TrafficDensity.DENSE, Random(seed), lanes = lanes).also { it.fill() }
                val hit = flow.vehicles.filter { !it.isOncoming && it.place > 200 }.minBy { it.place }
                val striker = strikerOf(CarState(hit.xAt(0) + 0.8, hit.place - 4, 65.0, 0.0), carOf(5))
                val after = flow.crash(hit.id, "anna", striker, 0) ?: continue
                assertNull(flow.crash(hit.id, "anna", striker, 50), "the same crash")
                assertTrue(after.slide!!.toX <= after.slide!!.fromX, "hit on the right it goes to the left")
                slid++
                for (millis in 50L..25_000L step 50) flow.advance(millis, hit.place, hit.place, emptyList())
                // An accident on the other side may close that one, and comes up farther ahead
                val standing = flow.vehicles.filter { it.slide != null && it.place < 900 }
                if (standing.size > 1) pileUps++
                val end = 25_000L
                for (one in standing) for (isOncoming in listOf(false, true)) {
                    val beside = standing.filter { abs(it.placeAt(end) - one.placeAt(end)) < 15 }
                    val isFree = generateSequence(CAR_WIDTH / 2) { it + 0.1 }.takeWhile { it < railX(lanes) - CAR_WIDTH / 2 }.any { x -> beside.all { gapTo(if (isOncoming) -x else x, it, end) > 0 } }
                    assertTrue(isFree, "$lanes lanes, seed $seed: closed by $beside")
                }
            }
            println("RACER $lanes lanes: $slid of 200 slide after a hit, $pileUps pile-ups")
            assertTrue(slid > 100 && pileUps > 10, "$slid $pileUps")
        }
    }

    @Test
    fun `an oncoming vehicle that is too heavy to be thrown aside stops after a crash and then drives on`() {
        val flow = RacerFlow(TrafficDensity.LIGHT, Random(3)).also { it.fill() }
        val truck = flow.vehicles.filter { it.isOncoming }.maxBy { it.place }
        val stopped = assertNotNull(flow.stopAfterCrash(truck.id, 100))
        assertEquals(0.0 to true, stopped.speed to stopped.hasHazards)
        for (millis in 150L..2_500L step 50) flow.advance(millis, 300.0, 300.0, emptyList())
        assertEquals(stopped.place, flow.find(truck.id)!!.placeAt(2_500), 0.01)
        for (millis in 2_550L..8_000L step 50) flow.advance(millis, 300.0, 300.0, emptyList())
        assertTrue(flow.find(truck.id)!!.speed > 5)
    }

    @Test
    fun `lanes and impact come with the start, and without impact nobody loses health`() {
        val anna = world.player("anna")
        race(""""lanes":"1","impact":"NONE","kilometers":"3"""", anna).driveToTheEnd()
        val start = anna.games("start").single()
        assertEquals(1 to "NONE", start.get("lanes").intValue() to start.get("impact").stringValue())
        assertTrue(anna.games("hit").all { it.get("health").intValue() == carOf(0).health && !it.get("isOut").booleanValue() })
        assertEquals(listOf(true, true, false, true), CrashImpact.entries.map { damageOf(HitKind.HEAD_ON, 1.0, it) }.let { (none, soft, normal, hard) -> listOf(none == 0, soft in 30..60, normal < 100, hard > 500) })
    }

    @Test
    fun `without impact a crash costs speed like a normal one, but no health and no power`() {
        fun crash(impact: CrashImpact): Pair<Double, Double> {
            val vehicle = Vehicle(id = 1, kind = VehicleKind.SMALL_CAR, isOncoming = false, lane = 1, at = 0, place = 20.0, speed = 15.0, change = null, look = 0)
            val car = RacerCar(CarState(laneX(1), 0.0, 55.0, 0.0), carOf(ESTATE), rules = RaceRules(impact = impact))
            car.controls = Controls(hasGas = true)
            var slowest = 55.0
            for (millis in 50L..1_500L step 50) {
                car.advance(millis, listOf(vehicle))
                slowest = minOf(slowest, car.state.speed)
            }
            return slowest to car.power
        }
        val (slowest, power) = crash(CrashImpact.NONE)
        assertTrue(slowest < 45, "$slowest")
        assertEquals(crash(CrashImpact.NORMAL).first, slowest, 0.5)
        assertEquals(1.0, power)
        for (kind in HitKind.entries) assertEquals(0, damageOf(kind, 1.0, CrashImpact.NONE), "$kind")
        assertEquals(0, damageOf(Ram(9.0, 0.0, 0.0, 0.0), isInJam = true, CrashImpact.NONE))
    }

    @Test
    fun `the light horn shines until it is let go, and the end is never dropped`() {
        val (anna, ben) = listOf("anna", "ben").map { world.player(it) }
        race(""""kilometers":"3"""", anna, ben)
        world.pass(4_100)
        fun horns() = ben.games("horn").filter { it.get("userId").stringValue() == anna.hex }.map { it.get("isOn").booleanValue() }
        assertNull(anna.game("""{"t":"horn","at":${world.time},"isOn":false}"""))
        assertEquals(emptyList(), horns(), "nothing to end")
        repeat(8) { assertNull(anna.game("""{"t":"horn","at":${world.time},"isOn":true}""")) }
        repeat(2) { assertNull(anna.game("""{"t":"horn","at":${world.time},"isOn":false}""")) }
        assertEquals(List(5) { true } + false, horns())
    }

    private fun race(settings: String, vararg players: LivePlayer): List<Phone> {
        world.lobby("RACER_LIVE", *players)
        assertNull(players.first().send("""{"type":"setSettings","settings":{"botCount":"0"}}"""))
        assertNull(players.first().send("""{"type":"setSettings","settings":{$settings}}"""))
        world.start(*players)
        return players.mapIndexed { index, player -> Phone(player, world, index + 1) }
    }

    private fun List<Phone>.driveToTheEnd(world: LiveWorld = this@LiveRacerTest.world) {
        // LAST_DRIVER ends after 10 minutes at the latest
        repeat(6_200) {
            if (first().player.phase != "RUNNING") return
            forEach { it.step() }
            world.pass(100)
        }
        error("the race doesn't end")
    }

    /** The computer drivers need not be good there (user 2026-12-28), but the race has to end and the server must believe the phones. */
    @Test
    fun `whole races up the mountain pass, also until the last driver`() {
        for (lanes in listOf(1, 3, 4)) for (mode in listOf(""""kilometers":"3"""", """"mode":"LAST_DRIVER"""")) {
            val game = RacerLiveDefinition()
            val world = LiveWorld(game).also { game.now = { it.time } }
            val anna = world.player("anna")
            world.lobby("RACER_LIVE", anna)
            assertNull(anna.send("""{"type":"setSettings","settings":{"botCount":"3","curves":"EXTREME","lanes":"$lanes",$mode}}"""))
            world.start(anna)
            val phone = Phone(anna, world, seed = lanes)
            listOf(phone).driveToTheEnd(world)
            println("RACER whole pass $lanes lanes $mode: ${world.time / 1000} s, ${phone.corrections} corrections, ${anna.games("matchEnd").single().get("standings")}")
            assertEquals(emptyList(), phone.refusals.take(3), "$lanes $mode")
            assertEquals(0, phone.corrections, "$lanes $mode")
        }
    }

    private class Against(val seconds: Double, val rams: List<Long>, val refusals: List<String>, val corrections: Int, val botsOut: Int, val isPersonOut: Boolean)

    /** One person of middling skill against seven computer drivers. */
    private fun againstSeven(mode: String, seed: Int): Against {
        val game = RacerLiveDefinition()
        val world = LiveWorld(game).also { game.now = { it.time } }
        val anna = world.player("anna")
        world.lobby("RACER_LIVE", anna)
        assertNull(anna.send("""{"type":"setSettings","settings":{"mode":"$mode","botCount":"7"}}"""))
        world.start(anna)
        val phone = Phone(anna, world, seed)
        val began = world.time
        while (anna.phase == "RUNNING" && world.time - began < 420_000) {
            phone.step()
            world.pass(100)
        }
        val startsAt = anna.games("start").last().get("startsAt").longValue()
        // Two cars that only stick together are moved apart with exactly this
        val rams = anna.games("ram").filter { it.get("toId").stringValue() == anna.hex && abs(it.get("sideways").doubleValue()) + it.get("forward").doubleValue() != 3.0 }
        val standings = anna.games("matchEnd").single().get("standings").toList()
        val (own, bots) = standings.partition { it.get("userId").stringValue() == anna.hex }
        return Against(
            seconds = (world.time - startsAt) / 1000.0, rams = rams.map { it.get("at").longValue() - startsAt }, refusals = phone.refusals, corrections = phone.corrections,
            botsOut = bots.count { it.get("isOut").booleanValue() }, isPersonOut = own.single().get("isOut").booleanValue(),
        )
    }

    @Test
    fun `alone against seven computer drivers it gets rough, but never by two at once`() {
        for (mode in listOf("FINISH", "LAST_DRIVER")) {
            // Their length depends on chance: half of 20 were over after 90 to 184 s
            val races = (1..if (mode == "LAST_DRIVER") 40 else 20).map { againstSeven(mode, it) }
            val apart = races.flatMap { race -> race.rams.zipWithNext { one, next -> next - one } }
            if (mode == "LAST_DRIVER") assertTrue(races.map { it.seconds }.sorted()[races.size / 2] in 100.0..260.0, "${races.map { it.seconds }}")
            println(
                "RACER $mode against 7: seconds ${races.map { it.seconds.toInt() }.sorted()}, one ram in ${races.sumOf { it.seconds } / races.sumOf { it.rams.size }.coerceAtLeast(1)} s, " +
                    "bots out ${races.map { it.botsOut }}, person out ${races.count { it.isPersonOut }} of ${races.size}, corrections ${races.sumOf { it.corrections }}, refused ${races.flatMap { it.refusals }.map { it.take(60) }}, closest rams ${apart.minOrNull()} ms",
            )
            assertTrue(races.all { race -> race.rams.all { it >= 5_000 } }, "$mode")
            assertTrue(apart.all { it >= 3_000 }, "$mode $apart")
        }
    }

    /** Two cars in the same lane, the one behind is [faster] in m/s and comes up to 3 m from middle to middle. */
    private fun ramsFromBehind(faster: Double): List<Boolean> {
        val game = RacerLiveDefinition()
        val world = LiveWorld(game).also { game.now = { it.time } }
        val people = (1..4).map { world.player("p$it") }
        world.lobby("RACER_LIVE", *people.toTypedArray())
        people.first().send("""{"type":"setSettings","settings":{"botCount":"0"}}""")
        world.start(*people.toTypedArray())
        val start = people.first().games("start").single()
        world.pass(start.get("startsAt").longValue() + 100 - world.time)
        val grid = start.get("drivers").toList().map { driver -> people.single { it.hex == driver.get("userId").stringValue() } }
        val (front, behind) = grid.first() to grid.last()
        for (number in 1..16) {
            val place = number * START_SPEED * 0.1
            assertNull(front.drive(number, place, at = world.time))
            assertNull(behind.drive(number, place - maxOf(3.0, 9.0 - number * 0.4), speed = START_SPEED + faster, at = world.time))
            world.pass(100)
        }
        return front.games("ram").filter { setOf(front.hex, behind.hex) == setOf(it.get("fromId").stringValue(), it.get("toId").stringValue()) }.map { it.get("counts").booleanValue() }
    }

    /** Somebody rolls along at the lowest speed: the traffic behind has to brake in time, and not from one moment to the next. */
    @Test
    fun `the traffic behind brakes for a slow driver and does not run into it`() {
        var closest = Double.MAX_VALUE
        var hardest = 0.0
        var followers = 0
        for (density in TrafficDensity.entries - TrafficDensity.NONE) for (seed in 1..15) for (lane in 0 until NORMAL_LANES) {
            val flow = RacerFlow(density, Random(seed)).also { it.fill() }
            var place = 700.0
            val speeds = HashMap<Int, Double>()
            for (millis in 50L..40_000L step 50) {
                place += CREEPS * 0.05
                val car = CarOnRoad(CarState(laneX(lane), place, CREEPS, 0.0), carOf(ESTATE).length)
                flow.advance(millis, place, place, listOf(car))
                val behind = flow.vehicles.filter { !it.isOncoming && it.placeAt(millis) < place && it.aside == null && abs(it.xAt(millis) - laneX(lane)) < 1.5 }.maxByOrNull { it.placeAt(millis) } ?: continue
                val room = place - behind.placeAt(millis) - (behind.kind.length + car.length) / 2
                val before = speeds[behind.id]
                speeds[behind.id] = behind.speed
                // The driver appears in the middle of the traffic: until then somebody may still be too close
                if (millis < 15_000) continue
                closest = minOf(closest, room)
                before?.let { hardest = maxOf(hardest, it - behind.speed) }
                if (room < 15 && behind.speed < CREEPS + 1) followers++
            }
        }
        println("RACER behind a driver at 20: closest $closest m, hardest braking $hardest m/s within 50 ms, $followers times close behind")
        assertTrue(closest > 0, "$closest")
        assertTrue(hardest < 6, "$hardest")
    }

    /** The traffic is faster than everybody at the start and after a crash (user 2026-12-29). Whoever was behind by then must not drive into the car. */
    @Test
    fun `nobody is run over from behind at the start, after a crash, or while getting going again`() {
        val runOver = mutableListOf<String>()
        var closest = Double.MAX_VALUE
        var cameUp = 0
        for (lanes in listOf(1, 3)) for (density in TrafficDensity.entries - TrafficDensity.NONE) for (seed in 1..12) for (crashAt in listOf(0L, 15_000L)) {
            val flow = RacerFlow(density, Random(seed), lanes = lanes).also { it.fill() }
            val x = laneX(seed % lanes)
            var place = 0.0
            var speed = START_SPEED
            var behind = emptySet<Int>()
            fun room(vehicle: Vehicle, millis: Long) = place - vehicle.placeAt(millis) - (vehicle.kind.length + carOf(ESTATE).length) / 2
            for (millis in 50L..crashAt + 20_000 step 50) {
                // Stands for 3 s, then gets going as slowly as the weakest car uphill
                speed = when {
                    millis < crashAt -> 200 * KMH
                    crashAt > 0 && millis < crashAt + 3_000 -> 0.0
                    else -> minOf(speed + 6.0 * 0.05, 160 * KMH)
                }
                place += speed * 0.05
                flow.advance(millis, place, place, listOf(CarOnRoad(CarState(x, place, speed, 0.0), carOf(ESTATE).length)))
                val near = flow.vehicles.filter { !it.isOncoming && it.slide == null }
                if (millis <= maxOf(crashAt, 50L)) behind = near.filter { room(it, millis) > 5 }.map { it.id }.toSet()
                for (vehicle in near.filter { it.id in behind && gapTo(x, it, millis) < 0 }) {
                    val room = room(vehicle, millis)
                    if (room < 40) cameUp++
                    if (room > -(vehicle.kind.length + carOf(ESTATE).length)) closest = minOf(closest, room)
                    if (room <= 0) {
                        // Whoever is far ahead has overtaken in another lane and pulled in
                        if (room > -(vehicle.kind.length + carOf(ESTATE).length)) runOver += "$lanes lanes $density seed $seed crash $crashAt at $millis: $vehicle"
                        behind = behind - vehicle.id
                    }
                }
            }
        }
        println("RACER from behind: closest $closest m, $cameUp times closer than 40 m, run over ${runOver.size}")
        assertTrue(cameUp > 0)
        assertTrue(runOver.isEmpty(), "${runOver.size}: ${runOver.firstOrNull()}")
    }

    @Test
    fun `a wreck in the way counts once, also for somebody who can hardly get past it`() {
        for (pedals in listOf(Controls(), Controls(hasBrake = true), Controls(hasGas = true))) for (speed in listOf(CREEPS, 50 * KMH, 100 * KMH, 200 * KMH)) {
            val wreck = Vehicle(id = 1, kind = VehicleKind.WRECK, isOncoming = false, lane = 1, at = 0, place = 40.0, speed = 0.0, change = null, look = 0)
            val car = RacerCar(CarState(laneX(1), 0.0, speed, 0.0), carOf(ESTATE), rules = RaceRules(impact = CrashImpact.NORMAL))
            car.controls = pedals
            // Whoever holds the brake after that drives backwards, and may back into it
            val hits = (50L..15_000L step 50).asSequence().takeWhile { !pedals.hasBrake || car.state.speed > 0 }.flatMap { car.advance(it, listOf(wreck)).hits }.map { it.kind }.toList()
            println("RACER wreck at ${(speed / KMH).toInt()} with $pedals: $hits, then ${(car.state.speed / KMH).toInt()} km/h at ${car.state.place.toInt()} m")
            // Slowly it stops before, and with the brake also from 100 km/h
            if (pedals.hasGas || speed > if (pedals.hasBrake) 150 * KMH else 60 * KMH) assertEquals(HitKind.REAR, hits.first())
            assertTrue(hits.size <= 2 && hits.drop(1).all { it == HitKind.SCRAPE }, "$hits")
        }
    }

    @Test
    fun `a slow car that the fastest one rams from behind is not put back`() {
        val tractor = 6
        val rammer = carOf(0)
        for (speed in listOf(CREEPS, START_SPEED, carOf(tractor).topSpeed)) {
            val game = RacerLiveDefinition()
            val world = LiveWorld(game).also { game.now = { it.time } }
            val people = (1..2).map { world.player("p$it") }
            val (me, other) = people
            world.lobby("RACER_LIVE", me, other)
            me.send("""{"type":"setSettings","settings":{"botCount":"0"}}""")
            people.forEach { it.send("""{"type":"setLook","model":$tractor,"paint":0}""") }
            world.start(me, other)
            val start = me.games("start").single()
            world.pass(start.get("startsAt").longValue() + 100 - world.time)
            var place = start.get("drivers").toList().first { it.get("userId").stringValue() == me.hex }.get("place").doubleValue()
            var now = START_SPEED
            // A boost would allow more in the first seconds
            for (number in 1..79) {
                now = if (now < speed) minOf(now + 1.0, speed) else maxOf(now - 1.0, speed)
                place += now * 0.1
                assertNull(me.drive(number, place, speed = now, at = world.time))
                world.pass(100)
            }
            val car = RacerCar(CarState(laneX(0), place, speed, 0.0), carOf(tractor))
            val push = ram(CarState(laneX(0), place - 3.5, rammer.boostSpeed, 0.0), car.state, rammer, carOf(tractor))!!
            car.pushed(push.pushedSideways, push.pushedForward)
            assertNull(me.drive(80, place + car.state.speed * 0.1, speed = car.state.speed, at = world.time), "from $speed to ${car.state.speed}")
            assertEquals(car.state.speed, other.games("driven").last { it.get("userId").stringValue() == me.hex }.get("speed").doubleValue(), 0.01, "it was taken, not dropped")
        }
    }

    @Test
    fun `a ram says whether it counts - hard, soft, and only moved apart`() {
        val hard = ramsFromBehind(faster = 6.0)
        assertTrue(hard.first(), "$hard")
        assertTrue(hard.size > 1 && hard.drop(1).none { it }, "still together: only moved apart, $hard")
        val soft = ramsFromBehind(faster = 2.0)
        assertTrue(soft.isNotEmpty() && soft.none { it }, "$soft")
        val apart = ramsFromBehind(faster = 0.0)
        assertTrue(apart.isNotEmpty() && apart.none { it }, "$apart")
    }

    @Test
    fun `the standings have exactly the rams that count`() {
        var counted = 0
        var others = 0
        for (seed in 1..4) {
            val game = RacerLiveDefinition()
            val world = LiveWorld(game).also { game.now = { it.time } }
            val anna = world.player("anna")
            world.lobby("RACER_LIVE", anna)
            assertNull(anna.send("""{"type":"setSettings","settings":{"mode":"FINISH","kilometers":"5","traffic":"DENSE","botCount":"7"}}"""))
            world.start(anna)
            listOf(Phone(anna, world, seed)).driveToTheEnd(world)
            val (real, soft) = anna.games("ram").partition { it.get("counts").booleanValue() }
            val byDriver = real.groupingBy { it.get("fromId").stringValue() }.eachCount()
            anna.games("matchEnd").single().get("standings").forEach { assertEquals(byDriver[it.get("userId").stringValue()] ?: 0, it.get("rams").intValue()) }
            counted += real.size
            others += soft.size
        }
        assertTrue(counted > 0 && others > 0, "$counted count, $others don't")
    }

    private fun JsonNode.places(): Map<String, Int> = get("standings").toList().associate { it.get("userId").stringValue() to it.get("place").intValue() }

    /** Rams, crashes and a lost connection, with everything 100 to 200 ms late in both directions. */
    @Test
    fun `an honest phone with delay is never told that its way is impossible`() {
        var crashes = 0
        var rams = 0
        val refused = mutableListOf<String>()
        var deaths = 0
        var disagreed = 0
        for (curves in listOf("NORMAL", "EXTREME")) for (mode in listOf("FINISH", "LAST_DRIVER")) for (seed in 1..15) {
            val game = RacerLiveDefinition()
            val world = LiveWorld(game).also { game.now = { it.time } }
            val anna = world.player("anna")
            world.lobby("RACER_LIVE", anna)
            assertNull(anna.send("""{"type":"setSettings","settings":{"mode":"$mode","kilometers":"5","traffic":"DENSE","botCount":"7","curves":"$curves"}}"""))
            world.start(anna)
            val phone = Phone(anna, world, seed, hasDelay = true)
            val lostAt = 200 + 10 * seed
            var steps = 0
            while (anna.phase == "RUNNING" && steps < 4_200) {
                steps++
                if (steps == lostAt) phone.loseConnection()
                if (steps == lostAt + seed) anna.connect()
                if (steps !in lostAt..<lostAt + seed) phone.step()
                world.pass(100)
            }
            crashes += anna.games("hit").count { it.get("userId").stringValue() == anna.hex && it.get("kind").stringValue() == "REAR" }
            rams += anna.games("ram").count { anna.hex in listOf(it.get("toId").stringValue(), it.get("fromId").stringValue()) }
            phone.outAt?.let { outAt ->
                deaths++
                if (anna.games("hit").none { it.get("userId").stringValue() == anna.hex && it.get("isOut").booleanValue() && abs(it.get("at").longValue() - outAt) < 300 }) disagreed++
            }
            refused += phone.refusals.filter { it.startsWith("BAD_DRIVE") }.map { "$curves $mode seed $seed (lost in step $lostAt): $it" }
        }
        println("RACER with delay: $crashes crashes, $rams rams, $deaths times out head-on for the phone, $disagreed of them not for the server, ${refused.size} impossible ways $refused")
        assertTrue(crashes > 10 && rams > 10, "$crashes crashes, $rams rams")
        assertEquals(emptyList(), refused)
    }

    @Test
    fun `one person alone drives through a race`() {
        val anna = world.player("anna")
        val phones = race(""""kilometers":"3","traffic":"LIGHT"""", anna)
        phones.driveToTheEnd()
        val end = anna.games("matchEnd").single()
        println("RACER alone: ${end.get("standings").get(0)}, corrections ${phones.single().corrections}")
        assertEquals(emptyList(), phones.single().refusals)
        assertEquals(0, phones.single().corrections)
        assertEquals(1, end.get("standings").size())
    }

    @Test
    fun `three people and five computer drivers race to the end, and everybody has a place`() {
        val people = listOf("anna", "ben", "cleo").map { world.player(it) }
        val phones = race(""""kilometers":"3","botCount":"5"""", *people.toTypedArray())
        phones.driveToTheEnd()
        val ends = people.map { it.games("matchEnd").single() }
        println("RACER eight: ${ends.first().get("standings")}, rams ${people.first().games("ram").size}, refused ${phones.map { it.refusals.size }}, corrections ${phones.map { it.corrections }}")
        assertEquals(1, ends.toSet().size)
        assertEquals(8, ends.first().places().size)
        assertTrue(1 in ends.first().places().values)
        assertEquals(emptyList(), phones.flatMap { it.refusals }.take(3))
    }

    @Test
    fun `the last one driving wins, and the match ends when everybody else is out`() {
        val people = listOf("anna", "ben").map { world.player(it) }
        val phones = race(""""mode":"LAST_DRIVER","botCount":"2"""", *people.toTypedArray())
        phones.driveToTheEnd()
        val end = people.first().games("matchEnd").single()
        println("RACER last driver: ${end.get("standings")}")
        assertEquals(end.places().filterValues { it == 1 }.keys, end.get("winnerIds").toList().map { it.stringValue() }.toSet())
    }

    private fun LivePlayer.drive(number: Int, place: Double, x: Double = laneX(0), speed: Double = START_SPEED, epoch: Int = 0, at: Long = world.time) =
        game("""{"t":"drive","number":$number,"epoch":$epoch,"at":$at,"x":$x,"place":$place,"speed":$speed,"sideways":0,"steer":0,"gas":false,"brake":false}""")

    @Test
    fun `nobody jumps ahead, and what a phone sends never touches another driver`() {
        val (anna, ben) = listOf("anna", "ben").map { world.player(it) }
        race(""""kilometers":"3"""", anna, ben)
        assertEquals("NOT_RUNNING", anna.drive(1, 1.0))
        world.pass(4_500)
        assertEquals("BAD_DRIVE", anna.drive(1, 900.0))
        val corrected = anna.games("corrected").single()
        assertTrue(corrected.get("place").doubleValue() < 60)
        assertNull(anna.drive(2, 30.0), "with the old epoch it counts no more")
        assertEquals(1, anna.games("corrected").size, "a second correction would put the car back again")
        assertEquals("BAD_DRIVE", anna.drive(3, corrected.get("place").doubleValue() + 8, x = 40.0, epoch = corrected.get("epoch").intValue()))
        assertEquals(listOf(1, 2), anna.games("corrected").map { it.get("epoch").intValue() }, "every new mistake gets its own correction")
        assertNull(anna.game("""{"t":"hit","epoch":0,"at":${world.time},"kind":"HEAD_ON","id":1}"""))
        assertTrue(ben.games("hit").isEmpty())
        assertEquals("NOT_READY", anna.game("""{"t":"boost","at":${world.time}}"""))
        assertEquals("BAD_MESSAGE", anna.game("""{"t":"fly"}"""))
    }

    @Test
    fun `the light horn needs no pause, only a flood of it is dropped`() {
        val (anna, ben) = listOf("anna", "ben").map { world.player(it) }
        race(""""kilometers":"3"""", anna, ben)
        world.pass(4_100)
        fun horns() = ben.games("horn").count { it.get("userId").stringValue() == anna.hex }
        repeat(10) {
            assertNull(anna.game("""{"t":"horn","at":${world.time}}"""))
            world.pass(200)
        }
        assertEquals(10, horns())
        world.pass(1_000)
        repeat(8) { assertNull(anna.game("""{"t":"horn","at":${world.time}}""")) }
        assertEquals(15, horns())
    }

    @Test
    fun `everybody sees who blinks, also after coming back, and a flood is dropped`() {
        val (anna, ben) = listOf("anna", "ben").map { world.player(it) }
        race(""""kilometers":"3"""", anna, ben)
        world.pass(4_100)
        fun seen() = ben.games("blinker").filter { it.get("userId").stringValue() == anna.hex }.map { it.get("side").stringValue() }
        for (side in listOf("LEFT", "LEFT", "HAZARD")) assertNull(anna.game("""{"t":"blinker","side":"$side"}"""))
        assertEquals(listOf("LEFT", "HAZARD"), seen())
        ben.disconnect()
        ben.connect()
        fun blinkers() = ben.games("snapshot").last().get("drivers").toList().associate { it.get("userId").stringValue() to it.get("blinker").stringValue() }
        assertEquals(mapOf(anna.hex to "HAZARD", ben.hex to "OFF"), blinkers())
        world.pass(1_100)
        repeat(6) { assertNull(anna.game("""{"t":"blinker","side":"${if (it % 2 == 0) "LEFT" else "RIGHT"}"}""")) }
        assertEquals(7, seen().size)
        assertEquals("BAD_MESSAGE", anna.game("""{"t":"blinker","side":"UP"}"""))
    }

    private class Flash(val seen: Set<Int>, val gone: Set<Int>, val pulledIn: List<Vehicle>, val grumpy: Set<Int>)

    /** Straight on in [lane] with [speed], the light horn every [every] ms for 4 s, until everything it reached is passed. */
    private fun flashOnce(seed: Int, lane: Int, speed: Double, density: TrafficDensity, every: Long = 5_000): Flash {
        val flow = RacerFlow(density, Random(seed)).also { it.fill() }
        val start = 300.0
        fun driverAt(millis: Long) = CarState(laneX(lane), start + speed * millis / 1000, speed, 0.0)
        fun isInLane(vehicle: Vehicle, millis: Long) = abs(vehicle.xAt(millis) - laneX(lane)) < (CAR_WIDTH + vehicle.kind.width) / 2
        fun own(millis: Long) = flow.vehicles.filter { !it.isOncoming && it.placeAt(millis) > driverAt(millis).place }
        val before = own(0).filter { it.placeAt(0) - start < speed * 4.5 }
        val inLane = before.filter { it.lanesFrom(0) == setOf(lane) && it.placeAt(0) - start > speed * 2 }.map { it.id }.toSet()
        val beside = before.filter { lane !in it.lanesFrom(0) }.map { it.id }.toSet()
        val gone = HashSet<Int>()
        val pulledIn = LinkedHashMap<Int, Vehicle>()
        for (millis in 0L..14_000L step 50) {
            val driver = driverAt(millis)
            if (millis < 4_000 && millis % every == 0L) flow.horn("anna", driver, millis, listOf(CarOnRoad(driver, carOf(ESTATE).length)))
            flow.advance(millis, driver.place, driver.place, listOf(CarOnRoad(driver, carOf(ESTATE).length)))
            for (vehicle in own(millis)) {
                if (vehicle.id in inLane) if (isInLane(vehicle, millis)) gone -= vehicle.id else gone += vehicle.id
                val change = vehicle.change ?: continue
                if (vehicle.id in beside && change.to == lane && millis in change.at..4_000L) pulledIn[vehicle.id] = vehicle
            }
        }
        val passed = inLane.filter { id -> flow.find(id)?.let { it.placeAt(14_000) < driverAt(14_000).place } ?: true }.toSet()
        return Flash(passed, gone intersect passed, pulledIn.values.toList(), flow.vehicles.filter { it.grumpy }.map { it.id }.toSet())
    }

    @Test
    fun `whoever stays in the lane and flashes gets it cleared, and only grumpy ones pull in`() {
        for (density in TrafficDensity.entries - TrafficDensity.NONE) for (kmh in listOf(200, 240)) {
            val flashes = (1..300).map { flashOnce(it, lane = it % 3, kmh / 3.6, density) }
            val withVehicles = flashes.filter { it.seen.isNotEmpty() }
            val seen = withVehicles.sumOf { it.seen.size }
            val gone = withVehicles.sumOf { it.gone.size }
            val seenToMove = withVehicles.count { it.gone.isNotEmpty() }
            val pulledIn = flashes.flatMap { it.pulledIn }
            println("RACER light horn $density $kmh km/h: $gone of $seen gone in time, ${withVehicles.size} flashes with somebody ahead, $seenToMove with a reaction, ${pulledIn.size} pulled in")
            assertTrue(pulledIn.all { it.grumpy }, "$pulledIn")
            // Bumper to bumper there is hardly any room to go to
            val least = when (density) { TrafficDensity.RUSH_HOUR -> 0.15; TrafficDensity.DENSE -> 0.35; else -> 0.6 }
            assertTrue(gone.toDouble() / seen in least..0.9, "$density $kmh: $gone of $seen")
            assertTrue(seenToMove > withVehicles.size * if (density == TrafficDensity.RUSH_HOUR) 0.5 else 0.7, "$density $kmh: $seenToMove of ${withVehicles.size}")
        }
    }

    @Test
    fun `hammering the light horn clears no more than one flash`() {
        fun gone(every: Long) = (1..300).sumOf { flashOnce(it, lane = it % 3, 200 / 3.6, TrafficDensity.NORMAL, every).gone.size }
        val (once, hammered) = gone(5_000) to gone(200)
        println("RACER light horn: $once gone after one flash, $hammered after hammering")
        assertTrue(hammered < once * 1.2, "$once, $hammered")
    }

    private fun LivePlayer.startPlace(): Double = games("start").last().get("drivers").toList().single { it.get("userId").stringValue() == hex }.get("place").doubleValue()

    @Test
    fun `everybody can stand, go backwards and drive against the race, but not faster than a car`() {
        val anna = world.player("anna")
        race(""""kilometers":"3"""", anna)
        world.pass(4_500)
        var place = anna.startPlace()
        fun drive(numbers: IntRange, speed: Double, metres: Double = speed * 0.1) = numbers.mapNotNull {
            world.pass(100)
            place += metres
            anna.drive(it, place, speed = speed)
        }
        assertEquals(emptyList(), drive(1..10, speed = 0.0))
        assertEquals(emptyList(), drive(11..60, speed = 40.0))
        assertEquals(emptyList(), drive(61..80, speed = -40.0))
        assertTrue("BAD_DRIVE" in drive(81..90, speed = -40.0, metres = -9.0))
    }

    @Test
    fun `a race to the finish ends although nobody gets there, and says when`() {
        val anna = world.player("anna")
        race(""""kilometers":"3"""", anna)
        world.pass(4_100)
        val start = anna.games("start").last()
        val lasts = start.get("endsAt").longValue() - start.get("startsAt").longValue()
        assertEquals(390_000, lasts)
        val place = anna.startPlace()
        var number = 0
        while (anna.phase == "RUNNING" && number < 5_000) {
            world.pass(100)
            anna.drive(++number, place, speed = 0.0)
        }
        assertEquals(lasts / 100.0, number.toDouble(), 30.0)
        assertTrue(anna.games("matchEnd").single().get("standings").get(0).get("millis").isNull)
    }

    @Test
    fun `the line catches whoever is too slow, and everybody else drives on`() {
        val (anna, ben) = listOf("anna", "ben").map { world.player(it) }
        race(""""mode":"LAST_DRIVER"""", anna, ben)
        world.pass(4_100)
        val (place, start) = anna.startPlace() to anna.games("start").last()
        val chaser = start.get("chaser").let { RacerChaser(it.get("place").doubleValue(), it.get("speed").doubleValue(), it.get("gain").doubleValue()) }
        var number = 0
        while (ben.games("caught").isEmpty() && number < 600) {
            world.pass(100)
            anna.drive(++number, place, speed = 0.0)
        }
        val caught = ben.games("caught").single()
        assertEquals(anna.hex, caught.get("userId").stringValue())
        assertEquals(place, chaser.placeAt(caught.get("at").longValue() - start.get("startsAt").longValue()), 3.0)
        assertEquals("OUT", anna.drive(++number, place))
    }

    @Test
    fun `every crash costs health by its strength, and without any the driver is out in both modes`() {
        for (mode in listOf("LAST_DRIVER", "FINISH")) {
            val game = RacerLiveDefinition()
            val world = LiveWorld(game).also { game.now = { it.time } }
            val (anna, ben) = listOf("anna", "ben").map { world.player(it) }
            world.lobby("RACER_LIVE", anna, ben)
            assertNull(anna.send("""{"type":"setSettings","settings":{"mode":"$mode","botCount":"0"}}"""))
            world.start(anna, ben)
            val startsAt = anna.games("start").last().get("startsAt").longValue()
            val vehicles = HashMap<Int, Vehicle>()
            val hits = mutableListOf<JsonNode>()
            world.pass(4_100)
            // Without a driver Ben is out some time, and with one left the race is over
            val phone = Phone(ben, world, seed = 2)
            var number = 0
            var place = 0.0
            var x = laneX(1)
            while (hits.lastOrNull()?.get("isOut")?.booleanValue() != true && world.time - startsAt < 80_000) {
                phone.step()
                world.pass(100)
                val millis = world.time - startsAt
                ben.received.toList().filter { it.get("type").stringValue() == "game" }.map { it.get("payload") }.filter { it.has("vehicles") }
                    .flatMap { it.get("vehicles").toList() }.forEach { node -> Json.mapper.treeToValue(node, Vehicle::class.java).let { vehicles[it.id] = it } }
                val speed = 60.0
                place += speed * 0.1
                x = minOf(laneX(2), x + 1)
                assertNull(anna.drive(++number, place, x, speed, at = world.time))
                val van = vehicles.values.find { !it.isOncoming && it.lane == 2 && it.change == null && abs(it.placeAt(millis) - place) < 3 } ?: continue
                assertNull(anna.game("""{"t":"hit","epoch":0,"at":${world.time},"kind":"REAR","id":${van.id}}"""))
                hits.clear()
                hits += ben.games("hit").filter { it.get("userId").stringValue() == anna.hex }
            }
            val health = hits.map { it.get("health").intValue() }
            val strengths = hits.map { it.get("strength").doubleValue() }
            println("RACER $mode health $health after hits of $strengths")
            val lost = (listOf(carOf(0).health) + health).zipWithNext { before, after -> before - after }
            strengths.zip(lost).dropLast(1).forEach { (strength, points) -> assertTrue(abs(points - damageOf(HitKind.REAR, strength, CrashImpact.NORMAL)) <= 1, "$strength cost $points") }
            assertEquals(0, health.last(), mode)
            assertTrue(hits.size >= 3 && hits.map { it.get("isOut").booleanValue() } == health.map { it == 0 }, "$hits")
        }
    }

    private class Balance(val botsIn: Int, val outAfterKm: List<Double>, val outBy: Map<String, Int>, val isPersonIn: Boolean, val isPersonOut: Boolean)

    /** One person who plays now and then against seven computer drivers over 5 km. */
    private fun balance(traffic: String, seed: Int): Balance {
        val game = RacerLiveDefinition()
        val world = LiveWorld(game).also { game.now = { it.time } }
        val anna = world.player("anna")
        world.lobby("RACER_LIVE", anna)
        assertNull(anna.send("""{"type":"setSettings","settings":{"kilometers":"5","traffic":"$traffic","botCount":"7"}}"""))
        world.start(anna)
        listOf(Phone(anna, world, seed)).driveToTheEnd(world)
        val standings = anna.games("matchEnd").single().get("standings").toList()
        val (person, bots) = standings.partition { it.get("userId").stringValue() == anna.hex }
        val out = bots.filter { it.get("isOut").booleanValue() }
        val lastHits = anna.games("hit").filter { it.get("isOut").booleanValue() }.map { "${it.get("kind").stringValue()} ${it.get("strength").doubleValue() >= 0.5}" } +
            anna.games("ram").filter { it.get("isOut").booleanValue() }.map { "RAM" }
        return Balance(
            botsIn = bots.size - out.size, out.map { it.get("metres").intValue() / 1000.0 }, lastHits.groupingBy { it }.eachCount(),
            isPersonIn = !person.single().get("millis").isNull, isPersonOut = person.single().get("isOut").booleanValue(),
        )
    }

    @Test
    fun `most computer drivers reach the finish, and hardly any is out after a kilometer`() {
        for (traffic in (TrafficDensity.entries - TrafficDensity.NONE).map { it.name }) {
            val races = (1..RACES).toList().parallelStream().map { balance(traffic, it) }.toList()
            val share = races.sumOf { it.botsIn } / (7.0 * RACES)
            val early = races.sumOf { race -> race.outAfterKm.count { it < 1 } } / (7.0 * RACES)
            val outBy = races.flatMap { it.outBy.entries }.groupingBy { it.key }.fold(0) { sum, entry -> sum + entry.value }
            println("RACER balance $traffic: ${(share * 100).toInt()} % of the computer drivers still in at the end, ${(early * 100).toInt()} % out in the first kilometer, person in ${races.count { it.isPersonIn }} out ${races.count { it.isPersonOut }} of $RACES, out by $outBy")
            // With the impact NORMAL, with HARD it is about half
            if (traffic == TrafficDensity.NORMAL.name) {
                println("RACER still in with normal traffic: ${(share * 100).toInt()} %, the goal is ${STILL_IN_WITH_NORMAL_TRAFFIC.start} to ${STILL_IN_WITH_NORMAL_TRAFFIC.endInclusive}")
                assertTrue(share in STILL_IN_WITH_NORMAL_TRAFFIC, "$share")
            }
            assertTrue(early < 0.15, "$traffic $early")
        }
    }

    @Test
    fun `whoever stays connected and sends nothing is not in the race forever`() {
        val (anna, ben) = listOf("anna", "ben").map { world.player(it) }
        val phones = race(""""mode":"LAST_DRIVER"""", anna, ben)
        val startsAt = anna.games("start").last().get("startsAt").longValue()
        while (anna.phase == "RUNNING" && world.time - startsAt < 330_000) {
            phones.last().step()
            world.pass(100)
        }
        val losses = (ben.games("hit").filter { it.get("health").intValue() == 0 } + ben.games("caught")).filter { it.get("userId").stringValue() == anna.hex }
        println("RACER silent phone out after ${losses.map { it.get("at").longValue() - startsAt }}")
        assertTrue(ben.games("hit").none { it.get("userId").stringValue() == anna.hex && it.get("health").intValue() == 0 && it.get("at").longValue() - startsAt < 30_000 })
        assertTrue(losses.isNotEmpty() || ben.games("matchEnd").isNotEmpty())
    }

    @Test
    fun `hostile frames are refused and never end the race`() {
        val (anna, ben) = listOf("anna", "ben").map { world.player(it) }
        race(""""kilometers":"3"""", anna, ben)
        world.pass(4_100)
        val good = mapOf(
            "drive" to mapOf("number" to "1", "epoch" to "0", "at" to "${world.time}", "x" to "2", "place" to "3", "speed" to "23", "sideways" to "0", "steer" to "0", "gas" to "true", "brake" to "false", "turn" to "0", "turnSpeed" to "0", "handbrake" to "true", "drift" to "1"),
            "hit" to mapOf("epoch" to "0", "at" to "${world.time}", "kind" to "\"REAR\"", "id" to "1"),
            "car" to mapOf("model" to "1", "paint" to "1"),
            "backOnRoad" to mapOf("epoch" to "0", "at" to "${world.time}"),
        )
        val bad = listOf("null", "\"x\"", "[]", "{}", "true", "1e999", "-1e308", "9".repeat(400), "-9223372036854775808", "99999999999")
        for ((type, fields) in good) for (field in fields.keys) for (value in bad) {
            val frame = (fields + (field to value)).entries.joinToString(",") { (name, content) -> "\"$name\":$content" }
            val code = anna.game("""{"t":"$type",$frame}""")
            assertTrue(code == null || code in setOf("BAD_MESSAGE", "BAD_DRIVE", "WRONG_PHASE"), "$type $field $value: $code")
        }
        world.pass(1_000)
        assertEquals("RUNNING", ben.phase)
        assertTrue(ben.games("driven").all { it.get("place").doubleValue().isFinite() && it.get("place").doubleValue() < 200 })
        assertTrue(ben.games("hit").none { it.get("userId").stringValue() == ben.hex })
    }

    /** Ben's view of what Anna sends: the e-brake and the side of the drift, frame by frame. */
    private fun driftsSeen(settings: String, vararg extras: String): List<Pair<Boolean, Int>> {
        val (anna, ben) = listOf("anna", "ben").map { world.player(it) }
        race(settings, anna, ben)
        world.pass(4_100)
        extras.forEachIndexed { index, extra ->
            world.pass(100)
            assertNull(anna.game("""{"t":"drive","number":${index + 1},"epoch":0,"at":${world.time},"x":${laneX(0)},"place":${START_SPEED * 0.1 * (index + 1)},"speed":$START_SPEED,"sideways":0,"steer":0,"gas":true,"brake":false$extra}"""))
        }
        return ben.games("driven").filter { it.get("userId").stringValue() == anna.hex }.map { it.get("handbrake").booleanValue() to it.get("drift").intValue() }
    }

    @Test
    fun `the others see the e-brake and the drift, and without the setting nobody drifts`() {
        val told = arrayOf(""","handbrake":true,"drift":1""", ""","drift":-1""", ""","handbrake":null,"drift":null""", "")
        assertEquals(listOf(true to 1, false to -1, false to 0, false to 0), driftsSeen(""""kilometers":"3"""", *told))
    }

    @Test
    fun `with drifting switched off a drift counts as none`() {
        assertEquals(listOf(true to 0, false to 0), driftsSeen(""""kilometers":"3","drift":false""", ""","handbrake":true,"drift":1""", ""","drift":-1"""))
    }

    @Test
    fun `a drift runs out when the server takes the wheel, and a side that does not exist is refused`() {
        val (anna, ben) = listOf("anna", "ben").map { world.player(it) }
        race(""""kilometers":"3"""", anna, ben)
        assertTrue(anna.games("start").single().get("drift").booleanValue(), "on by default")
        world.pass(4_200)
        fun drive(number: Int, drift: Int) = anna.game("""{"t":"drive","number":$number,"epoch":0,"at":${world.time},"x":${laneX(0)},"place":2,"speed":$START_SPEED,"sideways":0,"steer":0,"gas":true,"brake":false,"handbrake":true,"turn":0.8,"drift":$drift}""")
        assertEquals("BAD_MESSAGE", drive(1, 2))
        assertNull(drive(2, 1))
        ben.disconnect()
        ben.connect()
        fun annaIn(frame: JsonNode) = frame.get("drivers").toList().single { it.get("userId").stringValue() == anna.hex }
        val snapshot = ben.games("snapshot").last()
        assertEquals(true to 1, snapshot.get("drift").booleanValue() to annaIn(snapshot).get("drift").intValue())
        world.pass(4_000)
        val seen = ben.games("driven").filter { it.get("userId").stringValue() == anna.hex }
        assertEquals(false to 0, seen.last().let { it.get("handbrake").booleanValue() to it.get("drift").intValue() })
        assertTrue(seen.all { abs(it.get("turn").doubleValue()) < 1.2 }, "nobody spins by the own drift")
    }

    /** What the button says after driving straight on for so many [seconds], drifting unless [drift] is 0: null is a full boost. */
    private fun boostAfter(speed: Double, seconds: Int, settings: String = "", traffic: String = "LIGHT", drift: Int = 1, x: Double = laneX(0)): String? {
        val (anna, ben) = listOf("anna", "ben").map { world.player(it) }
        race(""""kilometers":"3","traffic":"$traffic"$settings""", anna, ben)
        world.pass(4_100)
        for (number in 1..seconds * 10) {
            world.pass(100)
            assertNull(anna.game("""{"t":"drive","number":$number,"epoch":0,"at":${world.time},"x":$x,"place":${speed * 0.1 * number},"speed":$speed,"sideways":0,"steer":0,"gas":true,"brake":false,"drift":$drift}"""))
        }
        return anna.game("""{"t":"boost","at":${world.time}}""")
    }

    @Test
    fun `drifting fills the boost, but not slowly and not without the setting`() {
        assertEquals("NOT_READY", boostAfter(DRIFT_FILL_FROM + 1, seconds = 4))
        assertNull(boostAfter(DRIFT_FILL_FROM + 1, seconds = 9))
        assertEquals("NOT_READY", boostAfter(DRIFT_FILL_FROM - 1, seconds = 9))
        assertEquals("NOT_READY", boostAfter(DRIFT_FILL_FROM + 1, seconds = 9, ""","drift":false"""))
    }

    /** Full after 25 s, and the server allows for 20 % less (user 2026-12-30). */
    @Test
    fun `without traffic the boost fills by itself, faster in a drift, and the wrong side gives nothing extra`() {
        val fast = 130 * KMH
        fun after(seconds: Int, traffic: String = "NONE", drift: Int = 0, x: Double = laneX(0), speed: Double = fast) = boostAfter(speed, seconds, traffic = traffic, drift = drift, x = x)
        assertEquals("NOT_READY", after(18))
        assertNull(after(21))
        assertNull(after(21, speed = 30 * KMH), "at any speed")
        assertEquals("NOT_READY", after(18, x = -laneX(0)))
        assertEquals("NOT_READY", after(4, drift = 1))
        assertNull(after(7, drift = 1))
        assertEquals("NOT_READY", after(21, traffic = "LIGHT", speed = 30 * KMH), "only there")
    }

    @Test
    fun `a road without traffic has only the ramp trucks, and a wreck still lies on it`() {
        for (lanes in 1..MOST_LANES) for (curves in RoadCurves.entries) for (isEndless in listOf(false, true)) {
            val rules = RaceRules(lanes = lanes, road = RacerRoad(lanes * 7_919L, curves, finish = 12_000.0, lanes), hasTraffic = false)
            val flow = RacerFlow(TrafficDensity.NONE, Random(lanes), isEndless, lanes, rules).also { it.fill() }
            var wreck: Vehicle? = null
            var trucks = 0
            for (millis in 50L..200_000L step 50) {
                val place = 60.0 * millis / 1000
                val car = CarState(laneX(0), place, 60.0, 0.0)
                if (millis >= 100_000L && wreck == null) wreck = flow.leaveWreck("someone", car.copy(place = place + 300), millis)
                if (millis % 5_000 == 0L) assertEquals(emptyList(), flow.horn("driver", car, millis, emptyList()))
                val news = flow.advance(millis, place, place, listOf(CarOnRoad(car, carOf(ESTATE).length)))
                assertTrue(news.added.all { it.kind == VehicleKind.RAMP_TRUCK } && news.jams.isEmpty(), "$lanes $curves at $millis")
                trucks += news.added.size
                val others = flow.vehicles.filter { it.kind != VehicleKind.RAMP_TRUCK }
                assertTrue(others.all { it.id == wreck?.id }, "$lanes $curves at $millis")
                // At a ramp truck there is no room for one, so it may come a bit later
                if (millis in 104_000L..106_000L) assertEquals(1, others.size, "$lanes $curves")
            }
            assertTrue(trucks > 0, "ramp trucks are there without traffic too")
            assertTrue(flow.vehicles.none { it.kind == VehicleKind.WRECK }, "the wreck is forgotten behind the last one")
        }
    }

    @Test
    fun `whole races without traffic, with one lane, up the pass and until the last driver`() {
        for (lanes in listOf(1, 3)) for (curves in listOf(RoadCurves.NORMAL, RoadCurves.EXTREME)) for (mode in listOf(""""kilometers":"3"""", """"mode":"LAST_DRIVER"""")) {
            val game = RacerLiveDefinition()
            val world = LiveWorld(game).also { game.now = { it.time } }
            val anna = world.player("anna")
            world.lobby("RACER_LIVE", anna)
            assertNull(anna.send("""{"type":"setSettings","settings":{"botCount":"3","traffic":"NONE","curves":"$curves","lanes":"$lanes",$mode}}"""))
            world.start(anna)
            val start = anna.games("start").single()
            assertEquals(false to 0, start.get("hasTraffic").booleanValue() to start.get("vehicles").size())
            val phone = Phone(anna, world, seed = lanes)
            listOf(phone).driveToTheEnd(world)
            val name = "$lanes lanes $curves $mode"
            println("RACER whole empty $name: ${world.time / 1000} s, ${anna.games("boost").size} boosts, ${phone.corrections} corrections, ${anna.games("matchEnd").single().get("standings")}")
            assertTrue(anna.games("traffic").flatMap { it.get("vehicles").toList() }.all { it.get("kind").stringValue() in listOf("WRECK", "RAMP_TRUCK") }, name)
            assertEquals(emptyList(), anna.games("jam"), name)
            assertEquals(emptyList(), phone.refusals.take(3), name)
            assertEquals(0, phone.corrections, name)
        }
    }

    @Test
    fun `start and snapshot tell whether there is traffic, and whether there are rails`() {
        for ((traffic, hasTraffic, rails) in listOf(Triple("NONE", false, ""), Triple("NORMAL", true, ""","rails":true"""), Triple("NORMAL", true, ""","rails":false"""))) {
            val game = RacerLiveDefinition()
            val world = LiveWorld(game).also { game.now = { it.time } }
            val (anna, ben) = listOf("anna", "ben").map { world.player(it) }
            world.lobby("RACER_LIVE", anna, ben)
            assertNull(anna.send("""{"type":"setSettings","settings":{"botCount":"0","traffic":"$traffic"$rails}}"""))
            world.start(anna, ben)
            ben.disconnect()
            ben.connect()
            for (frame in listOf(anna.games("start").single(), ben.games("snapshot").last())) {
                assertEquals(hasTraffic, frame.get("hasTraffic").booleanValue())
                assertEquals(!rails.endsWith("false"), frame.get("hasRails").booleanValue(), "on by default for now")
                assertEquals(hasTraffic, frame.get("vehicles").size() > 0)
            }
        }
    }

    @Test
    fun `a dirt track has no traffic, and start and snapshot tell the kind of road`() {
        for ((setting, surface, hasTraffic) in listOf(Triple("", "ASPHALT", true), Triple(""","surface":"MIXED"""", "MIXED", true), Triple(""","surface":"DIRT"""", "DIRT", false))) {
            val game = RacerLiveDefinition()
            val world = LiveWorld(game).also { game.now = { it.time } }
            val (anna, ben) = listOf("anna", "ben").map { world.player(it) }
            world.lobby("RACER_LIVE", anna, ben)
            assertNull(anna.send("""{"type":"setSettings","settings":{"botCount":"0","traffic":"NORMAL"$setting}}"""))
            world.start(anna, ben)
            ben.disconnect()
            ben.connect()
            for (frame in listOf(anna.games("start").single(), ben.games("snapshot").last())) {
                assertEquals(surface, frame.get("surface").stringValue())
                assertEquals(hasTraffic, frame.get("hasTraffic").booleanValue(), surface)
                assertEquals(hasTraffic, frame.get("vehicles").size() > 0, surface)
            }
        }
    }

    @Test
    fun `many small steps ahead are no shortcut`() {
        val (anna, ben) = listOf("anna", "ben").map { world.player(it) }
        race(""""kilometers":"3"""", anna, ben)
        world.pass(4_100)
        var place = 0.0
        val codes = (1..40).map { number ->
            world.pass(100)
            place += START_SPEED * 0.1 + 4
            anna.drive(number, place)
        }
        assertTrue("BAD_DRIVE" in codes.take(5), "$codes")
        val farthest = ben.games("driven").filter { it.get("userId").stringValue() == anna.hex }.maxOf { it.get("place").doubleValue() }
        assertTrue(farthest < START_SPEED * 4.5 + 15, "$farthest")
    }

    @Test
    fun `whoever is silent is driven on, and comes back with the server's place`() {
        val (anna, ben) = listOf("anna", "ben").map { world.player(it) }
        val phones = race(""""kilometers":"5","traffic":"LIGHT"""", anna, ben)
        repeat(80) { phones.forEach { it.step() }; world.pass(100) }
        anna.disconnect()
        repeat(40) { phones.last().step(); world.pass(100) }
        anna.received.clear()
        anna.connect()
        val snapshot = anna.games("snapshot").last()
        val own = snapshot.get("drivers").toList().single { it.get("userId").stringValue() == anna.hex }
        assertTrue(own.get("place").doubleValue() > 100)
        val back = Phone(anna, world, seed = 9)
        repeat(20) { back.step(); phones.last().step(); world.pass(100) }
        assertEquals(emptyList(), back.refusals)
        assertTrue(back.corrections <= 1, "${back.corrections}")
    }
}
