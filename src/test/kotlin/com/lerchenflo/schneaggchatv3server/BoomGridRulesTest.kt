package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.boomgrid.BoomChoice
import com.lerchenflo.schneaggchatv3server.games.live.boomgrid.BoomGrid
import com.lerchenflo.schneaggchatv3server.games.live.boomgrid.BoomGridBot
import com.lerchenflo.schneaggchatv3server.games.live.boomgrid.BoomPlayer
import com.lerchenflo.schneaggchatv3server.games.live.boomgrid.distanceOf
import com.lerchenflo.schneaggchatv3server.games.live.boomgrid.gridSizeFor
import com.lerchenflo.schneaggchatv3server.games.live.boomgrid.resolveMoves
import com.lerchenflo.schneaggchatv3server.games.live.boomgrid.ringOf
import org.junit.jupiter.api.Test
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The rules of Boom Grid, without a match around them. Tiles are row * 6 + column. */
class BoomGridRulesTest {

    /** Where everybody is after the moves. */
    private fun moved(from: Map<String, Int>, vararg targets: Pair<String, Int>): Map<String, Int> =
        resolveMoves(from, targets.toMap()).associate { it.userId to it.to }

    private fun grid(vararg tiles: Pair<String, Int>, turn: Int = 1, rings: Int = 0) =
        BoomGrid(tiles.map { (userId, tile) -> BoomPlayer(userId, tile) }, turn, rings)

    private fun move(tile: Int, bomb: Int? = null) = BoomChoice(tile, bomb)
    private fun bomb(tile: Int) = BoomChoice(null, tile)

    // ── Bounces ──

    @Test
    fun `free tiles are free, also right behind somebody who goes on`() {
        assertEquals(mapOf("a" to 1, "b" to 2), moved(mapOf("a" to 0, "b" to 1), "a" to 1, "b" to 2))
        val circle = mapOf("a" to 0, "b" to 1, "c" to 7, "d" to 6)
        assertEquals(mapOf("a" to 1, "b" to 7, "c" to 6, "d" to 0), moved(circle, "a" to 1, "b" to 7, "c" to 6, "d" to 0))
    }

    @Test
    fun `two or more to the same tile all go back`() {
        assertEquals(mapOf("a" to 0, "b" to 2), moved(mapOf("a" to 0, "b" to 2), "a" to 1, "b" to 1))
        val around = mapOf("a" to 1, "b" to 6, "c" to 8, "d" to 13)
        assertEquals(around, moved(around, "a" to 7, "b" to 7, "c" to 7, "d" to 7))
    }

    @Test
    fun `nobody swaps tiles`() {
        val both = mapOf("a" to 0, "b" to 1)
        assertEquals(both, moved(both, "a" to 1, "b" to 0))
    }

    @Test
    fun `not onto somebody who stays`() {
        assertEquals(mapOf("a" to 0, "b" to 1), moved(mapOf("a" to 0, "b" to 1), "a" to 1))
    }

    @Test
    fun `who bounced back stops everybody behind, one after the other`() {
        val row = mapOf("a" to 0, "b" to 1, "c" to 2, "d" to 3, "e" to 5)
        assertEquals(row, moved(row, "a" to 1, "b" to 2, "c" to 3, "d" to 4, "e" to 4))
    }

    @Test
    fun `random moves - nobody shares or swaps a tile, and nobody goes back without a reason`() {
        val random = Random(1)
        repeat(20_000) {
            val from = (0 until 36).shuffled(random).take(random.nextInt(2, 9)).mapIndexed { index, tile -> "p$index" to tile }.toMap()
            val targets = from.filterValues { random.nextInt(4) > 0 }.mapValues { (_, tile) -> (0 until 36).filter { distanceOf(it, tile) == 1 }.random(random) }
            val moves = resolveMoves(from, targets)
            val to = moves.associate { it.userId to it.to }
            assertEquals(from.size, to.values.toSet().size, "$from $targets")
            assertTrue(moves.all { it.to == it.from || it.to == it.target })
            for (a in moves) for (b in moves) if (a != b) assertTrue(a.to != b.from || b.to != a.from || a.to == a.from, "$a swaps with $b")
            moves.filter { it.to != it.target }.forEach { back ->
                assertTrue(moves.any { it != back && (it.to == back.target || it.target == back.target || it.from == back.target && it.target == back.from) }, "$back in $moves")
            }
        }
    }

