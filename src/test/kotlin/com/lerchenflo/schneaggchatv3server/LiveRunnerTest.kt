package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.engine.BotIds
import com.lerchenflo.schneaggchatv3server.games.live.runner.Contact
import com.lerchenflo.schneaggchatv3server.games.live.runner.ContactKind
import com.lerchenflo.schneaggchatv3server.games.live.runner.JUMP_HEIGHT
import com.lerchenflo.schneaggchatv3server.games.live.runner.LANES
import com.lerchenflo.schneaggchatv3server.games.live.runner.MoveKind
import com.lerchenflo.schneaggchatv3server.games.live.runner.ObjectKind
import com.lerchenflo.schneaggchatv3server.games.live.runner.PLATFORM_HEIGHT
import com.lerchenflo.schneaggchatv3server.games.live.runner.RunnerBody
import com.lerchenflo.schneaggchatv3server.games.live.runner.RunnerBot
import com.lerchenflo.schneaggchatv3server.games.live.runner.RunnerLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.runner.RunnerObject
import com.lerchenflo.schneaggchatv3server.games.live.runner.RunnerPace
import com.lerchenflo.schneaggchatv3server.games.live.runner.RunnerSpeed
import com.lerchenflo.schneaggchatv3server.games.live.runner.RunnerTrack
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The runner game over the game socket (docs/live-runner-frames.md), its track and its physics. */
class LiveRunnerTest {

    private val world: LiveWorld = LiveWorld(RunnerLiveDefinition().apply { now = { world.time } })
    private val anna = world.player("anna")
    private val ben = world.player("ben")
    private val cleo = world.player("cleo")
    private val watcher = world.player("watcher")
    private lateinit var lobbyId: String

    private fun startMatch(vararg players: LivePlayer = arrayOf(anna, ben, cleo), settings: String = "{}") {
        lobbyId = world.lobby("RUNNER_LIVE", *players)
        anna.send("""{"type":"setSettings","settings":$settings}""")
        watcher.send("""{"type":"joinLobby","lobbyId":"$lobbyId","asSpectator":true}""")
        world.start(*players)
        world.pass(3_000)
    }

    private fun LivePlayer.move(number: Int, lane: Int, kind: String = "LANE", epoch: Int = 0, at: Long = world.time) =
        game("""{"t":"move","number":$number,"epoch":$epoch,"at":$at,"kind":"$kind","lane":$lane}""")

    private fun LivePlayer.hit(id: Int, epoch: Int = 0) = game("""{"t":"hit","epoch":$epoch,"at":${world.time},"id":$id}""")
    private fun LivePlayer.push(side: String) = game("""{"t":"push","side":"$side","at":${world.time}}""")

    private val objects: List<JsonNode> get() = watcher.games("start").single().get("objects").toList() + watcher.games("track").flatMap { it.get("objects").toList() }
    private fun JsonNode.text(name: String) = get(name).stringValue()
    private fun JsonNode.number(name: String) = get(name).intValue()
    private val end: JsonNode get() = watcher.games("matchEnd").single()
    private fun places() = end.get("standings").toList().associate { it.text("userId") to it.number("place") }

    /** Runs on until the pack is at an object like that in a lane next to [lane], and tells its id. */
    private fun reach(lane: Int, kinds: Set<String>): Int {
        val pace = RunnerPace(RunnerSpeed.NORMAL)
        val startsAt = watcher.games("start").single().get("startsAt").longValue()
        repeat(3_000) {
            val distance = pace.distanceAt(world.time - startsAt)
            objects.find { it.text("kind") in kinds && abs(it.number("lane") - lane) <= 1 && it.get("at").doubleValue() in distance..distance + 5 }?.let { return it.number("id") }
            world.pass(100)
        }
        error("No such object")
    }

    // ── Physics ──

    private fun thing(kind: ObjectKind, lane: Int, at: Double, length: Double? = null) = RunnerObject(at.toInt(), kind, lane, at, length)

