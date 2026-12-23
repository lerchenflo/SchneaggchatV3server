package com.lerchenflo.schneaggchatv3server.games.live.jass

/** What a computer player does before the first round of Steigern. It only knows its own hand and the open cards. */
object SteigerBot {

    /** Null: pass. After every deal nobody wanted ([passedOutDeals]) it dares more, so the match gets going. */
    fun chooseBid(auction: SteigerAuction, target: Int, passedOutDeals: Int): Int? {
        val cards = auction.hands[auction.currentSeat] + auction.openCards
        val dares = expectedPoints(cards, target) + COURAGE + passedOutDeals * DARE_STEP
        return auction.nextBid.takeIf { it <= dares }
    }

    /** What the solo player has at the median when the others get to their [target], measured over thousands of matches of computer players. */
    private fun expectedPoints(cards: List<JassCard>, target: Int): Int =
        JassBot.trumpValue(cards, bestCall(cards)) * POINTS_PER_VALUE + target * SHARE_OF_TARGET_PERCENT / 100 - POINTS_LOST

    private fun bestCall(cards: List<JassCard>): JassCall = JassCall.WITH_TRUMP.maxBy { JassBot.trumpValue(cards, it) }

    /** Keeps the trumps and the Säu; of the rest the most points go away, where nobody can take them. */
    fun chooseAway(auction: SteigerAuction): Set<JassCard> {
        val call = bestCall(auction.soloCards)
        return auction.soloCards
            .sortedWith(compareBy<JassCard>({ call.isTrump(it) }, { it.rank == Rank.SAU }).thenByDescending { call.pointsOf(it) }.thenBy { it.rank })
            .take(MIDDLE_CARDS).toSet()
    }

    private const val POINTS_PER_VALUE = 5
    private const val SHARE_OF_TARGET_PERCENT = 44
    private const val POINTS_LOST = 185

    /** Without it nearly every deal at the usual minimum would be passed out. */
    private const val COURAGE = 100
    private const val DARE_STEP = 100
}
