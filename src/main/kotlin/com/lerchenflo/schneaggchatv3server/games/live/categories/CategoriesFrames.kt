package com.lerchenflo.schneaggchatv3server.games.live.categories

/**
 * Payloads of the `game` frames (docs/live-categories-frames.md). While everybody writes, no frame tells what somebody
 * else has written. Rounds count from 1.
 */
sealed class CategoriesFrame(val t: String) {

    data class PickStart(val rounds: Int, val startsAt: Long, val endsAt: Long, val players: List<String>, val categories: List<Category>) : CategoriesFrame("pickStart")

    data class Categories(val categories: List<Category>) : CategoriesFrame("categories")

    data class WriteStart(
        val round: Int,
        val rounds: Int,
        val letter: String,
        val startsAt: Long,
        val endsAt: Long,
        val categories: List<Category>,
    ) : CategoriesFrame("writeStart")

    data class Done(val round: Int, val userId: String, val isDone: Boolean) : CategoriesFrame("done")

    /** [userId] was the first with every field filled, the others only have until [endsAt]. */
    data class Hurry(val round: Int, val userId: String, val endsAt: Long) : CategoriesFrame("hurry")

    data class VoteStart(val round: Int, val startsAt: Long, val endsAt: Long, val words: List<Word>) : CategoriesFrame("voteStart")

    data class Voted(val round: Int, val userId: String, val isDone: Boolean) : CategoriesFrame("voted")

    /** [nextAt] is the next writeStart, null after the last round. */
    data class Reveal(val round: Int, val letter: String, val answers: List<Answer>, val scores: List<Score>, val nextAt: Long?) : CategoriesFrame("reveal")

    /** [myAnswers] and [myVotes] are the receiver's own. [words] is empty before the vote. */
    data class Snapshot(
        val phase: CategoriesPhase,
        val round: Int,
        val rounds: Int,
        val letter: String?,
        val startsAt: Long,
        val endsAt: Long,
        val players: List<String>,
        val categories: List<Category>,
        val doneIds: List<String>,
        val myAnswers: Map<String, String>,
        val words: List<Word>,
        val myVotes: Map<String, Boolean>,
        val lastReveal: Reveal?,
        val scores: List<Score>,
    ) : CategoriesFrame("snapshot")

    data class MatchEnd(val winnerIds: List<String>, val standings: List<Standing>) : CategoriesFrame("matchEnd")

    /** Exactly one of [preset] and [text]. */
    data class Category(val id: String, val preset: CategoryPreset?, val text: String?)

    data class Word(val id: String, val categoryId: String, val text: String, val authorId: String)

    data class Answer(val categoryId: String, val userId: String, val text: String, val state: AnswerState, val points: Int, val yes: Int, val no: Int)

    /** [gained] in the last round that was revealed. */
    data class Score(val userId: String, val points: Int, val gained: Int)

    data class Standing(val userId: String, val place: Int, val points: Int, val uniqueWords: Int)
}

enum class CategoriesPhase { PICK, WRITE, VOTE, REVEAL }

enum class AnswerState(val points: Int) {
    EMPTY(0),
    WRONG_LETTER(0),
    REFUSED(0),
    SHARED(5),
    UNIQUE(10),

    /** The only accepted answer in its category. */
    ONLY(20),
}

/** The app translates the names. */
enum class CategoryPreset(val isChosenAtStart: Boolean) {
    CITY(true),
    COUNTRY(true),
    RIVER(true),
    NAME(true),
    ANIMAL(true),
    JOB(true),
    PLANT(false),
    FOOD(false),
    BRAND(false),
    SPORT(false),
}
