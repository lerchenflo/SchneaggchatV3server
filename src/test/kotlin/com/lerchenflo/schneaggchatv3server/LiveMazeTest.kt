package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.maze.Maze
import com.lerchenflo.schneaggchatv3server.games.live.maze.MazeDirection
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

    private fun LivePlayer.turn(direction: String, number: Int = round) = game("""{"t":"turn","round":$number,"direction":"$direction"}""")

    private fun startMatch(count: Int, settings: String = """"rounds":"3"""") {
        playing = players.take(count)
        val lobbyId = world.lobby("MAZE_LIVE", *playing.toTypedArray())
        assertNull(playing.first().send("""{"type":"setSettings","settings":{$settings}}"""))
        watcher.send("""{"type":"joinLobby","lobbyId":"$lobbyId","asSpectator":true}""")
        world.start(*playing.toTypedArray())
    }

    private fun randomTurns(random: Random) = playing.filter { random.nextInt(3) == 0 }.forEach { it.turn(MazeDirection.entries.random(random).name) }

    private fun toRoundEnd(random: Random = Random(1)) {
        val before = watcher.games("roundEnd").size
        repeat(1_300) {
            if (watcher.games("roundEnd").size == before) {
                randomTurns(random)
                world.pass(100)
            }
        }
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
        assertEquals(6, actors.map { it.number("tile") }.toSet().size)
        assertTrue(playing.all { it.games("roundStart") == watcher.games("roundStart") })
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
        startMatch(count, """"runners":"${1 + random.nextInt(3)}","rounds":"3","roundSeconds":"60"""")
        val points = playing.associate { it.hex to 0 }.toMutableMap()
        fun give(actor: Int, gain: Int) = actors[actor].text("userId")?.let { points[it] = points.getValue(it) + gain }
        repeat(3) { index ->
            val from = watcher.all("game").size
            toRoundEnd(random)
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
            world.pass(6_000)
        }
        val end = watcher.games("matchEnd").single()
        val best = points.values.max()
        assertEquals(points.filterValues { it == best && it > 0 }.keys, end.get("winnerIds").toList().map { it.stringValue() }.toSet())
        assertEquals(end, watcher.lobby.get("results"))
    }

    @Test
    fun `a snapshot shows the maze as it is now`() {
        startMatch(3)
        val random = Random(3)
        repeat(100) { randomTurns(random); world.pass(100) }
        val late = world.player("late")
        late.send("""{"type":"joinLobby","lobbyId":"${watcher.lobby.get("lobbyId").stringValue()}","asSpectator":true}""")
        val snapshot = late.games("snapshot").single()
        val eaten = watcher.games("eaten").map { it.number("tile") }.toSet()
        assertTrue(eaten.isNotEmpty())
        val now = snapshot.get("maze").toList().joinToString("") { it.stringValue() }
        Maze.LAYOUT.joinToString("").forEachIndexed { tile, char -> assertEquals(if (tile in eaten) ' ' else char, now[tile]) }
        val newest = watcher.games("steps").flatMap { it.get("steps").toList() }.groupBy { it.number("id") }.mapValues { it.value.last() }
        val steps = snapshot.get("steps").toList().groupBy { it.number("id") }.mapValues { it.value.last() }
        assertEquals(newest, steps)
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
    fun `refused frames`() {
        startMatch(2)
        val anna = playing.first()
        assertNull(anna.turn("UP"), "also before the start")
        assertEquals("NOT_PLAYER", watcher.turn("UP"))
        listOf(0, 2).forEach { assertEquals("WRONG_ROUND", anna.turn("UP", number = it)) }
        listOf("""{"t":"turn","round":1,"direction":"NORTH"}""", """{"t":"turn","direction":"UP"}""", """{"t":"jump"}""").forEach { assertEquals("BAD_MESSAGE", anna.game(it), it) }
        toRoundEnd()
        assertEquals("WRONG_ROUND", anna.turn("UP"), "the pause")
    }

    @Test
    fun `no frame of a client ends the match of the others`() {
        world.surviveHostileInput(
            "MAZE_LIVE", players, watcher, "roundStart", settings = """{"roundSeconds":"60"}""",
            HostileFrame("turn", "round" to { listOf(it.get("round")) }, "direction" to { MazeDirection.entries.map { direction -> "\"$direction\"" } }),
        )
    }
}
