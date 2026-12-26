package com.lerchenflo.schneaggchatv3server.games.live.drawguess

import com.lerchenflo.schneaggchatv3server.games.live.engine.gameList
import com.lerchenflo.schneaggchatv3server.games.live.engine.plainText
import com.lerchenflo.schneaggchatv3server.games.live.engine.standsAlone
import java.text.Normalizer
import kotlin.random.Random

enum class DrawLanguage { DE, EN, IT }

/** [level]: 1 is easy to draw, 3 is hard. */
data class DrawWord(val word: String, val level: Int)

/** Lines of level and word. */
object DrawGuessWords {
    val LEVELS = 1..3

    private val words: Map<DrawLanguage, List<DrawWord>> by lazy { DrawLanguage.entries.associateWith(::load) }

    fun of(language: DrawLanguage): List<DrawWord> = words.getValue(language)

    private fun load(language: DrawLanguage): List<DrawWord> =
        gameList("drawguess/${language.name.lowercase()}.tsv").map { it.split('\t') }.map { (level, word) -> DrawWord(word, level.toInt()) }
}

/** The words of one match: every one is offered only once, as long as there are any left. */
class WordDecks(private val language: DrawLanguage, private val random: Random) {
    private val decks = HashMap<Int, ArrayDeque<DrawWord>>()

    /** One of every level. */
    fun draw(): List<DrawWord> = DrawGuessWords.LEVELS.map { level ->
        val deck = decks.getOrPut(level) { ArrayDeque() }
        if (deck.isEmpty()) deck += DrawGuessWords.of(language).filter { it.level == level }.shuffled(random)
        deck.removeFirst()
    }
}

/** What the guessers see of a word: `_` for every letter that is still hidden. */
class MaskedWord(private val word: String) {
    private val hidden = word.indices.filterTo(mutableSetOf()) { word[it].isLetter() }

    /** Never more than a third of the word, and nothing of a very short one. */
    val maxHints: Int = if (hidden.size <= SHORT_WORD) 0 else hidden.size / 3

    val mask: String get() = word.mapIndexed { index, letter -> if (index in hidden) HIDDEN else letter }.joinToString("")

    fun uncoverLetter(random: Random) {
        hidden -= hidden.random(random)
    }

    private companion object {
        const val HIDDEN = '_'
        const val SHORT_WORD = 3
    }
}

enum class GuessVerdict { RIGHT, CLOSE, WRONG }

/** A guess with more words around it is right too, or everybody would read the word there. */
fun judge(guess: String, word: String): GuessVerdict {
    val allowedMistakes = if (plainText(word).length >= LONG_WORD) 2 else 1
    return when {
        SPELLINGS.any { spell -> standsAlone(spell(guess), spell(word)) } -> GuessVerdict.RIGHT
        SPELLINGS.any { spell -> editDistance(plainText(spell(guess)), plainText(spell(word))) <= allowedMistakes } -> GuessVerdict.CLOSE
        else -> GuessVerdict.WRONG
    }
}

private const val LONG_WORD = 8

/** "Bär" can be written "bar" and "baer". */
private val SPELLINGS: List<(String) -> String> = listOf({ it }, ::withLongUmlauts)

private fun withLongUmlauts(text: String): String =
    Normalizer.normalize(text, Normalizer.Form.NFC).lowercase().replace("ä", "ae").replace("ö", "oe").replace("ü", "ue")

/** How many letters have to be added, removed or exchanged. */
private fun editDistance(from: String, to: String): Int {
    var previous = IntArray(to.length + 1) { it }
    from.forEachIndexed { row, letter ->
        val current = IntArray(to.length + 1)
        current[0] = row + 1
        to.forEachIndexed { column, other ->
            val exchanged = previous[column] + if (letter == other) 0 else 1
            current[column + 1] = minOf(exchanged, previous[column + 1] + 1, current[column] + 1)
        }
        previous = current
    }
    return previous[to.length]
}