    /** Runs over [things] with the [moves] at their time. */
    private fun contacts(vararg things: RunnerObject, until: Long = 10_000, moves: Map<Long, (RunnerBody) -> Unit> = emptyMap(), body: RunnerBody = RunnerBody(2, RunnerPace(RunnerSpeed.EASY))): List<Contact> {
        val found = mutableListOf<Contact>()
        moves.toSortedMap().forEach { (at, move) ->
            found += body.advance(at, things.toList())
            move(body)
        }
        return found + body.advance(until, things.toList())
    }

    @Test
    fun `the pack gets faster up to the top speed`() {
        for (speed in RunnerSpeed.entries) {
            val pace = RunnerPace(speed)
            assertEquals(0.0, pace.distanceAt(-500))
            for (millis in 0L..400_000L step 1_700) assertEquals(millis / 1000.0, pace.secondsAt(pace.distanceAt(millis)), 1e-6)
            assertEquals(speed.start, pace.speedAt(0.0), 1e-9)
            assertEquals(speed.top, pace.speedAt(20_000.0), 1e-9)
        }
    }

    @Test
    fun `a jump, a duck and a change of the lane`() {
        val body = RunnerBody(2, RunnerPace(RunnerSpeed.EASY))
        body.jump(1_000)
        assertEquals(JUMP_HEIGHT, body.heightAt(1_350), 1e-6)
        body.advance(1_750, emptyList())
        assertEquals(0.0, body.heightAt(1_750))
        body.changeLane(2_000, 3)
        assertEquals(listOf(2, 3), listOf(body.laneAt(2_050), body.laneAt(2_120)))
        body.jump(2_200)
        body.advance(2_500, emptyList())
        body.duck(2_500)
        body.advance(2_650, emptyList())
        assertTrue(!body.isInAir() && body.isDucking(2_700), "down fast, then ducked")
    }

    @Test
    fun `what gets past which obstacle`() {
        // 30 m are reached after 3.24 s
        assertEquals(listOf(ContactKind.CRASH), contacts(thing(ObjectKind.LOW, 2, 30.0, 1.0)).map { it.kind })
        assertTrue(contacts(thing(ObjectKind.LOW, 2, 30.0, 1.0), moves = mapOf(3_000L to { it.jump(3_000) })).isEmpty())
        assertTrue(contacts(thing(ObjectKind.HIGH, 2, 30.0, 1.0), moves = mapOf(3_000L to { it.duck(3_000) })).isEmpty())
        assertEquals(1, contacts(thing(ObjectKind.HIGH, 2, 30.0, 1.0), moves = mapOf(3_000L to { it.jump(3_000) })).size)
        assertEquals(1, contacts(thing(ObjectKind.BLOCK, 2, 30.0, 1.0), moves = mapOf(3_000L to { it.jump(3_000) })).size)
        assertTrue(contacts(thing(ObjectKind.BLOCK, 2, 30.0, 1.0), moves = mapOf(2_850L to { it.jump(2_850, isHigh = true) })).isEmpty())
        assertTrue(contacts(thing(ObjectKind.BLOCK, 2, 30.0, 1.0), moves = mapOf(3_000L to { it.changeLane(3_000, 1) })).isEmpty())
        assertEquals(listOf(ContactKind.SLIP), contacts(thing(ObjectKind.SLIME, 2, 30.0, 1.5)).map { it.kind })
        assertTrue(contacts(thing(ObjectKind.SLIME, 2, 30.0, 1.5), moves = mapOf(3_000L to { it.jump(3_000) })).isEmpty())
    }

