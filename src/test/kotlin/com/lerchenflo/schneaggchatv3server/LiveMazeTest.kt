package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.maze.Maze
import com.lerchenflo.schneaggchatv3server.games.live.maze.MazeLiveDefinition
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Schneaggman over the game socket (docs/live-maze-frames.md). The round itself is in MazeRulesTest. */
class LiveMazeTest {

    private val definition = MazeLiveDefinition()
    private val world = LiveWorld(definition).also { world -> definition.now = { world.time } }
    private val players = List(6) { world.player("player$it") }
    private val watcher = world.player("watcher")
    private var playing = emptyList<LivePlayer>()

    private val start: JsonNode get() = watcher.games("roundStart").last()
    private val round: Int get() = start.get("round").intValue()
    private val actors: List<JsonNode> get() = start.get("actors").toList()
    private fun JsonNode.text(name: String): String? = get(name)?.takeUnless { it.isNull }?.stringValue()
    private fun JsonNode.number(name: String): Int = get(name).intValue()
    private fun actorOf(player: LivePlayer): JsonNode = actors.first { it.text("userId") == player.hex }
    private val runners: List<LivePlayer> get() = playing.filter { actorOf(it).get("isRunner").booleanValue() }

    private var apps = emptyMap<LivePlayer, MazeTestApp>()

    /** Everybody who plays walks around like with a real app. */
    private fun walk(millis: Long) = repeat((millis / 100).toInt()) {
        world.pass(100)
        playing.forEach { apps.getValue(it).walk(100) }
    }

    private fun startMatch(count: Int, settings: String = """"rounds":"3"""", random: Random = Random(1)) {
        playing = players.take(count)
        apps = playing.associateWith { MazeTestApp(it, world, random) }
        val lobbyId = world.lobby("MAZE_LIVE", *playing.toTypedArray())
        assertNull(playing.first().send("""{"type":"setSettings","settings":{$settings}}"""))
        watcher.send("""{"type":"joinLobby","lobbyId":"$lobbyId","asSpectator":true}""")
        world.start(*playing.toTypedArray())
    }

    private fun toRoundEnd() {
        val before = watcher.games("roundEnd").size
        repeat(130) { if (watcher.games("roundEnd").size == before) walk(1_000) }
        assertEquals(before + 1, watcher.games("roundEnd").size)
    }

