package com.lerchenflo.schneaggchatv3server.games.live.wordle

import com.lerchenflo.schneaggchatv3server.games.live.engine.gameList
import kotlin.random.Random

const val WORDLE_LETTERS = 5
const val WORDLE_ROWS = 6

enum class WordleLanguage { DE, EN }

/** The app's lists of solutions (games/domain/wordle). No dictionary: any five letters are a guess. */
object WordleWords {
    private val lists: Map<WordleLanguage, List<String>> by lazy { WordleLanguage.entries.associateWith { gameList("wordle/${it.name.lowercase()}.txt") } }

    fun all(language: WordleLanguage): List<String> = lists.getValue(language)

    /** Different words. */
    fun pick(language: WordleLanguage, count: Int, random: Random): List<String> = lists.getValue(language).shuffled(random).take(count)
}

enum class LetterState { CORRECT, PRESENT, ABSENT }

/**
 * One to one the app's marking (games/domain/wordle/WordleEngine.kt): exact hits first, then the
 * other letters as often as they are left in the solution.
 */
fun markGuess(guess: String, solution: String): List<LetterState> {
    val leftovers = solution.indices.filter { guess[it] != solution[it] }.map { solution[it] }.toMutableList()
    return guess.indices.map { index ->
        when {
            guess[index] == solution[index] -> LetterState.CORRECT
            leftovers.remove(guess[index]) -> LetterState.PRESENT
            else -> LetterState.ABSENT
        }
    }
}
