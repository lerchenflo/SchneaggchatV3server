package com.lerchenflo.schneaggchatv3server.games.live.jass

import com.lerchenflo.schneaggchatv3server.games.live.cards.CardDrop

/**
 * Payloads of the `game` frames (docs/live-jass-frames.md). [State] goes to everybody and only has what
 * lies on the table or was said; the cards of a player are in [Hand], which only goes to its owner.
 */
sealed class JassFrame(val t: String) {

    /** After every change and to everybody who arrives. [step] grows with every move and phase. Teams and seats count from 0. */
    data class State(
        val step: Int,
        val round: Int,
        val phase: JassPhase,
        val phaseEndsAt: Long,
        val seats: List<Seat>,
        /** Whose turn it is, null while nobody can play. */
        val currentSeat: Int?,
        /** Names the trump or pushes, and leads the first trick. Null before the cards of the round are fixed. */
        val starterSeat: Int?,
        val isPushed: Boolean,
        val canPush: Boolean,
        val possibleCalls: List<JassCall>,
        val call: JassCall?,
        val table: List<PlayedCard>,
        val lastTrick: Trick?,
        val tricksOfTeams: List<Int>,
        val weis: List<Weis>,
        val roundScores: List<JassScore>,
        /** Every point of this round counts this many times. */
        val multiplier: Int,
        val totals: List<Int>,
        val target: Int,
        /** What each team has to reach. Null until the bidding is over. */
        val goals: List<Int>?,
        /** Null in Kreuzjass. */
        val steigern: Steigern?,
    ) : JassFrame("state")

    /**
     * [playable] and [weis] are what the owner can play and say now, empty when it is not their turn.
     * [laidAway]: what the solo player of Steigern laid away in this round.
     */
    data class Hand(
        val step: Int,
        val cards: List<JassCard>,
        val playable: List<JassCard>,
        val weis: List<OwnWeis>,
        val laidAway: List<JassCard>,
    ) : JassFrame("hand")

    data class MatchEnd(
        val winnerTeam: Int,
        val winnerIds: List<String>,
        val totals: List<Int>,
        val goals: List<Int>,
        val rounds: Int,
        val seats: List<Seat>,
    ) : JassFrame("matchEnd")

    /** [team] is null until the bidding of Steigern is over. [userId] is null for a computer player. [isAway]: the computer plays for this person until they are back. */
    data class Seat(val seat: Int, val team: Int?, val userId: String?, val cardCount: Int, val goneSince: Long?, val isAway: Boolean)

    /**
     * The bidding. [nextBid] is the lowest bid allowed now, null when it is over. [middle] are the open cards in the
     * middle, all of them once the bidding is over and none after the solo player laid cards away; [hiddenCards] lie face down.
     * Five players have no middle. There [wishedCard] went from [giverSeat] to the highest bidder, both null once the first
     * round begins; whoever held [calledCard] is the partner, and [movedSeats] are the two that changed places for it.
     */
    data class Steigern(
        val dealerSeat: Int,
        val nextBid: Int?,
        val highestBid: Int?,
        val highestSeat: Int?,
        val passedSeats: List<Int>,
        val middle: List<JassCard>,
        val hiddenCards: Int,
        val houseSuit: Suit?,
        val wishedCard: JassCard?,
        val giverSeat: Int?,
        val calledCard: JassCard?,
        val movedSeats: List<Int>,
    )

    /** [dropX] and [dropY]: where it was dropped, see [CardDrop]. */
    data class PlayedCard(val seat: Int, val card: JassCard, val dropX: Double?, val dropY: Double?)

    data class Trick(val cards: List<PlayedCard>, val winnerSeat: Int)

    data class OwnWeis(val cards: List<JassCard>, val points: Int)

    /** [cards] is null until the first trick is over, and stays null for the team that doesn't write its Weis. */
    data class Weis(val seat: Int, val points: Int, val cards: List<List<JassCard>>?)
}

/** PASSED_OUT (nobody bid), TRICK_DONE, ROUND_DONE and MATCH_DONE are pauses to look at the table. */
enum class JassPhase { BIDDING, PASSED_OUT, LAYING_AWAY, SWAPPING, CALLING_PARTNER, CALLING, PLAYING, TRICK_DONE, ROUND_DONE, MATCH_DONE }
