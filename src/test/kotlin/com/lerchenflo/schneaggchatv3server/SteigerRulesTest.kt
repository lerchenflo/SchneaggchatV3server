package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.jass.JASS_DECK
import com.lerchenflo.schneaggchatv3server.games.live.jass.JassCall
import com.lerchenflo.schneaggchatv3server.games.live.jass.JassRound
import com.lerchenflo.schneaggchatv3server.games.live.jass.SOLO_TEAM
import com.lerchenflo.schneaggchatv3server.games.live.jass.ScoreReason
import com.lerchenflo.schneaggchatv3server.games.live.jass.SteigerAuction
import com.lerchenflo.schneaggchatv3server.games.live.jass.Suit
import com.lerchenflo.schneaggchatv3server.games.live.jass.dealSteigernRound
import org.junit.jupiter.api.Test
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The bidding of Steigern and the points of its rounds, over many random deals. */
class SteigerRulesTest {

    private fun auction(seed: Int = 1) = SteigerAuction.deal(Random(seed), dealer = 0, minBid = 850)

    @Test
    fun `the first example of jassa_at`() {
        val decided = auction().bid(850)?.bid(870)?.pass()?.bid(880)?.pass()
        assertNotNull(decided)
        assertTrue(decided.isDecided)
        assertEquals(1, decided.highestSeat)
        assertEquals(880, decided.highestBid)
    }

    @Test
    fun `bids start at the minimum and go up by ten or more`() {
        assertNull(auction().bid(840))
        val opened = assertNotNull(auction().bid(850))
        assertNull(opened.bid(850))
        assertNull(opened.bid(855))
        assertNotNull(opened.bid(860))
    }

    @Test
    fun `new cards when all three pass`() {
        val passedOut = assertNotNull(auction().pass()?.pass()?.pass())
        assertTrue(passedOut.isPassedOut)
        assertNull(passedOut.bid(850))
    }

    @Test
    fun `the hidden cards show only after the bidding`() {
        assertEquals(3, auction().openCards.size)
        assertEquals(6, auction().bid(850)?.pass()?.pass()?.openCards?.size)
    }

    @Test
    fun `the first round counts double, with the cards laid away`() {
        repeat(200) { seed ->
            val decided = assertNotNull(auction(seed).bid(850)?.pass()?.pass())
            val away = decided.soloCards.shuffled(Random(seed)).take(6).toSet()
            assertNull(decided.layAway(away.drop(1).toSet()))
            val round = assertNotNull(decided.layAway(away)?.name(JassCall.HERZ))
            assertEquals(JASS_DECK.toSet(), round.hands.flatten().toSet() + away)
            assertEquals(2 * 157, playedPoints(round, Random(seed)))
        }
    }

    @Test
    fun `later rounds count double only with the house suit`() {
        repeat(200) { seed ->
            val round = dealSteigernRound(Random(seed), dealer = 1, solo = 2, houseSuit = Suit.LAUB)
            assertEquals(2, round.currentSeat)
            assertEquals(SOLO_TEAM, round.teams[2])
            assertEquals(if (round.call == JassCall.LAUB) 2 * 157 else 157, playedPoints(round, Random(seed)))
        }
    }

    /** Random allowed cards to the end; the points of the cards and the last trick. */
    private fun playedPoints(start: JassRound, random: Random): Int {
        var round = start
        var points = 0
        while (!round.isOver) {
            round = assertNotNull(round.play(round.playableCards.random(random)))
            points += round.scores.filter { it.reason == ScoreReason.TRICK || it.reason == ScoreReason.LAID_AWAY }.sumOf { it.points }
        }
        return points
    }
}
