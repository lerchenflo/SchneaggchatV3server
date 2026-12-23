package com.lerchenflo.schneaggchatv3server.games.live.whowroteit

/**
 * Payloads of the `game` frames (docs/live-who-wrote-it-frames.md). Who wrote what is in no frame before
 * [Reveal], apart from the receiver's own text. Rounds count from 1.
 */
sealed class WhoWroteItFrame(val t: String) {

    data class WriteStart(val round: Int, val rounds: Int, val startsAt: Long, val endsAt: Long, val players: List<String>) : WhoWroteItFrame("writeStart")

    /** Only the first time in a round. */
    data class Written(val round: Int, val userId: String) : WhoWroteItFrame("written")

    /** [texts] and [authorIds] are both in a random order of their own. [ownTextId] is the receiver's. */
    data class GuessStart(
        val round: Int,
        val startsAt: Long,
        val endsAt: Long,
        val texts: List<Text>,
        val authorIds: List<String>,
        val ownTextId: String?,
    ) : WhoWroteItFrame("guessStart")

    data class Done(val round: Int, val userId: String, val isDone: Boolean) : WhoWroteItFrame("done")

    /** [nextAt] is the next writeStart, null after the last round. */
    data class Reveal(val round: Int, val texts: List<RevealedText>, val scores: List<Score>, val nextAt: Long?) : WhoWroteItFrame("reveal")

    /** [myText], [ownTextId] and [myGuesses] are the receiver's own. [texts] and [authorIds] are empty while everybody writes. */
    data class Snapshot(
        val phase: WhoWroteItPhase,
        val round: Int,
        val rounds: Int,
        val startsAt: Long,
        val endsAt: Long,
        val players: List<String>,
        val writtenIds: List<String>,
        val doneIds: List<String>,
        val myText: String?,
        val texts: List<Text>,
        val authorIds: List<String>,
        val ownTextId: String?,
        val myGuesses: Map<String, String>,
        val lastReveal: Reveal?,
        val scores: List<Score>,
    ) : WhoWroteItFrame("snapshot")

    data class MatchEnd(val winnerIds: List<String>, val standings: List<Standing>) : WhoWroteItFrame("matchEnd")

    data class Text(val id: String, val text: String)

    /** [rightIds] have found the author. */
    data class RevealedText(val id: String, val text: String, val authorId: String, val rightIds: List<String>)

    /** [gained] in the last round that was revealed. */
    data class Score(val userId: String, val points: Int, val gained: Int)

    /** [recognized]: how often others have found this author. */
    data class Standing(val userId: String, val place: Int, val points: Int, val recognized: Int)
}

enum class WhoWroteItPhase { WRITE, GUESS, REVEAL }
