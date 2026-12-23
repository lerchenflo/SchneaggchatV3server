package com.lerchenflo.schneaggchatv3server.games.live.chess

import com.lerchenflo.schneaggchatv3server.games.live.turnbased.Cell
import com.lerchenflo.schneaggchatv3server.games.live.turnbased.EndReason

/** Payloads of the `game` frames (docs/live-chess-frames.md). Row 0 is Black's home row, column 0 the a-file. */
sealed class ChessFrame(val t: String) {

    /** The whole match, sent after every change and to everybody who arrives. [turn] grows with every move of the match. */
    data class State(
        val round: Int,
        val bestOf: Int,
        val turn: Int,
        val seats: List<SeatState>,
        val currentSeat: Int?,
        val turnEndsAt: Long?,
        val pieces: List<Piece>,
        val moves: List<Move>,
        val lastMove: LastMove?,
        val checkedSeat: Int?,
        val captured: List<Captured>,
        val drawOfferedBy: Int?,
        val roundOver: RoundOver?,
    ) : ChessFrame("state")

    /** [roundReason]: how the last game ended, null after a forfeit. */
    data class MatchEnd(val winnerId: String?, val reason: EndReason, val roundReason: ChessEndReason?, val seats: List<SeatState>) : ChessFrame("matchEnd")

    /** [clockMillis] is what was left when the frame was sent. */
    data class SeatState(val userId: String, val seat: Int, val wins: Int, val color: ChessColor, val clockMillis: Long, val goneSince: Long?)

    data class Piece(val id: Int, val color: ChessColor, val kind: ChessKind, val row: Int, val column: Int)

    /** [promotes]: the client has to say what the pawn becomes. */
    data class Move(val from: Cell, val to: Cell, val promotes: Boolean)

    data class LastMove(val from: Cell, val to: Cell)

    data class Captured(val color: ChessColor, val kind: ChessKind)

    /** [winnerSeat] is null for a draw, [nextAt] after the last game. */
    data class RoundOver(val winnerSeat: Int?, val reason: ChessEndReason, val nextAt: Long?)
}
