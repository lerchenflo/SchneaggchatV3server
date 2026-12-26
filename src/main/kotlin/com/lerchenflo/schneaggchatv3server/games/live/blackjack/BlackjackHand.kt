package com.lerchenflo.schneaggchatv3server.games.live.blackjack

/** The names go to the app. */
enum class BlackjackHandState { PLAYING, STANDING, BUST, BLACKJACK, WON, LOST, PUSH }

enum class BlackjackMove { HIT, STAND, DOUBLE, SPLIT }

/** One hand of a player and what lies on it. */
class BlackjackHand(cards: List<BlackjackCard>, bet: Int, private val isFromSplit: Boolean = false) {
    private val mutableCards = cards.toMutableList()
    val cards: List<BlackjackCard> get() = mutableCards
    var bet = bet
        private set
    var state = BlackjackHandState.PLAYING
        private set

    /** Chips more or less than before the round, once it is over. */
    var gained: Int? = null
        private set

    val isPlaying: Boolean get() = state == BlackjackHandState.PLAYING

    /** Already lost or won before the bank draws. */
    val needsNoBank: Boolean get() = state == BlackjackHandState.BUST || state == BlackjackHandState.BLACKJACK

    init {
        settleValue()
    }

    fun canDouble(chips: Int): Boolean = isPlaying && cards.size == 2 && chips >= bet

    fun canSplit(chips: Int, handCount: Int): Boolean =
        isPlaying && cards.size == 2 && cards[0].points() == cards[1].points() && chips >= bet && handCount < MOST_HANDS

    fun hit(card: BlackjackCard) {
        mutableCards += card
        settleValue()
    }

    fun stand() {
        state = BlackjackHandState.STANDING
    }

    fun double(card: BlackjackCard) {
        bet *= 2
        hit(card)
        if (isPlaying) stand()
    }

    /** Split aces get one card each and that is it. */
    fun split(draw: () -> BlackjackCard): List<BlackjackHand> = cards.map { card ->
        BlackjackHand(listOf(card, draw()), bet, isFromSplit = true).also { if (card.rank == ACE && it.isPlaying) it.stand() }
    }

    private fun settleValue() {
        val value = cards.handValue().value
        state = when {
            value > BEST_VALUE -> BlackjackHandState.BUST
            value < BEST_VALUE -> state
            cards.size == 2 && !isFromSplit -> BlackjackHandState.BLACKJACK
            else -> BlackjackHandState.STANDING
        }
    }

    /** Against the open cards of the bank. Gives back the chips the player gets, with the own bet. */
    fun settle(bank: List<BlackjackCard>): Int {
        val back = payout(bank)
        gained = back - bet
        state = when {
            back > bet -> BlackjackHandState.WON
            back < bet -> BlackjackHandState.LOST
            else -> BlackjackHandState.PUSH
        }
        return back
    }

    private fun payout(bank: List<BlackjackCard>): Int {
        val own = cards.handValue().value
        val other = bank.handValue().value
        return when {
            state == BlackjackHandState.BUST -> 0
            state == BlackjackHandState.BLACKJACK -> if (bank.isTwoCardBlackjack()) bet else bet + (bet * 3 + 1) / 2
            bank.isTwoCardBlackjack() -> 0
            other > BEST_VALUE || own > other -> bet * 2
            own == other -> bet
            else -> 0
        }
    }

    companion object {
        const val MOST_HANDS = 4
    }
}