    // ── What may be chosen ──

    @Test
    fun `one tile up, down, left or right`() {
        val grid = grid("a" to 14, "b" to 35)
        assertEquals(setOf(8, 20, 13, 15), (-2..40).filter { grid.isAllowed("a", move(it)) }.toSet())
        assertEquals(setOf(29, 34), (-2..40).filter { grid.isAllowed("b", move(it)) }.toSet())
        val edge = grid("a" to 5, "b" to 6)
        assertTrue(!edge.isAllowed("a", move(6)) && !edge.isAllowed("b", move(5)), "not around the edge")
        assertTrue(grid.isAllowed("a", BoomChoice(null, null)))
    }

    @Test
    fun `nothing goes to a ring that is gone, ghosts don't move`() {
        val grid = grid("a" to 7, "b" to 28, rings = 1)
        assertEquals(setOf(8, 13), (0..35).filter { grid.isAllowed("a", move(it)) }.toSet())
        assertEquals((0..35).filter { ringOf(it) >= 1 }, (-5..50).filter { grid.isAllowed("a", bomb(it)) })
        val ghost = BoomGrid(listOf(BoomPlayer("a", 14, outIn = 1), BoomPlayer("b", 0)))
        assertTrue(ghost.isAllowed("a", bomb(0)) && !ghost.isAllowed("a", move(15)))
    }

    @Test
    fun `the rings`() {
        assertEquals(listOf(20, 12, 4), (0..2).map { ring -> (0 until 36).count { ringOf(it) == ring } })
        assertEquals(setOf(14, 15, 20, 21), (0 until 36).filter { ringOf(it) == 2 }.toSet())
    }

    // ── A turn ──

    @Test
    fun `bombs hit where somebody is after the moves, only that tile`() {
        val outcome = grid("a" to 14, "b" to 0, "c" to 30, "d" to 35).reveal(mapOf("a" to move(15, bomb = 14), "b" to bomb(15), "c" to bomb(34), "d" to bomb(6)), emptySet())
        assertEquals(listOf("a"), outcome.hitIds)
        assertEquals(listOf(14, 15, 34, 6), outcome.bombs.map { it.tile })
        val ghost = outcome.next.players.first()
        assertEquals(listOf(15, 1, false), listOf(ghost.tile, ghost.outIn, ghost.isAlive))
        assertTrue(!outcome.isOver && outcome.next.turn == 2)
    }

    @Test
    fun `who bounced back is hit on the old tile`() {
        val outcome = grid("a" to 0, "b" to 2, "c" to 30).reveal(mapOf("a" to move(1), "b" to move(1), "c" to bomb(0)), emptySet())
        assertEquals(listOf("a"), outcome.hitIds)
    }

    @Test
    fun `the own bomb hits too, and ghosts still throw one`() {
        val ghost = BoomGrid(listOf(BoomPlayer("ghost", 3, outIn = 1), BoomPlayer("a", 14), BoomPlayer("b", 0), BoomPlayer("c", 35)), turn = 2)
        val outcome = ghost.reveal(mapOf("ghost" to bomb(0), "a" to bomb(14)), emptySet())
        assertEquals(listOf("a", "b"), outcome.hitIds)
        assertEquals("c", outcome.next.winnerId)
        assertEquals(listOf("a", "b", "c"), outcome.moves.map { it.userId }, "a ghost has no move")
    }