    @Test
    fun `first frame - roles, starts and computer ghosts`() {
        startMatch(3, """"runners":"2","roundSeconds":"60"""")
        assertEquals(world.time + 3_000, start.get("startsAt").longValue())
        assertEquals(60_000, start.get("endsAt").longValue() - start.get("startsAt").longValue())
        assertEquals(Maze.LAYOUT, start.get("maze").toList().map { it.stringValue() })
        assertEquals((0..5).toList(), actors.map { it.number("id") }, "two runners, a ghost, three computers")
        assertEquals(listOf(true, true, false, false, false, false), actors.map { it.get("isRunner").booleanValue() })
        assertEquals(3, actors.count { it.text("userId") == null })
        assertEquals(6, actors.map { it.get("x") to it.get("y") }.toSet().size)
        assertTrue(playing.all { it.games("roundStart") == watcher.games("roundStart") })
        playing.forEach { player ->
            val put = player.games("put").single()
            assertEquals(listOf(actorOf(player).get("x"), actorOf(player).get("y"), start.get("startsAt")), listOf(put.get("x"), put.get("y"), put.get("at")))
        }
        assertTrue(watcher.games("put").isEmpty())
    }

    @Test
    fun `without computer ghosts and never more runners than players - 1`() {
        startMatch(2, """"runners":"3","fillWithBots":false""")
        assertEquals(listOf(true, false), actors.map { it.get("isRunner").booleanValue() })
        assertTrue(actors.none { it.text("userId") == null })
    }

    @Test
    fun `everybody runs about equally often`() {
        startMatch(4, """"runners":"2","rounds":"5","roundSeconds":"60"""")
        val runs = playing.associateWith { 0 }.toMutableMap()
        repeat(5) { number ->
            assertEquals(number + 1, round)
            runners.forEach { runs[it] = runs.getValue(it) + 1 }
            toRoundEnd()
            world.pass(6_000)
        }
        assertTrue(runs.values.max() - runs.values.min() <= 1, "$runs")
        assertEquals(1, watcher.games("matchEnd").size)
        assertEquals(0, world.runningTimers)
    }

    @Test
    fun `points add up from what everybody saw`() {
        for (seed in 1..6) LiveMazeTest().playMatch(Random(seed), count = 2 + seed % 5)
    }

    private fun playMatch(random: Random, count: Int) {
        startMatch(count, """"runners":"${1 + random.nextInt(3)}","rounds":"3","roundSeconds":"60"""", random)
        val points = playing.associate { it.hex to 0 }.toMutableMap()
        fun give(actor: Int, gain: Int) = actors[actor].text("userId")?.let { points[it] = points.getValue(it) + gain }
        repeat(3) { index ->
            val from = watcher.all("game").size
            toRoundEnd()
            for (frame in watcher.all("game").drop(from).map { it.get("payload") }) when (frame.text("t")) {
                "eaten" -> give(frame.number("id"), if (frame.get("isBig").booleanValue()) 5 else 1)
                "ghostEaten" -> give(frame.number("byId"), 10)
                "caught" -> give(frame.number("byId"), 15)
                "roundEnd" -> {
                    val runnersWin = frame.text("winner") == "RUNNERS"
                    actors.filter { it.get("isRunner").booleanValue() == runnersWin }.forEach { give(it.number("id"), 20) }
                    assertEquals(points, frame.get("scores").toList().associate { it.text("userId")!! to it.number("points") })
                    assertEquals(index == 2, frame.get("nextAt").isNull)
                }
            }
            walk(6_000)
        }
        checkPuts()
        val end = watcher.games("matchEnd").single()
        val best = points.values.max()
        assertEquals(points.filterValues { it == best && it > 0 }.keys, end.get("winnerIds").toList().map { it.stringValue() }.toSet())
        assertEquals(end, watcher.lobby.get("results"))
    }

    /** Nobody who walks at the right speed is ever put back. */
    private fun checkPuts() = playing.forEach { player ->
        val frames = player.all("game").map { it.get("payload") }
        var ownId = -1
        val expected = frames.count { frame ->
            if (frame.text("t") == "roundStart") ownId = frame.get("actors").toList().find { it.text("userId") == player.hex }?.number("id") ?: -1
            when (frame.text("t")) {
                "roundStart" -> ownId >= 0
                "caught", "ghostEaten" -> frame.number("id") == ownId && !frame.get("backAt").isNull
                else -> false
            }
        }
        assertEquals(expected, player.games("put").size, player.name)
    }

    @Test
    fun `a snapshot shows the maze as it is now`() {
        startMatch(3)
        walk(10_000)
        val late = world.player("late")
        late.send("""{"type":"joinLobby","lobbyId":"${watcher.lobby.get("lobbyId").stringValue()}","asSpectator":true}""")
        val snapshot = late.games("snapshot").single()
        val eaten = watcher.games("eaten").map { it.number("tile") }.toSet()
        assertTrue(eaten.isNotEmpty())
        val now = snapshot.get("maze").toList().joinToString("") { it.stringValue() }
        Maze.LAYOUT.joinToString("").forEachIndexed { tile, char -> assertEquals(if (tile in eaten) ' ' else char, now[tile]) }
        val newest = watcher.games("positions").flatMap { it.get("snails").toList() }.associate { it.number("id") to (it.get("x") to it.get("y")) }
        val away = snapshot.get("backAtById").properties().map { it.key.toInt() }
        val shown = snapshot.get("actors").toList().associate { it.number("id") to (it.get("x") to it.get("y")) }
        assertEquals(newest - away, shown - away)
        assertTrue(late.games("put").isEmpty())
        assertEquals(start.get("actors").size(), snapshot.get("actors").size())
    }

    @Test
    fun `who leaves - a runner is out, a ghost goes to the computer`() {
        startMatch(4, """"runners":"2","rounds":"3","roundSeconds":"60"""")
        world.pass(3_500)
        val (runner, other) = runners
        val ghost = playing.first { it !in runners }
        val (runnerId, ghostId) = actorOf(runner).number("id") to actorOf(ghost).number("id")
        ghost.send("""{"type":"leaveLobby"}""")
        runner.send("""{"type":"leaveLobby"}""")
        world.pass(100)
        assertEquals(ghostId, watcher.games("replaced").single().number("id"))
        val out = watcher.games("caught").first { it.number("id") == runnerId && it.get("byId").isNull }
        assertTrue(out.number("livesLeft") == 0 && out.get("backAt").isNull)
        playing = playing - runner - ghost
        assertTrue(other in playing)
        toRoundEnd()
        world.pass(6_000)
        assertTrue(actors.mapNotNull { it.text("userId") }.toSet() == playing.map { it.hex }.toSet(), "the next round is without them")
    }

    @Test
    fun `a short connection loss changes nothing, after 10 s the computer takes over`() {
        startMatch(2)
        world.pass(3_000)
        val ghost = playing.first { it !in runners }
        ghost.disconnect()
        world.pass(5_000)
        ghost.connect()
        world.pass(6_000)
        assertTrue(watcher.games("replaced").isEmpty())
        ghost.disconnect()
        world.pass(10_100)
        assertTrue(watcher.games("replaced").size == 1 || watcher.games("roundEnd").isNotEmpty())
    }

    @Test
    fun `a reconnect brings back the place, a refused way puts the snail back`() {
        startMatch(2, """"fillWithBots":false,"rounds":"1"""")
        world.pass(3_100)
        val runner = runners.single()
        val app = apps.getValue(runner)
        app.readFrames()
        assertNull(app.report(8.0, 15.0))
        world.pass(500)
        runner.connect()
        val back = runner.games("put").last()
        assertEquals(listOf(8.0, 15.0), listOf("x", "y").map { back.get(it).doubleValue() })
        assertEquals(runner.games("put")[0].number("number"), back.number("number"), "an app that was there all the time ignores it")

        val before = runner.games("put").size
        assertNull(app.report(1.0, 1.0))
        val refused = runner.games("put").last()
        assertEquals(before + 1, runner.games("put").size)
        assertEquals(listOf(8.0, 15.0), listOf("x", "y").map { refused.get(it).doubleValue() })
        assertNull(app.report(1.0, 1.0), "still on the way, with the old number")
        assertEquals(before + 1, runner.games("put").size)
    }

    @Test
    fun `refused frames`() {
        startMatch(2)
        val anna = playing.first()
        assertNull(apps.getValue(anna).report(1.0, 1.0), "before the start")
        assertEquals("NOT_PLAYER", watcher.game("""{"t":"move","x":1,"y":1,"put":1}"""))
        listOf("""{"t":"move","x":1,"y":1}""", """{"t":"move","x":"1","y":1,"put":1}""", """{"t":"move","x":1e999,"y":1,"put":1}""", """{"t":"turn","round":1,"direction":"UP"}""")
            .forEach { assertEquals("BAD_MESSAGE", anna.game(it), it) }
        assertEquals(1, anna.games("put").size)
    }

    @Test
    fun `no frame of a client ends the match of the others`() {
        val places: (JsonNode) -> List<Any?> = { (-1..21).toList() + listOf(8.5, 9.02, 1e300) }
        world.surviveHostileInput(
            "MAZE_LIVE", players, watcher, "roundStart", settings = """{"roundSeconds":"60"}""",
            HostileFrame("move", "x" to places, "y" to places, "put" to { (1..40).toList() }),
        )
    }
}
