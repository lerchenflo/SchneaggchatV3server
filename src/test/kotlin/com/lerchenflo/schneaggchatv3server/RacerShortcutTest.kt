package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.racer.wheelFor
import com.lerchenflo.schneaggchatv3server.games.live.engine.BotSeat
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameContext
import com.lerchenflo.schneaggchatv3server.games.live.racer.BOOST_MS
import com.lerchenflo.schneaggchatv3server.games.live.racer.CARS
import com.lerchenflo.schneaggchatv3server.games.live.racer.CAR_WIDTH
import com.lerchenflo.schneaggchatv3server.games.live.racer.CarState
import com.lerchenflo.schneaggchatv3server.games.live.racer.Controls
import com.lerchenflo.schneaggchatv3server.games.live.racer.CrashImpact
import com.lerchenflo.schneaggchatv3server.games.live.racer.DriveEvents
import com.lerchenflo.schneaggchatv3server.games.live.racer.ENTRY_WIDTH
import com.lerchenflo.schneaggchatv3server.games.live.racer.HitKind
import com.lerchenflo.schneaggchatv3server.games.live.racer.KMH
import com.lerchenflo.schneaggchatv3server.games.live.racer.MUD_SPEED
import com.lerchenflo.schneaggchatv3server.games.live.racer.Obstacle
import com.lerchenflo.schneaggchatv3server.games.live.racer.ObstacleKind
import com.lerchenflo.schneaggchatv3server.games.live.racer.RaceRules
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerCar
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerFlow
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerFrame
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerMatch
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerMode
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerRoad
import com.lerchenflo.schneaggchatv3server.games.live.racer.RoadCurves
import com.lerchenflo.schneaggchatv3server.games.live.racer.Shortcut
import com.lerchenflo.schneaggchatv3server.games.live.racer.TrafficDensity
import com.lerchenflo.schneaggchatv3server.games.live.racer.carOf
import com.lerchenflo.schneaggchatv3server.games.live.racer.damageOf
import com.lerchenflo.schneaggchatv3server.games.live.racer.laneX
import com.lerchenflo.schneaggchatv3server.games.model.ServerScore
import com.lerchenflo.schneaggchatv3server.util.Json
import org.bson.types.ObjectId
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Trees, logs and mud on the shortcuts through the forest, and what the server does with whoever is on one (docs/street-race-slide-plan.md). */
class RacerShortcutTest {
    private companion object {
        const val FINISH = 8_000.0
        const val ESTATE = 2
    }

    private val roads = (1L..40).map { RacerRoad(it * 7_919, RoadCurves.NORMAL, FINISH) }

    private fun obstacles(kind: ObstacleKind): List<Pair<RacerRoad, Obstacle>> =
        roads.flatMap { road -> RaceRules(road = road).shortcuts.all.flatMap { it.obstacles }.filter { it.kind == kind }.map { road to it } }

    /** With room beside it on both sides and nothing else near. */
    private fun isAlone(road: RacerRoad, obstacle: Obstacle): Boolean {
        val shortcuts = RaceRules(road = road).shortcuts
        val shortcut = checkNotNull(shortcuts.at(obstacle.place))
        val besides = shortcuts.roomAt(obstacle.place, obstacle.x).let { minOf(it.right - obstacle.x, obstacle.x - it.left) }
        return besides > obstacle.kind.halfWidth + CAR_WIDTH + 0.3 && shortcut.obstacles.none { it.id != obstacle.id && abs(it.place - obstacle.place) < 20 }
    }

    /** Straight at the [obstacle], [off] meters beside its middle. */
    private fun driveInto(road: RacerRoad, obstacle: Obstacle, speed: Double, off: Double = 0.0, impact: CrashImpact = CrashImpact.HARD, isBoosting: Boolean = false): Pair<RacerCar, DriveEvents> {
        val before = obstacle.kind.halfLength + 4
        val car = RacerCar(CarState(obstacle.x + off, obstacle.place - before, speed, 0.0), carOf(ESTATE), rules = RaceRules(road = road, impact = impact))
        if (isBoosting) fillBoost(car)
        val events = car.advance(car.time + ((2 * before + 4) / speed * 1000).toLong(), emptyList())
        return car to events
    }

