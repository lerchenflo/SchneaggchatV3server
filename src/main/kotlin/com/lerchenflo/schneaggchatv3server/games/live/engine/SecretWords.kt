package com.lerchenflo.schneaggchatv3server.games.live.engine

import java.text.Normalizer

/**
 * Whether [text] gives away [word]: upper case, accents, spaces and punctuation don't hide it. A word of
 * up to three letters only counts on its own, or "MIT" would be in half of the German language.
 */
fun givesAway(text: String, word: String): Boolean {
    val secret = plainText(word)
    if (secret.length > SHORT_WORD) return secret in plainText(text)
    val parts = text.split(NOT_IN_WORD).map(::plainText)
    // Several parts together, because of words like "H&M"
    return parts.indices.any { start -> parts.drop(start).runningReduce(String::plus).any { it == secret } }
}

/** Only letters and digits, in lower case and without accents. "ß" is "SS" in capitals. */
fun plainText(text: String): String =
    Normalizer.normalize(text, Normalizer.Form.NFKD).lowercase().replace("ß", "ss").filter { it.isLetterOrDigit() }

private const val SHORT_WORD = 3
private val NOT_IN_WORD = Regex("[^\\p{L}\\p{M}\\p{N}]+")
