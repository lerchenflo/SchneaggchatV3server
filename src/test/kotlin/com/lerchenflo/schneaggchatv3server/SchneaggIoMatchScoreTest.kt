package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.EndReason
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.IoSlot
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.MatchScore
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.RoundResult
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.SlotResult
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.TeamResult
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Who wins a match of one or more rounds, two teams of one snail. */
class SchneaggIoMatchScoreTest {

    private fun round(winner: Int?, points: Pair<Int, Int> = 10 to 20, land: Int = 5) = RoundResult(
        winnerTeam = winner,
        reason = EndReason.TIMER,
        results = points.toList().mapIndexed { slot, own -> SlotResult(slot, own, kills = 1, landTiles = land) },
        teamResults = points.toList().mapIndexed { team, own -> TeamResult(team, own, isAlive = true) },
    )

    /** Plays the rounds and checks that only the last one decides. */
    private fun match(bestOf: Int, vararg winners: Int?) = MatchScore(bestOf).apply {
        winners.forEach { winner ->
            assertFalse(isDecided)
            add(round(winner))
        }
        assertTrue(isDecided)
    }

    @Test
    fun `a single round decides, a draw too`() {
        assertEquals(1, MatchScore(1).roundsToWin)
        assertEquals(1, match(1, 1).total().winnerTeam)
        assertNull(match(1, null).total().winnerTeam)
    }

    @Test
    fun `best of three ends with the second win`() {
        assertEquals(2, MatchScore(3).roundsToWin)
        assertEquals(0, match(3, 0, 0).total().winnerTeam)
        val score = match(3, 0, 1, 1)
        assertEquals(1, score.total().winnerTeam)
        assertEquals(listOf(1, 2), listOf(0, 1).map(score::roundsWon))
    }

    @Test
    fun `draws count for nobody and five rounds are the most`() {
        assertEquals(0, match(3, null, 0, null, null, 0).total().winnerTeam)
        assertEquals(1, match(3, null, null, 1, null, null).total().winnerTeam)
        assertNull(match(3, 0, 1, null, null, null).total().winnerTeam)
        assertNull(match(3, null, null, null, null, null).total().winnerTeam)
    }

    @Test
    fun `who moves to another slot takes the won rounds and the points along`() {
        fun slot(number: Int) = IoSlot(number, userId = null, standIn = false, team = number, shade = 0, slice = number)
        val score = MatchScore(3)
        score.add(round(0, points = 30 to 10))
        score.move(old = slot(0), new = slot(1))
        assertEquals(listOf(0, 1), listOf(0, 1).map(score::roundsWon))
        score.add(round(1, points = 1 to 2))
        assertTrue(score.isDecided)
        assertEquals(1, score.total().winnerTeam)
        assertEquals(listOf(11, 32), score.total().results.map { it.points })
        assertEquals(listOf(0, 1), score.total().results.map { it.slot })
    }

    @Test
    fun `within a team only the points move, the won rounds stay with the team`() {
        fun slot(number: Int) = IoSlot(number, userId = null, standIn = false, team = 0, shade = number, slice = number)
        val score = MatchScore(3)
        score.add(round(0, points = 30 to 10))
        score.move(old = slot(0), new = slot(1))
        assertEquals(listOf(1, 0), listOf(0, 1).map(score::roundsWon))
        assertEquals(listOf(30, 10), score.total().teamResults.map { it.score })
        assertEquals(listOf(10, 30), score.total().results.map { it.points })
    }

    @Test
    fun `points and kills add up, land is that of the last round`() {
        val score = MatchScore(3)
        score.add(round(0, points = 30 to 10, land = 50))
        score.add(round(0, points = 5 to 100, land = 7))

        val total = score.total()
        assertEquals(0, total.winnerTeam, "rounds count, not points")
        assertEquals(listOf(SlotResult(0, 35, 2, 7), SlotResult(1, 110, 2, 7)), total.results)
        assertEquals(listOf(35, 110), total.teamResults.map { it.score })
    }
}
