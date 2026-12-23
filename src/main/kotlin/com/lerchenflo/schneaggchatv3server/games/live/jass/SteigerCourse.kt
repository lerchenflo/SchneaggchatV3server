package com.lerchenflo.schneaggchatv3server.games.live.jass

import kotlin.random.Random

/** A match of Steigern over its rounds: who deals, who plays together for how many points, and which suit counts double. */
class SteigerCourse(private val minBid: Int, private val random: Random, private val seatCount: Int = STEIGERN_SEATS) {

    var dealer = random.nextInt(seatCount)
        private set

    var auction = SteigerAuction.deal(random, dealer, minBid, seatCount)

    /** In a row, since nobody wanted to play. */
    var passedOutDeals = 0
        private set

    /** The first trump of the match. Null until it is known. */
    var houseSuit: Suit? = null
        private set

    /** Null with three players and until the highest bidder of five has called one. */
    var partnerCall: PartnerCall? = null
        private set

    /** Null until it is known who plays together. */
    val teams: List<Int>? get() = if (seatCount == STEIGERN_SEATS) soloSeat?.let { steigernTeams(seatCount, setOf(it)) } else partnerCall?.round?.teams

    /** What the highest bidder has to reach. Null until the bidding is over. */
    val bid: Int? get() = auction.highestBid.takeIf { auction.isDecided }

    private val soloSeat: Int? get() = auction.highestSeat.takeIf { auction.isDecided }

    /** Nobody wanted to play: the same dealer gives new cards. */
    fun dealAgain() {
        passedOutDeals++
        auction = SteigerAuction.deal(random, dealer, minBid, seatCount)
    }

    fun partnerFound(call: PartnerCall) {
        partnerCall = call
        dealer = call.seatOrder.indexOf(dealer)
    }

    fun named(call: JassCall) {
        houseSuit = houseSuit ?: call.trump
    }

    /** From the second round on: all cards are dealt and the last one, turned over, says what is trump. */
    fun dealRound(number: Int): JassRound {
        val solo = checkNotNull(soloSeat) { "Nobody has won the bidding" }
        val teams = checkNotNull(teams) { "No partner yet" }
        dealer = when (number) {
            2 -> solo
            // Alone they deal twice, else it is the partner's turn
            3 -> teams.indices.find { it != solo && teams[it] == SOLO_TEAM } ?: solo
            else -> (dealer + 1) % seatCount
        }
        return dealSteigernRound(random, dealer, teams, houseSuit).also { round -> round.call?.let(::named) }
    }
}

/** Without a [houseSuit] so far the turned one becomes it. */
fun dealSteigernRound(random: Random, dealer: Int, teams: List<Int>, houseSuit: Suit?): JassRound {
    val cards = jassDeckFor(teams.size).shuffled(random)
    val trump = cards.last().suit
    val round = JassRound(
        hands = cards.chunked(cards.size / teams.size) { it.inHandOrder() },
        starter = (dealer + 1) % teams.size,
        teams = teams,
        multiplier = if (trump == (houseSuit ?: trump)) HOUSE_SUIT_MULTIPLIER else 1,
    )
    return checkNotNull(round.name(JassCall.WITH_TRUMP.first { it.trump == trump })) { "A turned suit is always allowed" }
}
