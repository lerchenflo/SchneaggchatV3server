package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.racer.HitKind
import com.lerchenflo.schneaggchatv3server.games.live.racer.KMH
import com.lerchenflo.schneaggchatv3server.games.live.racer.VehicleKind
import com.lerchenflo.schneaggchatv3server.games.live.racer.Vehicle
import com.lerchenflo.schneaggchatv3server.games.live.racer.Obstacle
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerLand
import com.lerchenflo.schneaggchatv3server.games.live.racer.ObstacleKind
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerCar
import com.lerchenflo.schneaggchatv3server.games.live.racer.Controls
import com.lerchenflo.schneaggchatv3server.games.live.engine.BotSeat
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameContext
import com.lerchenflo.schneaggchatv3server.games.live.racer.CARS
import com.lerchenflo.schneaggchatv3server.games.live.racer.CarState
import com.lerchenflo.schneaggchatv3server.games.live.racer.FIRST_MOTORCYCLE
import com.lerchenflo.schneaggchatv3server.games.live.racer.NORMAL_LANES
import com.lerchenflo.schneaggchatv3server.games.live.racer.RaceRules
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerDriver
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerFlow
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerFrame
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerMatch
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerMode
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerRoad
import com.lerchenflo.schneaggchatv3server.games.live.racer.RoadCurves
import com.lerchenflo.schneaggchatv3server.games.live.racer.TrafficDensity
import com.lerchenflo.schneaggchatv3server.games.live.racer.gapTo
import com.lerchenflo.schneaggchatv3server.games.live.racer.laneX
import com.lerchenflo.schneaggchatv3server.games.live.racer.railX
import com.lerchenflo.schneaggchatv3server.games.model.ServerScore
import com.lerchenflo.schneaggchatv3server.util.Json
import kotlin.math.PI
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.bson.types.ObjectId
import org.junit.jupiter.api.Test

/** The button for whoever is stuck beside the road (docs/live-racer-frames.md, `backOnRoad`). The cars are put there by hand, no phone gets there yet. */
class RacerBackOnRoadTest {

    private companion object {
        const val FINISH = 5_000.0
        val OUTER = laneX(NORMAL_LANES - 1)
        val LAND = railX(NORMAL_LANES) + 30
    }

    /** Two phones without a mind of their own, against a real match. */
    private class Race(hasRails: Boolean = false, hasLot: Boolean = false, density: TrafficDensity = TrafficDensity.NONE, seed: Int = 1, val road: RacerRoad = RacerRoad(7_919L, RoadCurves.NONE, FINISH)) : LiveGameContext {
        val stuck = ObjectId()
        val other = ObjectId()
        val corrections = mutableListOf<RacerFrame.Corrected>()
        val drivenToOthers = mutableListOf<RacerFrame.Driven>()
        val errors = mutableListOf<String>()
        var bot: ObjectId? = null
        val rams = mutableListOf<RacerFrame.Ram>()
        val finishes = mutableListOf<RacerFrame.Finished>()
        val hits = mutableListOf<RacerFrame.Hit>()
        val snapshots = mutableListOf<RacerFrame.Snapshot>()
        var time = 1_000_000L
        val startsAt = time + RacerMatch.LEAD_MS
        val rules = RaceRules(road = road, hasTraffic = density.hasTraffic, hasRails = hasRails, hasLot = hasLot)
        val flow = RacerFlow(density, Random(seed), rules = rules)
        val match = RacerMatch(this, listOf(stuck, other), emptyMap(), RacerMode.FINISH, FINISH, flow, rules, Random(seed), now = { time })
        private val places = HashMap<ObjectId, CarState>()

        init {
            match.start()
            time = startsAt
        }

        fun driver(id: ObjectId = stuck) = assertNotNull(match.driverOf(id))

        /** [who] stays at [state] or moves by [speed] meters a second for so many [millis]. The other one stands far behind unless it was put somewhere. */
        fun hold(state: CarState, millis: Int, speed: Double = 0.0) {
            for (step in 1..millis / 50) {
                time += 50
                driver().moveTo(state.copy(place = state.place + speed * step * 0.05), time - startsAt)
                driver(other).moveTo(places[other] ?: CarState(OUTER, 0.0, 0.0, 0.0), time - startsAt)
                match.tick(time)
            }
        }

        fun putOther(state: CarState) { places[other] = state }

        /** The answer, null when there is none. */
        fun press(epoch: Int = driver().epoch): RacerFrame.Corrected? {
            val before = corrections.size
            match.onInput(stuck, Json.mapper.readTree("""{"t":"backOnRoad","epoch":$epoch,"at":$time}"""))
            return corrections.getOrNull(before)
        }

