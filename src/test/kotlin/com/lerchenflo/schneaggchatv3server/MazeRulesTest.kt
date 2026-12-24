package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.maze.Maze
import com.lerchenflo.schneaggchatv3server.games.live.maze.MazeActor
import com.lerchenflo.schneaggchatv3server.games.live.maze.MazeDirection
import com.lerchenflo.schneaggchatv3server.games.live.maze.MazeEndReason
import com.lerchenflo.schneaggchatv3server.games.live.maze.MazeEvent
import com.lerchenflo.schneaggchatv3server.games.live.maze.MazeGhostBot
import com.lerchenflo.schneaggchatv3server.games.live.maze.MazeRound
import com.lerchenflo.schneaggchatv3server.games.live.maze.MazeWays
import com.lerchenflo.schneaggchatv3server.games.live.maze.MazeWinner
import com.lerchenflo.schneaggchatv3server.games.live.walk.Spot
import org.junit.jupiter.api.Test
import kotlin.random.Random
import kotlin.math.hypot
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The maze of Schneaggman and what happens in a round. */
class MazeRulesTest {

    private val tiles = 0 until Maze.ROWS * Maze.COLUMNS
    private val ways = tiles.filter { Maze.charAt(it) != Maze.WALL && !Maze.isHouse(it) }
    private fun waysFrom(tile: Int, isRunner: Boolean = true) = MazeDirection.entries.filter { Maze.neighbour(tile, it, isRunner) != null }
    private val start = 10_000L

    private fun runner(home: Int = Maze.RUNNER_STARTS[0], id: Int = 0) = MazeActor(id, "runner$id", isRunner = true, home)
    private fun ghost(home: Int, id: Int = 1, userId: String? = "ghost$id") = MazeActor(id, userId, isRunner = false, home)
    private fun round(vararg actors: MazeActor, seconds: Int = 90, seed: Int = 1) = MazeRound(actors.toList(), start, start + seconds * 1000L, Random(seed))

    // ── The maze ──

    @Test
    fun `19 x 21 and the same on both sides`() {
        assertEquals(List(21) { 19 }, Maze.LAYOUT.map { it.length })
        assertTrue(Maze.LAYOUT.all { it == it.reversed() })
        assertEquals(setOf('#', '.', 'o', ' ', '='), Maze.LAYOUT.joinToString("").toSet())
        assertEquals(4, Maze.LAYOUT.sumOf { row -> row.count { it == 'o' } })
    }

    @Test
    fun `no dead ends, every dot can be reached, the house only by ghosts`() {
        assertTrue(ways.all { waysFrom(it).size >= 2 }, "${ways.filter { waysFrom(it).size < 2 }}")
        val reached = mutableSetOf(Maze.RUNNER_STARTS[0])
        val waiting = ArrayDeque(reached)
        while (waiting.isNotEmpty()) {
            val tile = waiting.removeFirst()
            waysFrom(tile).map { Maze.neighbour(tile, it, isRunner = true)!! }.filter(reached::add).forEach(waiting::add)
        }
        assertEquals(ways.toSet(), reached)
        assertTrue(Maze.HOUSE.all { Maze.distancesTo(Maze.RUNNER_STARTS).containsKey(it) }, "ghosts get out")
    }

    @Test
    fun `one tunnel through the side`() {
        val left = tiles.filter { it % 19 == 0 && Maze.charAt(it) != '#' }.single()
        assertEquals(left + 18, Maze.neighbour(left, MazeDirection.LEFT, isRunner = true))
        assertEquals(left, Maze.neighbour(left + 18, MazeDirection.RIGHT, isRunner = true))
        assertTrue(Maze.isWrap(left, left + 18) && Maze.isWrap(left + 18, left) && !Maze.isWrap(left, left + 1))
    }

    // ── Ways ──

    private val runnerWays = MazeWays(isRunner = true)
    private fun at(row: Int, column: Double) = Spot(column, row.toDouble())

