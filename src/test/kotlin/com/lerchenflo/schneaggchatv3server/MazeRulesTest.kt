package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.maze.Maze
import com.lerchenflo.schneaggchatv3server.games.live.maze.MazeActor
import com.lerchenflo.schneaggchatv3server.games.live.maze.MazeDirection
import com.lerchenflo.schneaggchatv3server.games.live.maze.MazeEndReason
import com.lerchenflo.schneaggchatv3server.games.live.maze.MazeEvent
import com.lerchenflo.schneaggchatv3server.games.live.maze.MazeGhostBot
import com.lerchenflo.schneaggchatv3server.games.live.maze.MazeRound
import com.lerchenflo.schneaggchatv3server.games.live.maze.MazeWinner
import com.lerchenflo.schneaggchatv3server.games.live.maze.endsAt
import org.junit.jupiter.api.Test
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The maze of Schneaggman and what happens in a round. */
class MazeRulesTest {

    private val tiles = 0 until Maze.ROWS * Maze.COLUMNS
    private val ways = tiles.filter { Maze.charAt(it) != Maze.WALL && !Maze.isHouse(it) }
    private fun waysFrom(tile: Int, isRunner: Boolean = true) = MazeDirection.entries.filter { Maze.neighbour(tile, it, isRunner) != null }
    private val start = 10_000L

    private fun runner(home: Int = Maze.RUNNER_STARTS[0], id: Int = 0) = MazeActor(id, "runner$id", isRunner = true, home, start)
    private fun ghost(home: Int, id: Int = 1, userId: String? = "ghost$id") = MazeActor(id, userId, isRunner = false, home, start)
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

    // ── Moves ──

    @Test
    fun `steps come 100 ms early and fit together`() {
        val actors = arrayOf(runner(), ghost(Maze.HOUSE[0], 1, null), ghost(Maze.HOUSE[1], 2, null))
        val round = round(*actors)
        val last = mutableMapOf<Int, MazeEvent.Stepped>()
        var time = start - 3_000
        while (time < start + 20_000) {
            time += 50
            for (event in round.advance(time).filterIsInstance<MazeEvent.Stepped>()) {
                val step = event.step
                val before = last.put(step.id, event)?.step
                assertTrue(step.at >= start)
                assertTrue(step.at - time <= 100 || step.from == step.to, "$step at $time")
                if (before != null && step.at > before.endsAt) assertTrue(before.from == before.to || step.from == step.to, "$before $step")
                if (before != null && step.at == before.endsAt) assertEquals(before.to, step.from)
                if (step.from != step.to) assertTrue(waysFrom(step.from, isRunner = step.id == 0).any { Maze.neighbour(step.from, it, step.id == 0) == step.to })
            }
        }
        assertEquals(setOf(0, 1, 2), last.keys)
    }

    @Test
    fun `keeps going, a turn waits until it is possible`() {
        val runner = runner(home = Maze.tileAt(11, 9))
        val round = round(runner)
        round.turn(runner, MazeDirection.UP)
        round.advance(start + 190 * 4 + 50)
        assertEquals(Maze.tileAt(11, 5), runner.step.from, "no way up before column 5")
        assertEquals(Maze.tileAt(10, 5), runner.step.to)
        assertNull(runner.wanted)
        round.turn(runner, MazeDirection.DOWN)
        round.advance(start + 190 * 6)
        assertEquals(MazeDirection.DOWN, runner.direction, "turning around is allowed")
    }

    @Test
    fun `stands still at a wall and is told only once`() {
        val runner = runner(home = Maze.tileAt(19, 6))
        val round = round(runner)
        val steps = round.advance(start + 5_000).filterIsInstance<MazeEvent.Stepped>().map { it.step }
        assertEquals(listOf(Maze.tileAt(19, 5), Maze.tileAt(19, 5)), steps.map { it.to })
        round.turn(runner, MazeDirection.RIGHT)
        val next = round.advance(start + 5_050).filterIsInstance<MazeEvent.Stepped>().single().step
        assertEquals(start + 5_050, next.at, "at once")
    }

