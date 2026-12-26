package com.lerchenflo.schneaggchatv3server.games.live.drawguess

/**
 * Payloads of the `game` frames (docs/live-draw-guess-frames.md). The word is secret until [TurnEnd]:
 * before it only [Choices], [Word] and [Snapshot] have a field for it, and those are made for one person.
 */
sealed class DrawGuessFrame(val t: String) {

    data class TurnStart(val turn: Int, val turns: Int, val round: Int, val rounds: Int, val drawerId: String, val endsAt: Long) : DrawGuessFrame("turnStart")

    data class Choices(val turn: Int, val words: List<Choice>) : DrawGuessFrame("choices")

    data class DrawStart(
        val turn: Int,
        val drawerId: String,
        val startsAt: Long,
        val endsAt: Long,
        val mask: String,
        val level: Int,
        val twist: DrawTwist,
    ) : DrawGuessFrame("drawStart")

    data class Word(val turn: Int, val word: String) : DrawGuessFrame("word")

    data class Hint(val turn: Int, val mask: String) : DrawGuessFrame("hint")

    /** A new element, or more [points] for the last one. */
    data class Draw(
        val turn: Int,
        val id: Int,
        val kind: DrawKind,
        val color: Int,
        val width: Int,
        val isFilled: Boolean,
        val points: List<Int>,
    ) : DrawGuessFrame("draw")

    data class Undo(val turn: Int) : DrawGuessFrame("undo")

    data class Paper(val turn: Int, val color: Int) : DrawGuessFrame("paper")

    data class Clear(val turn: Int) : DrawGuessFrame("clear")

    data class Guess(val turn: Int, val userId: String, val text: String) : DrawGuessFrame("guess")

    /** Only to who wrote it: for the others it would be a hint. */
    data class Close(val turn: Int, val text: String) : DrawGuessFrame("close")

    data class Guessed(val turn: Int, val userId: String, val points: Int, val place: Int) : DrawGuessFrame("guessed")

    data class Liked(val turn: Int, val userId: String) : DrawGuessFrame("liked")

    /** [word] is null when the drawer went before choosing one, [nextAt] after the last turn. */
    data class TurnEnd(
        val turn: Int,
        val drawerId: String,
        val word: String?,
        val reason: TurnEndReason,
        val scores: List<Score>,
        val nextAt: Long?,
    ) : DrawGuessFrame("turnEnd")

    /** Before the first turn [turn] is 0. [choices] and [word] are only filled for who may know them. */
    data class Snapshot(
        val phase: DrawGuessPhase,
        val turn: Int,
        val turns: Int,
        val round: Int,
        val rounds: Int,
        val drawerId: String,
        val startsAt: Long,
        val endsAt: Long,
        val mask: String?,
        val level: Int?,
        val twist: DrawTwist?,
        val paper: Int,
        val elements: List<Element>,
        val choices: List<Choice>?,
        val word: String?,
        val guessedIds: List<String>,
        val likedIds: List<String>,
        val guesses: List<WrongGuess>,
        val lastTurnEnd: TurnEnd?,
        val scores: List<Score>,
    ) : DrawGuessFrame("snapshot")

    /** [mostLiked] is null in the results of the lobby, they go out with every lobby state. */
    data class MatchEnd(val winnerIds: List<String>, val standings: List<Standing>, val mostLiked: LikedDrawing?) : DrawGuessFrame("matchEnd")

    data class Choice(val word: String, val level: Int)

    /** [points]: x, y, x, y, ... */
    data class Element(val id: Int, val kind: DrawKind, val color: Int, val width: Int, val isFilled: Boolean, val points: List<Int>)

    data class WrongGuess(val userId: String, val text: String)

    /** [gained] in the last turn that ended. */
    data class Score(val userId: String, val points: Int, val gained: Int)

    /** [guessed]: how many words. [likes] for the own drawings. */
    data class Standing(val userId: String, val place: Int, val points: Int, val guessed: Int, val likes: Int)

    data class LikedDrawing(val drawerId: String, val word: String, val paper: Int, val elements: List<Element>, val likes: Int)
}

enum class DrawGuessPhase { CHOOSE, DRAW, REVEAL }

enum class TurnEndReason { ALL_GUESSED, TIME, DRAWER_LEFT }

enum class DrawKind { PEN, LINE, RECT, OVAL }

/** MIRROR and FADING only change what the apps show. */
enum class DrawTwist { NONE, ONE_COLOR, ONE_LINE, MIRROR, FADING }
