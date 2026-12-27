package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.categories.AnswerState
import com.lerchenflo.schneaggchatv3server.games.live.categories.CategoryList
import com.lerchenflo.schneaggchatv3server.games.live.categories.CategoryPreset
import com.lerchenflo.schneaggchatv3server.games.live.categories.WrittenAnswer
import com.lerchenflo.schneaggchatv3server.games.live.categories.beginsWith
import com.lerchenflo.schneaggchatv3server.games.live.categories.rate
import com.lerchenflo.schneaggchatv3server.games.live.categories.wordsOfOne
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CategoriesRulesTest {

    private fun answers(vararg texts: String) = texts.mapIndexed { index, text -> WrittenAnswer("city", "player$index", text) }

    private fun states(letter: Char, vararg texts: String, refused: Set<Int> = emptySet()): List<AnswerState> {
        val answers = answers(*texts)
        return rate(answers, letter, refused.map(answers::get).toSet()).map { it.state }
    }

    @Test
    fun `the first letter - case, accents and spaces don't count`() {
        listOf("Aachen", "aachen", "Ägypten", "ägypten", "A\u0308gypten", "Àrzl", "  Aachen").forEach { assertTrue(beginsWith('A', it), it) }
        assertTrue(beginsWith('E', "Épinal"))
        listOf("", " ", "Berlin", "!", "1A", "😀").forEach { assertFalse(beginsWith('A', it), it) }
    }

    @Test
    fun `the same word - case, accents, spaces, hyphens and punctuation don't count`() {
        assertEquals(List(5) { AnswerState.SHARED }, states('S', "Sao Paulo", "são paulo", "Sao-Paulo", "SAOPAULO!", "Sao  Paulo."))
        assertEquals(listOf(AnswerState.UNIQUE, AnswerState.UNIQUE), states('S', "Salzburg", "Salzburgs"))
        assertTrue(wordsOfOne(answers("Sao Paulo", "são-paulo"), 'S').isEmpty(), "nobody votes on them")
    }

    @Test
    fun `the same word in two categories is not the same answer`() {
        val answers = listOf(WrittenAnswer("city", "anna", "Berlin"), WrittenAnswer("name", "ben", "Berlin"))
        assertEquals(answers, wordsOfOne(answers, 'B'))
    }

    @Test
    fun `points for every kind of answer`() {
        assertEquals(listOf(AnswerState.ONLY, AnswerState.EMPTY, AnswerState.WRONG_LETTER), states('B', "Berlin", "", "Wien"))
        assertEquals(listOf(AnswerState.UNIQUE, AnswerState.SHARED, AnswerState.SHARED), states('B', "Berlin", "Bern", "bern"))
        assertEquals(listOf(AnswerState.ONLY, AnswerState.REFUSED), states('B', "Berlin", "Bxyz", refused = setOf(1)))
        assertEquals(listOf(20, 10, 5, 0, 0, 0), listOf(AnswerState.ONLY, AnswerState.UNIQUE, AnswerState.SHARED, AnswerState.REFUSED, AnswerState.WRONG_LETTER, AnswerState.EMPTY).map { it.points })
    }

    @Test
    fun `categories - 3 to 10, none twice, own ones have 1 to 30 characters`() {
        val list = CategoryList(null)
        assertEquals(listOf("CITY", "COUNTRY", "RIVER", "NAME", "ANIMAL", "JOB"), list.all.map { it.preset?.name })
        assertEquals("CATEGORY_EXISTS", list.add(CategoryPreset.CITY))
        assertEquals("BAD_CATEGORY", list.addOwn(""))
        assertEquals("BAD_CATEGORY", list.addOwn("x".repeat(31)))
        assertNull(list.addOwn("Movie Star"))
        assertEquals("CATEGORY_EXISTS", list.addOwn("movie  STAR"))
        listOf(CategoryPreset.PLANT, CategoryPreset.FOOD, CategoryPreset.BRAND).forEach { assertNull(list.add(it)) }
        assertEquals("TOO_MANY_CATEGORIES", list.addOwn("One more"))
        assertEquals(10, list.all.size)
        assertEquals("UNKNOWN_CATEGORY", list.remove("nope"))
        list.all.drop(3).forEach { assertNull(list.remove(it.id)) }
        assertEquals("TOO_FEW_CATEGORIES", list.remove(list.all.first().id))
        assertEquals(3, list.all.size)
    }

    @Test
    fun `the id of a removed category is not given to another one`() {
        val list = CategoryList(null)
        list.addOwn("Movie")
        val removed = list.all.last().id
        list.remove(removed)
        list.addOwn("Song")
        assertTrue(list.all.last().id != removed)
        val again = CategoryList(list.all)
        again.addOwn("Dish")
        assertEquals(again.all.size, again.all.map { it.id }.toSet().size, "also after a rematch")
    }
}
