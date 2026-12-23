package com.lerchenflo.schneaggchatv3server.games.live.undercover

import java.text.Normalizer
import kotlin.random.Random

enum class UndercoverLanguage { EN, DE }

data class WordPair(val civilianWord: String, val undercoverWord: String, val mrWhiteTip: String)

/** The app's word lists (games/domain/undercover/UndercoverWordList.kt), one pair and its tip per line. */
object UndercoverWords {

    private val pairs: Map<UndercoverLanguage, List<WordPair>> by lazy { UndercoverLanguage.entries.associateWith(::load) }

    /**
     * The lists are in the public app with the civilians' word first, so whoever knows them would know
     * their role from their word. That's why the two words swap at random.
     */
    fun pick(language: UndercoverLanguage, random: Random): WordPair {
        val pair = pairs.getValue(language).random(random)
        return if (random.nextBoolean()) pair else pair.copy(civilianWord = pair.undercoverWord, undercoverWord = pair.civilianWord)
    }

    private fun load(language: UndercoverLanguage): List<WordPair> {
        val path = "/games/undercover/${language.name.lowercase()}.tsv"
        val file = checkNotNull(UndercoverWords::class.java.getResourceAsStream(path)) { "$path is missing" }
        return file.bufferedReader().useLines { lines ->
            lines.filter { it.isNotBlank() }.map { it.split('\t') }.map { (first, second, tip) -> WordPair(first, second, tip) }.toList()
        }
    }
}

/**
 * Whether [clue] gives away [word]: upper case, accents, spaces and punctuation don't hide it. A word of
 * up to three letters only counts on its own, or "MIT" would forbid half of the German language.
 */
internal fun givesAway(clue: String, word: String): Boolean {
    val secret = plain(word)
    if (secret.length > SHORT_WORD) return secret in plain(clue)
    val parts = clue.split(NOT_IN_WORD).map(::plain)
    // Several parts together, because of words like "H&M"
    return parts.indices.any { start -> parts.drop(start).runningReduce(String::plus).any { it == secret } }
}

/** "ß" is "SS" in capitals. */
private fun plain(text: String): String =
    Normalizer.normalize(text, Normalizer.Form.NFKD).lowercase().replace("ß", "ss").filter { it.isLetterOrDigit() }

private const val SHORT_WORD = 3
private val NOT_IN_WORD = Regex("[^\\p{L}\\p{M}\\p{N}]+")
