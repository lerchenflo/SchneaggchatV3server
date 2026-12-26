package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.maze.MazeDirection
import com.lerchenflo.schneaggchatv3server.games.live.salt.SaltFrame
import com.lerchenflo.schneaggchatv3server.games.live.salt.SaltLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.salt.SaltMap
import com.lerchenflo.schneaggchatv3server.games.live.salt.SaltMeeting
import com.lerchenflo.schneaggchatv3server.games.live.salt.SaltSight
import com.lerchenflo.schneaggchatv3server.games.live.salt.SaltWays
import com.lerchenflo.schneaggchatv3server.games.live.walk.Spot
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** "Salz!" over the game socket (docs/live-salt-frames.md). */
class LiveSaltTest {

    private val definition = SaltLiveDefinition()
    private val world = LiveWorld(definition).also { world -> definition.now = { world.time } }
    private val everybody = List(10) { world.player("player$it") }
    private val watcher = world.player("watcher")
    private var players = emptyList<LivePlayer>()

    private fun JsonNode.int(name: String): Int? = get(name).takeUnless { it.isNull }?.intValue()
    private fun JsonNode.text(name: String): String? = get(name).takeUnless { it.isNull }?.stringValue()
    private fun JsonNode.ints(name: String): Set<Int> = get(name).toList().map { it.intValue() }.toSet()
    private val LivePlayer.start: JsonNode get() = games("start").last()
    private val LivePlayer.number: Int get() = watcher.start.get("players").toList().first { it.text("userId") == hex }.int("id")!!
    private val LivePlayer.isImpostor: Boolean get() = start.get("isImpostor").booleanValue()
    private val LivePlayer.stations: List<Int> get() = start.get("tasks").toList().map { it.int("station")!! }
    private val impostor: LivePlayer get() = players.first { it.isImpostor }
    private val snails: List<LivePlayer> get() = players.filterNot { it.isImpostor }
    private val matchEnd: JsonNode get() = watcher.games("matchEnd").single()