        override fun broadcast(payload: Any) {
            if (payload is RacerFrame.Ram) rams += payload
            if (payload is RacerFrame.Finished) finishes += payload
            if (payload is RacerFrame.Hit) hits += payload
        }
        override fun broadcastTo(payload: Any, isFor: (ObjectId) -> Boolean) {
            if (payload is RacerFrame.Driven && payload.userId == stuck.toHexString() && isFor(other)) drivenToOthers += payload
        }
        override fun send(userId: ObjectId, payload: Any) {
            if (payload is RacerFrame.Corrected && userId == stuck) corrections += payload
            if (payload is RacerFrame.Snapshot) snapshots += payload
        }
        override fun sendError(userId: ObjectId, code: String, message: String) { errors += code }
        override fun botSeats(bestFirst: List<ObjectId>): List<BotSeat> = emptyList()
        override fun seatOf(userId: ObjectId) = userId
        override fun isBot(userId: ObjectId) = userId == bot
        override fun isHost(userId: ObjectId) = true
        override fun <T> runInBackground(work: () -> T, then: (T) -> Unit) = then(work())
        override fun finish(matchEnd: Any, winnerIds: List<String>, scores: List<ServerScore>, summary: Any) = Unit
        override fun abort(code: String, message: String) = error(message)
    }

    private val onLand = CarState(LAND, 1_000.0, 0.0, 0.0, turn = 1.2)

    @Test
    fun `a phone drives onto the land and about on it, and the server believes it, also on a pass`() {
        for (curves in listOf(RoadCurves.NONE, RoadCurves.NORMAL, RoadCurves.EXTREME)) for (seed in 1L..5L) for (side in listOf(-1.0, 1.0)) {
            val race = Race(road = RacerRoad(seed * 7_919, curves, FINISH))
            val phone = RacerCar(race.driver().state, race.driver().values, 0, race.rules)
            var (number, farthest, epoch) = Triple(0, 0.0, 0)
            for (step in 1..400) {
                race.time += 80
                // Away from the road, along the land for a while, and back
                val aim = side * if (step < 150) 1.2 else if (step < 250) 0.0 else -1.2
                phone.controls = Controls(steer = ((aim - phone.state.turn) * 2).coerceIn(-1.0, 1.0), hasGas = phone.state.speed < 25)
                phone.advance(race.time - race.startsAt, emptyList())
                farthest = maxOf(farthest, abs(phone.state.x))
                val it = phone.state
                race.match.onInput(race.stuck, Json.mapper.readTree("""{"t":"drive","number":${++number},"epoch":$epoch,"at":${race.time},"x":${it.x},"place":${it.place},"speed":${it.speed},"sideways":${it.sideways},"steer":0,"gas":true,"brake":false,"turn":${it.turn},"turnSpeed":${it.turnSpeed}}"""))
                race.match.tick(race.time)
                epoch = race.driver().epoch
                assertEquals(emptyList(), race.errors, "$curves $seed $side at step $step: $it.place $it.x")
            }
            assertTrue(farthest > railX(NORMAL_LANES) + 20, "$curves $seed $side got only $farthest m aside")
        }
    }

    @Test
    fun `a rider who falls off after a trick stops at once out of 120 kmh, and is not corrected`() {
        for (x in listOf(OUTER, LAND)) {
            val race = Race()
            race.driver().model = FIRST_MOTORCYCLE
            race.hold(CarState(x, 1_000.0, 120 / 3.6, 0.0), 1_000, speed = 120 / 3.6)
            var (number, place) = 0 to race.driver().state.place
            fun tell(speed: Double, air: Double, trick: Int) {
                race.time += 80
                place += speed * 0.08
                race.match.onInput(race.stuck, Json.mapper.readTree("""{"t":"drive","number":${++number},"epoch":0,"at":${race.time},"x":$x,"place":$place,"speed":$speed,"sideways":0,"steer":0,"gas":true,"brake":false,"air":$air,"trick":$trick}"""))
                race.match.tick(race.time)
            }
            repeat(5) { tell(120 / 3.6, air = 2.0, trick = 1) }
            assertEquals(1, race.drivenToOthers.last().trick, "$x")
            repeat(20) { tell(0.0, air = 0.0, trick = 0) }
            assertEquals(listOf(0.0, 0.0), race.drivenToOthers.last().let { listOf(it.speed, it.air) }, "$x")
            for (step in 1..20) tell(step * 0.8, air = 0.0, trick = 0)
            assertEquals(emptyList(), race.errors, "$x")
            assertEquals(emptyList(), race.corrections, "$x")
        }
    }

