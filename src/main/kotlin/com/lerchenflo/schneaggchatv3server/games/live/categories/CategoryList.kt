package com.lerchenflo.schneaggchatv3server.games.live.categories

/** The categories of a match. Every change is checked, a refused one changes nothing. */
class CategoryList(start: List<CategoriesFrame.Category>?) {

    var all: List<CategoriesFrame.Category> = start ?: CategoryPreset.entries.filter { it.isChosenAtStart }.map { CategoriesFrame.Category(idOf(it), it, text = null) }
        private set

    /** No id is used twice, or a late "remove" could hit another category. */
    private var lastOwnNumber = all.mapNotNull { it.id.removePrefix(OWN_ID).toIntOrNull() }.maxOrNull() ?: 0

    /** Null when it was added, else the reason. */
    fun add(preset: CategoryPreset): String? = add(CategoriesFrame.Category(idOf(preset), preset, text = null)) { it.preset == preset }

    fun addOwn(text: String): String? {
        if (text.length !in 1..MAX_TEXT) return BAD_CATEGORY
        lastOwnNumber++
        return add(CategoriesFrame.Category("$OWN_ID$lastOwnNumber", preset = null, text)) { it.text != null && comparable(it.text) == comparable(text) }
    }

    fun remove(id: String): String? = when {
        all.none { it.id == id } -> UNKNOWN_CATEGORY
        all.size == FEWEST -> TOO_FEW_CATEGORIES
        else -> {
            all = all.filter { it.id != id }
            null
        }
    }

    private fun add(category: CategoriesFrame.Category, isSame: (CategoriesFrame.Category) -> Boolean): String? = when {
        all.any(isSame) -> CATEGORY_EXISTS
        all.size == MOST -> TOO_MANY_CATEGORIES
        else -> {
            all += category
            null
        }
    }

    private fun idOf(preset: CategoryPreset) = preset.name.lowercase()

    private fun comparable(text: String) = text.filterNot { it.isWhitespace() }.lowercase()

    companion object {
        const val FEWEST = 3
        const val MOST = 10
        const val MAX_TEXT = 30
        private const val OWN_ID = "own"

        const val BAD_CATEGORY = "BAD_CATEGORY"
        const val CATEGORY_EXISTS = "CATEGORY_EXISTS"
        const val UNKNOWN_CATEGORY = "UNKNOWN_CATEGORY"
        const val TOO_FEW_CATEGORIES = "TOO_FEW_CATEGORIES"
        const val TOO_MANY_CATEGORIES = "TOO_MANY_CATEGORIES"
    }
}
