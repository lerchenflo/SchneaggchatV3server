package com.lerchenflo.schneaggchatv3server.games.live.tarock

import com.lerchenflo.schneaggchatv3server.games.live.cards.CardDrop

/**
 * Payloads of the `game` frames (docs/live-tarock-frames.md). [State] goes to everybody and only has what
 * lies on the table or was said; [Hand] only goes to its owner.
 */
sealed class TarockFrame(val t: String) {

    data class State(
        val step: Int,
        val round: Int,
        val rounds: Int,
        val phase: TarockPhase,
        val phaseEndsAt: Long,
        val seats: List<Seat>,
        /** Null during a pause. */
        val currentSeat: Int?,
        val dealerSeat: Int,
        val forehandSeat: Int,
        val highestBid: TarockContract?,
        val highestSeat: Int?,
        val passedSeats: List<Int>,
        /** Everything said in the bidding of this round, in this order. */
        val bids: List<TarockBid>,
        val contract: TarockContract?,
        val declarerSeat: Int?,
        /** Null while it is a secret. */
        val partnerSeat: Int?,
        val isAlone: Boolean,
        /** Null for a fourth king nobody has seen yet. */
        val calledCard: TarockCard?,
        val isFourthKing: Boolean,
        /** Both halves while they lie open, else empty. */
        val talon: List<List<TarockCard>>,
        val chosenHalf: Int?,
        val laidAwayOpen: List<TarockCard>,
        val announcements: List<TarockAnnouncement>,
        val doubles: List<Double>,
        val table: List<PlayedCard>,
        val lastTrick: LastTrick?,
        /** Trischaken: goes with this trick. */
        val talonCard: TarockCard?,
        val openHands: List<OpenHand>,
        val result: Result?,
        val totals: List<Int>,
    ) : TarockFrame("state")

    /** What the owner has and may do right now. */
    data class Hand(
        val step: Int,
        val cards: List<TarockCard>,
        val isPartner: Boolean,
        val playable: List<TarockCard>,
        val bids: List<TarockContract>,
        val canPass: Boolean,
        val callable: List<TarockCard>,
        val canChooseHalf: Boolean,
        val canGiveUp: Boolean,
        val layAwayCount: Int,
        val canLayAway: List<TarockCard>,
        val mustLayAway: List<TarockCard>,
        val canAnnounce: List<TarockBonus>,
        val canDouble: List<String>,
    ) : TarockFrame("hand")

    data class MatchEnd(val winnerIds: List<String>, val seats: List<Seat>, val totals: List<Int>, val rounds: Int) : TarockFrame("matchEnd")

    data class Seat(val seat: Int, val userId: String?, val cardCount: Int, val tricks: Int, val goneSince: Long?, val isAway: Boolean)

    /** [dropX] and [dropY]: where it was dropped, see [CardDrop]. */
    data class PlayedCard(val seat: Int, val card: TarockCard, val dropX: kotlin.Double?, val dropY: kotlin.Double?)

    data class LastTrick(val winnerSeat: Int)

    data class OpenHand(val seat: Int, val cards: List<TarockCard>)

    /** [target]: "GAME" or a bonus. [seat]: whose game, only in negative ones. */
    data class Double(val target: String, val seat: Int?, val factor: Int)

    data class Line(val target: String, val isAnnounced: Boolean, val factor: Int, val value: Int, val isForDeclarer: Boolean, val seat: Int?)

    data class Result(
        val contract: TarockContract,
        val declarerSeats: List<Int>,
        val thirds: List<Int>,
        val isWon: Boolean,
        val lines: List<Line>,
        val changes: List<Int>,
    )

    companion object {
        const val GAME = "GAME"

        fun nameOf(bonus: TarockBonus?): String = bonus?.name ?: GAME
    }
}

fun TarockResult.toFrame() = TarockFrame.Result(
    contract = contract,
    declarerSeats = declarerSeats,
    thirds = thirds,
    isWon = isWon,
    lines = lines.map { TarockFrame.Line(TarockFrame.nameOf(it.target), it.isAnnounced, it.factor, it.value, it.isForDeclarer, it.seat) },
    changes = changes,
)