    @Test
    fun `a phone drives up a ramp truck and jumps over somebody, with rails too, and the others hear how high it is`() {
        for (hasRails in listOf(false, true)) for (kmh in listOf(60, 120, 240)) for (model in listOf(0, FIRST_MOTORCYCLE)) {
            val name = "rails $hasRails, $kmh km/h, car $model"
            val race = Race(hasRails)
            race.driver().model = model
            race.hold(CarState(OUTER, 200.0, 0.0, 0.0), 100)
            val truck = race.flow.vehicles.first { it.kind == VehicleKind.RAMP_TRUCK }
            race.hold(CarState(OUTER, truck.place - 150, kmh * KMH, 0.0), 500, speed = kmh * KMH)
            val phone = RacerCar(race.driver().state, race.driver().values, race.time - race.startsAt, race.rules)
            if (kmh >= 120) race.putOther(CarState(OUTER, truck.place + 16, 0.0, 0.0))
            var number = 0
            fun tell(air: Double) = phone.state.let {
                race.match.onInput(race.stuck, Json.mapper.readTree("""{"t":"drive","number":${++number},"epoch":${race.driver().epoch},"at":${race.time},"x":${it.x},"place":${it.place},"speed":${it.speed},"sideways":${it.sideways},"steer":0,"gas":true,"brake":false,"turn":${it.turn},"turnSpeed":${it.turnSpeed},"air":$air}"""))
                race.match.tick(race.time)
            }
            var highest = 0.0
            while (phone.state.place < truck.place + 130) {
                race.time += 80
                phone.controls = Controls(hasGas = phone.state.speed < kmh * KMH)
                assertEquals(emptyList(), phone.advance(race.time - race.startsAt, race.flow.vehicles).hits.map { it.kind }, name)
                tell(phone.heightAboveRoad)
                highest = maxOf(highest, phone.heightAboveRoad)
                assertEquals(phone.heightAboveRoad, race.drivenToOthers.last().air, "$name at ${phone.state.place - truck.place}")
            }
            assertTrue(highest in 2.4..5.0, "$name: $highest m high")
            assertEquals(emptyList(), race.errors + race.corrections.map { "corrected" } + race.rams.map { "ram" }, name)
            race.time += 80
            phone.advance(race.time - race.startsAt, emptyList())
            tell(air = 5.0)
            assertEquals(if (hasRails) 0.0 else 5.0, race.drivenToOthers.last().air, "$name: nothing to jump from there")
        }
    }

    @Test
    fun `a bale of hay bursts once for everybody and costs no health, also for a protected car`() {
        val race = Race()
        val bale = (-4..4).asSequence().flatMap { east -> (5..40).asSequence().flatMap { north -> race.rules.land.treesOn(east, north) } }.first { it.kind == ObstacleKind.HAY }
        fun burstInSnapshot(): List<Int> {
            race.match.onArrive(race.other)
            return Json.mapper.readTree(Json.mapper.writeValueAsString(race.snapshots.last())).get("burst").toList().map { it.intValue() }
        }
        assertEquals(emptyList(), burstInSnapshot())
        race.hold(CarState(bale.x, bale.place - 2.0, 30.0, 0.0), 500)
        race.driver().protectedUntil = race.time - race.startsAt + 5_000
        val before = race.driver().health to race.driver().protectedUntil
        repeat(2) { race.match.onInput(race.stuck, Json.mapper.readTree("""{"t":"hit","epoch":${race.driver().epoch},"at":${race.time},"kind":"HAY","id":${bale.id}}""")) }
        assertEquals(listOf(HitKind.HAY to bale.id), race.hits.map { it.kind to it.id }, "told to everybody, and only once")
        assertEquals(before, race.driver().health to race.driver().protectedUntil)
        assertTrue(race.rules.land.hasBurst(bale.id))
        race.match.onInput(race.stuck, Json.mapper.readTree("""{"t":"hit","epoch":${race.driver().epoch},"at":${race.time},"kind":"TREE","id":${bale.id}}"""))
        assertEquals(1, race.hits.size)
        assertEquals(listOf(bale.id), burstInSnapshot(), "who comes later knows that it is gone")
    }

