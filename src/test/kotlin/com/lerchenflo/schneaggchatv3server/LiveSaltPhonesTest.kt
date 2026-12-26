package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.maze.MazeDirection
import com.lerchenflo.schneaggchatv3server.games.live.salt.SaltActor
import com.lerchenflo.schneaggchatv3server.games.live.salt.SaltLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.salt.SaltMap
import com.lerchenflo.schneaggchatv3server.games.live.salt.SaltMatch
import com.lerchenflo.schneaggchatv3server.games.live.salt.SaltSight
import com.lerchenflo.schneaggchatv3server.games.live.salt.SaltWays
import com.lerchenflo.schneaggchatv3server.games.live.walk.Spot
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Whole matches with phones that only know what the frames tell them (docs/live-salt-frames.md). */
class LiveSaltPhonesTest {

    private val world: LiveWorld = LiveWorld(SaltLiveDefinition().apply { now = { world.time } })

    private fun JsonNode.text(name: String) = get(name).stringValue()
    private fun JsonNode.int(name: String) = get(name).intValue()
    private fun JsonNode.long(name: String): Long? = get(name)?.takeUnless { it.isNull }?.longValue()
    private fun JsonNode.intOrNull(name: String): Int? = get(name)?.takeUnless { it.isNull }?.intValue()
    private fun JsonNode.node(name: String): JsonNode? = get(name)?.takeUnless { it.isNull }
    private fun JsonNode.list(name: String): List<JsonNode> = node(name)?.toList().orEmpty()
    private fun JsonNode.ids(name: String): Set<Int> = list(name).map { it.intValue() }.toSet()
    private fun JsonNode.spot(): Spot? = node("x")?.let { Spot(it.doubleValue(), get("y").doubleValue()) }
    private fun List<JsonNode>.spots(): Map<Int, Spot> = mapNotNull { snail -> snail.spot()?.let { snail.int("id") to it } }.toMap()

    /** What an app has on the screen, from a `start` or `snapshot` and all frames after it. Without the own snail, the app moves that itself. */
    private data class Picture(
        val me: Int?,
        val allIds: Set<Int>,
        val phase: String,
        val startsAt: Long,
        val seen: Map<Int, Spot>,
        val busy: Map<Int, Int>,
        val puddles: Map<Int, Int>,
        val trails: Set<JsonNode>,
        val progress: Pair<Int, Int>,
        val openTasks: Set<Int>,
        val saltAt: Long?,
        val ventAt: Long?,
        val sabotageAt: Long?,
        val bellLeft: Int,
        val aliveIds: Set<Int>,
        val meetingEnd: Long?,
        val said: List<String>,
        val votedIds: Set<Int>,
        val outId: Int?,
        val sabotage: Pair<String, Long>?,
        val vent: Pair<Int, Long>?,
    ) {
        val isOut: Boolean get() = me != null && me !in aliveIds
        val isDark: Boolean get() = sabotage?.first == "DARK"

        fun without(id: Int): Picture = copy(aliveIds = aliveIds - id).let { if (it.isOut) it.copy(saltAt = null, ventAt = null, sabotageAt = null) else it }

        fun at(time: Long): Picture = copy(
            trails = trails.filter { it.get("at").longValue() > time - SaltMatch.TRAIL_MS }.toSet(),
            sabotage = sabotage?.takeIf { it.second > time },
        )

        /** During a meeting the app doesn't show the farm. */
        fun comparable(): Picture = when (phase) {
            "PLAY" -> this
            else -> copy(seen = emptyMap(), puddles = emptyMap(), trails = emptySet(), busy = emptyMap())
        }
    }

