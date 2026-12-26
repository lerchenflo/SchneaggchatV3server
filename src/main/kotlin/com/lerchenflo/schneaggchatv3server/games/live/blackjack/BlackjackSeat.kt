package com.lerchenflo.schneaggchatv3server.games.live.blackjack

import com.lerchenflo.schneaggchatv3server.games.live.engine.Presence
import org.bson.types.ObjectId

/** Somebody at the table with their chips and what they do in this round. Bets go up in steps of [betStep]. */
class BlackjackSeat(val index: Int, val userId: ObjectId, startChips: Int, private val betStep: Int) {
    val hex: String = userId.toHexString()
    val presence = Presence()

    /** In a row. */
    private var missedMoves = 0

    /** Missed too many moves: the computer plays until the person is back. */
    var isAway = false
        private set

    /** Without what lies on the table. */
    var chips = startChips
        private set
    var best = startChips
        private set
    var blackjacks = 0
        private set
    var place = 1

    /** The round in which the last chips were lost. */
    var outInRound: Int? = null
        private set
    val isOut: Boolean get() = outInRound != null

    /** 0: sits this round out. Null: nothing said yet. */
    var bet: Int? = null
        private set
    private var lastBet = FIRST_BET_STEPS * betStep
    private var hasSatOut = false

    /** 0: not wanted. Null: not said, or not asked. */
    var insurance: Int? = null
        private set
    val hands = mutableListOf<BlackjackHand>()
    var gained: Int? = null
        private set

    /** Has seen the result and wants the next round. */
    var isReady = false

    /** When the last card came or the last move was made. */
    var movedAt = 0L

    val isInRound: Boolean get() = hands.isNotEmpty()
    val currentHand: Int? get() = hands.indexOfFirst { it.isPlaying }.takeIf { it >= 0 }
    val smallestBet: Int get() = minOf(betStep, chips)

    fun isAbsent(now: Long): Boolean = isAway || !presence.isAwaited(now)

    fun isBack() {
        missedMoves = 0
        isAway = false
    }

    fun missMove() {
        if (++missedMoves >= MAX_MISSED_MOVES) isAway = true
    }

    // ── Bets ──

    fun beginRound() {
        hasSatOut = bet == 0
        bet = null
        insurance = null
        gained = null
        isReady = false
        hands.clear()
    }

    /** Whoever has less than one step or an odd rest can only get rid of it by betting everything. */
    fun mayBet(amount: Int): Boolean = when (amount) {
        0 -> !hasSatOut
        chips -> chips > 0
        else -> amount in betStep..chips && amount % betStep == 0
    }

    fun bet(amount: Int) {
        bet = amount
    }

    fun betAsBefore() = bet(minOf(lastBet, chips))

    fun deal(first: BlackjackCard, second: BlackjackCard) {
        val amount = checkNotNull(bet)
        lastBet = amount
        chips -= amount
        hands += BlackjackHand(listOf(first, second), amount)
        if (hands[0].state == BlackjackHandState.BLACKJACK) blackjacks++
    }

    // ── Insurance ──

    private val insurancePrice: Int get() = (bet ?: 0) / 2
    val canInsure: Boolean get() = isInRound && insurance == null && insurancePrice in 1..chips

    fun insure(isWanted: Boolean) {
        val price = if (isWanted) insurancePrice else 0
        insurance = price
        chips -= price
    }

    // ── Moves ──

    fun canDouble(index: Int): Boolean = index == currentHand && hands[index].canDouble(chips)

    fun canSplit(index: Int): Boolean = index == currentHand && hands[index].canSplit(chips, hands.size)

    /** False: not allowed. */
    fun move(kind: BlackjackMove, draw: () -> BlackjackCard): Boolean {
        val index = currentHand ?: return false
        val hand = hands[index]
        when (kind) {
            BlackjackMove.HIT -> hand.hit(draw())
            BlackjackMove.STAND -> hand.stand()
            BlackjackMove.DOUBLE -> {
                if (!canDouble(index)) return false
                chips -= hand.bet
                hand.double(draw())
            }
            BlackjackMove.SPLIT -> {
                if (!canSplit(index)) return false
                chips -= hand.bet
                hands.removeAt(index)
                hands.addAll(index, hand.split(draw))
            }
        }
        return true
    }

    // ── End of the round ──

    fun settle(bank: List<BlackjackCard>, round: Int) {
        if (!isInRound) return
        val insured = insurance ?: 0
        val insuranceBack = if (bank.isTwoCardBlackjack()) insured * 3 else 0
        chips += hands.sumOf { it.settle(bank) } + insuranceBack
        gained = hands.sumOf { it.gained ?: 0 } + insuranceBack - insured
        best = maxOf(best, chips)
        if (chips == 0) outInRound = round
    }

    companion object {
        const val FIRST_BET_STEPS = 5
        const val MAX_MISSED_MOVES = 2
    }
}
