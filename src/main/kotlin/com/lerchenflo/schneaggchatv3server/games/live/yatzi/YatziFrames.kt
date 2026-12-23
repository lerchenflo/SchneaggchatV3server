package com.lerchenflo.schneaggchatv3server.games.live.yatzi

/** Payloads of the `game` frames (docs/live-yatzi-frames.md). */
sealed class YatziFrame(val t: String) {

    /** The whole match, after every change and to everybody who arrives. [turn] grows with every roll and every turn. */
    data class State(
        val turn: Int,
        val currentPlayerId: String,
        val turnEndsAt: Long,
        val rollsLeft: Int,
        val dice: List<Die>,
        val players: List<Player>,
        val lastTurn: LastTurn?,
    ) : YatziFrame("state")

    data class MatchEnd(val reason: EndReason, val winnerIds: List<String>, val standings: List<Standing>, val players: List<Player>) :
        YatziFrame("matchEnd")

    data class Die(val value: Int, val isKept: Boolean)

    /** In turn order. [isSkipped]: missed too many turns and gets none any more. [goneSince] is null while connected. */
    data class Player(
        val userId: String,
        val scores: Map<YatziCategory, Int>,
        val upperScore: Int,
        val bonus: Int,
        val totalScore: Int,
        val goneSince: Long?,
        val isSkipped: Boolean,
    )

    /** What the player before scored, because the dice are gone by then. [byTimer]: the server chose, the time was up. */
    data class LastTurn(val userId: String, val dice: List<Int>, val category: YatziCategory, val points: Int, val byTimer: Boolean)

    data class Standing(val userId: String, val place: Int, val totalScore: Int)
}

/** LAST_PLAYER: everybody else is gone. */
enum class EndReason { FINISHED, LAST_PLAYER }