    @Test
    fun `straight, back and around one corner, never through a wall`() {
        assertEquals(listOf(at(19, 3.0)), runnerWays.between(at(19, 1.4), at(19, 3.0)))
        assertEquals(listOf(at(19, 1.4)), runnerWays.between(at(19, 3.0), at(19, 1.4)))
        assertEquals(listOf(at(19, 5.0), Spot(5.0, 18.7)), runnerWays.between(at(19, 5.4), Spot(5.0, 18.7)), "over the corner")
        assertNull(runnerWays.between(at(1, 3.0), at(1, 5.0)), "a wall in between")
        assertNull(runnerWays.between(at(1, 3.0), at(1, 3.4)), "into a wall")
        assertNull(runnerWays.between(at(19, 5.4), Spot(5.4, 18.6)), "beside the way")
        assertNull(runnerWays.between(at(19, 1.0), at(1, 1.0)), "walls on the straight way")
        listOf(Spot(-5.0, 9.0), Spot(3.0, 25.0), Spot(1e300, 1.0)).forEach { assertNull(runnerWays.between(at(19, 1.0), it), "$it") }
        assertEquals(listOf(at(19, 2.0)), runnerWays.between(at(19, 1.4), Spot(2.01, 18.99)), "rounded positions are put on the line")
    }

    @Test
    fun `through the tunnel in both directions`() {
        assertEquals(listOf(at(9, -0.5), at(9, 18.5), at(9, 18.0)), runnerWays.between(at(9, 0.0), at(9, 18.0)))
        assertEquals(listOf(at(9, 18.5), at(9, -0.5), at(9, 0.2)), runnerWays.between(at(9, 18.3), at(9, 0.2)))
        assertEquals(1.0, runnerWays.distance(at(9, 0.0), at(9, 18.0)), 0.001)
    }

    @Test
    fun `only ghosts go through the door`() {
        val (outside, inside) = Maze.spotOf(Maze.tileAt(7, 9)) to Maze.spotOf(Maze.HOUSE[0])
        assertNull(runnerWays.between(outside, inside))
        assertEquals(listOf(inside), MazeWays(isRunner = false).between(outside, inside))
    }

    // ── Moves ──

    /** Reports a straight way to [tile] in time, 50 ms at a time, and gives back what happened. */
    private fun MazeRound.walkTo(actor: MazeActor, tile: Int, from: Long, millisPerTile: Long = 190): List<MazeEvent> {
        val begin = actor.spot
        val end = Maze.spotOf(tile)
        val millis = hypot(end.x - begin.x, end.y - begin.y) * millisPerTile
        val events = advance(from).toMutableList()
        var walked = 0L
        while (walked < millis) {
            walked += 50
            val part = (walked / millis).coerceAtMost(1.0)
            assertTrue(report(actor, Spot(begin.x + (end.x - begin.x) * part, begin.y + (end.y - begin.y) * part), from + walked))
            events += advance(from + walked)
        }
        return events
    }

    @Test
    fun `walks where the app says and is told to everybody every 50 ms`() {
        val runner = runner(home = Maze.tileAt(19, 5))
        val round = round(runner)
        val moved = round.walkTo(runner, Maze.tileAt(19, 9), from = start).filterIsInstance<MazeEvent.Moved>()
        assertEquals(Maze.spotOf(Maze.tileAt(19, 9)), runner.spot)
        assertEquals((1..16).map { start + it * 50L }, moved.map { it.at })
        assertTrue(moved.zipWithNext().all { (a, b) -> a.snails.single().x < b.snails.single().x })
        assertTrue(round.advance(start + 5_000).none { it is MazeEvent.Moved }, "standing still is not told")
    }

    @Test
    fun `nothing before the start, a way through walls is refused, too fast is refused in the end`() {
        val runner = runner(home = Maze.tileAt(19, 5))
        val round = round(runner)
        round.report(runner, Spot(6.0, 19.0), start - 100)
        round.advance(start + 500)
        assertEquals(Maze.spotOf(runner.home), runner.spot)
        assertFalse(round.report(runner, Spot(5.0, 1.0), start + 500))
        assertTrue(round.report(runner, Spot(9.0, 19.0), start + 500))
        assertFalse(round.report(runner, Spot(5.0, 19.0), start + 500), "8 tiles at once")
        round.advance(start + 5_000)
        assertEquals(Maze.spotOf(runner.home), runner.spot, "nothing is walked after a refusal")
    }