    @Test
    fun `a place from nowhere is refused at once, on the land and right after a snapshot`() {
        for (hasRails in listOf(false, true)) for (isAfterSnapshot in listOf(false, true)) for (far in listOf(5_000.0, 1e12, 1e300)) {
            val race = Race(hasRails)
            val x = if (hasRails) OUTER else LAND
            race.hold(CarState(x, 1_000.0, 20.0, 0.0), 500, speed = 20.0)
            if (isAfterSnapshot) race.match.onArrive(race.stuck)
            race.time += 80
            val from = System.nanoTime()
            race.match.onInput(race.stuck, Json.mapper.readTree("""{"t":"drive","number":1,"epoch":${race.driver().epoch},"at":${race.time},"x":$x,"place":$far,"speed":20,"sideways":0,"steer":0,"gas":true,"brake":false}"""))
            assertEquals(1, race.errors.size, "rails $hasRails, snapshot $isAfterSnapshot, $far: ${race.driver().state}")
            assertTrue(race.driver().state.place < 1_100)
            assertTrue(System.nanoTime() - from < 1_000_000_000, "$far took too long")
        }
    }

    @Test
    fun `there is traffic again for whoever comes back from a long way over the land`() {
        val race = Race(density = TrafficDensity.NORMAL)
        race.hold(CarState(LAND, 1_000.0, 40.0, 0.0), 75_000, speed = 40.0)
        val ahead = race.flow.vehicles.count { it.placeAt(race.time - race.startsAt) in 4_000.0..4_850.0 }
        assertTrue(ahead > 10, "$ahead vehicles")
    }

    private fun Race.houses(): Sequence<Obstacle> {
        val land = RacerLand(rules.road, rules.shortcuts.all, railX(NORMAL_LANES))
        return (-4..4).asSequence().flatMap { east -> (5..40).asSequence().flatMap { north -> land.treesOn(east, north) } }.filter { it.kind == ObstacleKind.HOUSE }
    }

    @Test
    fun `a house on the land is solid, a phone tells it as a tree, and it counts again after the protection`() {
        val race = Race()
        val house = race.houses().first()
        val atTheWall = CarState(house.x, house.place - house.kind.halfLength - 2.3, 20.0, 0.0)
        var health = race.driver().health
        fun tell() = race.match.onInput(race.stuck, Json.mapper.readTree("""{"t":"hit","epoch":${race.driver().epoch},"at":${race.time},"kind":"TREE","id":${house.id}}"""))
        repeat(2) { time ->
            race.hold(atTheWall, 500)
            tell()
            assertTrue(race.driver().health < health, "time $time: ${race.driver().health} of $health at ${house.place} ${house.x}")
            health = race.driver().health
            tell()
            assertEquals(health, race.driver().health, "twice at once")
            race.hold(atTheWall, 4_000)
        }
    }

    @Test
    fun `computer drivers find a way around the houses`() {
        for (seed in 1L..5L) {
            val road = RacerRoad(seed * 7_919, RoadCurves.NONE, FINISH)
            for (house in Race(road = road).houses().take(6)) {
                val race = Race(road = road)
                race.bot = race.other
                val away = if (house.x > 0) 1 else -1
                race.driver(race.other).moveTo(CarState(house.x + away * 9, house.place - 4, 0.0, 0.0, turn = -away * 1.2), 0)
                var isBack = false
                repeat(1_200) {
                    race.time += 50
                    race.match.tick(race.time)
                    isBack = isBack || abs(race.driver(race.other).state.x) <= railX(NORMAL_LANES)
                }
                assertTrue(isBack, "$seed, house at ${house.place} ${house.x}: ${race.driver(race.other).state}")
            }
        }
    }

    @Test
    fun `who jumps off the land over an oncoming car is not hit by it, who drives into it on the road is`() {
        for (isJump in listOf(true, false)) {
            val race = Race()
            val driver = race.driver()
            val oncoming = Vehicle(1, VehicleKind.TRUCK, isOncoming = true, lane = 0, at = 0, place = 1_020.0, speed = 20.0, change = null, look = 0)
            val x = oncoming.xAt(0)
            driver.moveTo(CarState(if (isJump) -LAND else x, 1_000.0, 20.0, 0.0), 100)
            driver.follow(CarState(x, 1_004.0, 20.0, 0.0), 300, emptyList())
            driver.moveTo(CarState(x, 1_004.0, 20.0, 0.0), 300)
            assertEquals(!isJump, driver.follow(CarState(x, 1_010.0, 20.0, 0.0), 600, listOf(oncoming)) != null, "jump $isJump")
        }
    }

    @Test
    fun `computer drivers find back from anywhere on the land, past the trees`() {
        for (curves in listOf(RoadCurves.NORMAL, RoadCurves.EXTREME)) for (seed in 1L..10L) {
            val race = Race(road = RacerRoad(seed * 7_919, curves, FINISH))
            race.bot = race.other
            race.driver(race.other).moveTo(CarState(if (seed % 2 == 0L) 90.0 else -90.0, 200.0 * seed, 0.0, 0.0, turn = seed.toDouble() % 3 - 1), 0)
            var isBack = false
            repeat(1_200) {
                race.time += 50
                race.match.tick(race.time)
                isBack = isBack || abs(race.driver(race.other).state.x) <= railX(NORMAL_LANES)
            }
            assertTrue(isBack, "$curves $seed: ${race.driver(race.other).state.place} ${race.driver(race.other).state.x}")
        }
    }