    private fun pictureOf(frame: JsonNode, userId: String): Picture {
        val players = frame.list("players")
        val me = players.find { it.text("userId") == userId }?.int("id")
        val allIds = players.map { it.int("id") }.toSet()
        return Picture(
            me = me,
            allIds = allIds,
            phase = frame.node("phase")?.stringValue() ?: "PLAY",
            startsAt = frame.long("startsAt")!!,
            seen = players.spots().filterKeys { it != me },
            busy = frame.list("busy").associate { it.int("id") to it.int("station") }.filterKeys { it != me },
            puddles = frame.list("puddles").associate { it.int("id") to it.int("tile") },
            trails = frame.list("trails").toSet(),
            progress = frame.int("done") to frame.int("total"),
            openTasks = frame.list("tasks").filterNot { it.get("isDone").booleanValue() }.map { it.int("station") }.toSet(),
            saltAt = frame.long("saltAt"),
            ventAt = frame.long("ventAt"),
            sabotageAt = frame.long("sabotageAt"),
            bellLeft = frame.int("bellLeft"),
            aliveIds = if (frame.has("aliveIds")) frame.ids("aliveIds") else allIds,
            meetingEnd = frame.node("meeting")?.long("endsAt"),
            said = frame.list("said").map { it.text("text") },
            votedIds = frame.ids("votedIds"),
            outId = frame.node("voteEnd")?.intOrNull("outId"),
            sabotage = frame.node("sabotage")?.let { it.text("kind") to it.long("until")!! },
            vent = frame.node("vent")?.let { it.int("tile") to it.long("until")!! },
        )
    }

    private fun Picture.after(frame: JsonNode): Picture = when (frame.text("t")) {
        "positions" -> copy(seen = seen + frame.list("snails").spots() - setOfNotNull(me))
        "trails" -> copy(trails = trails + frame.list("pieces"))
        "gone" -> copy(seen = seen - frame.ids("ids"), busy = busy - frame.ids("ids"))
        "busy" -> frame.int("id").let { id -> if (id == me) this else copy(busy = frame.intOrNull("station")?.let { busy + (id to it) } ?: (busy - id)) }
        "puddle" -> copy(puddles = puddles + (frame.int("id") to frame.int("tile")))
        "progress" -> copy(progress = frame.int("done") to frame.int("total"))
        "taskDone" -> copy(openTasks = openTasks - frame.int("station"))
        // While they walk, the living learn of it at the next meeting, also who did it
        "salted" -> if (phase != "PLAY" || me == null || isOut || frame.int("id") == me) without(frame.int("id")) else this
        "saltAt" -> copy(saltAt = frame.long("at"))
        "vent" -> copy(vent = frame.int("tile") to frame.long("until")!!)
        "ventAt" -> copy(ventAt = frame.long("at"), vent = null)
        "sabotage" -> copy(sabotage = frame.text("kind") to frame.long("until")!!, sabotageAt = frame.long("nextAt"))
        "meeting" -> copy(
            phase = "MEETING", meetingEnd = frame.long("endsAt"), aliveIds = frame.ids("aliveIds"), sabotage = null, vent = null, busy = emptyMap(),
            bellLeft = if (frame.int("byId") == me && frame.node("puddleOfId") == null) bellLeft - 1 else bellLeft,
        )
        "said" -> copy(said = (said + frame.text("text")).takeLast(100))
        "voted" -> copy(votedIds = votedIds + frame.int("id"))
        "voteEnd" -> copy(phase = "RESULT", outId = frame.intOrNull("outId")).let { after -> after.outId?.let(after::without) ?: after }
        "back" -> copy(
            phase = "PLAY", startsAt = frame.long("startsAt")!!, seen = frame.list("players").spots() - setOfNotNull(me), busy = emptyMap(), puddles = emptyMap(), trails = emptySet(),
            saltAt = frame.long("saltAt"), ventAt = frame.long("ventAt"), bellLeft = frame.int("bellLeft"), aliveIds = allIds - frame.ids("outIds"),
            meetingEnd = null, said = emptyList(), votedIds = emptySet(), outId = null,
        )
        else -> this
    }

