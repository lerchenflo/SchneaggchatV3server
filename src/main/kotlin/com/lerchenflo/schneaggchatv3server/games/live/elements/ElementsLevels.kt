package com.lerchenflo.schneaggchatv3server.games.live.elements

import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGame

/** In the languages of the app. */
data class ElementsLevelName(val en: String, val de: String, val it: String)

/** `key=value` lines, then `grid` and its rows, then `machines` and their lines, which the app gets as they are. */
class ElementsLevelFile(text: String) {
    private val lines = text.lines()
    private val gridAt = lines.indexOf("grid")
    private val machinesAt = lines.indexOf("machines")
    private val values = lines.take(gridAt).filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }

    val name = ElementsLevelName(en = values.getValue("name.en"), de = values.getValue("name.de"), it = values.getValue("name.it"))
    val targetSeconds: Int = values.getValue("target").toInt()
    val rows: List<String> = lines.subList(gridAt + 1, machinesAt)
    val machines: List<String> = lines.drop(machinesAt + 1).filter { it.isNotBlank() }
    val level: ElementsLevel = ElementsLevel.of(rows, machines)
}

/** The names are values of a lobby setting. */
enum class ElementsDifficulty { EASY, NORMAL, HARD }

/** `src/main/resources/games/elements`: `two-01.level`, `two-02.level` and so on, the easiest first. */
object ElementsLevels {
    private val FILE_NAMES = mapOf(2 to "two", 3 to "three", 4 to "four")

    private val byTeamSize: Map<Int, List<ElementsLevelFile>> = FILE_NAMES.mapValues { (_, name) -> readAll(name) }

    fun forTeamOf(size: Int): List<ElementsLevelFile> = byTeamSize[size].orEmpty()

    private fun readAll(name: String): List<ElementsLevelFile> =
        generateSequence(1) { it + 1 }.map { number -> read("$name-${number.toString().padStart(2, '0')}") }.takeWhile { it != null }.filterNotNull().toList()

    private fun read(name: String): ElementsLevelFile? =
        LiveGame::class.java.getResourceAsStream("/games/elements/$name.level")?.use { ElementsLevelFile(it.readBytes().decodeToString()) }
}

/** [count] levels in a row, or as many as there are. */
fun List<ElementsLevelFile>.journey(count: Int, difficulty: ElementsDifficulty): List<ElementsLevelFile> {
    val left = (size - count).coerceAtLeast(0)
    val first = when (difficulty) {
        ElementsDifficulty.EASY -> 0
        ElementsDifficulty.NORMAL -> left / 2
        ElementsDifficulty.HARD -> left
    }
    return drop(first).take(count)
}