    @Test
    fun `up a ramp, over the platform and down again`() {
        val body = RunnerBody(2, RunnerPace(RunnerSpeed.EASY))
        val things = arrayOf(thing(ObjectKind.RAMP, 2, 20.0, 8.0), thing(ObjectKind.PLATFORM, 2, 28.0, 20.0))
        assertTrue(contacts(*things, until = 4_000, body = body).isEmpty())
        assertEquals(PLATFORM_HEIGHT, body.heightAt(4_000))
        assertTrue(contacts(*things, until = 7_000, body = body).isEmpty())
        assertEquals(0.0, body.heightAt(7_000))
    }

    @Test
    fun `the front of a platform is a crash, its side only a bump`() {
        val platform = thing(ObjectKind.PLATFORM, 2, 28.0, 40.0)
        val front = RunnerBody(2, RunnerPace(RunnerSpeed.EASY))
        assertEquals(listOf(ContactKind.CRASH), contacts(platform, until = 5_000, body = front).map { it.kind })
        assertEquals(PLATFORM_HEIGHT, front.heightAt(5_000), "ends on top")
        val side = RunnerBody(3, RunnerPace(RunnerSpeed.EASY))
        assertEquals(listOf(ContactKind.BUMP), contacts(platform, until = 5_000, moves = mapOf(4_000L to { it.changeLane(4_000, 2) }), body = side).map { it.kind })
        assertEquals(listOf(3, 3), listOf(side.lane, side.laneAt(5_000)))
        assertEquals(0.0, side.heightAt(5_000))
        assertEquals(listOf(ContactKind.BUMP), side.apply { changeLane(5_000, 2) }.advance(5_500, listOf(platform)).map { it.kind }, "every time")
    }

    @Test
    fun `against a platform on the way through its lane it goes back to where the runner came from`() {
        val platform = thing(ObjectKind.PLATFORM, 2, 28.0, 40.0)
        val body = RunnerBody(3, RunnerPace(RunnerSpeed.EASY))
        body.advance(4_000, listOf(platform))
        body.changeLane(4_000, 2)
        body.advance(4_050, listOf(platform))
        body.changeLane(4_050, 1)
        assertEquals(listOf(ContactKind.BUMP), body.advance(5_000, listOf(platform)).map { it.kind })
        assertEquals(listOf(3, 3), listOf(body.lane, body.laneAt(5_000)))
    }

    @Test
    fun `a stumble costs five meters for a while, more of them nine at most`() {
        val body = RunnerBody(2, RunnerPace(RunnerSpeed.EASY))
        body.stumble(1_000)
        assertEquals(listOf(0.0, 5.0, 0.0), listOf(1_000L, 1_500L, 5_000L).map { body.lagAt(it) })
        body.stumble(1_500)
        assertEquals(9.0, body.lagAt(2_000), 1e-9)
        assertEquals(listOf(1_000L, 1_500L), body.stumbles)
        body.stumble(6_000)
        assertEquals(listOf(6_000L), body.stumbles)
    }

    // ── Track ──

    /** Runs without a mistake; pushed right after a row now and then. Tells what went wrong. */
    private fun crashesOnTrack(seed: Int, speed: RunnerSpeed, seconds: Int): List<String> {
        val random = Random(seed)
        val pace = RunnerPace(speed)
        val track = RunnerTrack(speed, hasItems = true, random)
        val body = RunnerBody(seed % LANES, pace)
        val bot = RunnerBot(pace, random, mistakeChance = 0.0)
        for (now in 0L..seconds * 1000L step 50) {
            while (track.until < pace.distanceAt(now + 12_000)) track.build()
            track.forgetBefore(pace.distanceAt(now) - 40)
            val distance = body.distanceAt(now)
            val near = track.objects.filter { it.at + (it.length ?: 0.0) > distance - 40 && it.at < distance + 75 }
            val contact = body.advance(now, near).find { it.kind != ContactKind.PICKUP }
            if (contact != null) return listOf("seed $seed $speed at $now: ${contact.kind} ${contact.what}")
            bot.decide(now, body, near)?.let {
                when (it.kind) {
                    MoveKind.LANE -> body.changeLane(now, it.lane)
                    MoveKind.JUMP -> body.jump(now)
                    MoveKind.DUCK -> body.duck(now)
                }
            }
        }
        return emptyList()
    }