    @Test
    fun `the outer ring falls after turns 3 and 6, then never again`() {
        val inside = arrayOf("a" to 14, "b" to 21)
        assertEquals(listOf(3, 6), (1..20).filter { grid(*inside, turn = it).fallsAfter })
        val third = grid(*inside, "c" to 0, "d" to 7, turn = 3).reveal(mapOf("d" to move(1)), emptySet())
        assertEquals(listOf("c", "d"), third.fallenIds, "also who has just moved there")
        assertEquals(1, third.next.rings)
        val sixth = grid(*inside, "c" to 7, turn = 6, rings = 1).reveal(emptyMap(), emptySet())
        assertEquals(listOf(listOf("c"), 2), listOf(sixth.fallenIds, sixth.next.rings))
        val late = grid(*inside, turn = 9, rings = 2).reveal(emptyMap(), emptySet())
        assertTrue(!late.ringFalls && late.next.rings == 2)
    }

    @Test
    fun `the last one after the bombs wins, before the ring could fall`() {
        val outcome = grid("a" to 0, "b" to 14, turn = 3).reveal(mapOf("a" to bomb(14)), emptySet())
        assertTrue(outcome.isOver && !outcome.ringFalls && outcome.fallenIds.isEmpty())
        assertEquals("a", outcome.next.winnerId)
    }

    @Test
    fun `the falling ring can decide it too`() {
        val won = grid("a" to 0, "b" to 14, turn = 3).reveal(emptyMap(), emptySet())
        assertTrue(won.isOver && won.ringFalls)
        assertEquals("b", won.next.winnerId)
        val draw = grid("a" to 0, "b" to 5, turn = 3).reveal(emptyMap(), emptySet())
        assertTrue(draw.isOver)
        assertNull(draw.next.winnerId)
    }

    @Test
    fun `nobody left or twenty turns is a draw`() {
        val both = grid("a" to 0, "b" to 35).reveal(mapOf("a" to bomb(35), "b" to bomb(0)), emptySet())
        assertTrue(both.isOver)
        assertNull(both.next.winnerId)
        val inside = arrayOf("a" to 14, "b" to 21)
        assertTrue(!grid(*inside, turn = 19, rings = 2).reveal(emptyMap(), emptySet()).isOver)
        val last = grid(*inside, turn = 20, rings = 2).reveal(emptyMap(), emptySet())
        assertTrue(last.isOver)
        assertNull(last.next.winnerId)
    }

    @Test
    fun `who left stands still, throws nothing and is out`() {
        val outcome = grid("a" to 0, "b" to 14, "c" to 1).reveal(mapOf("a" to move(6, bomb = 14), "c" to move(0, bomb = 0)), setOf("a"))
        assertEquals(listOf("a"), outcome.leftIds)
        assertEquals(mapOf("a" to 0, "b" to 14, "c" to 1), outcome.moves.associate { it.userId to it.to }, "still in the way")
        assertEquals(listOf("c"), outcome.bombs.map { it.userId })
        assertTrue(outcome.hitIds.isEmpty() && !outcome.isOver)
    }

    @Test
    fun `the grid grows with the players, and rings fall until the middle is left`() {
        assertEquals(listOf(6, 6, 7, 7, 8, 8, 9, 9), listOf(2, 8, 9, 10, 11, 13, 14, 16).map(::gridSizeFor))
        for ((size, tilesLeft) in listOf(6 to 4, 7 to 9, 8 to 4, 9 to 9)) {
            val grid = BoomGrid(listOf(BoomPlayer("a", 0), BoomPlayer("b", 1)), size = size)
            val falls = (1..20).filter { turn -> grid.copy(turn = turn).fallsAfter }
            assertEquals(listOf(3, 6, 9).take((size - 2) / 2), falls)
            assertEquals(tilesLeft, (0 until size * size).count { ringOf(it, size) >= falls.size })
        }
    }

