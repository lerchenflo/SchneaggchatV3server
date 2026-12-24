package com.lerchenflo.schneaggchatv3server.games.live.boomgrid

/** Payloads of the `game` frames (docs/live-boom-grid-frames.md). What somebody has chosen is in no frame to anybody else before [Reveal]. */
sealed class BoomGridFrame(val t: String) {

    /** [gridSize]: tiles per side, the same in the whole match. [rings]: outer rings already gone. [fallsAfter]: the next one falls after this round. */
    data class RoundStart(
        val round: Int,
        val gridSize: Int,
        val rings: Int,
        val fallsAfter: Boolean,
        val startsAt: Long,
        val endsAt: Long,
        val players: List<Player>,
    ) : BoomGridFrame("roundStart")

    /** Somebody has chosen something, only the first time in a round. */
    data class Chosen(val round: Int, val userId: String) : BoomGridFrame("chosen")

    /** [players] are how it is afterwards. [nextAt] is the next roundStart, null when the match is over. */
    data class Reveal(
        val round: Int,
        val moves: List<BoomMove>,
        val bombs: List<BoomBomb>,
        val hitIds: List<String>,
        val ringFalls: Boolean,
        val fallenIds: List<String>,
        val leftIds: List<String>,
        val players: List<Player>,
        val nextAt: Long?,
    ) : BoomGridFrame("reveal")

    /** [myMove] and [myBomb] are the receiver's own. With [lastReveal] of the same [round] it is over, [rings] and [players] are how it is now. */
    data class Snapshot(
        val round: Int,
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

    /** [winnerId] is null for a draw. */
    data class MatchEnd(val winnerId: String?, val standings: List<Standing>) : BoomGridFrame("matchEnd")

    data class Player(val userId: String, val tile: Int, val isAlive: Boolean)

    /** [rounds] survived. */
    data class Standing(val userId: String, val place: Int, val rounds: Int)
}