    @Test
    fun `there is always a way through`() {
        val crashes = (1..2_100).toList().parallelStream().flatMap { seed ->
            // To the top speed and beyond with some of them
            crashesOnTrack(seed, RunnerSpeed.entries[seed % 3], seconds = if (seed % 7 < 3) 200 else 60).stream()
        }.toList()
        assertTrue(crashes.isEmpty(), "${crashes.size} tracks: ${crashes.take(5)}")
    }

    @Test
    fun `every row leaves an open lane that can be reached from each other lane`() {
        for (seed in 1..300) {
            val speed = RunnerSpeed.entries[seed % 3]
            val pace = RunnerPace(speed)
            val track = RunnerTrack(speed, hasItems = false, Random(seed))
            while (track.until < pace.distanceAt(240_000)) track.build()
            val solid = track.objects.filter { it.kind != ObjectKind.COIN }
            assertTrue(solid.first().at >= RunnerTrack.START_FREE)
            val platforms = solid.filter { it.kind == ObjectKind.PLATFORM }
            val rows = solid.filter { it.kind != ObjectKind.PLATFORM || solid.none { ramp -> ramp.kind == ObjectKind.RAMP && ramp.lane == it.lane && abs(ramp.at + 8 - it.at) < 0.1 } }.groupBy { it.at }
            for ((at, row) in rows) {
                val walls = platforms.filter { it.at < at - 0.1 && it.at + it.length!! + pace.speedAt(at) * 1.2 > at }.map { it.lane }.toSet()
                val shut = row.filter { it.kind == ObjectKind.BLOCK || it.kind == ObjectKind.PLATFORM }.map { it.lane }.toSet()
                assertTrue(row.none { it.lane in walls }, "seed $seed at $at: nothing on a platform or right behind it")
                (0 until LANES).filter { it in shut }.forEach { lane ->
                    val isReachable = listOf(-1, 1).any { side -> generateSequence(lane + side) { it + side }.takeWhile { it in 0 until LANES && it !in walls }.any { it !in shut } }
                    assertTrue(isReachable, "seed $seed at $at: no way out of lane $lane")
                }
            }
        }
    }

    // ── Match ──

    @Test
    fun `everybody gets the same track in time`() {
        startMatch()
        val start = anna.games("start").single()
        assertEquals(start, watcher.games("start").single())
        assertTrue(start.get("endsAt").isNull)
        assertEquals(3, start.get("runners").toList().map { it.number("lane") }.toSet().size)
        world.pass(5_000)
        val pieces = watcher.games("track")
        assertTrue(pieces.isNotEmpty())
        pieces.zipWithNext().forEach { (one, next) -> assertEquals(one.get("to"), next.get("from")) }
        assertEquals(objects.size, objects.map { it.number("id") }.toSet().size)
    }

    @Test
    fun `moves go to the others, impossible ones back`() {
        startMatch()
        world.pass(1_000)
        assertNull(anna.move(1, lane = 1))
        assertEquals(listOf(anna.hex, "LANE"), ben.games("moved").single().let { listOf(it.text("userId"), it.text("kind")) })
        assertTrue(anna.games("moved").isEmpty())
        assertEquals("BAD_MOVE", anna.move(2, lane = 3))
        assertEquals("BAD_MOVE", anna.move(1, lane = 2), "a number counts once")
        assertEquals("BAD_MOVE", anna.move(2, lane = 2, at = world.time - 501))
        assertEquals("BAD_MESSAGE", anna.move(2, lane = 2, kind = "FLY"))
        assertEquals("NOT_PLAYER", watcher.move(1, lane = 1))
        assertEquals(1, anna.games("moveRefused").last().number("lane"))
        assertNull(anna.move(2, lane = 1, kind = "JUMP"))
    }

