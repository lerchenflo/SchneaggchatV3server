package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.racer.CarOnRoad
import com.lerchenflo.schneaggchatv3server.games.live.racer.CarState
import com.lerchenflo.schneaggchatv3server.games.live.racer.HitKind
import com.lerchenflo.schneaggchatv3server.games.live.racer.LANE_CHANGE_MS
import com.lerchenflo.schneaggchatv3server.games.live.racer.MIN_SPEED
import com.lerchenflo.schneaggchatv3server.games.live.racer.QUICK_LANE_CHANGE_MS
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerBot
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerCar
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerFlow
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerSkill
import com.lerchenflo.schneaggchatv3server.games.live.racer.TrafficDensity
import com.lerchenflo.schneaggchatv3server.games.live.racer.Vehicle
import com.lerchenflo.schneaggchatv3server.games.live.racer.carLength
import com.lerchenflo.schneaggchatv3server.games.live.racer.laneX
import com.lerchenflo.schneaggchatv3server.games.live.racer.lowestSpeed
import com.lerchenflo.schneaggchatv3server.util.Json
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The street race (docs/live-racer-frames.md): traffic, and whole races with phones that only know the frames. */
class LiveRacerTest {

    private class Drive(val seconds: Double, val metres: Double, val hits: List<HitKind>)

    /** A middling driver alone, for five kilometers or until an oncoming car. */
    private fun driveAlone(seed: Int, gap: Double, length: Double = carLength(0), look: (Long, RacerFlow, CarState) -> Unit = { _, _, _ -> }): Drive {
        val random = Random(seed)
        val flow = RacerFlow(gap, random).also { it.fill() }
        val car = RacerCar(CarState(laneX(1), 0.0, MIN_SPEED, 0.0), length)
        val driver = RacerBot(length, RacerSkill.MIDDLING, random)
        val hits = mutableListOf<HitKind>()
        var millis = 0L
        while (car.state.place < 5_000 && HitKind.HEAD_ON !in hits && millis < 300_000) {
            millis += 50
            car.controls = driver.decide(millis, car.state, flow.vehicles)
            hits += car.advance(millis, flow.vehicles).hits.map { it.kind }
            flow.advance(millis, car.state.place, car.state.place, listOf(CarOnRoad(car.state, length)))
            look(millis, flow, car.state)
        }
        return Drive(millis / 1000.0, car.state.place, hits)
    }

    @Test
    fun `a middling driver gets through the traffic, slower the denser it is`() {
        val middle = TrafficDensity.entries.associateWith { density ->
            val drives = (1..100).map { driveAlone(it, density.gap) }
            val rear = drives.sumOf { drive -> drive.hits.count { it == HitKind.REAR } } / 100.0
            val out = drives.count { HitKind.HEAD_ON in it.hits }
            println("RACER $density: 5 km in ${drives.map { it.seconds }.sorted()[50]} s, $rear crashes into the own side, $out of 100 out, best ${drives.minOf { it.seconds }} s")
            assertTrue(drives.count { it.metres >= 5_000 } >= 95, "$density")
            drives.map { it.seconds }.sorted()[50]
        }
        assertTrue(middle.getValue(TrafficDensity.LIGHT) in 88.0..102.0, "$middle")
        assertTrue(middle.getValue(TrafficDensity.NORMAL) in 102.0..115.0, "$middle")
        assertTrue(middle.getValue(TrafficDensity.DENSE) in 117.0..133.0, "$middle")
    }

