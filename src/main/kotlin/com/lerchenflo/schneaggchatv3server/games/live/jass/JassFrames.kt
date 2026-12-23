package com.lerchenflo.schneaggchatv3server.games.live.jass

/**
 * Payloads of the `game` frames (docs/live-jass-frames.md). [State] goes to everybody and only has what
 * lies on the table or was said; the cards of a player are in [Hand], which only goes to its owner.
 */
sealed class JassFrame(val t: String) {

    /** After every change and to everybody who arrives. [step] grows with every move and phase. Teams and seats count from 0. */
    data class State(
        val step: Int,
        val round: Int,
        val phase: JassPhase,
        val phaseEndsAt: Long,
        val seats: List<Seat>,
        /** Whose turn it is, null while nobody can play. */
        val currentSeat: Int?,
        /** Names the trump or pushes, and leads the first trick. */
        val starterSeat: Int,
        val isPushed: Boolean,
        val canPush: Boolean,
        val possibleCalls: List<JassCall>,
        val call: JassCall?,
        val table: List<PlayedCard>,
        val lastTrick: Trick?,
        val tricksOfTeams: List<Int>,
        val weis: List<Weis>,
        val roundScores: List<JassScore>,
        val totals: List<Int>,
        val target: Int,
    ) : JassFrame("state")

    /** [playable] and [weis] are what the owner can play and say now, empty when it is not their turn. */
    data class Hand(val step: Int, val cards: List<JassCard>, val playable: List<JassCard>, val weis: List<OwnWeis>) : JassFrame("hand")

    data class MatchEnd(val winnerTeam: Int, val winnerIds: List<String>, val totals: List<Int>, val rounds: Int, val seats: List<Seat>) :
        JassFrame("matchEnd")

    /** [userId] is null for a computer player. [isAway]: the computer plays for this person until they are back. */
    data class Seat(val seat: Int, val team: Int, val userId: String?, val cardCount: Int, val goneSince: Long?, val isAway: Boolean)

    data class PlayedCard(val seat: Int, val card: JassCard)

    data class Trick(val cards: List<PlayedCard>, val winnerSeat: Int)

    data class OwnWeis(val cards: List<JassCard>, val points: Int)

    /** [cards] is null until the first trick is over, and stays null for the team that doesn't write its Weis. */
    data class Weis(val seat: Int, val points: Int, val cards: List<List<JassCard>>?)
}

/** TRICK_DONE, ROUND_DONE and MATCH_DONE are pauses to look at the table. */
enum class JassPhase { CALLING, PLAYING, TRICK_DONE, ROUND_DONE, MATCH_DONE }
