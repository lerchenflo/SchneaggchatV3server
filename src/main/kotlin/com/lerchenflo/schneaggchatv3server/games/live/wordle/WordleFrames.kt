package com.lerchenflo.schneaggchatv3server.games.live.wordle

/**
 * Payloads of the `game` frames (docs/live-wordle-frames.md). The solution is only in [RoundEnd], and the
 * letters of a guess only in [MyRows], which goes to nobody but the player: everybody else gets the colors.
 */
sealed class WordleFrame(val t: String) {

    data class RoundStart(val round: Int, val rounds: Int, val startsAt: Long, val endsAt: Long, val players: List<Player>) : WordleFrame("roundStart")

    /** After every own guess and after a reconnect. */
    data class MyRows(val round: Int, val rows: List<Row>) : WordleFrame("myRows")

    /** One more row of a player. [endsAt] gets earlier when the first one has solved it. */
    data class Progress(val round: Int, val userId: String, val states: List<LetterState>, val isSolved: Boolean, val isDone: Boolean, val endsAt: Long) :
        WordleFrame("progress")

    /** [results] best first. [nextAt] is the time of the next roundStart, null after the last round. */
    data class RoundEnd(val round: Int, val solution: String, val results: List<Result>, val standings: List<Standing>, val nextAt: Long?) :
        WordleFrame("roundEnd")

    data class Snapshot(val round: Int, val rounds: Int, val startsAt: Long, val endsAt: Long, val players: List<Player>, val lastRoundEnd: RoundEnd?) :
        WordleFrame("snapshot")

    data class MatchEnd(val winnerIds: List<String>, val standings: List<Standing>) : WordleFrame("matchEnd")

    data class Player(val userId: String, val points: Int, val rows: List<List<LetterState>>, val isSolved: Boolean, val isDone: Boolean)

    data class Row(val word: String, val states: List<LetterState>)

    /** [tries] and [solvedMillis] are null when the word was not found. */
    data class Result(val userId: String, val tries: Int?, val solvedMillis: Long?, val points: Int)

    data class Standing(val userId: String, val place: Int, val points: Int, val totalMillis: Long)
}