    @Test
    fun `the road is seldom closed, and vehicles don't drive into each other`() {
        val closed = HashMap<Pair<Int, Int>, MutableList<Long>>()
        for (seed in 1..60) driveAlone(seed, TrafficDensity.DENSE.gap) { millis, flow, car ->
            val near = flow.vehicles.filter { abs(it.placeAt(millis) - car.place) < 600 }
            for ((_, lane) in near.groupBy { it.isOncoming to it.lanesFrom(millis).last() }) {
                lane.sortedBy { it.placeAt(millis) }.zipWithNext { one, next ->
                    val room = next.placeAt(millis) - one.placeAt(millis) - (one.kind.length + next.kind.length) / 2
                    assertTrue(room > 0, "seed $seed at $millis: $one $next")
                }
            }
            val own = near.filter { !it.isOncoming && it.placeAt(millis) - car.place in 0.0..150.0 }
            for (first in own.filter { it.lane == 0 }) {
                fun isBeside(lane: Int) = own.any { it.lane == lane && it.change == null && abs(it.placeAt(millis) - first.placeAt(millis)) < 8 + (it.kind.length + first.kind.length) / 2 }
                if (first.change == null && isBeside(1) && isBeside(2)) closed.getOrPut(seed to first.id) { mutableListOf() } += millis
            }
        }
        println("RACER closed for a moment in 60 dense races: ${closed.values.map { it.size * 50 }} ms")
        // Now and then somebody has to brake behind three beside each other, that is wanted
        assertTrue(closed.values.count { it.size * 50 >= 1_000 } <= 6, "${closed.mapValues { it.value.size * 50 }}")
    }

    @Test
    fun `a slow change of lane starts only where a way stays free, and the light horn makes it quicker`() {
        val seen = HashSet<Pair<Int, Long>>()
        for (seed in 1..20) driveAlone(seed, TrafficDensity.DENSE.gap) { millis, flow, _ ->
            val own = flow.vehicles.filter { !it.isOncoming }
            for (vehicle in own) {
                val change = vehicle.change ?: continue
                if (vehicle.at != millis || !seen.add(seed * 100_000 + vehicle.id to change.at) || change.at < millis) continue
                assertEquals(LANE_CHANGE_MS, change.lasts)
                val third = own.filter { other -> other.lanesFrom(millis).none { it == vehicle.lane || it == change.to } }
                if (change.at == millis + 1_500) assertTrue(third.none { abs(it.placeAt(change.at) - vehicle.placeAt(change.at)) < 18 }, "seed $seed: $vehicle")
            }
        }
        assertTrue(seen.size > 100, "${seen.size}")

        val moved = (1..20).flatMap { seed ->
            val flow = RacerFlow(TrafficDensity.LIGHT.gap, Random(seed)).also { it.fill() }
            val slow = flow.vehicles.filter { !it.isOncoming }.minBy { it.place }
            flow.horn(CarState(laneX(slow.lane), slow.place - 40, 50.0, 0.0), 0, emptyList())
        }
        assertTrue(moved.isNotEmpty() && moved.all { it.change!!.lasts == QUICK_LANE_CHANGE_MS && it.change!!.at == 400L }, "$moved")
        assertEquals(QUICK_LANE_CHANGE_MS, Json.mapper.valueToTree<JsonNode>(moved.first()).get("change").get("lasts").longValue())
    }

    private val game = RacerLiveDefinition()
    private val world = LiveWorld(game).also { game.now = { it.time } }

    /** Knows only what arrives in frames, and drives with the shared files as the app does. */
    private class Phone(val player: LivePlayer, private val world: LiveWorld, private val isPaceRising: Boolean, seed: Int, private val hasDelay: Boolean = false) {
        private class Sent(val arrivesAt: Long, val payload: String)