    private fun fillBoost(car: RacerCar) = RacerCar::class.java.getDeclaredField("boostUntil").apply { isAccessible = true }.setLong(car, BOOST_MS)

    @Test
    fun `a tree is a hard hit, less at its edge, and each counts once`() {
        val (road, tree) = obstacles(ObstacleKind.TREE).first()
        val (car, events) = driveInto(road, tree, 50.0)
        val hit = events.hits.single { it.kind == HitKind.TREE }
        assertEquals(tree.id, hit.id)
        assertTrue(car.state.speed < 60 * KMH, "${car.state.speed}")
        assertTrue(car.isProtected(car.time))
        val (grazed, soft) = driveInto(road, tree, 50.0, off = CAR_WIDTH / 2 + tree.kind.halfWidth - 0.1)
        assertTrue(soft.hits.single { it.kind == HitKind.TREE }.strength < hit.strength * 0.7)
        assertTrue(grazed.state.speed > car.state.speed + 5)
        val (_, past) = driveInto(road, tree, 50.0, off = CAR_WIDTH / 2 + tree.kind.halfWidth + 0.1)
        assertTrue(past.hits.none { it.kind == HitKind.TREE })
    }

    @Test
    fun `a log costs some speed but not the control, mud slows down without a hit and not during a boost`() {
        val (road, log) = obstacles(ObstacleKind.LOG).first()
        val (car, events) = driveInto(road, log, 50.0)
        assertEquals(listOf(log.id), events.hits.filter { it.kind == HitKind.LOG }.map { it.id })
        assertTrue(car.state.speed in 28.0..42.0, "${car.state.speed}")
        assertTrue(!car.isSpinning(car.time))
        val (muddyRoad, mud) = obstacles(ObstacleKind.MUD).first { (road, mud) -> isAlone(road, mud) }
        val (slow, none) = driveInto(muddyRoad, mud, 50.0)
        assertTrue(none.hits.none { it.obstacle != null })
        assertTrue(slow.state.speed in MUD_SPEED..45.0, "${slow.state.speed}")
        assertTrue(driveInto(muddyRoad, mud, 50.0, isBoosting = true).first.state.speed > 50)
        val rolls = driveInto(muddyRoad, mud, 15.0, off = CAR_WIDTH / 2 + mud.kind.halfWidth + 0.1).first
        assertEquals(rolls.state.speed, driveInto(muddyRoad, mud, 15.0).first.state.speed, 0.2, "whoever is slow already only rolls on")
    }

    @Test
    fun `a softer impact costs less, NONE no health, and a tree alone never ends a new car at once`() {
        val (road, tree) = obstacles(ObstacleKind.TREE).first()
        val left = CrashImpact.entries.associateWith { driveInto(road, tree, 55.0, impact = it).first.state.speed }
        assertTrue(left.getValue(CrashImpact.SOFT) > left.getValue(CrashImpact.NORMAL) && left.getValue(CrashImpact.NORMAL) > left.getValue(CrashImpact.HARD), "$left")
        for (kind in listOf(HitKind.TREE, HitKind.LOG)) {
            assertEquals(0, damageOf(kind, 1.0, CrashImpact.NONE))
            for (impact in CrashImpact.entries) assertTrue(damageOf(kind, 1.0, impact) < CARS.minOf { it.health })
        }
        assertTrue(damageOf(HitKind.TREE, 1.0, CrashImpact.NORMAL) > 2 * damageOf(HitKind.LOG, 1.0, CrashImpact.NORMAL))
    }

    /** The nearest place across from which nothing is in the way, also not on the way there. At the end the narrow way back to the road. */
    private fun wayAround(shortcut: Shortcut, state: CarState): Double {
        val along = shortcut.alongAt(state.place) + 40
        val inner = shortcut.rail + 0.5
        val width = shortcut.widthAt(along.coerceAtMost(shortcut.length))
        val next = shortcut.obstacles.filter { it.place > state.place - 3 && it.place < state.place + 90 }
        fun roomOnTheWayTo(x: Double) = next.minOfOrNull {
            val aside = 5.0 * ((it.place - state.place) / shortcut.gain / state.speed).coerceAtLeast(0.0)
            abs(it.x - state.x - (x - state.x).coerceIn(-aside, aside)) - it.kind.halfWidth
        } ?: 9.0
        val free = generateSequence(inner + 1.5) { it + 0.25 }.takeWhile { it < inner + width - 1.5 }.map { it * shortcut.side }
        return free.maxBy { x -> minOf(roomOnTheWayTo(x), 1.9) - abs(x - state.x) * 0.05 }
    }