    @Test
    fun `a jump of the nearest place counts only as fast as the car could drive`() {
        val race = Race()
        race.hold(onLand, 1_000)
        val before = race.driver().progress
        race.time += 1_000
        race.driver().moveTo(onLand.copy(place = 1_600.0), race.time - race.startsAt)
        assertTrue(race.driver().progress - before < 100, "${race.driver().progress}")
        repeat(30) { race.time += 1_000; race.driver().moveTo(onLand.copy(place = 1_600.0), race.time - race.startsAt) }
        assertEquals(1_600.0, race.driver().progress)
    }

    private fun Race.drive(number: Int, x: Double, place: Double, speed: Double = 20.0) =
        match.onInput(stuck, Json.mapper.readTree("""{"t":"drive","number":$number,"epoch":${driver().epoch},"at":$time,"x":$x,"place":$place,"speed":$speed,"sideways":0,"steer":0,"gas":true,"brake":false}"""))

    @Test
    fun `who drives over the line has finished at that moment, however far the counted progress is behind`() {
        for (x in listOf(LAND, OUTER)) {
            val race = Race()
            race.hold(CarState(x, 4_000.0, 0.0, 0.0), 1_000)
            race.time += 50
            // The nearest place has jumped, so the progress lags behind
            race.driver().moveTo(CarState(x, FINISH - 1, 20.0, 0.0), race.time - race.startsAt)
            assertTrue(race.driver().progress < 4_100)
            val before = race.time
            race.time += 100
            race.drive(1, x, FINISH + 1)
            val finished = race.finishes.single()
            assertEquals(before + 50, finished.at, "half of the step")
            race.time += 80
            race.drive(2, x, FINISH + 2.6)
            assertEquals(emptyList(), race.errors, "it drives on until it hears of it")
            assertEquals(1, race.finishes.size)
            assertEquals(FINISH + 1, race.driver().state.place)
        }
    }

    @Test
    fun `a jump of the nearest place over the line is no finish, the counted progress still gets there`() {
        val driver = RacerDriver(ObjectId(), CarState(LAND, 4_500.0, 20.0, 0.0), Race().rules)
        fun goTo(place: Double, millis: Long): Long? {
            val next = CarState(LAND, place, 20.0, 0.0)
            driver.followLine(FINISH, next, millis)
            driver.moveTo(next, millis)
            return driver.overLineAt
        }
        assertEquals(null, goTo(5_100.0, 100))
        assertEquals(null, goTo(5_102.0, 200))
        assertEquals(null, goTo(4_999.0, 10_000))
        assertEquals(10_050, goTo(5_001.0, 10_100))
        assertEquals(10_050, goTo(5_003.0, 10_200))
        assertEquals(null, goTo(4_998.0, 10_300), "behind the line again")
    }

    /** So many [millis] nothing gets through, then every report of that time at once. The car goes from [place] on with 40 m/s and brakes to a stop at [stopsAt]. */
    private fun Race.stall(millis: Int, place: Double, stopsAt: Double = Double.MAX_VALUE) {
        val from = time
        repeat(millis / 50) {
            time += 50
            match.tick(time)
        }
        for (step in 1..millis / 80) {
            val next = minOf(place + 40 * step * 0.08, stopsAt)
            val report = """{"t":"drive","number":$step,"epoch":0,"at":${from + step * 80},"x":$OUTER,"place":$next,"speed":${if (next < stopsAt) 40 else 0},"sideways":0,"steer":0,"gas":true,"brake":false}"""
            match.onInput(stuck, Json.mapper.readTree(report))
        }
    }

    @Test
    fun `after a short stall of the network all reports count, after a long one the server has driven on`() {
        for ((millis, isPutBack) in listOf(600 to false, 1_200 to false, 1_900 to false, 2_600 to true)) {
            val race = Race()
            race.hold(CarState(OUTER, 1_000.0, 40.0, 0.0), 1_000, speed = 40.0)
            val place = race.driver().state.place
            race.stall(millis, place)
            assertEquals(isPutBack, race.corrections.isNotEmpty(), "$millis ms")
            assertEquals(emptyList(), race.errors, "$millis ms")
            if (!isPutBack) assertEquals(place + 40 * (millis / 80) * 0.08, race.driver().state.place, 0.01)
        }
    }

