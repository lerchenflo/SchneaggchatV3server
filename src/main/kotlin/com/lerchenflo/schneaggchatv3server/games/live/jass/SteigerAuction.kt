package com.lerchenflo.schneaggchatv3server.games.live.jass

import kotlin.random.Random

const val STEIGERN_SEATS = 3
const val STEIGERN_FIVE_SEATS = 5

/** Whoever wins the bidding, with five players also their partner; the others play against them together. */
const val SOLO_TEAM = 0
const val MIDDLE_CARDS = 6
const val BID_STEP = 10
const val MAX_BID = 3_000

private const val OPEN_CARDS = 3

/** The first round of Steigern and every round with its trump count double. */
const val HOUSE_SUIT_MULTIPLIER = 2

/** The highest bidder of five got [wished] from [giver], who has another card for it. */
data class CardSwap(val wished: JassCard, val giver: Int)

/**
 * The partner is found and the first round can begin. Partners never sit side by side: [seatOrder]
 * has the old seat of whoever sits in each seat now. [round] has the new seats already.
 */
data class PartnerCall(val card: JassCard, val seatOrder: List<Int>, val round: JassRound)

/**
 * The bidding of Steigern (docs/done/LIVE_JASS_PLAN.md): who promises the most points wins it. With three
 * players they change cards with the middle and play alone; with five they swap one card and call a
 * partner. Never changes: every move makes a new one, null when the rules don't allow it.
 */
data class SteigerAuction(
    val hands: List<List<JassCard>>,
    /** The first three lie open from the start. Empty with five players. */
    val middle: List<JassCard>,
    val dealer: Int,
    val minBid: Int,
    val currentSeat: Int = (dealer + 1) % hands.size,
    val highestBid: Int? = null,
    val highestSeat: Int? = null,
    /** Out for good. */
    val passed: Set<Int> = emptySet(),
    val swap: CardSwap? = null,
) {
    val openCards: List<JassCard> get() = if (isDecided) middle else middle.take(OPEN_CARDS)

    val nextBid: Int get() = highestBid?.plus(BID_STEP) ?: minBid

    /** Nobody wanted to play: new cards. */
    val isPassedOut: Boolean get() = passed.size == hands.size

    val isDecided: Boolean get() = highestSeat != null && passed.size == hands.size - 1

    /** What happens next. */
    val phase: JassPhase
        get() = when {
            isPassedOut -> JassPhase.PASSED_OUT
            !isDecided -> JassPhase.BIDDING
            middle.isNotEmpty() -> JassPhase.LAYING_AWAY
            swap == null -> JassPhase.SWAPPING
            else -> JassPhase.CALLING_PARTNER
        }

    fun bid(points: Int): SteigerAuction? {
        if (phase != JassPhase.BIDDING || points !in nextBid..MAX_BID || points % BID_STEP != 0) return null
        return copy(highestBid = points, highestSeat = currentSeat).toNextSeat()
    }

    fun pass(): SteigerAuction? = if (phase == JassPhase.BIDDING) copy(passed = passed + currentSeat).toNextSeat() else null

    private fun toNextSeat(): SteigerAuction {
        val next = (1..hands.size).map { (currentSeat + it) % hands.size }.firstOrNull { it !in passed }
        return copy(currentSeat = next ?: currentSeat)
    }

    /** What everybody holds right now: the highest bidder takes the middle when the bidding is over. */
    val cardsInHand: List<List<JassCard>> get() = hands.mapIndexed { seat, hand -> if (isDecided && seat == highestSeat) soloCards else hand }

    /** The cards of the highest bidder once the bidding is over. */
    val soloCards: List<JassCard> get() = highestSeat?.takeIf { isDecided }?.let { (hands[it] + middle).inHandOrder() }.orEmpty()

    /** Three players: the solo player lays six cards away, names the trump next and leads. */
    fun layAway(cards: Set<JassCard>): JassRound? {
        val solo = highestSeat?.takeIf { phase == JassPhase.LAYING_AWAY } ?: return null
        if (cards.size != MIDDLE_CARDS || !soloCards.containsAll(cards)) return null
        return JassRound(
            hands = hands.mapIndexed { seat, hand -> if (seat == solo) soloCards - cards else hand },
            starter = solo,
            teams = steigernTeams(hands.size, setOf(solo)),
            multiplier = HOUSE_SUIT_MULTIPLIER,
            laidAway = cards.toList(),
        )
    }

    /** Five players: whoever holds [wished] gets [given] for it. */
    fun swap(wished: JassCard, given: JassCard): SteigerAuction? {
        val solo = highestSeat?.takeIf { phase == JassPhase.SWAPPING } ?: return null
        val giver = holderOf(wished) ?: return null
        if (given !in hands[solo]) return null
        return copy(
            hands = hands.mapIndexed { seat, hand ->
                when (seat) {
                    solo -> (hand - given + wished).inHandOrder()
                    giver -> (hand - wished + given).inHandOrder()
                    else -> hand
                }
            },
            swap = CardSwap(wished, giver),
        )
    }

    /** Five players: whoever holds [card] is the partner for the whole match. The highest bidder names the trump or Bock next and leads. */
    fun callPartner(card: JassCard): PartnerCall? {
        val solo = highestSeat?.takeIf { phase == JassPhase.CALLING_PARTNER } ?: return null
        val holder = holderOf(card) ?: return null
        val seatOrder = seatOrderApart(solo, holder)
        return PartnerCall(
            card = card,
            seatOrder = seatOrder,
            round = JassRound(
                hands = seatOrder.map(hands::get),
                starter = solo,
                allowedCalls = JassCall.WITH_TRUMP + JassCall.BOCK,
                teams = steigernTeams(hands.size, setOf(solo, seatOrder.indexOf(holder))),
                multiplier = HOUSE_SUIT_MULTIPLIER,
            ),
        )
    }

    /** Null also when the highest bidder holds it. */
    private fun holderOf(card: JassCard): Int? = hands.indices.find { it != highestSeat && card in hands[it] }

    /** A partner next to [solo] changes seats with the opponent on the other side. */
    private fun seatOrderApart(solo: Int, partner: Int): List<Int> {
        val side = when (partner) {
            (solo + 1) % hands.size -> 1
            (solo - 1).mod(hands.size) -> -1
            else -> return hands.indices.toList()
        }
        val opponent = (partner + side).mod(hands.size)
        return hands.indices.map { seat ->
            when (seat) {
                partner -> opponent
                opponent -> partner
                else -> seat
            }
        }
    }

    companion object {
        fun deal(random: Random, dealer: Int, minBid: Int, seatCount: Int = STEIGERN_SEATS): SteigerAuction {
            val cards = jassDeckFor(seatCount).shuffled(random)
            val middle = cards.take(if (seatCount == STEIGERN_SEATS) MIDDLE_CARDS else 0)
            return SteigerAuction(
                hands = cards.drop(middle.size).chunked((cards.size - middle.size) / seatCount) { it.inHandOrder() },
                middle = middle,
                dealer = dealer,
                minBid = minBid,
            )
        }
    }
}

fun steigernTeams(seatCount: Int, partners: Set<Int>): List<Int> = List(seatCount) { seat -> if (seat in partners) SOLO_TEAM else 1 - SOLO_TEAM }
