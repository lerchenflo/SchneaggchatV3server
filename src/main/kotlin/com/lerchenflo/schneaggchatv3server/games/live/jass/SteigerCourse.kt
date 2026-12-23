package com.lerchenflo.schneaggchatv3server.games.live.jass

import kotlin.random.Random

/** A match of Steigern over its rounds: who deals, who plays alone for how many points, and which suit counts double. */
class SteigerCourse(private val minBid: Int, private val random: Random) {

    var dealer = random.nextInt(STEIGERN_SEATS)
        private set

    var auction = SteigerAuction.deal(random, dealer, minBid)

    /** In a row, since nobody wanted to play. */
    var passedOutDeals = 0
        private set

    /** The trump of the first round. Null until it is named. */
    var houseSuit: Suit? = null
        private set

    /** Null until the bidding is over. */
    val teams: List<Int>? get() = soloSeat?.let(::steigernTeams)

    /** What the solo player has to reach. Null until the bidding is over. */
    val bid: Int? get() = auction.highestBid.takeIf { auction.isDecided }

    private val soloSeat: Int? get() = auction.highestSeat.takeIf { auction.isDecided }

    /** Nobody wanted to play: the same dealer gives new cards. */
    fun dealAgain() {
        passedOutDeals++
        auction = SteigerAuction.deal(random, dealer, minBid)
    }

    fun named(call: JassCall) {
        houseSuit = houseSuit ?: call.trump
    }

    /** From the second round on: all cards are dealt and the last one, turned over, says what is trump. */
    fun dealRound(number: Int): JassRound {
        val solo = checkNotNull(soloSeat) { "Nobody has won the bidding" }
        dealer = if (number <= LAST_ROUND_OF_SOLO_DEALER) solo else (dealer + 1) % STEIGERN_SEATS
        return dealSteigernRound(random, dealer, solo, houseSuit)
    }

    private companion object {
        const val LAST_ROUND_OF_SOLO_DEALER = 3
    }
}

/** Without a [houseSuit] so far the turned one becomes it. */
fun dealSteigernRound(random: Random, dealer: Int, solo: Int, houseSuit: Suit?): JassRound {
    val cards = JASS_DECK.shuffled(random)
    val trump = cards.last().suit
    val round = JassRound(
        hands = cards.chunked(JASS_DECK.size / STEIGERN_SEATS) { it.inHandOrder() },
        starter = (dealer + 1) % STEIGERN_SEATS,
        teams = steigernTeams(solo),
        multiplier = if (trump == (houseSuit ?: trump)) HOUSE_SUIT_MULTIPLIER else 1,
    )
    return checkNotNull(round.name(JassCall.WITH_TRUMP.first { it.trump == trump })) { "A turned suit is always allowed" }
}
