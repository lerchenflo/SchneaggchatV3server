package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.jass.JASS_DECK
import com.lerchenflo.schneaggchatv3server.games.live.jass.JassBotLevel
import com.lerchenflo.schneaggchatv3server.games.live.jass.JassBrain
import com.lerchenflo.schneaggchatv3server.games.live.jass.JassCall
import com.lerchenflo.schneaggchatv3server.games.live.jass.JassPhase
import com.lerchenflo.schneaggchatv3server.games.live.jass.JassRound
import com.lerchenflo.schneaggchatv3server.games.live.jass.SOLO_TEAM
import com.lerchenflo.schneaggchatv3server.games.live.jass.ScoreReason
import com.lerchenflo.schneaggchatv3server.games.live.jass.SteigerAuction
import com.lerchenflo.schneaggchatv3server.games.live.jass.SteigerBot
import com.lerchenflo.schneaggchatv3server.games.live.jass.SteigerCourse
import com.lerchenflo.schneaggchatv3server.games.live.jass.Suit
import com.lerchenflo.schneaggchatv3server.games.live.jass.WELI
import com.lerchenflo.schneaggchatv3server.games.live.jass.dealSteigernRound
import com.lerchenflo.schneaggchatv3server.games.live.jass.steigernTeams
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
            val round = dealSteigernRound(Random(seed), dealer = 1, teams = steigernTeams(3, setOf(2)), houseSuit = Suit.LAUB)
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
        checkBotMatches(seatCount = 3, listOf(500 to 500, 850 to 1000, 1000 to 1200, 2000 to 500))
        checkBotMatches(seatCount = 5, listOf(500 to 500, 1000 to 1000, 1100 to 1200, 2000 to 500))
        checkBotMatches(seatCount = 3, listOf(850 to 1000), JassBotLevel.MEDIUM)
        checkBotMatches(seatCount = 5, listOf(1100 to 1200), JassBotLevel.MEDIUM)
        checkBotMatches(seatCount = 3, listOf(850 to 1000), JassBotLevel.HARD)
        checkBotMatches(seatCount = 5, listOf(1100 to 1200), JassBotLevel.HARD)
    }

    @Test
    fun `no level looks at hidden cards when it lays away`() {
        repeat(100) { seed ->
            val decided = assertNotNull(auction(seed).bid(850)?.pass()?.pass())
            val solo = decided.highestSeat!!
            val hidden = decided.hands.filterIndexed { seat, _ -> seat != solo }.flatten().shuffled(Random(seed)).chunked(decided.hands[solo].size).iterator()
            val other = decided.copy(hands = decided.hands.mapIndexed { seat, hand -> if (seat == solo) hand else hidden.next() })
            JassBotLevel.entries.forEach { level ->
                val away = JassBrain(level, Random(seed)).chooseAway(decided)
                assertNotNull(decided.layAway(away), "$level")
                assertEquals(away, JassBrain(level, Random(seed)).chooseAway(other), "$level")
            }
        }
    }

    private fun checkBotMatches(seatCount: Int, goals: List<Pair<Int, Int>>, level: JassBotLevel = JassBotLevel.EASY) {
        for ((minBid, target) in goals) {
            val matches = (1..400).toList().parallelStream().map { playBotMatch(Random(it), minBid, target, seatCount, level) }.toList()
            val wins = matches.count { it.hasSoloWon }
            println("$level $seatCount seats, minimum $minBid, others $target: solo wins $wins of 400, deals ${matches.map { it.deals }.average()}, bid ${matches.map { it.bid }.average()}, rounds ${matches.map { it.rounds }.average()}")
            assertTrue(matches.maxOf { it.deals } < 60, "somebody always dares at last")
            if (minBid <= target) assertTrue(wins in 80..280, "minimum $minBid: solo won $wins of 400")
        }
    }

    private class BotMatch(val hasSoloWon: Boolean, val bid: Int, val deals: Int, val rounds: Int)

    private fun playBotMatch(random: Random, minBid: Int, target: Int, seatCount: Int, level: JassBotLevel): BotMatch {
        val brain = JassBrain(level, random)
        val course = SteigerCourse(minBid, random, seatCount)
        while (!course.auction.isDecided) {
            val auction = course.auction
            if (auction.isPassedOut) course.dealAgain() else course.auction = assertNotNull(SteigerBot.chooseBid(auction, target, course.passedOutDeals)?.let(auction::bid) ?: auction.pass())
        }
        val goals = listOf(course.bid!!, target)
        val totals = IntArray(2)
        var number = 1
        var round = botFirstRound(course, brain)
        while (true) {
            while (!round.isOver) {
                round = assertNotNull(if (round.call == null) round.name(brain.chooseCall(round)!!) else round.play(brain.chooseCard(round)))
                course.named(round.call!!)
                round.scores.forEach { score ->
                    totals[score.team] += score.points
                    if (totals[score.team] >= goals[score.team]) return BotMatch(score.team == SOLO_TEAM, goals[SOLO_TEAM], course.passedOutDeals + 1, number)
                }
            }
            round = course.dealRound(++number)
        }
    }

    private fun botFirstRound(course: SteigerCourse, brain: JassBrain = JassBrain(JassBotLevel.EASY, Random(1))): JassRound {
        if (course.auction.phase == JassPhase.LAYING_AWAY) return assertNotNull(course.auction.layAway(brain.chooseAway(course.auction)))
        val (wished, given) = SteigerBot.chooseSwap(course.auction)
        course.auction = assertNotNull(course.auction.swap(wished, given))
        val call = assertNotNull(course.auction.callPartner(SteigerBot.choosePartnerCard(course.auction)))
        course.partnerFound(call)
        return call.round
    }

    // ── Five players ──

    private fun decidedByFive(seed: Int): SteigerAuction {
        val start = SteigerAuction.deal(Random(seed), dealer = seed % 5, minBid = 1100, seatCount = 5)
        return assertNotNull(start.bid(1100)?.pass()?.pass()?.pass()?.pass())
    }

    @Test
    fun `five players - one card is swapped, partners never sit side by side`() {
        repeat(300) { seed ->
            val random = Random(seed)
            val decided = decidedByFive(seed)
            val solo = decided.highestSeat!!
            assertEquals(JASS_DECK - WELI, decided.hands.flatten().sortedWith(compareBy({ it.suit }, { it.rank })))
            assertTrue(decided.hands.all { it.size == 7 } && decided.middle.isEmpty())
            val own = decided.hands[solo]
            val wished = (decided.hands.flatten() - own.toSet()).random(random)
            assertNull(decided.swap(own.first(), own.last()), "an own card")
            assertNull(decided.swap(WELI, own.first()), "not in the game")
            assertNull(decided.swap(wished, wished), "only an own card can be given")
            assertNull(decided.callPartner(wished), "the swap comes first")
            val swapped = assertNotNull(decided.swap(wished, own.first()))
            assertTrue(wished in swapped.hands[solo] && own.first() in swapped.hands[swapped.swap!!.giver])

            assertNull(swapped.callPartner(wished), "an own card")
            val called = (swapped.hands.flatten() - swapped.hands[solo].toSet()).random(random)
            val call = assertNotNull(swapped.callPartner(called))
            val partner = call.round.hands.indexOfFirst { called in it }
            assertEquals(setOf(solo, partner), call.round.teams.indices.filter { call.round.teams[it] == SOLO_TEAM }.toSet())
            assertTrue((partner - solo).mod(5) in setOf(2, 3), "$solo and $partner")
            assertEquals(solo, call.seatOrder[solo], "the highest bidder stays")
            assertEquals(call.seatOrder.map { swapped.hands[it] }, call.round.hands, "the cards move with the people")
            assertTrue(call.seatOrder.withIndex().count { (seat, before) -> seat != before } in setOf(0, 2))
        }
    }

    @Test
    fun `five players - Bock in the first round, then the turned suit is the house suit`() {
        repeat(200) { seed ->
            val course = SteigerCourse(minBid = 1100, Random(seed), seatCount = 5)
            course.auction = assertNotNull(course.auction.bid(1100)?.pass()?.pass()?.pass()?.pass())
            val first = botFirstRound(course)
            assertNull(first.name(JassCall.GEISS))
            val bock = assertNotNull(first.name(JassCall.BOCK))
            course.named(JassCall.BOCK)
            assertNull(course.houseSuit)
            assertEquals(2 * 157, playedPoints(bock, Random(seed)))

            val solo = first.starter
            val partner = first.teams.indices.single { it != solo && first.teams[it] == SOLO_TEAM }
            val second = course.dealRound(2)
            assertEquals(second.call?.trump, course.houseSuit)
            assertEquals(2 * 157, playedPoints(second, Random(seed)))
            val dealers = listOf(course.dealer) + (3..5).map { course.dealRound(it); course.dealer }
            assertEquals(listOf(solo, partner, (partner + 1) % 5, (partner + 2) % 5), dealers)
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
