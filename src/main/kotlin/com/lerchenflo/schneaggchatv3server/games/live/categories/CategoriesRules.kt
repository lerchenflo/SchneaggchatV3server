package com.lerchenflo.schneaggchatv3server.games.live.categories

import com.lerchenflo.schneaggchatv3server.games.live.engine.plainText

/** [author] is whatever stands for a player. */
data class WrittenAnswer<P>(val categoryId: String, val author: P, val text: String)

data class RatedAnswer<P>(val answer: WrittenAnswer<P>, val state: AnswerState)

/** Upper case, accents, spaces and punctuation in front don't count. */
fun beginsWith(letter: Char, text: String): Boolean = plainText(text).firstOrNull() == letter.lowercaseChar()

/** The words with the right letter that only one player has: the others vote on them. */
fun <P> wordsOfOne(answers: List<WrittenAnswer<P>>, letter: Char): List<WrittenAnswer<P>> = answers
    .filter { beginsWith(letter, it.text) }
    .groupBy { it.categoryId to plainText(it.text) }
    .values.filter { it.size == 1 }.flatten()

fun <P> rate(answers: List<WrittenAnswer<P>>, letter: Char, refused: Set<WrittenAnswer<P>>): List<RatedAnswer<P>> {
    val ofOne = wordsOfOne(answers, letter).toSet()
    val acceptedPerCategory = answers.filter { beginsWith(letter, it.text) && it !in refused }.groupingBy { it.categoryId }.eachCount()
    return answers.map { answer ->
        val state = when {
            answer.text.isEmpty() -> AnswerState.EMPTY
            !beginsWith(letter, answer.text) -> AnswerState.WRONG_LETTER
            answer in refused -> AnswerState.REFUSED
            answer !in ofOne -> AnswerState.SHARED
            acceptedPerCategory[answer.categoryId] == 1 -> AnswerState.ONLY
            else -> AnswerState.UNIQUE
        }
        RatedAnswer(answer, state)
    }
}