    @Test
    fun `nobody is rammed by the guess of where a silent car is`() {
        val race = Race()
        race.putOther(CarState(OUTER, 1_080.0, 0.0, 0.0))
        race.driver(race.other).moveTo(CarState(OUTER, 1_080.0, 0.0, 0.0), 0)
        race.hold(CarState(OUTER, 1_000.0, 40.0, 0.0), 1_000, speed = 40.0)
        race.driver(race.other).moveTo(CarState(OUTER, 1_080.0, 0.0, 0.0), race.time - race.startsAt + 1_900)
        race.stall(1_900, race.driver().state.place, stopsAt = 1_070.0)
        assertEquals(1_070.0, race.driver().state.place)
        assertEquals(0, race.rams.size)
    }

    @Test
    fun `once the server has the wheel of a silent phone it drives and tells it all the time`() {
        val race = Race()
        race.hold(CarState(OUTER, 1_000.0, 30.0, 0.0), 1_000, speed = 30.0)
        val told = race.drivenToOthers.size
        repeat(100) { race.time += 50; race.match.tick(race.time) }
        assertTrue(race.drivenToOthers.size - told > 25, "${race.drivenToOthers.size - told} in 3 s")
    }

    @Test
    fun `the parking lot has no traffic`() {
        val race = Race(hasLot = true, density = TrafficDensity.RUSH_HOUR)
        var most = 0
        repeat(120) {
            race.hold(CarState(OUTER, -200.0, 0.0, 0.0), 500)
            val places = race.flow.vehicles.map { it.placeAt(race.time - race.startsAt) }
            assertTrue(places.none { it < -5 }, "${places.min()}")
            most = maxOf(most, places.count { it in 0.0..300.0 })
        }
        assertTrue(most > 3, "$most")
    }

    @Test
    fun `two cars on the land push each other`() {
        val race = Race()
        val rams = race.rams
        race.putOther(CarState(LAND + 0.5, 1_000.0, 0.0, 0.0))
        race.hold(CarState(LAND - 0.5, 1_000.0, 0.0, 0.0), 1_000)
        assertTrue(rams.isNotEmpty())
        assertTrue(rams.all { abs(it.sideways) + abs(it.forward) > 0 })
    }

    @Test
    fun `a car in the air above another one does not touch it, but nobody flies for good`() {
        for (air in listOf(0.0, 1.0, 3.0)) {
            val race = Race()
            race.putOther(CarState(LAND + 0.5, 1_000.0, 0.0, 0.0))
            for (step in 1..60) {
                race.driver(race.other).moveTo(CarState(LAND + 0.5, 1_000.0, 0.0, 0.0), race.time - race.startsAt + 50)
                race.driver().flyAt(air, race.time - race.startsAt)
                race.hold(CarState(LAND - 0.5, 1_000.0, 0.0, 0.0), 50)
            }
            assertEquals(air < 1.8, race.rams.isNotEmpty(), "$air m")
            assertEquals(air, race.driver().air)
        }
        val driver = Race().driver()
        for (millis in 0L..6_000L step 100) driver.flyAt(50.0, millis)
        assertEquals(0.0, driver.air, "too long")
        driver.flyAt(0.0, 6_100)
        driver.flyAt(50.0, 6_200)
        assertEquals(30.0, driver.air, "a new jump")
        assertEquals(0.0, Race(hasRails = true).driver().also { it.flyAt(3.0, 100) }.air, "with rails")
    }

    @Test
    fun `back on the parking lot and about on it, with rails and without`() {
        for (hasRails in listOf(true, false)) {
            val race = Race(hasRails = hasRails, hasLot = true)
            race.driver().moveTo(CarState(OUTER, 0.0, 0.0, 0.0), 0)
            val phone = RacerCar(race.driver().state, race.driver().values, 0, race.rules)
            var (number, farthest, aside, epoch) = listOf(0.0, 0.0, 0.0, 0.0)
            for (step in 1..600) {
                race.time += 80
                // Backwards onto the lot, out to the side on the way. In reverse the wheel turns the nose the other way round
                val aim = if (phone.state.place > -60 || abs(phone.state.x) > 30) 0.0 else -0.5
                phone.controls = Controls(steer = ((phone.state.turn - aim) * 2).coerceIn(-1.0, 1.0), hasBrake = true)
                phone.advance(race.time - race.startsAt, emptyList())
                val it = phone.state
                farthest = minOf(farthest, it.place)
                aside = maxOf(aside, abs(it.x))
                race.match.onInput(race.stuck, Json.mapper.readTree("""{"t":"drive","number":${(++number).toInt()},"epoch":${epoch.toInt()},"at":${race.time},"x":${it.x},"place":${it.place},"speed":${it.speed},"sideways":${it.sideways},"steer":0,"gas":false,"brake":true,"turn":${it.turn},"turnSpeed":${it.turnSpeed}}"""))
                race.match.tick(race.time)
                epoch = race.driver().epoch.toDouble()
                assertEquals(emptyList(), race.errors, "$hasRails at step $step: ${it.place} ${it.x}")
            }
            assertTrue(farthest < -200 && aside > railX(NORMAL_LANES) + 3, "$hasRails: $farthest m behind, $aside m aside")
        }
    }