        private val delays = Random(seed)
        private val onTheWay = ArrayDeque<Sent>()
        private val receivedUntil = ArrayDeque<Pair<Long, Int>>()
        private val vehicles = HashMap<Int, Vehicle>()
        private val driver by lazy { RacerBot(length, RacerSkill.MIDDLING, Random(seed)) }
        private var length = carLength(0)
        private var car: RacerCar? = null
        private var read = 0
        private var number = 0
        private var epoch = 0
        private var startsAt = 0L
        private var isOver = false
        val refusals = mutableListOf<String>()
        var corrections = 0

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
            tell("""{"t":"drive","number":${++number},"epoch":$epoch,"at":${world.time},"x":${state.x},"place":${state.place},"speed":${state.speed},"sideways":${state.sideways},"steer":${own.controls.steer},"gas":${own.controls.hasGas},"brake":${own.controls.hasBrake}}""")
            events.hits.forEach { tell("""{"t":"hit","epoch":$epoch,"at":${startsAt + it.at},"kind":"${it.kind}","id":${it.vehicle?.id}}""") }
            if (own.boost()) tell("""{"t":"boost","at":${world.time}}""")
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
            player.game(payload)?.let { refusals += "$it for $payload" }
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
                    length = carLength(me.get("model").intValue())
                    place(me, maxOf(0, world.time - startsAt))
                }
                "traffic", "changed" -> frame.get("vehicles").forEach(::keep)
                "corrected" -> {
                    corrections++
                    epoch = frame.get("epoch").intValue()
                    place(frame, frame.get("at").longValue() - startsAt)
                }
                "ram" -> {
                    if (isOwn("toId")) car?.pushed(frame.get("sideways").doubleValue(), frame.get("forward").doubleValue())
                    if (isOwn("fromId")) car?.pushed(frame.get("ownSideways").doubleValue(), frame.get("ownForward").doubleValue())
                }
                "hit" -> if (isOwn("userId") && frame.get("isOut").booleanValue()) isOver = true
                "finished" -> if (isOwn("userId")) isOver = true
            }
        }

        private fun place(at: JsonNode, millis: Long) {
            val state = CarState(at.get("x").doubleValue(), at.get("place").doubleValue(), at.get("speed").doubleValue(), 0.0)
            car?.putTo(state, millis) ?: run { car = RacerCar(state, length, millis, isPaceRising) }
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
        viewer.send("""{"type":"joinLobby","lobbyId":"$lobbyId","asSpectator":true}""")
        listOf(ben, viewer).forEach { assertNull(it.send("""{"type":"setLook","model":4,"paint":12}""")) }
        world.start(anna, ben)
        val cars = viewer.games("start").single().get("drivers").toList().associate { it.get("userId").stringValue() to (it.get("model").intValue() to it.get("paint").intValue()) }
        assertEquals(mapOf(anna.hex to (0 to 0), ben.hex to (4 to 12)), cars)
        assertNull(anna.game("""{"t":"car","model":2,"paint":3}"""))
        assertEquals(2, viewer.games("car").single().get("model").intValue())
    }

    @Test
    fun `whole races are as good to drive with the van and the tractor`() {
        for (model in listOf(5, 6)) {
            val drives = (1..40).map { driveAlone(it, TrafficDensity.NORMAL.gap, carLength(model)) }
            println("RACER model $model: 5 km in ${drives.map { it.seconds }.sorted()[20]} s, ${drives.sumOf { drive -> drive.hits.count { it == HitKind.REAR } } / 40.0} crashes")
            assertTrue(drives.count { it.metres >= 5_000 } >= 37, "$model")
            assertTrue(drives.map { it.seconds }.sorted()[20] in 100.0..117.0, "$model")
        }
    }

    @Test
    fun `a vehicle brakes behind a van earlier than behind a tractor`() {
        val flow = RacerFlow(TrafficDensity.LIGHT.gap, Random(1)).also { it.fill() }
        val vehicle = flow.vehicles.filter { !it.isOncoming && it.lane == 2 }.minBy { it.place }
        // 15 m to a car of middle length, where a vehicle that is 5 m/s faster begins to brake
        val ahead = CarState(laneX(2), vehicle.place + 15 + (4.75 + vehicle.kind.length) / 2, vehicle.speed - 5, 0.0)
        fun brakes(model: Int) = RacerFlow(TrafficDensity.LIGHT.gap, Random(1)).also { it.fill() }
            .advance(0, 0.0, 0.0, listOf(CarOnRoad(ahead, carLength(model)))).changed.any { it.id == vehicle.id && it.speed < vehicle.speed }
        assertEquals(true to false, brakes(5) to brakes(6))
    }

    /** Eight of the same car, all with silent phones: they roll on side by side and behind each other. */
    @Test
    fun `eight vans fit the start and none touches another`() {
        val people = (1..8).map { world.player("p$it") }
        world.lobby("RACER_LIVE", *people.toTypedArray())
        people.forEach { assertNull(it.send("""{"type":"setLook","model":5,"paint":8}""")) }
        world.start(*people.toTypedArray())
        val drivers = people.first().games("start").single().get("drivers").toList()
        assertEquals(setOf(5 to 8), drivers.map { it.get("model").intValue() to it.get("paint").intValue() }.toSet())
        for ((_, row) in drivers.groupBy { it.get("x").doubleValue() }) {
            row.map { it.get("place").doubleValue() }.sorted().zipWithNext { one, next -> assertTrue(next - one - carLength(5) >= 2.5, "$one $next") }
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
            people.forEach { assertNull(it.send("""{"type":"setLook","model":$model,"paint":0}""")) }
            world.start(*people.toTypedArray())
            val start = people.first().games("start").single()
            world.pass(start.get("startsAt").longValue() + 100 - world.time)
            // The first and the fourth on the grid start in the same lane
            val grid = start.get("drivers").toList().map { driver -> people.single { it.hex == driver.get("userId").stringValue() } }
            val (front, behind) = grid.first() to grid.last()
            for (number in 1..14) {
                val place = number * MIN_SPEED * 0.1
                assertNull(front.drive(number, place, at = world.time))
                // Comes closer, up to 5 m from middle to middle
                val distance = maxOf(5.0, 9.0 - number * 0.4)
                assertNull(behind.drive(number, place - distance, speed = MIN_SPEED + 4, at = world.time))
                world.pass(100)
            }
            return front.games("ram").count { ram -> setOf(front.hex, behind.hex) == listOf("fromId", "toId").map { ram.get(it).stringValue() }.toSet() }
        }
        assertTrue(ramsWith(5) > 0, "vans touch at 6 m")
        assertEquals(0, ramsWith(6), "tractors only at 3.5 m")
    }

    private fun race(settings: String, vararg players: LivePlayer): List<Phone> {
        world.lobby("RACER_LIVE", *players)
        assertNull(players.first().send("""{"type":"setSettings","settings":{$settings}}"""))
        world.start(*players)
        return players.mapIndexed { index, player -> Phone(player, world, "LAST_DRIVER" in settings, index + 1) }
    }

    private fun List<Phone>.driveToTheEnd() {
        repeat(6_000) {
            if (first().player.phase != "RUNNING") return
            forEach { it.step() }
            world.pass(100)
        }
        error("the race doesn't end")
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
        val phone = Phone(anna, world, isPaceRising = mode == "LAST_DRIVER", seed)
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
            val races = (1..20).map { againstSeven(mode, it) }
            val apart = races.flatMap { race -> race.rams.zipWithNext { one, next -> next - one } }
            if (mode == "LAST_DRIVER") assertTrue(races.map { it.seconds }.sorted()[10] in 100.0..260.0, "${races.map { it.seconds }}")
            println(
                "RACER $mode against 7: seconds ${races.map { it.seconds.toInt() }.sorted()}, one ram in ${races.sumOf { it.seconds } / races.sumOf { it.rams.size }.coerceAtLeast(1)} s, " +
                    "bots out ${races.map { it.botsOut }}, person out ${races.count { it.isPersonOut }} of 20, corrections ${races.sumOf { it.corrections }}, refused ${races.flatMap { it.refusals }.map { it.take(60) }}, closest rams ${apart.minOrNull()} ms",
            )
            assertTrue(races.all { race -> race.rams.all { it >= 5_000 } }, "$mode")
            assertTrue(apart.all { it >= 3_000 }, "$mode $apart")
        }
    }

    private fun JsonNode.places(): Map<String, Int> = get("standings").toList().associate { it.get("userId").stringValue() to it.get("place").intValue() }

    /** Rams, crashes and a lost connection, with everything 100 to 200 ms late in both directions. */
    @Test
    fun `an honest phone with delay is never told that its way is impossible`() {
        var crashes = 0
        var rams = 0
        val refused = mutableListOf<String>()
        for (mode in listOf("FINISH", "LAST_DRIVER")) for (seed in 1..15) {
            val game = RacerLiveDefinition()
            val world = LiveWorld(game).also { game.now = { it.time } }
            val anna = world.player("anna")
            world.lobby("RACER_LIVE", anna)
            assertNull(anna.send("""{"type":"setSettings","settings":{"mode":"$mode","kilometers":"5","traffic":"DENSE","botCount":"7"}}"""))
            world.start(anna)
            val phone = Phone(anna, world, isPaceRising = mode == "LAST_DRIVER", seed, hasDelay = true)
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
            refused += phone.refusals.filter { it.startsWith("BAD_DRIVE") }.map { "$mode seed $seed (lost in step $lostAt): $it" }
        }
        println("RACER with delay: $crashes crashes, $rams rams, ${refused.size} impossible ways $refused")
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

    private fun LivePlayer.drive(number: Int, place: Double, x: Double = laneX(0), speed: Double = MIN_SPEED, epoch: Int = 0, at: Long = world.time) =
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
    fun `a vehicle looks at a light horn once in four seconds, whoever flashes`() {
        var moved = 0
        for (seed in 1..40) {
            val flow = RacerFlow(TrafficDensity.LIGHT.gap, Random(seed)).also { it.fill() }
            val slow = flow.vehicles.filter { !it.isOncoming && it.lane == 1 }.minBy { it.place }
            val driver = CarState(laneX(1), slow.place - 40, 50.0, 0.0)
            fun hornAt(millis: Long) = slow.id in flow.horn(driver.copy(place = slow.placeAt(millis) - 40), millis, emptyList()).map { it.id }
            if (!hornAt(0)) continue
            moved++
            val next = driver.copy(x = laneX(flow.find(slow.id)!!.change!!.to))
            fun hornBehindIt(millis: Long) = slow.id in flow.horn(next.copy(place = flow.find(slow.id)!!.placeAt(millis) - 40), millis, emptyList()).map { it.id }
            assertTrue((2_000L..3_900L step 100).none(::hornBehindIt), "seed $seed")
        }
        assertTrue(moved > 10, "$moved")
    }

    @Test
    fun `nobody can stand still or drive back in small steps`() {
        val anna = world.player("anna")
        race(""""kilometers":"3"""", anna)
        world.pass(4_500)
        var place = anna.games("start").single().get("drivers").get(0).get("place").doubleValue()
        val answers = (1..20).map { number ->
            world.pass(100)
            place -= 1
            anna.drive(number, place)
        }
        assertTrue("BAD_DRIVE" in answers.take(5), "$answers")
    }

    @Test
    fun `three crashes into the own side are too many without a line, and cost nothing but time with one`() {
        for ((mode, lives) in listOf("LAST_DRIVER" to listOf(2, 1, 0), "FINISH" to listOf(null, null, null))) {
            val game = RacerLiveDefinition()
            val world = LiveWorld(game).also { game.now = { it.time } }
            val (anna, ben) = listOf("anna", "ben").map { world.player(it) }
            world.lobby("RACER_LIVE", anna, ben)
            assertNull(anna.send("""{"type":"setSettings","settings":{"mode":"$mode"}}"""))
            world.start(anna, ben)
            val startsAt = anna.games("start").last().get("startsAt").longValue()
            val vehicles = HashMap<Int, Vehicle>()
            val hits = mutableListOf<JsonNode>()
            world.pass(4_100)
            // Without a driver Ben is out some time, and with one left the race is over
            val phone = Phone(ben, world, isPaceRising = mode == "LAST_DRIVER", seed = 2)
            var number = 0
            var place = 0.0
            var x = laneX(1)
            while (hits.size < 3 && world.time - startsAt < 200_000) {
                phone.step()
                world.pass(100)
                val millis = world.time - startsAt
                ben.received.toList().filter { it.get("type").stringValue() == "game" }.map { it.get("payload") }.filter { it.has("vehicles") }
                    .flatMap { it.get("vehicles").toList() }.forEach { node -> Json.mapper.treeToValue(node, Vehicle::class.java).let { vehicles[it.id] = it } }
                val speed = lowestSpeed(millis, isPaceRising = mode == "LAST_DRIVER") + 8
                place += speed * 0.1
                x = minOf(laneX(2), x + 1)
                assertNull(anna.drive(++number, place, x, speed, at = world.time))
                val van = vehicles.values.find { !it.isOncoming && it.lane == 2 && it.change == null && abs(it.placeAt(millis) - place) < 3 } ?: continue
                assertNull(anna.game("""{"t":"hit","epoch":0,"at":${world.time},"kind":"REAR","id":${van.id}}"""))
                hits.clear()
                hits += ben.games("hit").filter { it.get("userId").stringValue() == anna.hex }
            }
            assertEquals(lives, hits.map { hit -> hit.get("lives").takeUnless { it.isNull }?.intValue() }, mode)
            assertEquals(mode == "LAST_DRIVER", hits.last().get("isOut").booleanValue(), mode)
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
        val losses = ben.games("hit").filter { it.get("userId").stringValue() == anna.hex && it.get("lives").intValue() == 0 }
        println("RACER silent phone out after ${losses.map { it.get("at").longValue() - startsAt }}")
        assertTrue(losses.all { it.get("at").longValue() - startsAt >= 30_000 })
        assertTrue(losses.isNotEmpty() || ben.games("matchEnd").isNotEmpty())
    }

    @Test
    fun `hostile frames are refused and never end the race`() {
        val (anna, ben) = listOf("anna", "ben").map { world.player(it) }
        race(""""kilometers":"3"""", anna, ben)
        world.pass(4_100)
        val good = mapOf(
            "drive" to mapOf("number" to "1", "epoch" to "0", "at" to "${world.time}", "x" to "2", "place" to "3", "speed" to "23", "sideways" to "0", "steer" to "0", "gas" to "true", "brake" to "false"),
            "hit" to mapOf("epoch" to "0", "at" to "${world.time}", "kind" to "\"REAR\"", "id" to "1"),
            "car" to mapOf("model" to "1", "paint" to "1"),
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

    @Test
    fun `many small steps ahead are no shortcut`() {
        val (anna, ben) = listOf("anna", "ben").map { world.player(it) }
        race(""""kilometers":"3"""", anna, ben)
        world.pass(4_100)
        var place = 0.0
        val codes = (1..40).map { number ->
            world.pass(100)
            place += MIN_SPEED * 0.1 + 4
            anna.drive(number, place)
        }
        assertTrue("BAD_DRIVE" in codes.take(5), "$codes")
        val farthest = ben.games("driven").filter { it.get("userId").stringValue() == anna.hex }.maxOf { it.get("place").doubleValue() }
        assertTrue(farthest < MIN_SPEED * 4.5 + 15, "$farthest")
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
        val back = Phone(anna, world, isPaceRising = false, seed = 9)
        repeat(20) { back.step(); phones.last().step(); world.pass(100) }
        assertEquals(emptyList(), back.refusals)
        assertTrue(back.corrections <= 1, "${back.corrections}")
    }
}
