package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.maze.MazeDirection
import com.lerchenflo.schneaggchatv3server.games.live.salt.SaltActor
import com.lerchenflo.schneaggchatv3server.games.live.salt.SaltFrame
import com.lerchenflo.schneaggchatv3server.games.live.salt.SaltLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.salt.SaltMap
import com.lerchenflo.schneaggchatv3server.games.live.salt.SaltMeeting
import com.lerchenflo.schneaggchatv3server.games.live.salt.SaltSight
import org.bson.types.ObjectId
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode
import kotlin.math.hypot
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
    private fun LivePlayer.walk(direction: MazeDirection?) = act("walk", ""","direction":${direction?.let { "\"$it\"" }}""")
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

    /** Where the player goes to right now, as spectators see it. */
    private fun tileOf(player: LivePlayer): Int {
        val id = player.number
        val frames = watcher.all("game").map { it.get("payload") }
        val back = frames.indexOfLast { it.text("t") == "back" }
        val steps = frames.drop(back + 1).filter { it.text("t") == "steps" }.flatMap { it.get("steps").toList() }
        return steps.lastOrNull { it.int("id") == id }?.int("to")
            ?: (if (back >= 0) frames[back] else watcher.start).get("players").toList().first { it.int("id") == id }.int("tile")!!
    }

    private fun JsonNode.long(name: String): Long = get(name).longValue()

    /** Snail, tile, next tile, time; null for standing still. */
    private fun pieceOf(step: JsonNode): List<Long>? = listOf("id", "from", "to", "at").map { step.long(it) }.takeIf { it[1] != it[2] }

    /** Row and column of everybody, on the way between two tiles. Only before the first meeting. */
    private fun placesNow(): Map<Int, Pair<Double, Double>> {
        val steps = watcher.games("steps").flatMap { it.get("steps").toList() }.filter { it.get("at").longValue() <= world.time }.associateBy { it.int("id") }
        return watcher.start.get("players").toList().associate { player ->
            val step = steps[player.int("id")]
            val (from, to) = (step ?: player).let { if (step == null) it.int("tile")!! to it.int("tile")!! else it.int("from")!! to it.int("to")!! }
            val part = if (step == null || from == to) 1.0 else ((world.time - step.get("at").longValue()) / 210.0).coerceAtMost(1.0)
            player.int("id")!! to (from / 27 + (to / 27 - from / 27) * part to from % 27 + (to % 27 - from % 27) * part)
        }
    }

    private fun distances(target: Int): Map<Int, Int> {
        val found = hashMapOf(target to 0)
        val waiting = ArrayDeque(listOf(target))
        while (waiting.isNotEmpty()) {
            val tile = waiting.removeFirst()
            MazeDirection.entries.mapNotNull { SaltMap.neighbour(tile, it) }.filter { it !in found }.forEach { found[it] = found.getValue(tile) + 1; waiting += it }
        }
        return found
    }

    /** All at once, each to an own target. */
    private fun walkTo(vararg ways: Pair<LivePlayer, Int>) {
        val open = ways.associate { (player, target) -> player to distances(target) }.toMutableMap()
        repeat(400) {
            for ((player, distance) in open.toMap()) {
                val tile = tileOf(player)
                if (distance.getValue(tile) == 0) {
                    player.walk(null)
                    open -= player
                } else player.walk(MazeDirection.entries.first { direction -> SaltMap.neighbour(tile, direction)?.let { distance.getValue(it) < distance.getValue(tile) } == true })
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
        assertTrue(floor.all { tile -> MazeDirection.entries.count { SaltMap.neighbour(tile, it) != null } >= 2 })
        // Closing one door of a room never locks it: from the station the bell can still be reached
        val doors = floor.filter { tile -> listOf(MazeDirection.UP to MazeDirection.DOWN, MazeDirection.LEFT to MazeDirection.RIGHT).any { (a, b) -> SaltMap.neighbour(tile, a) == null && SaltMap.neighbour(tile, b) == null } }
        for (door in doors) for (station in SaltMap.STATIONS.values - door) {
            val reached = hashSetOf(station)
            val waiting = ArrayDeque(reached)
            while (waiting.isNotEmpty()) waiting.removeFirst().let { tile -> MazeDirection.entries.mapNotNull { SaltMap.neighbour(tile, it) }.filter { it != door && reached.add(it) }.forEach(waiting::add) }
            assertTrue(SaltMap.BELL in reached, "door $door, station $station")
        }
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
        assertEquals(7, watcher.start.get("players").toList().map { it.int("tile") }.toSet().size)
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
        snail.walk(MazeDirection.entries.first { SaltMap.neighbour(station(station), it) != null })
        world.pass(400)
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
        val steps = snail.games("steps").size
        world.pass(12_000)
        assertTrue(snail.games("steps").size > steps, "they are back with the light")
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
            fun actorAt(tile: Int) = SaltActor(0, ObjectId.get(), isImpostor = false, tasks = emptyList(), home = tile, startsAt = 0)
            return SaltSight.canSee(actorAt(from), to) && SaltSight.canSee(actorAt(from), actorAt(to), time = 0)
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

    private fun checkSight(random: Random) {
        startMatch(7, """"impostors":"2"""")
        val known = players.associateWith { player -> player.start.get("players").toList().filter { it.int("tile") != null }.map { it.int("id")!! }.toMutableSet() }
        val read = players.associateWith { 0 }.toMutableMap()
        val out = mutableSetOf<Int>()
        val slime = mutableListOf<List<Long>>()
        val pieces = players.associateWith { mutableSetOf<List<Long>>() }
        repeat(500) {
            if (watcher.games("matchEnd").isNotEmpty() || watcher.games("meeting").isNotEmpty()) return
            players.filter { random.nextInt(4) == 0 }.forEach { it.walk(MazeDirection.entries.random(random)) }
            players.filter { it.isImpostor }.forEach { killer -> snails.forEach { killer.salt(it) } }
            out += watcher.games("salted").map { it.int("id")!! }
            val stepFrames = watcher.games("steps").size
            world.pass(100)
            slime += watcher.games("steps").drop(stepFrames).flatMap { it.get("steps").toList() }.filter { it.int("id") !in out }.mapNotNull(::pieceOf)
            val places = placesNow()
            for (player in players) {
                val found = mutableListOf<List<Long>>()
                val frames = player.all("game").map { it.get("payload") }
                for (frame in frames.drop(read.getValue(player))) when (frame.text("t")) {
                    "steps" -> {
                        known.getValue(player) += frame.get("steps").toList().map { it.int("id")!! }
                        pieces.getValue(player) += frame.get("steps").toList().mapNotNull(::pieceOf)
                    }
                    "trails" -> frame.get("pieces").toList().map { listOf(it.long("id"), it.long("tile"), it.long("to"), it.long("at")) }.forEach { piece ->
                        assertTrue(piece in slime && pieces.getValue(player).add(piece), "a real one, and not twice")
                        assertTrue(piece[3] > world.time - 15_100)
                        found += piece
                    }
                    "gone" -> known.getValue(player) -= frame.ints("ids")
                    "busy" -> assertTrue(frame.int("id") in known.getValue(player))
                }
                read[player] = frames.size
                if (player.number in out) {
                    assertEquals(7, known.getValue(player).size, "a ghost sees everybody")
                    continue
                }
                val (row, column) = places.getValue(player.number)
                fun distanceOf(id: Int) = places.getValue(id).let { hypot(it.first - row, it.second - column) }
                val sight = if (player.isImpostor) 7 else 6
                assertTrue(known.getValue(player).none { it in out }, "nobody alive sees a ghost")
                val near = places.keys.filter { it !in out && distanceOf(it) <= sight }.toSet()
                assertTrue(known.getValue(player).all { it in near }, "nobody far away")
                assertEquals(emptyList(), near.filter { SaltSight.isAnySideInSight(row to column, places.getValue(it)) && it !in known.getValue(player) }, "everybody the app can show")
                fun distanceOf(piece: List<Long>) = hypot(piece[1] / 27 - row, piece[1] % 27 - column)
                // Between two tiles a gap may open for less than a tick
                val isOnTile = row % 1 == 0.0 && column % 1 == 0.0
                val young = slime.filter { isOnTile && it[3] in world.time - 14_900..world.time }
                assertEquals(emptyList(), young.filter { it !in pieces.getValue(player) && distanceOf(it) <= sight && SaltSight.isAnySideInSight(row to column, (it[1] / 27).toDouble() to (it[1] % 27).toDouble()) }, "all slime in sight")
                // In the 50 ms between two looks nobody gets further than a quarter of a tile
                assertTrue(found.all { distanceOf(it) <= sight + .25 }, "none far away")
            }
        }
        for (snail in snails.filter { it.number !in out }) assertTrue(snail.all("game").none { it.get("payload").text("t") in listOf("salted", "saltAt") })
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
        assertEquals(setOf(far.number), snapshot(far).get("steps").toList().map { it.int("id") }.toSet())
        assertEquals(setOf(far.number), snapshot(far).get("players").toList().filter { it.int("tile") != null }.map { it.int("id") }.toSet())
        assertTrue(victim.number !in snapshot(victim).ints("aliveIds"))
        assertEquals(6, snapshot(victim).get("steps").toList().map { it.int("id") }.toSet().size)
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
        first.walk(MazeDirection.LEFT)
        world.pass(500)
        first.disconnect(); first.connect()
        val snapshot = first.games("snapshot").last()
        val left = snapshot.get("trails").toList().filter { it.int("id") == first.number }
        assertTrue(station(1) in left.map { it.int("tile") })
        assertTrue(left.none { piece -> snapshot.get("steps").toList().any { it.long("at") == piece.long("at") && it.int("id") == first.number } }, "not twice")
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
        HostileFrame("walk", "direction" to { MazeDirection.entries.map { "\"$it\"" } + "null" }),
        HostileFrame("taskStart", "station" to { listOf(1, 2) }),
        HostileFrame("taskDone", "station" to { listOf(1, 2) }),
        HostileFrame("salt", "id" to { listOf(0, 1) }),
        HostileFrame("sabotage", "kind" to { listOf("\"DARK\"", "\"SAME\"") }),
        HostileFrame("report"),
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
}
