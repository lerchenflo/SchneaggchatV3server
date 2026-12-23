package com.lerchenflo.schneaggchatv3server.games.live.jass

import kotlin.random.Random

const val STEIGERN_SEATS = 3
const val SOLO_TEAM = 0
const val MIDDLE_CARDS = 6
const val BID_STEP = 10
const val MAX_BID = 3_000

private const val AUCTION_HAND = 10
private const val OPEN_CARDS = 3

/** The first round of Steigern and every round with its trump count double. */
const val HOUSE_SUIT_MULTIPLIER = 2

/**
 * The bidding of Steigern for three (docs/LIVE_JASS_PLAN.md): who promises the most points plays alone
 * against the other two and changes cards with the middle first. Never changes: every move makes a
 * new one, null when the rules don't allow it.
 */
data class SteigerAuction(
    val hands: List<List<JassCard>>,
    /** The first three lie open from the start. */
    val middle: List<JassCard>,
    val dealer: Int,
    val minBid: Int,
    val currentSeat: Int = (dealer + 1) % STEIGERN_SEATS,
    val highestBid: Int? = null,
    val highestSeat: Int? = null,
    /** Out for good. */
    val passed: Set<Int> = emptySet(),
) {
    val openCards: List<JassCard> get() = if (isDecided) middle else middle.take(OPEN_CARDS)

    val nextBid: Int get() = highestBid?.plus(BID_STEP) ?: minBid

    /** Nobody wanted to play: new cards. */
    val isPassedOut: Boolean get() = passed.size == STEIGERN_SEATS

    val isDecided: Boolean get() = highestSeat != null && passed.size == STEIGERN_SEATS - 1

    fun bid(points: Int): SteigerAuction? {
        if (isDecided || isPassedOut || points !in nextBid..MAX_BID || points % BID_STEP != 0) return null
        return copy(highestBid = points, highestSeat = currentSeat).toNextSeat()
    }

    fun pass(): SteigerAuction? = if (isDecided || isPassedOut) null else copy(passed = passed + currentSeat).toNextSeat()

    private fun toNextSeat(): SteigerAuction {
        val next = (1..STEIGERN_SEATS).map { (currentSeat + it) % STEIGERN_SEATS }.firstOrNull { it !in passed }
        return copy(currentSeat = next ?: currentSeat)
    }

    /** The cards the solo player chooses from. */
    val soloCards: List<JassCard> get() = highestSeat?.takeIf { isDecided }?.let { (hands[it] + middle).inHandOrder() }.orEmpty()

    /** The solo player lays six cards away, names the trump next and leads. */
    fun layAway(cards: Set<JassCard>): JassRound? {
        val solo = highestSeat?.takeIf { isDecided } ?: return null
        if (cards.size != MIDDLE_CARDS || !soloCards.containsAll(cards)) return null
        return JassRound(
            hands = hands.mapIndexed { seat, hand -> if (seat == solo) soloCards - cards else hand },
            starter = solo,
            isFirst = true,
            teams = steigernTeams(solo),
            multiplier = HOUSE_SUIT_MULTIPLIER,
            laidAway = cards.toList(),
        )
    }

    companion object {
        fun deal(random: Random, dealer: Int, minBid: Int): SteigerAuction {
            val cards = JASS_DECK.shuffled(random)
            return SteigerAuction(
                hands = cards.drop(MIDDLE_CARDS).chunked(AUCTION_HAND) { it.inHandOrder() },
                middle = cards.take(MIDDLE_CARDS),
                dealer = dealer,
                minBid = minBid,
            )
        }
    }
}

fun steigernTeams(solo: Int): List<Int> = List(STEIGERN_SEATS) { seat -> if (seat == solo) SOLO_TEAM else 1 - SOLO_TEAM }

/** From the second round on: all cards are dealt and the last one, turned over, says what is trump. */
fun dealSteigernRound(random: Random, dealer: Int, solo: Int, houseSuit: Suit): JassRound {
    val cards = JASS_DECK.shuffled(random)
    val trump = cards.last().suit
    val round = JassRound(
        hands = cards.chunked(JASS_DECK.size / STEIGERN_SEATS) { it.inHandOrder() },
        starter = (dealer + 1) % STEIGERN_SEATS,
        isFirst = false,
        teams = steigernTeams(solo),
        multiplier = if (trump == houseSuit) HOUSE_SUIT_MULTIPLIER else 1,
    )
    return checkNotNull(round.name(JassCall.WITH_TRUMP.first { it.trump == trump })) { "A turned suit is always allowed" }
}