    @Test
    fun `nobody jumps over the land`() {
        val race = Race()
        race.hold(onLand, 1_000)
        race.time += 80
        race.match.onInput(race.stuck, Json.mapper.readTree("""{"t":"drive","number":1,"epoch":${race.driver().epoch},"at":${race.time},"x":$LAND,"place":1500,"speed":20,"sideways":0,"steer":0,"gas":true,"brake":false}"""))
        assertEquals(listOf(RacerMatch.BAD_DRIVE), race.errors)
    }

    @Test
    fun `on the land a silent phone's car stands, and a computer driver comes back to the road`() {
        val race = Race()
        race.bot = race.other
        race.driver().moveTo(onLand.copy(speed = 15.0), 0)
        race.driver(race.other).moveTo(CarState(-LAND, 1_000.0, 0.0, 0.0), 0)
        var isBack = false
        repeat(600) {
            race.time += 50
            race.match.tick(race.time)
            isBack = isBack || abs(race.driver(race.other).state.x) <= railX(NORMAL_LANES)
        }
        assertTrue(isBack, "${race.driver(race.other).state.x}")
        assertTrue(abs(race.driver().state.speed) < 1 && abs(race.driver().state.x) > railX(NORMAL_LANES), "${race.driver().state.x} at ${race.driver().state.speed}")
    }

    @Test
    fun `whoever is stuck on the land stands on the road again, protected and unhurt, and drives on from there`() {
        val race = Race()
        race.hold(onLand, 3_000)
        val (epoch, health) = race.driver().epoch to race.driver().health
        val back = assertNotNull(race.press())
        assertEquals(listOf(OUTER, 1_000.0, 0.0, 0.0, 0.0), listOf(back.x, back.place, back.speed, back.turn, back.turnSpeed))
        assertEquals(epoch + 1, back.epoch)
        assertTrue(assertNotNull(back.protectedUntil) > race.time)
        assertEquals(health, race.driver().health)
        assertEquals(OUTER to 1_000.0, race.drivenToOthers.last().let { it.x to it.place }, "the others see it too")
        race.time += 100
        race.match.onInput(race.stuck, Json.mapper.readTree("""{"t":"drive","number":1,"epoch":${back.epoch},"at":${race.time},"x":$OUTER,"place":1000.1,"speed":1,"sideways":0,"steer":0,"gas":true,"brake":false}"""))
        assertEquals(1_000.1, race.driver().state.place)
        assertEquals(1, race.corrections.size)
        assertEquals(emptyList(), race.errors)
    }

    @Test
    fun `everybody else presses in vain, and hears nothing`() {
        fun ignored(why: String, race: Race = Race(), epoch: Int? = null, prepare: Race.() -> Unit) {
            race.prepare()
            assertEquals(null, race.press(epoch ?: race.driver().epoch), why)
            assertEquals(emptyList(), race.errors, why)
        }
        ignored("with rails", Race(hasRails = true)) { hold(onLand, 3_000) }
        ignored("not long enough") { hold(onLand.copy(place = 900.0), 1_000); hold(onLand, 2_000) }
        ignored("it still moves") { hold(onLand, 3_000, speed = 2.0) }
        ignored("on the road") { hold(onLand.copy(x = OUTER), 3_000) }
        ignored("an old epoch", epoch = -1) { hold(onLand, 3_000) }
        ignored("out") { hold(onLand, 3_000); driver().putOut(time - startsAt) }
        ignored("before the start") { driver().moveTo(onLand, -5_000); time = startsAt - 1_000 }
    }

