package com.lerchenflo.schneaggchatv3server.games.live.wordle

/**
 * Payloads of the `game` frames (docs/live-wordle-frames.md). The solution is only in [RoundEnd], and a
 * whole guess only in [MyRows], which goes to nobody but the player: everybody else gets the colors, and
 * in [Letters] the letters that are in the word, without their places.
 */
sealed class WordleFrame(val t: String) {

    data class RoundStart(val round: Int, val rounds: Int, val startsAt: Long, val endsAt: Long, val players: List<Player>) : WordleFrame("roundStart")

    /** After every own guess and after a reconnect. */
    data class MyRows(val round: Int, val rows: List<Row>) : WordleFrame("myRows")

    /** One more row of a player. [endsAt] gets earlier when the first one has solved it. */
    data class Progress(val round: Int, val userId: String, val states: List<LetterState>, val isSolved: Boolean, val isDone: Boolean, val endsAt: Long) :
        WordleFrame("progress")

    /** [mixed] has all letters of the word out of order, null until the first one has solved it. */
    data class Letters(val round: Int, val found: List<FoundLetter>, val mixed: String?) : WordleFrame("letters")

    /** [results] best first. [nextAt] is the time of the next roundStart, null after the last round. */
    data class RoundEnd(val round: Int, val solution: String, val results: List<Result>, val standings: List<Standing>, val nextAt: Long?) :
        WordleFrame("roundEnd")

    data class Snapshot(val round: Int, val rounds: Int, val startsAt: Long, val endsAt: Long, val players: List<Player>, val letters: Letters, val lastRoundEnd: RoundEnd?) :
        WordleFrame("snapshot")

    data class MatchEnd(val winnerIds: List<String>, val standings: List<Standing>) : WordleFrame("matchEnd")

    data class Player(val userId: String, val points: Int, val rows: List<List<LetterState>>, val isSolved: Boolean, val isDone: Boolean)

    data class Row(val word: String, val states: List<LetterState>)

    /** Who had the letter first. A letter that is in the word twice can be found twice. */
    data class FoundLetter(val letter: String, val userId: String)

    /** [tries] and [solvedMillis] are null when the word was not found. [points] include one for each of [foundLetters]. */
    data class Result(val userId: String, val tries: Int?, val solvedMillis: Long?, val foundLetters: Int, val points: Int)

    data class Standing(val userId: String, val place: Int, val points: Int, val totalMillis: Long)
}
