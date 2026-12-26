package com.lerchenflo.schneaggchatv3server.games.live.blackjack

enum class BlackjackPhase { BETTING, INSURANCE, PLAYING, DEALER, ROUND_DONE }

/** Payloads of the `game` frames (docs/live-blackjack-frames.md). */
sealed class BlackjackFrame(val t: String) {

    /**
     * The whole table. The same for everybody, but for the bets during BETTING: there everybody only sees the own one.
     * [phaseMillis]: how long the phase takes in all, during PLAYING every move.
     */
    data class State(
        val step: Int,
        val round: Int,
        val rounds: Int,
        val phase: BlackjackPhase,
        val phaseEndsAt: Long,
        val phaseMillis: Long,
        val startChips: Int,
        val betStep: Int,
        val dealer: Dealer,
        val seats: List<Seat>,
        val shoeShare: Double,
        val isShuffled: Boolean,
    ) : BlackjackFrame("state")

    /** A hidden card is null, and everything else only counts the open ones. */
    data class Dealer(val cards: List<BlackjackCard?>, val value: Int, val isSoft: Boolean, val isBlackjack: Boolean, val isBust: Boolean)

    /** [chips]: without what lies on the table. [goneSince] is null while connected. [isReady]: wants the next round. */
    data class Seat(
        val seat: Int,
        val userId: String,
        val chips: Int,
        val hasBet: Boolean,
        val bet: Int?,
        val isSittingOut: Boolean,
        val insurance: Int?,
        val hands: List<Hand>,
        val moveEndsAt: Long?,
        val currentHand: Int?,
        val gained: Int?,
        val place: Int,
        val isOut: Boolean,
        val goneSince: Long?,
        val isAway: Boolean,
        val isReady: Boolean,
    )

    data class Hand(
        val cards: List<BlackjackCard>,
        val bet: Int,
        val value: Int,
        val isSoft: Boolean,
        val state: BlackjackHandState,
        val gained: Int?,
        val canHit: Boolean,
        val canDouble: Boolean,
        val canSplit: Boolean,
    )

    /** [places]: best first. */
    data class MatchEnd(val winnerIds: List<String>, val places: List<Place>) : BlackjackFrame("matchEnd")

    data class Place(val userId: String, val place: Int, val chips: Int, val best: Int, val blackjacks: Int)
}
