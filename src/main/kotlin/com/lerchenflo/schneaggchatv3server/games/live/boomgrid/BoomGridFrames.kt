package com.lerchenflo.schneaggchatv3server.games.live.boomgrid

/** Payloads of the `game` frames (docs/live-boom-grid-frames.md). What somebody has chosen is in no frame to anybody else before [Reveal]. A round is a whole grid until it is decided, a turn is one move and bomb. */
sealed class BoomGridFrame(val t: String) {

    /** [gridSize]: tiles per side, the same in the whole match. [rings]: outer rings already gone. [fallsAfter]: the next one falls after this turn. */
    data class TurnStart(
        val round: Int,
        val rounds: Int,
        val turn: Int,
        val gridSize: Int,
        val rings: Int,
        val fallsAfter: Boolean,
        val startsAt: Long,
        val endsAt: Long,
        val players: List<Player>,
    ) : BoomGridFrame("turnStart")

    /** Somebody has chosen something, only the first time in a turn. */
    data class Chosen(val round: Int, val turn: Int, val userId: String) : BoomGridFrame("chosen")

    /** [players] are how it is afterwards. [nextAt] is the next turnStart, with a new grid when [isRoundOver]; null when the match is over. */
    data class Reveal(
        val round: Int,
        val turn: Int,
        val moves: List<BoomMove>,
        val bombs: List<BoomBomb>,
        val hitIds: List<String>,
        val ringFalls: Boolean,
        val fallenIds: List<String>,
        val leftIds: List<String>,
        val players: List<Player>,
        val isRoundOver: Boolean,
        val nextAt: Long?,
    ) : BoomGridFrame("reveal")

    /** [myMove] and [myBomb] are the receiver's own. With [lastReveal] of the same [round] and [turn] it is over, [rings] and [players] are how it is now. */
    data class Snapshot(
        val round: Int,
        val rounds: Int,
        val turn: Int,
        val gridSize: Int,
        val rings: Int,
        val fallsAfter: Boolean,
        val startsAt: Long,
        val endsAt: Long,
        val players: List<Player>,
        val chosenIds: List<String>,
        val myMove: Int?,
        val myBomb: Int?,
        val lastReveal: Reveal?,
    ) : BoomGridFrame("snapshot")

    /** No [winnerIds]: nobody has a point. */
    data class MatchEnd(val winnerIds: List<String>, val standings: List<Standing>) : BoomGridFrame("matchEnd")

    data class Player(val userId: String, val tile: Int, val isAlive: Boolean)

    data class Standing(val userId: String, val place: Int, val points: Int)
}