    @Test
    fun `computer ghosts walk at their speed, only on ways`() {
        val ghosts = Array(4) { ghost(Maze.HOUSE[it], it + 1, userId = null) }
        val moved = round(runner(), *ghosts).advance(start + 4_000).filterIsInstance<MazeEvent.Moved>()
        val ways = MazeWays(isRunner = false)
        ghosts.forEach { ghost ->
            val spots = moved.takeWhile { it.at < start + 2_000 }.flatMap { it.snails }.filter { it.id == ghost.id }.map { Spot(it.x, it.y) }
            spots.zipWithNext().forEach { (a, b) ->
                assertTrue(ways.between(a, b) != null, "$a $b")
                assertTrue(ways.distance(a, b) <= 0.26, "$a $b")
            }
        }
    }

    @Test
    fun `a ghost left between two tiles is played on by the computer`() {
        val ghost = ghost(Maze.tileAt(19, 1))
        val round = round(runner(), ghost)
        round.report(ghost, Spot(2.4, 19.0), start)
        round.advance(start + 500)
        assertEquals(Spot(2.4, 19.0), ghost.spot)
        round.leave(ghost)
        val events = round.advance(start + 3_000)
        assertTrue(events.any { it is MazeEvent.Replaced })
        assertTrue(events.filterIsInstance<MazeEvent.Moved>().size > 40)
    }

    // ── Dots, power, touches ──

    @Test
    fun `eats what is on the way`() {
        val runner = runner(home = Maze.tileAt(15, 9))
        val eaten = round(runner).walkTo(runner, Maze.tileAt(15, 7), from = start).filterIsInstance<MazeEvent.Eaten>()
        assertEquals(listOf(Maze.tileAt(15, 8), Maze.tileAt(15, 7)), eaten.map { it.tile })
        assertEquals(Maze.LAYOUT.sumOf { row -> row.count { it == '.' || it == 'o' } } - 2, eaten.last().dotsLeft)
    }

    @Test
    fun `nobody passes a dot or a ghost unseen when all reports come at once`() {
        val runner = runner(home = Maze.tileAt(19, 5))
        val ghost = ghost(Maze.tileAt(19, 7))
        val round = round(runner, ghost)
        round.advance(start + 1_000)
        assertTrue(round.report(runner, Spot(9.0, 19.0), start + 1_000))
        val events = round.advance(start + 2_000)
        assertEquals(1, events.count { it is MazeEvent.Caught })
        assertEquals(listOf(Maze.tileAt(19, 6), Maze.tileAt(19, 7)), events.filterIsInstance<MazeEvent.Eaten>().map { it.tile })
    }

    @Test
    fun `caught three times is out - back after 2 s and safe for 2 more`() {
        val runner = runner(home = Maze.tileAt(19, 5))
        val round = round(runner, ghost(Maze.tileAt(19, 5)))
        val events = round.advance(start + 30_000)
        val caught = events.filterIsInstance<MazeEvent.Caught>()
        assertEquals(3, caught.size)
        assertTrue(caught[2].backAt == null && runner.isOut)
        assertEquals(4_000, caught[1].backAt!! - caught[0].backAt!!)
        assertEquals(listOf(caught[0].backAt, caught[1].backAt), events.filterIsInstance<MazeEvent.Moved>().filter { moved -> moved.snails.any { it.id == 0 } }.map { it.at }, "shown again when it is back")
        assertEquals(MazeEvent.Ended(MazeWinner.GHOSTS, MazeEndReason.CAUGHT), events.last())
        assertTrue(round.advance(start + 60_000).isEmpty(), "nothing after the end")
    }

    @Test
    fun `the view of the runner counts - a ghost is where it was 150 ms ago`() {
        val runner = runner(home = Maze.tileAt(19, 5))
        val ghost = ghost(Maze.tileAt(19, 8))
        val round = round(runner, ghost)
        val events = round.walkTo(ghost, Maze.tileAt(19, 5), from = start, millisPerTile = 200) + round.advance(start + 1_000)
        val caught = events.filterIsInstance<MazeEvent.Caught>().single()
        // 2.4 tiles are walked after 480 ms
        assertEquals(start + 500 + 150 + 2_000, caught.backAt)
    }

    @Test
    fun `what the app sent before it was caught does not move it at home`() {
        val runner = runner(home = Maze.tileAt(19, 5))
        val round = round(runner, ghost(Maze.tileAt(19, 5)))
        round.advance(start + 100)
        assertTrue(round.report(runner, Spot(6.0, 19.0), start + 200), "away: ignored")
        round.advance(start + 3_000)
        assertEquals(Maze.spotOf(runner.home), runner.spot)
    }