    private fun LivePlayer.act(t: String, more: String = "") = game("""{"t":"$t"$more}""")
    private fun LivePlayer.move(to: Spot, put: Int = games("put").last().int("number")!!) = act("move", ""","x":${to.x},"y":${to.y},"put":$put""")
    private fun LivePlayer.salt(victim: LivePlayer) = act("salt", ""","id":${victim.number}""")
    private fun LivePlayer.vote(target: LivePlayer?) = act("vote", ""","id":${target?.number}""")
    private fun LivePlayer.say(text: String) = act("say", ""","text":"$text"""")

    private fun startMatch(count: Int = 5, settings: String = """"meetingSeconds":"30"""") {
        players = everybody.take(count)
        val lobbyId = world.lobby("SALT_LIVE", *players.toTypedArray())
        assertNull(players.first().send("""{"type":"setSettings","settings":{$settings}}"""))
        watcher.send("""{"type":"joinLobby","lobbyId":"$lobbyId","asSpectator":true}""")
        world.start(*players.toTypedArray())
        world.pass(4_000)
    }

    @Test
    fun `ends without a winner when nobody does anything for ten minutes`() {
        startMatch()
        world.pass(9 * 60_000L)
        val from = spotOf(players[0])
        world.pass(50_000)
        assertEquals("RUNNING", watcher.phase)
        assertNull(players[0].move(stepTo(from, SaltMap.spotOf(MazeDirection.entries.firstNotNullOf { neighbour(tileOf(players[0]), it) }))))
        world.pass(9 * 60_000L + 50_000)
        assertEquals("RUNNING", watcher.phase, "one step keeps it alive")
        assertNull(players[1].move(spotOf(players[1])), "the same place again is no step")
        world.pass(20_000)
        assertEquals("LOBBY", watcher.phase)
        assertEquals("MATCH_ABORTED", watcher.last("error").text("code"))
        assertTrue(watcher.games("matchEnd").isEmpty())
    }

    private fun neighbour(tile: Int, direction: MazeDirection): Int? = (tile + direction.row * SaltMap.COLUMNS + direction.column).takeUnless(SaltMap::isWall)
    private fun JsonNode.spot() = Spot(get("x").doubleValue(), get("y").doubleValue())
    private fun JsonNode.long(name: String): Long = get(name).longValue()

    /** Where everybody is, as spectators see it. */
    private fun placesNow(): Map<Int, Spot> {
        val places = watcher.start.get("players").toList().associate { it.int("id")!! to it.spot() }.toMutableMap()
        for (frame in watcher.all("game").map { it.get("payload") }) when (frame.text("t")) {
            "back" -> frame.get("players").toList().forEach { places[it.int("id")!!] = it.spot() }
            "positions" -> frame.get("snails").toList().forEach { places[it.int("id")!!] = it.spot() }
        }
        return places
    }

    private fun spotOf(player: LivePlayer): Spot = placesNow().getValue(player.number)
    private fun tileOf(player: LivePlayer): Int = SaltMap.tileOf(spotOf(player))

    /** What an app walks in 100 ms, straight to [target]. */
    private fun stepTo(from: Spot, target: Spot): Spot {
        val part = (100 / 210.0 / SaltWays.distance(from, target)).coerceAtMost(1.0)
        return if (from == target) from else Spot(from.x + (target.x - from.x) * part, from.y + (target.y - from.y) * part)
    }

    private fun distances(target: Int): Map<Int, Int> {
        val found = hashMapOf(target to 0)
        val waiting = ArrayDeque(listOf(target))
        while (waiting.isNotEmpty()) {
            val tile = waiting.removeFirst()
            MazeDirection.entries.mapNotNull { neighbour(tile, it) }.filter { it !in found }.forEach { found[it] = found.getValue(tile) + 1; waiting += it }
        }
        return found
    }

    /** All at once, each to the middle of an own target, from tile to tile. */
    private fun walkTo(vararg ways: Pair<LivePlayer, Int>) {
        class Walk(val distances: Map<Int, Int>, var spot: Spot, var next: Int)
        val places = placesNow()
        val open = ways.associate { (player, target) ->
            val spot = places.getValue(player.number)
            player to Walk(distances(target), spot, SaltMap.tileOf(spot))
        }.toMutableMap()
        repeat(400) {
            for ((player, walk) in open.toMap()) {
                if (walk.spot == SaltMap.spotOf(walk.next)) {
                    if (walk.distances.getValue(walk.next) == 0) {
                        open -= player
                        continue
                    }
                    walk.next = MazeDirection.entries.mapNotNull { neighbour(walk.next, it) }.minBy(walk.distances::getValue)
                }
                walk.spot = stepTo(walk.spot, SaltMap.spotOf(walk.next))
                assertNull(player.move(walk.spot))
            }
            if (open.isEmpty()) return world.pass(500)
            world.pass(100)
        }
        error("never arrived")
    }

    private fun station(number: Int) = SaltMap.STATIONS.getValue(number)

    private fun LivePlayer.doTask(station: Int) {
        walkTo(this to station(station))
        assertNull(act("taskStart", ""","station":$station"""))
        world.pass(4_000)
        assertNull(act("taskDone", ""","station":$station"""))
    }

    /** The impostor goes to where [victim] is and salts as soon as possible. */
    private fun saltNow(victim: LivePlayer, by: LivePlayer = impostor) {
        walkTo(by to tileOf(victim))
        repeat(300) { if (by.salt(victim) == null) return else world.pass(100) }
        error("never salted")
    }

    private fun allVote(target: LivePlayer?, voters: List<LivePlayer>) {
        voters.forEach { assertNull(it.vote(target)) }
        world.pass(100)
    }

    // ── The farm ──

    @Test
    fun `the farm - everything can be reached, no dead ends, two doors for every room`() {
        assertEquals(List(27) { 27 }, SaltMap.LAYOUT.map { it.length })
        assertEquals((1..8).toSet(), SaltMap.STATIONS.keys)
        assertTrue(SaltMap.STARTS.size >= 10)
        val floor = (0 until 27 * 27).filterNot(SaltMap::isWall)
        assertEquals(floor.toSet(), distances(SaltMap.BELL).keys)
        assertTrue(floor.all { tile -> MazeDirection.entries.count { neighbour(tile, it) != null } >= 2 })
        // Closing one door of a room never locks it: from the station the bell can still be reached
        val doors = floor.filter { tile -> listOf(MazeDirection.UP to MazeDirection.DOWN, MazeDirection.LEFT to MazeDirection.RIGHT).any { (a, b) -> neighbour(tile, a) == null && neighbour(tile, b) == null } }
        for (door in doors) for (station in SaltMap.STATIONS.values - door) {
            val reached = hashSetOf(station)
            val waiting = ArrayDeque(reached)
            while (waiting.isNotEmpty()) waiting.removeFirst().let { tile -> MazeDirection.entries.mapNotNull { neighbour(tile, it) }.filter { it != door && reached.add(it) }.forEach(waiting::add) }
            assertTrue(SaltMap.BELL in reached, "door $door, station $station")
        }
    }

    // ── Walking ──

    @Test
    fun `in any direction and around corners, but not into a wall`() {
        assertEquals(listOf(Spot(2.2, 10.6)), SaltWays.between(Spot(1.0, 9.0), Spot(2.2, 10.6)))
        assertEquals(listOf(Spot(7.2, 9.0)), SaltWays.between(Spot(5.0, 9.0), Spot(7.2, 9.0)))
        assertEquals(listOf(Spot(5.0, 9.0), Spot(5.0, 11.0)), SaltWays.between(Spot(2.0, 9.0), Spot(5.0, 11.0)), "around the corner of a block")
        // With 0.35 around the middle, as close to a corner as the app gets
        assertEquals(listOf(Spot(2.26, 9.26)), SaltWays.between(Spot(2.0, 9.0), Spot(2.26, 9.26)))
        assertNull(SaltWays.between(Spot(2.0, 9.0), Spot(3.0, 10.0)), "into a block")
        assertNull(SaltWays.between(Spot(2.0, 9.0), Spot(2.0, 7.0)), "through the wall of a room")
        listOf(Spot(0.4, 9.0), Spot(-3.0, 9.0), Spot(40.0, 9.0), Spot(1e300, 9.0)).forEach { assertNull(SaltWays.between(Spot(2.0, 9.0), it), "$it") }
    }

    @Test
    fun `everybody gets a place, a refused way puts the snail back`() {
        startMatch()
        val snail = snails.first()
        val home = spotOf(snail)
        val put = snail.games("put").single()
        assertEquals(home to world.time, put.spot() to put.long("at"))
        assertTrue(watcher.games("put").isEmpty())

        val near = MazeDirection.entries.firstNotNullOf { neighbour(SaltMap.tileOf(home), it) }.let(SaltMap::spotOf)
        val between = Spot((home.x + near.x) / 2, (home.y + near.y) / 2)
        assertNull(snail.move(between))
        world.pass(200)
        assertEquals(between, spotOf(snail))
        assertNull(snail.move(Spot(1.0, 1.0)))
        val refused = snail.games("put").last()
        assertEquals(between, refused.spot())
        assertNull(snail.move(home, put = put.int("number")!!), "on the way before it was put back")
        world.pass(200)
        assertEquals(between, spotOf(snail))

        snail.connect()
        assertEquals(refused.int("number") to between, snail.games("put").last().let { it.int("number") to it.spot() })
        assertEquals("NOT_PLAYER", watcher.act("move", ""","x":5,"y":9,"put":1"""))
        assertEquals("BAD_MESSAGE", snail.act("move", ""","x":5,"put":1"""))
        assertEquals("BAD_MESSAGE", snail.act("walk", ""","direction":"UP""""))
    }

    // ── Start and roles ──

    @Test
    fun `only the impostors know who they are`() {
        startMatch(7, """"impostors":"2"""")
        val impostors = players.filter { it.isImpostor }
        assertEquals(2, impostors.size)
        assertEquals(impostors.map { setOf(it.number) }.reversed(), impostors.map { it.start.ints("partnerIds") })
        for (other in snails + watcher) {
            assertEquals(0, other.start.get("partnerIds").size())
            assertTrue(other.start.get("saltAt").isNull && other.start.get("sabotageAt").isNull)
        }
        assertTrue(!watcher.start.get("isImpostor").booleanValue() && watcher.start.get("tasks").isEmpty)
        assertEquals(setOf(4), players.map { it.stations.toSet().size }.toSet())
        assertEquals(5 * 4, watcher.start.int("total"), "those of the impostors don't count")
        assertEquals(7, watcher.start.get("players").toList().map { it.spot() }.toSet().size)
    }

    @Test
    fun `two impostors only from seven players`() {
        startMatch(6, """"impostors":"2"""")
        assertEquals(1, players.count { it.isImpostor })
    }

    // ── Tasks ──

    @Test
    fun `a task takes 4 s at its station`() {
        startMatch()
        val snail = snails.first()
        val station = snail.stations.first()
        assertEquals("TOO_FAR", snail.act("taskStart", ""","station":$station"""))
        assertEquals("BAD_TASK", snail.act("taskStart", ""","station":${(1..8).first { it !in snail.stations }}"""))
        walkTo(snail to station(station))
        assertEquals("BAD_TASK", snail.act("taskDone", ""","station":$station"""), "not started")
        assertNull(snail.act("taskStart", ""","station":$station"""))
        assertEquals(station, watcher.games("busy").last().int("station"))
        world.pass(3_000)
        assertEquals("NOT_READY", snail.act("taskDone", ""","station":$station"""))
        walkTo(snail to MazeDirection.entries.firstNotNullOf { neighbour(station(station), it) })
        assertNull(watcher.games("busy").last().int("station"), "walking away stops it")
        assertEquals("BAD_TASK", snail.act("taskDone", ""","station":$station"""))
        snail.doTask(station)
        assertEquals(listOf(station), snail.games("taskDone").map { it.int("station") })
        assertEquals(1 to 16, snail.games("progress").last().let { it.int("done") to it.int("total") })
        assertEquals("BAD_TASK", snail.act("taskStart", ""","station":$station"""), "only once")
    }

    @Test
    fun `the tasks of an impostor look the same and count for nothing`() {
        startMatch()
        val station = impostor.stations.first()
        impostor.doTask(station)
        assertEquals(1, impostor.games("taskDone").size)
        assertTrue(watcher.games("progress").isEmpty())
        assertEquals(listOf(station, null), watcher.games("busy").map { it.int("station") })
    }

    @Test
    fun `all tasks done - the snails win, ghosts help`() {
        startMatch(4, """"tasks":"3"""")
        val ghost = snails.first()
        saltNow(ghost)
        for (snail in snails) snail.stations.forEach { snail.doTask(it) }
        world.pass(100)
        assertEquals("SNAILS" to "TASKS", matchEnd.text("winner") to matchEnd.text("reason"))
        assertEquals(snails.map { it.hex }.toSet(), matchEnd.get("winnerIds").toList().map { it.stringValue() }.toSet())
        val standings = matchEnd.get("standings").toList().associateBy { it.text("userId") }
        assertEquals(listOf(1, 3, 0), standings.getValue(ghost.hex).let { listOf(it.int("place"), it.int("tasks"), it.int("salted")) })
        assertEquals(listOf(4, 0, 1), standings.getValue(impostor.hex).let { listOf(it.int("place"), it.int("tasks"), it.int("salted")) })
        assertEquals(matchEnd, watcher.lobby.get("results"))
        assertEquals(0, world.runningTimers)
    }

    // ── Salt ──

    @Test
    fun `salting - first after 20 s, then every 25 s, and only somebody near`() {
        startMatch(6)
        val (first, second) = snails
        walkTo(impostor to tileOf(first))
        assertEquals("NOT_READY", impostor.salt(first), "too early")
        assertEquals("NOT_READY", first.salt(second), "no impostor")
        world.pass(20_000)
        walkTo(second to station(1))
        assertEquals("TOO_FAR", impostor.salt(second))
        assertEquals("TOO_FAR", impostor.act("salt", ""","id":99"""))
        assertEquals("TOO_FAR", impostor.salt(impostor))
        assertNull(impostor.salt(first))
        assertEquals(world.time + 25_000, impostor.games("saltAt").single().get("at").longValue())
        assertEquals("NOT_READY", impostor.salt(snails[2]))

        assertEquals(impostor.number, first.games("salted").single().int("byId"))
        assertEquals(1, impostor.games("salted").size)
        assertNull(watcher.games("salted").single().int("byId"), "spectators don't hear who it was")
        assertTrue(snails.drop(1).all { it.games("salted").isEmpty() })
        assertTrue(second.games("puddle").isEmpty(), "far away")
        val near = snails.drop(2).filter { it.games("puddle").isNotEmpty() }
        assertTrue(near.isNotEmpty() && near.all { first.number in it.games("gone").last().ints("ids") })
    }

    @Test
    fun `salted in the middle of a task - it stops`() {
        startMatch(5)
        val victim = snails.first()
        val station = victim.stations.first()
        walkTo(victim to station(station))
        assertNull(victim.act("taskStart", ""","station":$station"""))
        saltNow(victim)
        for (player in listOf(victim, watcher)) assertNull(player.games("busy").last { it.int("id") == victim.number }.int("station"))
        world.pass(4_000)
        assertEquals("BAD_TASK", victim.act("taskDone", ""","station":$station"""))
        victim.doTask(station)
        assertEquals(1, victim.games("taskDone").size, "a ghost can start again")
    }

    @Test
    fun `as many impostors as snails - the impostors win`() {
        startMatch(4)
        val (first, second) = snails
        saltNow(first)
        assertTrue(watcher.games("matchEnd").isEmpty())
        saltNow(second)
        world.pass(100)
        assertEquals("IMPOSTORS" to "SALTED", matchEnd.text("winner") to matchEnd.text("reason"))
        assertEquals(listOf(impostor.hex), matchEnd.get("impostorIds").toList().map { it.stringValue() })
    }

    @Test
    fun `sabotage - one for all impostors every 40 s, the dark takes the sight`() {
        startMatch(5)
        assertEquals("NOT_READY", impostor.act("sabotage", ""","kind":"DARK""""))
        world.pass(20_000)
        assertEquals("NOT_READY", snails.first().act("sabotage", ""","kind":"DARK""""))
        val snail = snails.first()
        walkTo(snail to SaltMap.BELL - 5)
        assertNull(impostor.act("sabotage", ""","kind":"DARK""""))
        assertEquals(world.time + 40_000, impostor.games("sabotage").single().get("nextAt").longValue())
        assertTrue((snails + watcher).all { it.games("sabotage").single().get("nextAt").isNull })
        assertEquals("NOT_READY", impostor.act("sabotage", ""","kind":"SAME""""))
        val before = snail.games("gone").size
        world.pass(100)
        assertTrue(snail.games("gone").size > before)
        val steps = snail.games("positions").size
        world.pass(12_000)
        assertTrue(snail.games("positions").size > steps, "they are back with the light")
    }

    // ── Vents ──

    private fun ventsOf(sign: Char): List<Int> = SaltMap.LAYOUT.joinToString("").let { map -> map.indices.filter { map[it] == sign } }
    private fun LivePlayer.ventOut(tile: Int) = act("ventOut", ""","tile":$tile""")

    @Test
    fun `eight vents in two groups, one in every room and none in a doorway`() {
        assertEquals(listOf(4, 4), listOf('V', 'W').map { ventsOf(it).size })
        for ((vent, group) in SaltMap.VENTS) {
            assertEquals(ventsOf(SaltMap.LAYOUT[vent / 27][vent % 27]), group)
            val isDoor = listOf(MazeDirection.UP to MazeDirection.DOWN, MazeDirection.LEFT to MazeDirection.RIGHT).any { (a, b) -> neighbour(vent, a) == null && neighbour(vent, b) == null }
            assertFalse(isDoor, "$vent")
        }
        startMatch(4, """"vents":false""")
        assertTrue(watcher.start.get("map").toList().none { row -> row.stringValue().any { it in "VW" } })
        assertTrue(impostor.start.get("ventAt").isNull)
        walkTo(impostor to ventsOf('V').first())
        assertEquals("NOT_READY", impostor.act("ventIn"), "switched off")
    }

    @Test
    fun `in at one vent and out of another one - only the lid tells it`() {
        startMatch(5)
        val (from, to) = ventsOf('V')
        val (near, far) = snails
        assertEquals(impostor.start.get("startsAt"), impostor.start.get("ventAt"))
        assertTrue((snails + watcher).all { it.start.get("ventAt").isNull })
        assertEquals("TOO_FAR", impostor.act("ventIn"))
        assertEquals("NOT_READY", impostor.ventOut(to), "not inside")
        walkTo(impostor to from, near to from - 2, far to to + 2)
        assertEquals("NOT_READY", near.act("ventIn"), "no impostor")
        assertNull(impostor.act("ventIn"))

        val inside = impostor.games("vent").single()
        assertEquals(from to world.time + 4_000, inside.int("tile") to inside.long("until"))
        assertEquals(listOf(from), near.games("lid").map { it.int("tile") })
        assertTrue(far.games("lid").isEmpty())
        for (viewer in listOf(near, watcher)) assertEquals(setOf(impostor.number), viewer.games("gone").last().ints("ids"))
        for (frame in listOf("""{"t":"ventIn"}""", """{"t":"salt","id":${near.number}}""", """{"t":"report"}""", """{"t":"bell"}""", """{"t":"sabotage","kind":"DARK"}""")) {
            assertEquals("NOT_READY", impostor.game(frame), frame)
        }
        assertEquals("BAD_VENT", impostor.ventOut(ventsOf('W').first()))
        assertEquals("BAD_VENT", impostor.ventOut(1))
        val puts = impostor.games("put").size
        assertNull(impostor.move(SaltMap.spotOf(from - 1)), "ignored")
        impostor.connect()
        assertEquals(from, impostor.games("snapshot").single().get("vent").int("tile"))
        watcher.connect()
        val seen = watcher.games("snapshot").last()
        assertTrue(seen.get("vent").isNull && seen.get("players").toList().single { it.int("id") == impostor.number }.get("x").isNull)
        assertEquals(puts, impostor.games("put").size)

        world.pass(1_000)
        assertNull(impostor.ventOut(to))
        assertEquals(SaltMap.spotOf(to) to world.time, impostor.games("put").last().let { it.spot() to it.long("at") })
        assertEquals(world.time + 15_000, impostor.games("ventAt").single().long("at"))
        assertEquals(listOf(to), far.games("lid").map { it.int("tile") })
        assertEquals(SaltMap.spotOf(to), far.games("positions").last().get("snails").toList().single { it.int("id") == impostor.number }.spot())
        assertEquals(1, near.games("lid").size, "too far away")
        assertTrue(watcher.games("trails").flatMap { it.get("pieces").toList() }.none { it.int("id") == impostor.number && it.int("to") == to }, "no slime to there")
        assertEquals("NOT_READY", impostor.act("ventIn"), "the pause")
        world.pass(15_000)
        assertNull(impostor.act("ventIn"))
    }

    @Test
    fun `whoever does not choose comes out of a random other vent, a meeting ends it`() {
        startMatch(5)
        val group = ventsOf('W')
        walkTo(impostor to group[0], snails[0] to SaltMap.BELL)
        world.pass(15_000)
        assertNull(impostor.act("ventIn"))
        world.pass(4_200)
        assertTrue(impostor.games("ventAt").isEmpty(), "the choice may still be on the way")
        world.pass(100)
        assertTrue(tileOf(impostor) in group - group[0])
        world.pass(15_000)
        assertNull(impostor.act("ventIn"))
        assertNull(snails[0].act("bell"))
        assertEquals("WRONG_PHASE", impostor.ventOut(group[0]))
        impostor.connect()
        assertTrue(impostor.games("snapshot").last().get("vent").isNull)
        allVote(null, players)
        world.pass(5_000)
        val back = impostor.games("back").single()
        assertEquals(back.get("startsAt"), back.get("ventAt"))
        assertEquals(5, back.get("players").size(), "in sight of everybody again")
        assertTrue(snails[0].games("back").single().get("ventAt").isNull)
    }

    // ── Meetings ──

    @Test
    fun `the bell - who, when and how often`() {
        startMatch()
        val snail = snails.first()
        walkTo(snail to SaltMap.BELL)
        assertEquals("NOT_READY", snail.act("bell"), "not in the first 15 s")
        assertEquals("TOO_FAR", snails[1].act("report"))
        world.pass(15_000)
        assertEquals("TOO_FAR", snails[1].act("bell"))
        assertEquals("WRONG_PHASE", snail.say("hello"))
        assertNull(snail.act("bell"))
        val meeting = watcher.games("meeting").single()
        assertEquals(snail.number, meeting.int("byId"))
        assertTrue(meeting.get("puddleOfId").isNull)
        assertEquals(world.time + 30_000, meeting.get("endsAt").longValue())
        assertEquals("WRONG_PHASE", impostor.salt(snail))
        assertNull(snail.move(Spot(1.0, 9.0)), "nobody walks now, and that is no reason to complain")
        assertEquals(1, snail.games("put").size)
        assertEquals("NOT_PLAYER", watcher.say("hello"))

        assertNull(snail.say(" It was\\nplayer3! "))
        assertEquals("It was player3!", impostor.games("said").single().text("text"))
        assertEquals(listOf("BAD_TEXT", "BAD_TEXT"), listOf(" ", "x".repeat(121)).map { snail.say(it) })
        assertEquals("BAD_VOTE", snail.act("vote", ""","id":77"""))
        world.pass(30_400)
        val result = watcher.games("voteEnd").single()
        assertTrue(result.get("outId").isNull && result.get("wasImpostor").isNull && result.get("votes").isEmpty)
        assertEquals("WRONG_PHASE", snail.vote(null))
        world.pass(5_000)
        val back = snail.games("back").single()
        assertEquals(0, back.int("bellLeft"))
        assertEquals(world.time + 4_000, back.get("startsAt").longValue())
        assertEquals(5, back.get("players").size())
        assertEquals(back.long("startsAt"), snail.games("put").last().long("at"))
        assertEquals(back.get("startsAt").longValue() + 20_000, impostor.games("back").single().get("saltAt").longValue())
        assertTrue(back.get("saltAt").isNull)
        world.pass(20_000)
        walkTo(snail to SaltMap.BELL)
        assertEquals("NOT_READY", snail.act("bell"), "once per match")
    }

    @Test
    fun `a puddle is reported, the impostor voted out, the snails win`() {
        startMatch(5)
        val (victim, finder) = snails
        saltNow(victim)
        assertEquals("NOT_READY", victim.act("report"), "a ghost can't")
        walkTo(finder to tileOf(victim))
        assertNull(finder.act("report"))
        val meeting = finder.games("meeting").single()
        assertEquals(victim.number, meeting.int("puddleOfId"))
        assertEquals(setOf(victim.number), meeting.ints("outIds"))
        assertEquals("NOT_READY", victim.vote(impostor))
        assertEquals("NOT_READY", victim.say("it was them"))
        assertEquals("BAD_VOTE", finder.vote(victim))
        assertNull(finder.vote(impostor))
        assertEquals("NOT_READY", finder.vote(null), "only once")
        assertEquals(1, watcher.games("voted").size)
        allVote(impostor, snails.drop(2))
        assertTrue(watcher.games("voteEnd").isEmpty())
        allVote(finder, listOf(impostor))
        val result = watcher.games("voteEnd").single()
        assertEquals(impostor.number, result.int("outId"))
        assertTrue(result.get("wasImpostor").booleanValue())
        assertEquals(4, result.get("votes").size())
        world.pass(4_800)
        assertTrue(watcher.games("matchEnd").isEmpty(), "first the result")
        world.pass(200)
        assertEquals("SNAILS" to "VOTED", matchEnd.text("winner") to matchEnd.text("reason"))
        assertTrue(watcher.games("back").isEmpty())
    }

    @Test
    fun `somebody leaves during a meeting - everybody hears of it, votes for them are none`() {
        startMatch(7)
        val (ringer, leaver, other) = snails
        val stayers = players - leaver
        walkTo(ringer to SaltMap.BELL)
        world.pass(15_000)
        assertNull(ringer.act("bell"))
        allVote(leaver, listOf(ringer, impostor))
        allVote(impostor, listOf(other))
        leaver.send("""{"type":"leaveLobby"}""")
        world.pass(100)
        for (player in stayers + watcher) {
            val told = player.games("salted").single()
            assertEquals(leaver.number to null, told.int("id") to told.int("byId"), player.name)
        }
        assertEquals("BAD_VOTE", snails.last().vote(leaver))
        assertEquals("NOT_READY", ringer.vote(null), "the app lets nobody vote twice")
        other.disconnect()
        other.connect()
        assertTrue(leaver.number !in other.games("snapshot").last().ints("aliveIds"))

        allVote(null, stayers - setOf(ringer, impostor, other, snails.last()))
        assertTrue(watcher.games("voteEnd").isEmpty())
        allVote(impostor, listOf(snails.last()))
        val result = watcher.games("voteEnd").single()
        assertEquals(stayers.size - 2, result.get("votes").size(), "without the two for the leaver")
    }

    @Test
    fun `who is out of a vote`() {
        fun outOf(vararg votes: Int?) = SaltMeeting.outOf(votes.mapIndexed { id, forId -> SaltFrame.Vote(id, forId) })
        assertEquals(3, outOf(3, 3, null, 1))
        assertNull(outOf(3, 3, 1, 1))
        assertNull(outOf(3, 3, null, null))
        assertNull(outOf(null, null, 3))
        assertNull(outOf())
    }

    // ── Secrets ──

    @Test
    fun `walls block the sight, doors and corners don't`() {
        fun tile(row: Int, column: Int) = row * 27 + column
        fun sees(from: Int, to: Int): Boolean {
            val (eye, place) = SaltMap.spotOf(from) to SaltMap.spotOf(to)
            return SaltSight.canSee(eye, to) && SaltSight.canSee(eye, place)
        }
        assertFalse(sees(tile(1, 6), tile(1, 10)), "the next room")
        assertFalse(sees(tile(7, 7), tile(9, 7)), "right behind a wall, near enough to report")
        assertTrue(sees(tile(7, 4), tile(9, 4)), "through a door")
        assertTrue(sees(tile(9, 1), tile(9, 9)), "along the garden")
        assertTrue(sees(tile(5, 1), tile(4, 2)), "around a corner")
        assertFalse(sees(tile(6, 1), tile(5, 5)), "a block in the room")
    }

    @Test
    fun `nobody hears of anything out of sight`() {
        for (seed in 1..8) LiveSaltTest().checkSight(Random(seed))
    }

    /** Snail, tile, next tile, time. */
    private fun pieceOf(piece: JsonNode): List<Long> = listOf("id", "tile", "to", "at").map { piece.long(it) }

    /** Also when the rounded places are a little off. */
    private fun isSurelyInSight(eye: Spot, place: Spot): Boolean = around(eye).all { from -> around(place).all { SaltSight.isAnySideInSight(from, it) } }

    private fun around(spot: Spot): List<Spot> = listOf(-ROUNDED, 0.0, ROUNDED).let { offsets -> offsets.flatMap { right -> offsets.map { Spot(spot.x + right, spot.y + it) } } }

    private fun checkSight(random: Random) {
        startMatch(7, """"impostors":"2"""")
        val known = players.associateWith { player -> player.start.get("players").toList().filterNot { it.get("x").isNull }.map { it.int("id")!! }.toMutableSet() }
        val read = (players + watcher).associateWith { 0 }.toMutableMap()
        fun newFrames(player: LivePlayer): List<JsonNode> = player.received.drop(read.getValue(player)).also { read[player] = player.received.size }
            .filter { it.text("type") == "game" }.map { it.get("payload") }
        val places = mutableMapOf<Int, Spot>()
        var hasEnded = false
        val spots = players.associateWith(::spotOf).toMutableMap()
        // Looked up once, there are thousands of frames
        val numbers = players.associateWith { it.number }
        val puts = players.associateWith { it.games("put").last().int("number")!! }.toMutableMap()
        val (impostors, victims) = players.partition { it.isImpostor }
        val angles = players.associateWith { random.nextDouble() * 2 * PI }.toMutableMap()
        val out = mutableSetOf<Int>()
        val slime = mutableListOf<List<Long>>()
        val pieces = players.associateWith { mutableSetOf<List<Long>>() }
        repeat(500) {
            if (hasEnded) return
            players.forEach { player ->
                if (random.nextInt(8) == 0) angles[player] = random.nextDouble() * 2 * PI
                val (from, angle) = spots.getValue(player) to angles.getValue(player)
                val to = Spot(from.x + cos(angle) * .47, from.y + sin(angle) * .47)
                if (SaltWays.between(from, to) == null) angles[player] = random.nextDouble() * 2 * PI
                else {
                    spots[player] = to
                    player.move(to, puts.getValue(player))
                }
            }
            impostors.forEach { killer -> victims.forEach { killer.act("salt", ""","id":${numbers.getValue(it)}""") } }
            world.pass(100)
            for (frame in newFrames(watcher)) when (frame.text("t")) {
                "start" -> frame.get("players").toList().forEach { places[it.int("id")!!] = it.spot() }
                "positions" -> frame.get("snails").toList().forEach { places[it.int("id")!!] = it.spot() }
                "salted" -> out += frame.int("id")!!
                "trails" -> slime += frame.get("pieces").toList().map(::pieceOf)
                "matchEnd" -> hasEnded = true
            }
            for (player in players) {
                val found = mutableListOf<List<Long>>()
                val frames = newFrames(player)
                for (frame in frames) when (frame.text("t")) {
                    "positions" -> known.getValue(player) += frame.get("snails").toList().map { it.int("id")!! }
                    "trails" -> frame.get("pieces").toList().map(::pieceOf).forEach { piece ->
                        assertTrue(piece in slime && pieces.getValue(player).add(piece), "a real one, and not twice")
                        assertTrue(piece[3] > world.time - 15_100)
                        found += piece
                    }
                    "gone" -> known.getValue(player) -= frame.ints("ids")
                    "put" -> puts[player] = frame.int("number")!!
                    "busy" -> assertTrue(frame.int("id") in known.getValue(player))
                }
                val number = numbers.getValue(player)
                if (number in out) {
                    assertEquals(7, known.getValue(player).size, "a ghost sees everybody")
                    continue
                }
                val own = places.getValue(number)
                fun distanceOf(id: Int) = SaltWays.distance(own, places.getValue(id))
                val sight = if (player in impostors) 7.0 else 6.0
                assertTrue(known.getValue(player).none { it in out }, "nobody alive sees a ghost")
                assertTrue(known.getValue(player).all { distanceOf(it) <= sight + ROUNDED }, "nobody far away")
                val near = places.keys.filter { it !in out && distanceOf(it) <= sight - ROUNDED }
                assertEquals(emptyList(), near.filter { it !in known.getValue(player) && isSurelyInSight(own, places.getValue(it)) }, "everybody the app can show")
                fun distanceOf(piece: List<Long>) = SaltWays.distance(own, SaltMap.spotOf(piece[1].toInt()))
                val young = slime.filter { it[3] >= world.time - 14_900 && it !in pieces.getValue(player) && distanceOf(it) <= sight - ROUNDED }
                assertEquals(emptyList(), young.filter { isSurelyInSight(own, SaltMap.spotOf(it[1].toInt())) }, "all slime in sight")
                // Found up to 50 ms ago
                assertTrue(found.all { distanceOf(it) <= sight + .5 }, "none far away")
            }
        }
        for (snail in victims.filter { numbers.getValue(it) !in out }) assertTrue(snail.all("game").none { it.get("payload").text("t") in listOf("salted", "saltAt") })
    }

    @Test
    fun `a snapshot has only what the player may know`() {
        startMatch(6)
        val (victim, far, near) = snails
        walkTo(far to station(4))
        saltNow(victim)
        listOf(victim, far, near, impostor, watcher).forEach { it.disconnect(); it.connect() }
        fun snapshot(player: LivePlayer) = player.games("snapshot").last()
        assertTrue(victim.number in snapshot(far).ints("aliveIds"), "far has not heard of it")
        assertTrue(snapshot(far).get("puddles").isEmpty)
        assertEquals(setOf(far.number), snapshot(far).get("players").toList().filterNot { it.get("x").isNull }.map { it.int("id") }.toSet())
        assertTrue(victim.number !in snapshot(victim).ints("aliveIds"))
        assertEquals(6, snapshot(victim).get("players").toList().count { !it.get("x").isNull })
        assertTrue(snapshot(impostor).get("isImpostor").booleanValue())
        assertEquals(impostor.stations, snapshot(impostor).get("tasks").toList().map { it.int("station") })
        for (player in listOf(victim, far, near, watcher)) {
            assertTrue(!snapshot(player).get("isImpostor").booleanValue() && snapshot(player).get("saltAt").isNull && snapshot(player).get("sabotageAt").isNull)
        }
        assertEquals("PLAY", snapshot(watcher).text("phase"))
    }

    @Test
    fun `slime stays for 15 s and tells who was here`() {
        startMatch(5)
        val (first, second) = snails
        walkTo(first to station(1), second to station(5))
        assertTrue(second.games("trails").none { frame -> frame.get("pieces").toList().any { it.int("id") == first.number && it.int("tile") == station(1) } })
        walkTo(first to station(1) - 1)
        assertTrue(first.games("trails").flatMap { it.get("pieces").toList() }.any { it.int("id") == first.number && it.int("tile") == station(1) }, "own slime too")
        first.disconnect(); first.connect()
        val snapshot = first.games("snapshot").last()
        val left = snapshot.get("trails").toList().filter { it.int("id") == first.number }
        assertTrue(station(1) in left.map { it.int("tile") })
        world.pass(15_500)
        first.disconnect(); first.connect()
        assertTrue(first.games("snapshot").last().get("trails").isEmpty, "gone after 15 s")
    }

    // ── Connections ──

    @Test
    fun `who leaves is out, and the tasks don't count any more`() {
        startMatch(6)
        val (first, second) = snails
        first.send("""{"type":"leaveLobby"}""")
        world.pass(100)
        assertEquals(4 * 4, watcher.games("progress").last().int("total"))
        second.disconnect()
        world.pass(5_000)
        second.connect()
        world.pass(10_000)
        assertEquals(1, watcher.games("progress").size, "a short loss changes nothing")
        impostor.send("""{"type":"leaveLobby"}""")
        world.pass(100)
        assertEquals("SNAILS" to "LEFT", matchEnd.text("winner") to matchEnd.text("reason"))
        assertTrue(first.hex !in matchEnd.get("winnerIds").toList().map { it.stringValue() })
    }

    @Test
    fun `no frame of a client ends the match of the others`() = world.surviveHostileInput(
        "SALT_LIVE", everybody.take(6), watcher, "start", settings = """{"meetingSeconds":"30"}""",
        HostileFrame("move", "x" to { (0..27).toList() + listOf(9.5, 1e300) }, "y" to { (0..27).toList() + listOf(12.3) }, "put" to { (1..40).toList() }),
        HostileFrame("taskStart", "station" to { listOf(1, 2) }),
        HostileFrame("taskDone", "station" to { listOf(1, 2) }),
        HostileFrame("salt", "id" to { listOf(0, 1) }),
        HostileFrame("sabotage", "kind" to { listOf("\"DARK\"", "\"SAME\"") }),
        HostileFrame("report"),
        HostileFrame("ventIn"),
        HostileFrame("ventOut", "tile" to { SaltMap.VENTS.keys.toList() }),
        HostileFrame("bell"),
        HostileFrame("say", "text" to { listOf("\"hi\"") }),
        HostileFrame("vote", "id" to { listOf(0, 1) }),
    )

    @Test
    fun `a salted player writes to watchers only, and the living don't learn who is out`() {
        startMatch()
        val victim = snails.first()
        saltNow(victim)
        val living = players - victim
        val statesBefore = living.first().all("lobby").size
        assertNull(victim.chat("I know who it was"))
        assertNull(living.first().chat("all well"))

        living.forEach { assertEquals(listOf("all well" to false), it.chats) }
        listOf(victim, watcher).forEach { assertEquals(listOf("I know who it was" to true, "all well" to false), it.chats) }
        assertEquals(statesBefore, living.first().all("lobby").size)
    }

    private companion object {
        /** Frames have two decimals. */
        const val ROUNDED = .02
    }}