    private open inner class Screen(val player: LivePlayer) {
        lateinit var picture: Picture
            private set

        /** The picture just before the newest snapshot. */
        var beforeSnapshot: Picture? = null
            private set

        var matchEnd: JsonNode? = null
            private set

        fun readFrames() {
            val frames = player.received.toList()
            player.received.clear()
            frames.filter { it.text("type") == "game" }.forEach { handle(it.get("payload")) }
            if (::picture.isInitialized) picture = picture.at(world.time)
        }

        private fun handle(frame: JsonNode) {
            when (frame.text("t")) {
                "start" -> picture = pictureOf(frame, player.hex)
                "snapshot" -> {
                    beforeSnapshot = if (::picture.isInitialized) picture.at(world.time) else null
                    picture = pictureOf(frame, player.hex)
                }
                "matchEnd" -> matchEnd = frame
                else -> picture = picture.after(frame)
            }
            onFrame(frame)
        }

        protected open fun onFrame(frame: JsonNode) = Unit
    }

    /** Walks and plays like the app, everything it sends is up to 300 ms late. */
    private inner class Phone(player: LivePlayer, private val random: Random) : Screen(player) {
        var isImpostor = false
            private set
        private var partnerIds = emptySet<Int>()
        private val underway = ArrayDeque<Pair<Long, String>>()
        private var putNumber = 0
        private var walksFrom = Long.MAX_VALUE
        private var next = 0
        private var target = 0
        private var work: Pair<Int, Long>? = null
        private var votesAt = Long.MAX_VALUE
        private var awaitsPut = false
        private var stationsDone = 0

        lateinit var spot: Spot
            private set
        var isAway = false
            private set
        var salted = 0
            private set

        /** The server didn't believe the way of this phone. */
        var putBacks = 0
            private set
        val refusals = mutableListOf<String>()

        override fun onFrame(frame: JsonNode) {
            when (frame.text("t")) {
                "start", "snapshot" -> {
                    isImpostor = frame.get("isImpostor").booleanValue()
                    partnerIds = frame.ids("partnerIds")
                    awaitsPut = true
                    work = null
                    votesAt = world.time + random.nextLong(1_000, 25_000)
                }
                "back" -> awaitsPut = true
                "salted" -> if (frame.int("id") == picture.me) work = null else if (frame.intOrNull("byId") == picture.me) salted++
                "taskDone" -> work = null
                "vent" -> awaitsPut = true
                "meeting" -> {
                    work = null
                    votesAt = world.time + random.nextLong(1_000, 35_000)
                }
                "put" -> isPut(frame)
            }
        }

        private fun isPut(frame: JsonNode) {
            if (!awaitsPut) putBacks++
            awaitsPut = false
            putNumber = frame.int("number")
            spot = frame.spot()!!
            next = SaltMap.tileOf(spot)
            walksFrom = frame.long("at")!!
            chooseTarget()
        }

        fun disconnect() {
            isAway = true
            underway.clear()
            player.disconnect()
        }

        fun connect() {
            isAway = false
            player.connect()
            readFrames()
        }

        /** Another 100 ms. */
        fun play() {
            if (isAway) return
            when {
                picture.phase == "MEETING" -> talk()
                picture.phase == "PLAY" && world.time >= walksFrom -> if (picture.vent == null) roam() else hide()
            }
            while (underway.firstOrNull()?.let { it.first <= world.time } == true) deliver(underway.removeFirst().second)
        }

        private fun deliver(payload: String) {
            player.game(payload)?.let { refusals += "$it for $payload" }
        }

        private fun talk() {
            if (picture.isOut || world.time < votesAt) return
            votesAt = Long.MAX_VALUE
            tell("say", ""","text":"it was ${random.nextInt(10)}"""")
            tell("vote", ""","id":${(picture.aliveIds + null).random(random)}""")
        }

        private fun hide() {
            val (tile, until) = picture.vent!!
            if (world.time in until - 3_500..until - 400 && random.nextInt(40) == 0) tell("ventOut", ""","tile":${SaltMap.VENTS.getValue(tile).random(random)}""")
        }

        private fun roam() {
            work?.let { (station, since) ->
                if (world.time == since + SaltMatch.TASK_MS) tell("taskDone", ""","station":$station""")
                if (world.time < since + SaltMatch.TASK_MS + 1_000) return
                work = null
            }
            if (!picture.isOut) act()
            if (spot == SaltMap.spotOf(target)) arrive() else walk()
        }

        private fun act() {
            val near = picture.puddles.values.any { SaltWays.distance(spot, SaltMap.spotOf(it)) < SaltMatch.REPORT_TILES && SaltSight.canSee(spot, it) }
            if (near && random.nextInt(if (isImpostor) 200 else 20) == 0) tell("report")
            if (!isImpostor) return
            val prey = picture.seen.filterKeys { it in picture.aliveIds && it !in partnerIds && it !in picture.puddles }
            if (world.time >= picture.saltAt!!) {
                prey.entries.find { SaltWays.distance(spot, it.value) < 1 }?.let { tell("salt", ""","id":${it.key}""") }
                if (random.nextInt(10) == 0) prey.values.minByOrNull { SaltWays.distance(spot, it) }?.let { target = SaltMap.tileOf(it) }
            }
            if (world.time >= picture.sabotageAt!! && random.nextInt(100) == 0) tell("sabotage", ""","kind":"${listOf("DARK", "DARK", "MIRROR", "SAME").random(random)}"""")
        }

        private fun arrive() {
            val station = SaltMap.STATIONS.entries.find { it.value == target }?.key
            when {
                station in picture.openTasks -> {
                    work = station!! to world.time
                    tell("taskStart", ""","station":$station""")
                    if (isImpostor || ++stationsDone % 2 == 0) chooseTarget()
                }
                target == SaltMap.BELL && !picture.isOut && picture.bellLeft > 0 && world.time > picture.startsAt + SaltMatch.BELL_BLOCKED_MS -> tell("bell").also { chooseTarget() }
                target in SaltMap.VENTS && !picture.isOut && picture.ventAt?.let { world.time >= it } == true -> tell("ventIn").also { chooseTarget() }
                else -> chooseTarget()
            }
        }

        private fun chooseTarget() {
            val places = picture.openTasks.map(SaltMap.STATIONS::getValue).ifEmpty { SaltMap.STATIONS.values.toList() } + SaltMap.BELL
            target = (if (isImpostor) places + SaltMap.VENTS.keys else places).random(random)
        }

        private fun walk() {
            val distances = distancesTo(target)
            if (spot == SaltMap.spotOf(next)) next = neighbours(next).minBy(distances::getValue)
            val goal = SaltMap.spotOf(next)
            val part = (STEP_MS / SaltActor.MILLIS_PER_TILE.toDouble() / SaltWays.distance(spot, goal)).coerceAtMost(1.0)
            spot = if (part == 1.0) goal else Spot(spot.x + (goal.x - spot.x) * part, spot.y + (goal.y - spot.y) * part)
            tell("move", ""","x":${spot.x},"y":${spot.y},"put":$putNumber""")
        }

        /** In order, each up to 300 ms late. */
        private fun tell(type: String, more: String = "") {
            val arrives = maxOf(world.time + random.nextLong(300), underway.lastOrNull()?.first ?: 0L)
            underway += arrives to """{"t":"$type"$more}"""
        }
    }

    private val ways = HashMap<Int, Map<Int, Int>>()

    private fun neighbours(tile: Int) = MazeDirection.entries.map { tile + it.row * SaltMap.COLUMNS + it.column }.filterNot(SaltMap::isWall)

    private fun distancesTo(target: Int): Map<Int, Int> = ways.getOrPut(target) {
        val found = hashMapOf(target to 0)
        val waiting = ArrayDeque(listOf(target))
        while (waiting.isNotEmpty()) {
            val tile = waiting.removeFirst()
            neighbours(tile).filter { it !in found }.forEach { found[it] = found.getValue(tile) + 1; waiting += it }
        }
        found
    }

    private inner class Table(players: Int, settings: String, seed: Int) {
        private val random = Random(seed)
        val watcher = Screen(world.player("watcher$seed"))
        val phones = List(players) { Phone(world.player("phone$seed-$it"), Random(seed * 100 + it)) }

        init {
            val all = phones.map { it.player }.toTypedArray()
            val lobbyId = world.lobby("SALT_LIVE", *all)
            all.first().send("""{"type":"setSettings","settings":$settings}""")
            watcher.player.send("""{"type":"joinLobby","lobbyId":"$lobbyId","asSpectator":true}""")
            world.start(*all)
        }

        /** After [leavesAfter] seconds one goes away for good. */
        fun playToTheEnd(leavesAfter: Int? = null): JsonNode {
            for (step in 0 until 12_000) {
                (phones + watcher).forEach { it.readFrames() }
                watcher.matchEnd?.let { return it }
                if (step % 10 == 0) phones.filter { !it.isAway && !it.picture.isOut }.forEach(::assertSeesWhoIsNear)
                if (step % 7 == 0) phones.random(random).takeUnless { it.isAway }?.let(::assertSnapshotFits)
                phones.forEach { it.play() }
                (phones + watcher).forEach { it.readFrames() }
                if (leavesAfter != null && step == leavesAfter * 10) phones.last().disconnect()
                if (step % 300 == 0) watcher.also { it.player.disconnect(); it.player.connect(); it.readFrames() }
                world.pass(STEP_MS)
            }
            error("no end")
        }

        /** Otherwise they get every lobby list of the next matches, and nobody reads those. */
        fun goHome() = (phones.filterNot { it.isAway } + watcher).forEach {
            it.player.send("""{"type":"leaveLobby"}""")
            it.player.disconnect()
        }

        private fun assertSnapshotFits(phone: Phone) {
            phone.disconnect()
            phone.connect()
            assertEquals(phone.picture.comparable(), phone.beforeSnapshot!!.comparable(), "${phone.player.name}: the snapshot and the frames before")
        }

        /** Where a snail with this rounded place may really be. */
        private fun around(spot: Spot) = listOf(0.0, ROUNDING, -ROUNDING).let { nudges -> nudges.flatMap { x -> nudges.map { y -> Spot(spot.x + x, spot.y + y) } } }

        private fun assertSeesWhoIsNear(phone: Phone) {
            val picture = phone.picture
            if (picture.phase != "PLAY") return
            val everybody = watcher.picture
            val own = everybody.seen[picture.me] ?: return
            val sight = if (phone.isImpostor) SaltMatch.IMPOSTOR_SIGHT else if (picture.isDark) SaltMatch.DARK_SIGHT else SaltMatch.SIGHT
            for ((id, spot) in everybody.seen - setOfNotNull(picture.me)) {
                val isGhost = id !in everybody.aliveIds
                val distance = SaltWays.distance(own, spot)
                val views = around(own).flatMap { eye -> around(spot).map { SaltSight.canSee(eye, it) } }
                if (id in picture.seen) assertTrue(!isGhost && distance < sight + ROUNDING * 2 && views.any { it }, "${phone.player.name} at $own must not see $id at $spot, ghost: $isGhost")
                else assertTrue(isGhost || distance > sight - ROUNDING * 2 || !views.all { it }, "${phone.player.name} at $own misses $id at $spot")
            }
            (picture.seen.keys - everybody.seen.keys).let { assertTrue(it.isEmpty(), "${phone.player.name} sees $it in a vent") }
        }
    }

    @Test
    fun `every phone sees what is near it, and a snapshot is what it already knew`() {
        for (seed in 1..8) {
            val players = 3 + seed
            val settings = """{"impostors":"${1 + seed % 2}","tasks":"${3 + seed % 3}","meetingSeconds":"30","vents":${seed % 4 != 0}}"""
            val table = Table(players.coerceAtMost(10), settings, seed)
            val matchEnd = table.playToTheEnd(leavesAfter = 40.takeIf { seed % 3 == 0 })
            println("MATCH $seed: ${matchEnd.text("winner")} ${matchEnd.text("reason")}, put back ${table.phones.map { it.putBacks }}, salted ${table.phones.sumOf { it.salted }}, refused ${table.phones.flatMap { it.refusals }.groupingBy { it.replace(Regex("[-0-9.]+"), "#") }.eachCount()}")
            assertEquals(0, world.runningTimers)
            table.goHome()
        }
    }

    private companion object {
        const val STEP_MS = 100L

        /** The frames have two decimals. */
        const val ROUNDING = 0.011
    }
}
