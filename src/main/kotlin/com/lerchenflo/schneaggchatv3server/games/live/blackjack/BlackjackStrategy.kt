package com.lerchenflo.schneaggchatv3server.games.live.blackjack

/** The basic strategy for six decks and a bank that stands on every 17. It only knows the open card of the bank. */
object BlackjackStrategy {

    fun decide(hand: BlackjackHand, bankCard: BlackjackCard, canDouble: Boolean, canSplit: Boolean): BlackjackMove {
        val bank = if (bankCard.rank == ACE) 11 else bankCard.points()
        val (value, isSoft) = hand.cards.handValue()
        return when {
            canSplit && splits(hand.cards[0], bank) -> BlackjackMove.SPLIT
            isSoft -> soft(value, bank, canDouble)
            else -> hard(value, bank, canDouble)
        }
    }

    private fun splits(card: BlackjackCard, bank: Int): Boolean = when (card.points()) {
        1, 8 -> true
        2, 3, 7 -> bank in 2..7
        4 -> bank in 5..6
        6 -> bank in 2..6
        9 -> bank in 2..6 || bank in 8..9
        else -> false
    }

    private fun soft(value: Int, bank: Int, canDouble: Boolean): BlackjackMove {
        val doublesFrom = when (value) {
            13, 14 -> 5
            15, 16 -> 4
            17, 18 -> 3
            else -> NEVER
        }
        return when {
            canDouble && bank in doublesFrom..6 -> BlackjackMove.DOUBLE
            value >= 19 || value == 18 && bank <= 8 -> BlackjackMove.STAND
            else -> BlackjackMove.HIT
        }
    }

    private fun hard(value: Int, bank: Int, canDouble: Boolean): BlackjackMove {
        val doublesAgainst = when (value) {
            9 -> 3..6
            10 -> 2..9
            11 -> 2..10
            else -> IntRange.EMPTY
        }
        val standsAgainst = when {
            value >= 17 -> 2..11
            value >= 13 -> 2..6
            value == 12 -> 4..6
            else -> IntRange.EMPTY
        }
        return when {
            canDouble && bank in doublesAgainst -> BlackjackMove.DOUBLE
            bank in standsAgainst -> BlackjackMove.STAND
            else -> BlackjackMove.HIT
        }
    }

    private const val NEVER = 99
}