    @Test
    fun `a big dot scares all ghosts, who is touched goes home for 3 s`() {
        val runner = runner(home = Maze.tileAt(4, 1))
        val ghost = ghost(Maze.tileAt(3, 1))
        val other = ghost(Maze.tileAt(5, 17), id = 2, userId = null)
        val round = round(runner, ghost, other)
        val events = round.walkTo(runner, Maze.tileAt(3, 1), from = start) + round.advance(start + 2_000)
        val power = events.filterIsInstance<MazeEvent.Power>().single()
        assertEquals(start + 100 + 7_000, power.until, "half a tile")
        val eaten = events.filterIsInstance<MazeEvent.GhostEaten>().single()
        assertTrue(events.none { it is MazeEvent.Caught })
        assertTrue(!ghost.isThere(eaten.backAt - 1) && ghost.isThere(eaten.backAt))
        assertEquals(Maze.spotOf(ghost.home), ghost.spot)
        val slow = events.filterIsInstance<MazeEvent.Moved>().filter { it.at in start + 1_000..start + 2_000 }.flatMap { it.snails }.filter { it.id == 2 }.map { Spot(it.x, it.y) }
        val walked = slow.zipWithNext().sumOf { (a, b) -> runnerWays.distance(a, b) }
        assertTrue(walked in 2.6..3.2, "about 3 tiles in a second: $walked")
    }

    @Test
    fun `the time ends it for the ghosts, the last dot for the runners`() {
        val ended = round(runner(), seconds = 60).advance(start + 60_000).last()
        assertEquals(MazeEvent.Ended(MazeWinner.GHOSTS, MazeEndReason.TIME), ended)

        val runner = runner()
        val round = round(runner, seconds = 3_600)
        val random = Random(1)
        var time = start
        var last: MazeEvent? = null
        while (last !is MazeEvent.Ended) {
            if (runner.walker.goal == runner.spot) {
                val next = Maze.neighbour(runner.tile, waysFrom(runner.tile).random(random), isRunner = true)!!
                assertTrue(round.report(runner, Maze.spotOf(next), time))
            }
            time += 50
            last = round.advance(time).lastOrNull()
        }
        assertEquals(MazeEvent.Ended(MazeWinner.RUNNERS, MazeEndReason.CLEARED), last)
        assertTrue(round.maze.none { row -> '.' in row || 'o' in row })
    }

    @Test
    fun `a late timer changes nothing`() {
        fun play(pause: Long): List<MazeEvent.Moved> {
            val round = round(runner(), ghost(Maze.HOUSE[0], 1, null), ghost(Maze.HOUSE[1], 2, null), seed = 5)
            return (1..(20_000 / pause)).flatMap { round.advance(start + it * pause) }.filterIsInstance<MazeEvent.Moved>()
        }
        assertEquals(play(50), play(1_000))
    }

    @Test
    fun `computer ghosts leave the house, catch a runner who stands still and stay out`() {
        repeat(30) { seed ->
            val runner = runner(home = Maze.tileAt(19, 5))
            val round = round(runner, *Array(4) { ghost(Maze.HOUSE[it], it + 1, userId = null) }, seed = seed)
            val events = round.advance(start + 90_000)
            assertEquals(MazeEvent.Ended(MazeWinner.GHOSTS, MazeEndReason.CAUGHT), events.last(), "seed $seed")
            events.filterIsInstance<MazeEvent.Moved>().flatMap { it.snails }.groupBy { it.id }.values.forEach { spots ->
                assertTrue(spots.map { Maze.isHouse(Maze.tileOf(Spot(it.x, it.y))) }.zipWithNext().none { (before, after) -> !before && after })
            }
        }
    }

    @Test
    fun `computer ghosts run away while they are scared`() {
        val runner = Maze.tileAt(11, 9)
        val near = Maze.distancesTo(listOf(runner))
        val ghost = ghost(Maze.tileAt(11, 7), userId = null)
        val choices = (1..200).map { MazeGhostBot.chooseDirection(ghost, Maze.tileAt(11, 7), listOf(runner), isScared = true, Random(it)) }
        val away = choices.count { near.getValue(Maze.neighbour(Maze.tileAt(11, 7), it!!, isRunner = false)!!) > near.getValue(Maze.tileAt(11, 7)) }
        assertTrue(away > 150, "$away")
    }
}