    @Test
    fun `three crashes are out, two seconds of protection after each`() {
        startMatch(settings = """{"items":false}""")
        val kinds = setOf("BLOCK", "LOW", "HIGH")
        repeat(3) { round ->
            val id = reach(lane = 2, kinds)
            anna.hit(id)
            anna.hit(id)
            assertEquals(2 - round, watcher.games("hit").last().number("lives"))
            world.pass(2_100)
        }
        assertEquals(3, watcher.games("hit").count { it.text("userId") == anna.hex })
        assertTrue(watcher.games("hit").last().get("isOut").booleanValue())
        assertEquals("OUT", anna.move(1, lane = 2))
        ben.send("""{"type":"leaveLobby"}""")
        world.pass(31_000)
        assertEquals(mapOf(cleo.hex to 1, ben.hex to 2, anna.hex to 3), places())
    }

    @Test
    fun `a crash with something that is not there counts nothing`() {
        startMatch()
        anna.hit(999_999)
        anna.hit(objects.first { it.text("kind") == "COIN" }.number("id"))
        anna.hit(objects.last { it.text("kind") != "COIN" }.number("id"))
        assertTrue(watcher.games("hit").isEmpty())
    }

    @Test
    fun `a push moves the neighbor, over the edge it costs a life`() {
        startMatch()
        // anna 2, ben 1, cleo 3
        assertNull(anna.push("LEFT"))
        val push = watcher.games("push").single()
        assertEquals(listOf(ben.hex, "0", "1"), listOf(push.text("toId"), push.get("toLane").toString(), push.get("epoch").toString()))
        assertEquals("BAD_PUSH", anna.push("LEFT"))
        assertNull(ben.move(1, lane = 1))
        assertEquals(listOf(0, 1), ben.games("moveRefused").single().let { listOf(it.number("lane"), it.number("epoch")) })
        // Until ben has caught up
        world.pass(3_500)
        anna.move(1, lane = 1)
        anna.push("LEFT")
        val second = watcher.games("push").last()
        assertTrue(second.get("isHit").booleanValue())
        assertEquals(1, second.number("epoch"), "not moved")
        assertEquals(2, watcher.games("hit").single().number("lives"))
        world.pass(1_500)
        anna.push("LEFT")
        assertTrue(watcher.games("push").last().get("toId").isNull, "ben is protected")
    }

    @Test
    fun `a slip against a platform on the way through its lane ends where the runner came from`() {
        startMatch()
        val pace = RunnerPace(RunnerSpeed.NORMAL)
        val startsAt = watcher.games("start").single().get("startsAt").longValue()
        fun beside() = objects.find {
            it.text("kind") == "PLATFORM" && it.number("lane") in 1..3 && pace.distanceAt(world.time - startsAt) - it.get("at").doubleValue() in 1.0..8.0
        }
        repeat(1_500) { if (beside() == null) world.pass(100) }
        val platform = checkNotNull(beside())
        val lane = platform.number("lane")
        var number = 0
        // The server does not judge the way there, a phone would have to run around the obstacles
        while (anna.games("snapshot").isEmpty()) { anna.disconnect(); anna.connect() }
        var own = anna.games("snapshot").last().get("runners").toList().single { it.text("userId") == anna.hex }.number("lane")
        while (own != lane + 1) {
            own += if (own < lane + 1) 1 else -1
            assertNull(anna.move(++number, own))
        }
        world.time += 200
        assertNull(anna.move(++number, lane))
        world.time += 50
        assertNull(anna.move(++number, lane - 1))
        world.time += 50
        assertNull(anna.game("""{"t":"slip","epoch":0,"at":${world.time},"id":${platform.number("id")}}"""))
        assertEquals(lane + 1, watcher.games("slipped").single().number("lane"))
        assertNull(anna.move(++number, lane), "the server counts on from there")
    }

