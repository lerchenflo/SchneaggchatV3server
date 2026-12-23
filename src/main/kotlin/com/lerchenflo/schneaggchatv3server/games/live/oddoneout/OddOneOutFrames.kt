package com.lerchenflo.schneaggchatv3server.games.live.oddoneout

/** Payloads of the `game` frames (docs/live-odd-one-out-frames.md). Rounds count from 1. */
sealed class OddOneOutFrame(val t: String) {

    /** Sent a moment before [startsAt], when every app shows the grid at the same time. */
    data class RoundStart(
        val round: Int,
        val rounds: Int,
        val grid: OddOneOutGrid,
        val startsAt: Long,
        val endsAt: Long,
        val standings: List<Standing>,
    ) : OddOneOutFrame("roundStart")

    /** A wrong tap. */
    data class Out(val round: Int, val userId: String) : OddOneOutFrame("out")

    /** [winnerId] is null when nobody found the tile, [nextAt] (the next roundStart) after the last round. */
    data class RoundEnd(
        val round: Int,
        val winnerId: String?,
        val oddIndex: Int,
        val taps: List<Tap>,
        val standings: List<Standing>,
        val nextAt: Long?,
    ) : OddOneOutFrame("roundEnd")

    data class Snapshot(
        val round: Int,
        val rounds: Int,
        val grid: OddOneOutGrid,
        val startsAt: Long,
        val endsAt: Long,
        val standings: List<Standing>,
        val outUserIds: List<String>,
        val myTap: Int?,
        val lastRoundEnd: RoundEnd?,
    ) : OddOneOutFrame("snapshot")

    data class MatchEnd(val winnerIds: List<String>, val standings: List<Standing>) : OddOneOutFrame("matchEnd")

    /** [reactionMillis]: the counted one, see OddOneOutMatch. */
    data class Tap(val userId: String, val index: Int, val isRight: Boolean, val reactionMillis: Long)

    data class Standing(val userId: String, val place: Int, val points: Int, val bestReactionMillis: Long?)
}
