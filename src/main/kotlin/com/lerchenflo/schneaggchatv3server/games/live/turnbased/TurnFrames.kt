package com.lerchenflo.schneaggchatv3server.games.live.turnbased

/** Payloads of the `game` frames of the turn-based games (docs/live-turn-games-frames.md). */
sealed class TurnFrame(val t: String) {

    /** The whole match, sent after every change and to everybody who arrives. [turn] grows with every turn of the match. */
    data class State(
        val round: Int,
        val bestOf: Int,
        val turn: Int,
        val seats: List<SeatState>,
        val currentSeat: Int?,
        val turnEndsAt: Long?,
        val board: Any,
        val roundOver: RoundOver?,
    ) : TurnFrame("state")

    data class MatchEnd(val winnerId: String?, val reason: EndReason, val seats: List<SeatState>) : TurnFrame("matchEnd")

    /** [goneUntil]: the player lost the connection and has until then to come back. */
    data class SeatState(val userId: String, val seat: Int, val wins: Int, val goneUntil: Long?)

    /** [winnerSeat] is null for a draw, [nextAt] after the last round. */
    data class RoundOver(val winnerSeat: Int?, val nextAt: Long?)
}

enum class EndReason { WINS, TIME, FORFEIT, RESIGNED, DRAW }
