package com.lerchenflo.schneaggchatv3server.games.live.turnbased

import com.lerchenflo.schneaggchatv3server.games.live.protocol.FrameFields
import kotlin.random.Random

/** Row 0 is the top row, column 0 the left column. */
data class Cell(val row: Int, val column: Int)

/** The rules of one board game for the seats 0 and 1. A [Position] never changes, a move makes a new one. */
interface TurnRules<Position : Any> {
    fun newRound(startingSeat: Int): Position

    /** The position after the move in [fields] by the current seat, null when the rules don't allow it. */
    fun move(position: Position, fields: FrameFields): Position?

    /** The move timer ran out: the turn passes. */
    fun skip(position: Position): Position

    fun currentSeat(position: Position): Int

    /** Null while the round goes on. */
    fun outcome(position: Position): RoundOutcome?

    /** A move for the current seat as the app would send it, without `t`, `round` and `turn`. Null when there is none. */
    fun botMove(position: Position, random: Random): Map<String, Any?>?

    /** What the app draws. */
    fun board(position: Position): Any
}

/** [winnerSeat] is null for a draw. */
data class RoundOutcome(val winnerSeat: Int?)
