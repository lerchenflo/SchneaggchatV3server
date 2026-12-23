package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.jass.JASS_DECK
import com.lerchenflo.schneaggchatv3server.games.live.jass.JassBot
import com.lerchenflo.schneaggchatv3server.games.live.jass.SteigerBot
import com.lerchenflo.schneaggchatv3server.games.live.jass.SteigerCourse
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

    @Test
    fun `dealer - the solo player in rounds 2 and 3, then clockwise`() {
        val course = SteigerCourse(minBid = 850, Random(3))
        course.auction = assertNotNull(course.auction.bid(850)?.pass()?.pass())
        val solo = course.auction.highestSeat!!
        course.named(JassCall.HERZ)
        val dealers = (2..6).map { number ->
            val round = course.dealRound(number)
            assertEquals((course.dealer + 1) % 3, round.starter, "left of the dealer leads")
            assertEquals(12, round.hands.map { it.size }.distinct().single())
            course.dealer
        }
        assertEquals(listOf(0, 0, 1, 2, 0).map { (solo + it) % 3 }, dealers)
        assertEquals(Suit.HERZ, course.houseSuit)
        assertEquals(listOf(850, solo), listOf(course.bid, course.teams?.indexOf(SOLO_TEAM)))
    }

    @Test
    fun `new cards come from the same dealer`() {
        val course = SteigerCourse(minBid = 850, Random(3))
        val (dealer, cards) = course.dealer to course.auction.hands
        course.auction = assertNotNull(course.auction.pass()?.pass()?.pass())
        assertNull(course.teams)
        course.dealAgain()
        assertEquals(dealer, course.dealer)
        assertTrue(cards != course.auction.hands && course.auction.passed.isEmpty())
    }

    /** Bids and plays whole matches between computer players. */
    @Test
    fun `the computer bids so that both sides can win`() {
        for ((minBid, target) in listOf(500 to 500, 850 to 1000, 1000 to 1200, 2000 to 500)) {
            val matches = (1..400).map { playBotMatch(Random(it), minBid, target) }
            val wins = matches.count { it.hasSoloWon }
            println("minimum $minBid, others $target: solo wins $wins of 400, deals ${matches.map { it.deals }.average()}, bid ${matches.map { it.bid }.average()}, rounds ${matches.map { it.rounds }.average()}")
            assertTrue(matches.maxOf { it.deals } < 60, "somebody always dares at last")
            if (minBid <= target) assertTrue(wins in 80..280, "minimum $minBid: solo won $wins of 400")
        }
    }

    private class BotMatch(val hasSoloWon: Boolean, val bid: Int, val deals: Int, val rounds: Int)

    private fun playBotMatch(random: Random, minBid: Int, target: Int): BotMatch {
        val course = SteigerCourse(minBid, random)
        while (!course.auction.isDecided) {
            val auction = course.auction
            if (auction.isPassedOut) course.dealAgain() else course.auction = assertNotNull(SteigerBot.chooseBid(auction, target, course.passedOutDeals)?.let(auction::bid) ?: auction.pass())
        }
        val goals = listOf(course.bid!!, target)
        val totals = IntArray(2)
        var number = 1
        var round = assertNotNull(course.auction.layAway(SteigerBot.chooseAway(course.auction)))
        while (true) {
            while (!round.isOver) {
                round = assertNotNull(if (round.call == null) round.name(JassBot.chooseCall(round)!!) else round.play(JassBot.chooseCard(round)))
                course.named(round.call!!)
                round.scores.forEach { score ->
                    totals[score.team] += score.points
                    if (totals[score.team] >= goals[score.team]) return BotMatch(score.team == SOLO_TEAM, goals[SOLO_TEAM], course.passedOutDeals + 1, number)
                }
            }
            round = course.dealRound(++number)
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
