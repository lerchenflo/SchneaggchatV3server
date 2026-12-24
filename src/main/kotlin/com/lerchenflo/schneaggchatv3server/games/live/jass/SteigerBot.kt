package com.lerchenflo.schneaggchatv3server.games.live.jass

/** What a computer player does before the first round of Steigern. It only knows its own hand and the open cards. */
object SteigerBot {

    /** Null: pass. After every deal nobody wanted ([passedOutDeals]) it dares more, so the match gets going. */
    fun chooseBid(auction: SteigerAuction, target: Int, passedOutDeals: Int): Int? {
        val cards = auction.hands[auction.currentSeat] + auction.openCards
        val dares = expectedPoints(cards, target, auction.hands.size) + COURAGE + passedOutDeals * DARE_STEP
        return auction.nextBid.takeIf { it <= dares }
    }

    /** Five players: the best card missing for the own trump, for one that is worth nothing. */
    fun chooseSwap(auction: SteigerAuction): Pair<JassCard, JassCard> {
        val call = bestCall(auction.soloCards)
        val given = auction.soloCards.minWith(compareBy({ call.isTrump(it) }, { it.rank == Rank.SAU }, { call.pointsOf(it) }))
        return bestMissing(auction.soloCards, call) to given
    }

    /** Five players: whoever holds the best card still missing is the best partner. */
    fun choosePartnerCard(auction: SteigerAuction): JassCard = bestMissing(auction.soloCards, bestCall(auction.soloCards))

    /** Buur, Nell and Sau of trump, then the other Säu: more cards than a hand of five players has. */
    private fun bestMissing(hand: List<JassCard>, call: JassCall): JassCard {
        val trump = checkNotNull(call.trump) { "The computer always wants a trump" }
        val trumps = listOf(Rank.UNTER, Rank.NINE, Rank.SAU, Rank.KOENIG, Rank.OBER, Rank.TEN).map { JassCard(trump, it) }
        val aces = (Suit.entries - trump).map { JassCard(it, Rank.SAU) }
        return (trumps.take(HIGH_TRUMPS) + aces + trumps.drop(HIGH_TRUMPS)).first { it !in hand }
    }

    /** What the highest bidder has at the median when the others get to their [target], measured over thousands of matches of computer players. */
    private fun expectedPoints(cards: List<JassCard>, target: Int, seatCount: Int): Int {
        val measured = if (seatCount == STEIGERN_SEATS) ALONE else WITH_PARTNER
        return JassBot.trumpValue(cards, bestCall(cards)) * measured.pointsPerValue + target * measured.percentOfTarget / 100 - measured.lost
    }

    private fun bestCall(cards: List<JassCard>): JassCall = JassCall.WITH_TRUMP.maxBy { JassBot.trumpValue(cards, it) }

    /** Keeps the trumps and the Säu; of the rest the most points go away, where nobody can take them. */
    fun chooseAway(auction: SteigerAuction, call: JassCall = bestCall(auction.soloCards)): Set<JassCard> =
        auction.soloCards
            .sortedWith(compareBy<JassCard>({ call.isTrump(it) }, { it.rank == Rank.SAU }).thenByDescending { call.pointsOf(it) }.thenBy { it.rank })
            .take(MIDDLE_CARDS).toSet()

    /** Keeps the trumps and the Säu too, but gets rid of short suits first, to trump them later. */
    fun chooseAwayWholeSuits(auction: SteigerAuction, call: JassCall): Set<JassCard> {
        val bySuit = auction.soloCards.groupBy { it.suit }
        return auction.soloCards
            .sortedWith(compareBy<JassCard>({ call.isTrump(it) }, { it.rank == Rank.SAU }, { bySuit.getValue(it.suit).size }, { it.suit }).thenByDescending { call.pointsOf(it) })
            .take(MIDDLE_CARDS).toSet()
    }

    private const val HIGH_TRUMPS = 3

    private class Measured(val pointsPerValue: Int, val percentOfTarget: Int, val lost: Int)

    private val ALONE = Measured(pointsPerValue = 5, percentOfTarget = 44, lost = 185)
    private val WITH_PARTNER = Measured(pointsPerValue = 8, percentOfTarget = 59, lost = 230)

    /** Without it nearly every deal at the usual minimum would be passed out. */
    private const val COURAGE = 100
    private const val DARE_STEP = 100
}
