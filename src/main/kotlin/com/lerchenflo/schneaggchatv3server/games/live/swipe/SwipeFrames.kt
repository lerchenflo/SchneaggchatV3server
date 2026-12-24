package com.lerchenflo.schneaggchatv3server.games.live.swipe

/** Payloads of the `game` frames (docs/live-swipe-frames.md). */
sealed class SwipeFrame(val t: String) {

    /** The [arrows] appear at [startsAt] and have to be swiped from the first to the last one, those that say so not at all. */
    data class RoundStart(val round: Int, val arrows: List<SwipeArrow>, val startsAt: Long, val endsAt: Long, val aliveIds: List<String>) : SwipeFrame("roundStart")

    /** Has swiped, not whether it was right. */
    data class Answered(val round: Int, val userId: String) : SwipeFrame("answered")

    /** [outIds] is empty when everybody was wrong. [nextAt] is null after the last round. */
    data class RoundEnd(
        val round: Int,
        val outIds: List<String>,
        val wasEverybodyWrong: Boolean,
        val fastestId: String?,
        val fastestMillis: Long?,
        val nextAt: Long?,
    ) : SwipeFrame("roundEnd")

    data class Snapshot(
        val round: Int,
        val arrows: List<SwipeArrow>,
        val startsAt: Long,
        val endsAt: Long,
        val aliveIds: List<String>,
        val answeredIds: List<String>,
        val hasAnswered: Boolean,
        val lastRoundEnd: RoundEnd?,
    ) : SwipeFrame("snapshot")

    data class MatchEnd(val winnerIds: List<String>, val standings: List<Standing>) : SwipeFrame("matchEnd")

    /** [rounds]: how many were right. */
    data class Standing(val userId: String, val place: Int, val rounds: Int, val bestReactionMillis: Long?)
}