    @Test
    fun `coins and points`() {
        startMatch(settings = """{"mode":"POINTS","seconds":"90"}""")
        val start = watcher.games("start").single()
        assertEquals(90_000, start.get("endsAt").longValue() - start.get("startsAt").longValue())
        val coins = objects.filter { it.text("kind") == "COIN" }.take(3)
        val pace = RunnerPace(RunnerSpeed.NORMAL)
        while (pace.distanceAt(world.time - start.get("startsAt").longValue()) < coins.last().get("at").doubleValue()) world.pass(100)
        val near = coins.joinToString { it.get("id").toString() }
        anna.game("""{"t":"coins","ids":[$near,$near,999999]}""")
        world.pass(500)
        val collected = watcher.games("collected").single()
        assertEquals(listOf(3, 30), listOf(collected.number("coins"), collected.number("points")))
        ben.push("RIGHT")
        assertEquals(3, watcher.games("push").single().number("toLane"))
        val id = reach(lane = 3, setOf("BLOCK", "LOW", "HIGH"))
        anna.hit(id, epoch = 1)
        assertEquals(0, watcher.games("hit").last { it.text("userId") == anna.hex }.number("points"), "never below 0")
        repeat(100) { if (watcher.games("matchEnd").isEmpty()) world.pass(1_000) }
        assertEquals(1, places()[ben.hex])
        assertTrue(watcher.games("hit").none { it.get("isOut").booleanValue() })
    }

    @Test
    fun `who comes back gets everything, who does not is out after half a minute`() {
        startMatch()
        anna.move(1, lane = 1)
        world.pass(200)
        anna.disconnect()
        world.pass(5_000)
        anna.connect()
        val snapshot = anna.games("snapshot").last()
        val own = snapshot.get("runners").toList().first { it.text("userId") == anna.hex }
        assertEquals(listOf(1, 1), listOf(own.number("lane"), own.get("lastMove").number("number")))
        assertTrue(snapshot.get("objects").toList().isNotEmpty())
        anna.disconnect()
        repeat(35) { if (watcher.games("matchEnd").isEmpty()) world.pass(1_000) }
        assertTrue(watcher.games("hit").last { it.text("userId") == anna.hex }.get("isOut").booleanValue())
    }

    @Test
    fun `computer players run, push and lose some time`() {
        startMatch(anna, settings = """{"botCount":"4","mode":"POINTS","seconds":"180"}""")
        val bots = (1..4).map { BotIds.of(it).toHexString() }.toSet()
        repeat(182) { if (watcher.games("matchEnd").isEmpty()) world.pass(1_000) }
        val standings = end.get("standings").toList()
        assertTrue(standings.filter { it.text("userId") in bots }.all { it.number("coins") > 0 && it.number("metres") > 200 }, "$standings")
        assertEquals(setOf("LANE", "JUMP", "DUCK"), watcher.games("moved").map { it.text("kind") }.toSet())
        assertTrue(watcher.games("push").any { !it.get("toId").isNull })
        assertTrue(watcher.games("took").isNotEmpty())
        assertTrue(watcher.games("hit").any { it.text("userId") in bots })
    }

    @Test
    fun `joining a running match only with points`() {
        startMatch(anna, ben)
        assertTrue(watcher.lobby.get("canJoin").isEmpty)
    }

    @Test
    fun `with points a viewer gets a free seat`() {
        startMatch(anna, ben, settings = """{"mode":"POINTS"}""")
        world.pass(1_000)
        assertTrue(watcher.hex in watcher.lobby.get("canJoin").toList().map { it.stringValue() })
        assertNull(watcher.send("""{"type":"joinMatch","join":true}"""))
        world.pass(200)
        val runners = watcher.games("snapshot").last().get("runners").toList()
        assertEquals(3, runners.size)
        assertEquals(listOf(watcher.hex, "0", "2"), runners.last().let { listOf(it.text("userId"), it.get("points").toString(), it.get("lane").toString()) })
        assertNull(watcher.move(1, lane = 3, epoch = 1))
    }
}