    @Test
    fun `through the tunnel`() {
        val left = Maze.tileAt(9, 0)
        val runner = runner(home = left)
        val round = round(runner, ghost(left + 17))
        val steps = round.advance(start).filterIsInstance<MazeEvent.Stepped>().filter { it.step.id == 0 }
        assertEquals(listOf(left + 18 to true), steps.map { it.step.to to it.step.isWrap })
        val caught = round.advance(start + 400).filterIsInstance<MazeEvent.Caught>()
        assertEquals(1, caught.size, "also touches there")
    }

    // ── Dots, power, touches ──

    @Test
    fun `eats what is on the way`() {
        val runner = runner(home = Maze.tileAt(15, 9))
        val eaten = round(runner).advance(start + 400).filterIsInstance<MazeEvent.Eaten>()
        assertEquals(listOf(Maze.tileAt(15, 8), Maze.tileAt(15, 7)), eaten.map { it.tile })
        assertEquals(Maze.LAYOUT.sumOf { row -> row.count { it == '.' || it == 'o' } } - 2, eaten.last().dotsLeft)
    }

    @Test
    fun `caught three times is out - back after 2 s and safe for 2 more`() {
        // Both walk the same way, the runner into the ghost that stands at the wall
        val runner = runner(home = Maze.tileAt(19, 7))
        val ghost = ghost(Maze.tileAt(19, 5))
        val round = round(runner, ghost)
        val events = round.advance(start + 30_000)
        val caught = events.filterIsInstance<MazeEvent.Caught>()
        assertEquals(3, caught.size)
        assertTrue(caught[2].backAt == null && runner.isOut)
        assertTrue(caught[1].backAt!! - caught[0].backAt!! >= 4_000)
        assertEquals(MazeEvent.Ended(MazeWinner.GHOSTS, MazeEndReason.CAUGHT), events.last())
        assertTrue(round.advance(start + 60_000).isEmpty(), "nothing after the end")
    }

    @Test
    fun `a big dot scares all ghosts, who is touched goes home for 3 s`() {
        val runner = runner(home = Maze.tileAt(4, 1))
        runner.direction = MazeDirection.UP
        val ghost = ghost(Maze.tileAt(1, 1)).also { it.direction = MazeDirection.DOWN }
        val other = ghost(Maze.tileAt(5, 17), id = 2)
        val round = round(runner, ghost, other)
        val events = round.advance(start + 1_000)
        val power = events.filterIsInstance<MazeEvent.Power>().single()
        // The step of 190 ms is over at the tick after it
        assertEquals(start + 200 + 7_000, power.until)
        val eaten = events.filterIsInstance<MazeEvent.GhostEaten>().single()
        assertTrue(events.none { it is MazeEvent.Caught })
        assertTrue(!ghost.isThere(eaten.backAt - 1) && ghost.isThere(eaten.backAt))
        assertEquals(ghost.home, ghost.step.to)
        val slow = events.filterIsInstance<MazeEvent.Stepped>().map { it.step }.filter { it.id == 2 && it.at > start + 200 }
        assertTrue(slow.isNotEmpty() && slow.all { it.millis == 320L }, "$slow")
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
            time += 50
            if (runner.next == null) round.turn(runner, waysFrom(runner.step.to).random(random))
            last = round.advance(time).lastOrNull()
        }
        assertEquals(MazeEvent.Ended(MazeWinner.RUNNERS, MazeEndReason.CLEARED), last)
        assertTrue(round.maze.none { row -> '.' in row || 'o' in row })
    }

    @Test
    fun `a late timer changes nothing`() {
        fun play(pause: Long): List<MazeEvent.Stepped> {
            val round = round(runner(), ghost(Maze.HOUSE[0], 1, null), ghost(Maze.HOUSE[1], 2, null), seed = 5)
            return (1..(20_000 / pause)).flatMap { round.advance(start + it * pause) }.filterIsInstance<MazeEvent.Stepped>()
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
            assertTrue(events.filterIsInstance<MazeEvent.Stepped>().none { !Maze.isHouse(it.step.from) && Maze.isHouse(it.step.to) })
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