    @Test
    fun `a phone drives over the ends of the shortcuts and beside them, both ways, and the server believes it`() {
        val roads = (1L..60L).map { RacerRoad(it * 7_919, RoadCurves.EXTREME, FINISH) }.filter { RaceRules(road = it, hasRails = false).shortcuts.all.isNotEmpty() }.take(12)
        var crossings = 0
        for (road in roads) for (way in RaceRules(road = road, hasRails = false).shortcuts.all.take(2)) for (isAtEnd in listOf(false, true)) for (isBack in listOf(false, true)) for (aside in listOf(-4, 0, 3, 7, 12, 20)) {
            val end = if (isAtEnd) way.joins else way.leaves
            val from = CarState(way.side * (railX(NORMAL_LANES) + aside), end + if (isBack) 30 else -30, if (isBack) -15.0 else 15.0, 0.0, turn = if (isBack) PI else 0.0)
            val race = Race(road = road)
            race.driver().moveTo(from, 0)
            val phone = RacerCar(from, race.driver().values, 0, race.rules)
            var wasOnWay = race.rules.shortcuts.holds(from.place, from.x)
            for (step in 1..60) {
                race.time += 80
                phone.controls = Controls(hasGas = phone.state.pace < 20)
                // Only the phone knows of a fall, and tells nothing more then
                if (phone.advance(race.time - race.startsAt, emptyList()).fellAt != null) break
                val it = phone.state
                race.match.onInput(race.stuck, Json.mapper.readTree("""{"t":"drive","number":$step,"epoch":0,"at":${race.time},"x":${it.x},"place":${it.place},"speed":${it.speed},"sideways":${it.sideways},"steer":0,"gas":true,"brake":false,"turn":${it.turn},"turnSpeed":${it.turnSpeed}}"""))
                race.match.tick(race.time)
                val isOnWay = race.rules.shortcuts.holds(it.place, it.x)
                if (isOnWay != wasOnWay) crossings++
                wasOnWay = isOnWay
                assertEquals(0 to emptyList<String>(), race.driver().epoch to race.errors, "seed ${road.seed} ${way.kind} end $isAtEnd back $isBack aside $aside step $step: ${it.place} ${it.x}")
            }
        }
        println("RACER ends of shortcuts: $crossings times onto a way or off it")
        assertTrue(crossings > 100, "$crossings")
    }

    @Test
    fun `on a shortcut the button does nothing, however far from the road that is`() {
        val road = (1L..200L).map { RacerRoad(it * 7_919, RoadCurves.EXTREME, FINISH) }.first { RaceRules(road = it).shortcuts.all.isNotEmpty() }
        val race = Race(road = road)
        val way = race.rules.shortcuts.all.first()
        val place = (way.leaves + way.joins) / 2
        val room = race.rules.shortcuts.roomAt(place, way.middle)
        val onWay = CarState((room.left + room.right) / 2, place, 0.0, 0.0)
        assertTrue(way.isOnWay(onWay.place, onWay.x) && !onWay.isOnRoad(NORMAL_LANES))
        race.hold(onWay, 3_000)
        assertEquals(null, race.press())
    }

    @Test
    fun `once in three seconds, and only when it is stuck again`() {
        val race = Race()
        race.hold(onLand, 3_000)
        assertNotNull(race.press())
        race.hold(onLand, 2_400)
        assertEquals(null, race.press())
        race.hold(onLand, 800)
        assertNotNull(race.press())
    }

    @Test
    fun `nobody is put into somebody else`() {
        val race = Race()
        race.putOther(CarState(OUTER, 1_001.0, 0.0, 0.0))
        race.hold(onLand, 3_000)
        val back = assertNotNull(race.press())
        val length = CARS[0].length
        assertTrue(1_001 - back.place in 2 * length - 0.01..2 * length + 1.01, "${back.place}")

        var movedBack = 0
        for (density in TrafficDensity.entries - TrafficDensity.NONE) {
            var closest = Double.MAX_VALUE
            var inJam = 0
            for (seed in 1..40) {
                val busy = Race(density = density, seed = seed)
                // At the start the outer lane is still nearly empty. Driven on the road: for the traffic a car on the land counts where it left it
                busy.hold(CarState(OUTER, 10.0 * seed, 0.0, 0.0), 40_000, speed = 40.0)
                val level = 1_600 + 10.0 * seed
                busy.hold(onLand.copy(place = level), 3_000)
                val millis = busy.time - busy.startsAt
                val there = assertNotNull(busy.press(), "$density $seed")
                if (there.x != OUTER) inJam++
                val inLane = busy.flow.vehicles.filter { gapTo(there.x, it, millis) < 0 }
                val room = inLane.minOfOrNull { abs(it.placeAt(millis) - there.place) - (it.lengthAt(millis) + length) / 2 } ?: continue
                closest = minOf(closest, room)
                if (there.place < level) movedBack++
                assertTrue(there.place in level - 60..level)
            }
            println("RACER back on the road $density: closest vehicle $closest m, $movedBack farther back so far, $inJam in the emergency lane of a jam")
            assertTrue(closest >= length - 0.01, "$density $closest")
        }
        assertTrue(movedBack > 0)
    }
}
