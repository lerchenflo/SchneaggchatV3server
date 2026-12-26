package com.lerchenflo.schneaggchatv3server.games.live.undercover

import com.lerchenflo.schneaggchatv3server.games.live.engine.gameList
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

    private fun load(language: UndercoverLanguage): List<WordPair> =
        gameList("undercover/${language.name.lowercase()}.tsv").map { it.split('\t') }.map { (first, second, tip) -> WordPair(first, second, tip) }
}
