package com.lerchenflo.schneaggchatv3server.games.live.schneaggo

enum class SchneaggoPhase { PLAYING, ROUND_DONE, MATCH_DONE }

/** Payloads of the `game` frames (docs/live-schneaggo-frames.md). */
sealed class SchneaggoFrame(val t: String) {

    /** The whole match without any hand. [step] grows with every move, but not when somebody calls or is caught. */
    data class State(
        val step: Int,
        val round: Int,
        val rounds: Int,
        val phase: SchneaggoPhase,
        val phaseEndsAt: Long,
        val seats: List<Seat>,
        val currentSeat: Int?,
        val isClockwise: Boolean,
        val topCard: SchneaggoCard,
        val color: SchneaggoColor,
        val drawSum: Int,
        val lastMove: SchneaggoMove?,
        val roundWinnerSeat: Int?,
        val roundPoints: Int?,
    ) : SchneaggoFrame("state")

    /** [goneSince] is null while connected. [points] of the whole match. */
    data class Seat(
        val seat: Int,
        val userId: String,
        val cardCount: Int,
        val points: Int,
        val goneSince: Long?,
        val isAway: Boolean,
        val hasCalled: Boolean,
        val isCatchable: Boolean,
    )

    /** Only to its owner, right after every [State]. */
    data class Hand(
        val step: Int,
        val cards: List<SchneaggoCard>,
        val playable: List<Int>,
        val throwable: List<Int>,
        val canDraw: Boolean,
        val canPass: Boolean,
        val canCall: Boolean,
    ) : SchneaggoFrame("hand")

    /** Best first. */
    data class MatchEnd(val places: List<Place>) : SchneaggoFrame("matchEnd")

    data class Place(val userId: String, val place: Int, val points: Int)
}