    private class Race(val errors: List<String>, val hits: List<RacerFrame.Hit>, val driver: RacerFrame.Driver, val offRoadSeconds: Double, val corrected: Int, val wrecks: Int)

    /** A phone alone in the race takes the first shortcut on the right. With [aimsAt] it drives into the first one of that kind there, else around everything. [tells] every hit so many times. */
    private fun race(road: RacerRoad, shortcut: Shortcut, aimsAt: ObstacleKind? = null, tells: Int = 1, impact: CrashImpact = CrashImpact.NORMAL, liesAbout: Int? = null, steersIn: Boolean = true, entrySpeed: Double = 34.0, traffic: Int = 0): Race {
        val person = ObjectId()
        var time = 1_000_000L
        val errors = mutableListOf<String>()
        val hits = mutableListOf<RacerFrame.Hit>()
        var corrected = 0
        var wrecks = 0
        lateinit var last: RacerFrame.Snapshot
        val context = object : LiveGameContext {
            override fun broadcast(payload: Any) {
                if (payload is RacerFrame.Hit) hits += payload
                if (payload is RacerFrame.Traffic) wrecks += payload.vehicles.count { it.driverId != null }
            }
            override fun broadcastTo(payload: Any, isFor: (ObjectId) -> Boolean) = Unit
            override fun send(userId: ObjectId, payload: Any) {
                if (payload is RacerFrame.Corrected) corrected++
                if (payload is RacerFrame.Snapshot) last = payload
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
        val random = Random(road.seed + traffic)
        val rules = RaceRules(road = road, impact = impact)
        val match = RacerMatch(context, listOf(person), emptyMap(), RacerMode.FINISH, FINISH, RacerFlow(TrafficDensity.LIGHT, random), rules, random, now = { time })
        match.start()
        val startsAt = time + RacerMatch.LEAD_MS
        match.onArrive(person)
        val mine = last.drivers.single()
        val values = carOf(mine.model)
        val car = RacerCar(CarState(mine.x, mine.place, mine.speed, 0.0), values, 0, rules)
        fun send(json: String) = match.onInput(person, Json.mapper.readTree(json))
        time = startsAt
        var number = 0
        var offRoad = 0
        while (car.state.place < shortcut.to + 150 && hits.none { it.isOut } && time < startsAt + 240_000) {
            time += 50
            val state = car.state
            val isOnWay = shortcut.isOnWay(state.place, state.x)
            val target = shortcut.obstacles.firstOrNull { it.kind == aimsAt && it.place > state.place }
            val wheel = if (!steersIn && state.place > shortcut.from) 0.0 else {
                val middle = when {
                    !isOnWay && state.place in shortcut.from..shortcut.to -> shortcut.side * (shortcut.outerEdgeAt((state.place + state.speed * 0.25).coerceAtMost(shortcut.to)) - ENTRY_WIDTH / 2)
                    // Not longer than needed among the oncoming ones
                    shortcut.side < 0 && state.place !in shortcut.from - 130..shortcut.to -> laneX(1)
                    !isOnWay -> shortcut.side * (shortcut.rail - ENTRY_WIDTH / 2)
                    target != null -> target.x
                    else -> wayAround(shortcut, state)
                }
                // On the way in the middle itself goes away from the road
                val further = (state.place + state.speed * 0.1).coerceAtMost(shortcut.to)
                val along = if (isOnWay || state.place !in shortcut.from..shortcut.to) 0.0 else shortcut.side * (shortcut.outerEdgeAt(further) - shortcut.outerEdgeAt(state.place)) / 0.1
                wheelFor(state, sideways = along + (middle - state.x) * 1.5, rules.shortcuts.bendAt(state.place, state.x), values)
            }
            // The way in is tight: whoever comes too fast ends at the tip beside it
            val fastest = if (state.place in shortcut.from - 200..shortcut.from + 120) entrySpeed else 45.0
            car.controls = Controls(wheel.coerceIn(-1.0, 1.0), hasGas = state.speed < fastest, hasBrake = state.speed > fastest + 1)
            val events = car.advance(time - startsAt, emptyList())
            if (!car.state.isOnRoad(rules.lanes)) offRoad++
            for (hit in events.hits) repeat(tells) { send("""{"t":"hit","epoch":0,"at":${startsAt + hit.at},"kind":"${hit.kind}"${hit.id?.let { ""","id":$it""" }.orEmpty()}}""") }
            if (liesAbout != null && number % 5 == 0) send("""{"t":"hit","epoch":0,"at":$time,"kind":"TREE","id":$liesAbout}""")
            if ((time - startsAt) % 100 == 0L && hits.none { it.isOut }) {
                val now = car.state
                send("""{"t":"drive","number":${++number},"epoch":0,"at":$time,"x":${now.x},"place":${now.place},"speed":${now.speed},"sideways":${now.sideways},"steer":${car.controls.steer},"gas":${car.controls.hasGas},"brake":false,"turn":${now.turn},"turnSpeed":${now.turnSpeed}}""")
            }
            match.tick(time)
        }
        match.onArrive(person)
        return Race(errors, hits, last.drivers.single(), offRoad / 20.0, corrected, wrecks)
    }

    private fun woods(side: Int) = roads.mapNotNull { road -> RaceRules(road = road).shortcuts.all.firstOrNull { it.side == side && it.obstacles.isNotEmpty() }?.let { road to it } }.take(12)
    private val onTheRight = woods(side = 1)
    private fun woodsBeside(road: RacerRoad, shortcut: Shortcut) = RaceRules(road = road).shortcuts.all.filter { it.from != shortcut.from && it.obstacles.isNotEmpty() }

    @Test
    fun `the server believes an honest phone the whole way through the forest`() {
        for (side in listOf(1, -1)) {
            // On the left it crosses the oncoming ones without looking, so it gets other traffic until there is a gap
            val tries = woods(side).map { (road, shortcut) -> generateSequence(0) { it + 1 }.take(if (side == 1) 1 else 12).map { race(road, shortcut, traffic = it) }.let { all -> buildList { for (race in all) { add(race); if (race.offRoadSeconds > 10) break } } } }
            val races = tries.map { it.last() }
            println("RACER shortcuts ${if (side == 1) "on the right" else "on the left"}: ${races.size} races, ${races.map { it.offRoadSeconds }} s off the road, hits ${races.map { race -> race.hits.map { it.kind } }}")
            assertTrue(races.count { it.offRoadSeconds > 10 } >= if (side == 1) 12 else 9)
            for (race in tries.flatten()) {
                assertEquals(emptyList(), race.errors)
                assertEquals(0, race.corrected)
            }
        }
    }

    @Test
    fun `nobody gets into a shortcut without steering, but ends at the wall`() {
        for ((road, shortcut) in onTheRight) {
            val race = race(road, shortcut, steersIn = false)
            assertEquals(0.0, race.offRoadSeconds, "from ${shortcut.from}")
            assertTrue(race.hits.any { it.kind == HitKind.RAIL })
            assertEquals(0, race.corrected)
        }
    }

    @Test
    fun `a tree costs health once, however often a phone tells it, and one far away does nothing`() {
        val (road, shortcut) = onTheRight.first { (road, shortcut) -> woodsBeside(road, shortcut).isNotEmpty() && race(road, shortcut, ObstacleKind.TREE).hits.any { it.kind == HitKind.TREE } }
        val once = race(road, shortcut, ObstacleKind.TREE)
        val often = race(road, shortcut, ObstacleKind.TREE, tells = 5)
        assertEquals(1, once.hits.count { it.kind == HitKind.TREE && it.id == once.hits.first { hit -> hit.kind == HitKind.TREE }.id })
        assertEquals(once.hits.count { it.kind == HitKind.TREE }, often.hits.count { it.kind == HitKind.TREE })
        assertEquals(once.driver.health, often.driver.health)
        assertTrue(once.driver.health < carOf(once.driver.model).health)
        val far = woodsBeside(road, shortcut).last().obstacles.first().id
        assertEquals(0, race(road, shortcut, liesAbout = far).hits.count { it.id == far })
        assertEquals(0, race(road, shortcut, liesAbout = -5).hits.count { it.id == -5 })
    }
}