    @Test
    fun `everybody starts on another tile, spread out`() {
        repeat(500) { seed ->
            for (count in 2..8) {
                val tiles = BoomGrid.start(Random(seed), List(count) { "p$it" }).players.map { it.tile }
                assertEquals(count, tiles.toSet().size)
                val nearest = tiles.flatMapIndexed { index, tile -> tiles.drop(index + 1).map { distanceOf(tile, it) } }.min()
                assertTrue(nearest >= if (count <= 3) 4 else 2, "$count players: $tiles")
            }
        }
        repeat(200) { seed ->
            for (count in 9..16) {
                val grid = BoomGrid.start(Random(seed), List(count) { "p$it" })
                val tiles = grid.players.map { it.tile }
                assertEquals(count, tiles.toSet().size)
                assertTrue(tiles.all { it in 0 until grid.size * grid.size })
            }
        }
        assertTrue((1..50).map { BoomGrid.start(Random(it), listOf("a", "b")) }.toSet().size > 40)
    }

    // ── Several rounds, and nobody may stand still ──

    @Test
    fun `points are how many were out before, the same for the same turn`() {
        val end = BoomGrid(listOf(BoomPlayer("missing", 0, outIn = 0), BoomPlayer("a", 1, outIn = 2), BoomPlayer("b", 2, outIn = 2), BoomPlayer("c", 3, outIn = 5), BoomPlayer("d", 14)))
        assertEquals(listOf(0, 1, 1, 3, 4), end.players.map(end::pointsOf))
        val draw = BoomGrid(listOf(BoomPlayer("a", 14), BoomPlayer("b", 21)))
        assertEquals(listOf(0, 0), draw.players.map(draw::pointsOf))
        val start = BoomGrid.start(Random(1), listOf("a", "b", "c"), missingIds = setOf("b"))
        assertEquals(listOf(true, false, true), start.players.map { it.isAlive })
    }

    @Test
    fun `whoever stands still is pushed to a tile next to them`() {
        val grid = grid("a" to 14, "b" to 28, "c" to 7, rings = 1).copy(mustMove = true)
        val pushedTo = (1..200).map { seed ->
            val outcome = grid.reveal(mapOf("b" to move(27), "c" to bomb(20)), setOf("c"), Random(seed))
            assertEquals(listOf(27, 7), outcome.moves.drop(1).map { it.target }, "who moves or left is not pushed")
            outcome.moves.first().target
        }
        assertEquals(setOf(8, 13, 15, 20), pushedTo.toSet())
        val corner = grid("a" to 7, "b" to 28, rings = 1).copy(mustMove = true)
        assertEquals(setOf(8, 13), (1..50).map { corner.reveal(mapOf("a" to bomb(21)), emptySet(), Random(it)).moves.first().target }.toSet(), "never off the grid, also with a bomb and no move")
        assertEquals(14, grid("a" to 14, "b" to 28).reveal(emptyMap(), emptySet()).moves.first().target)
    }

    @Test
    fun `then nobody aims at a tile somebody stands on, bots neither`() {
        val ghost = BoomPlayer("ghost", 0, outIn = 1)
        val grid = BoomGrid(listOf(BoomPlayer("a", 14), BoomPlayer("b", 21), ghost), mustMove = true)
        for (userId in listOf("a", "ghost")) assertEquals((0..35).toSet() - setOf(14, 21), (0..35).filter { grid.isAllowed(userId, bomb(it)) }.toSet(), userId)
        assertTrue(grid.copy(mustMove = false).isAllowed("a", bomb(21)))
        repeat(500) { seed ->
            val crowd = BoomGrid.start(Random(seed), List(8) { "p$it" }, mustMove = true)
            crowd.players.forEach { player ->
                val choice = BoomGridBot.choose(crowd, player.userId, Random(seed))
                assertTrue(choice.move != null && crowd.isAllowed(player.userId, choice), "$choice")
            }
        }
    }
}
