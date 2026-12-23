package com.lerchenflo.schneaggchatv3server.games.live.engine

/** The lines of a word list under src/main/resources/games. */
fun gameList(path: String): List<String> {
    val file = checkNotNull(LiveGame::class.java.getResourceAsStream("/games/$path")) { "The list $path is missing" }
    return file.bufferedReader().useLines { lines -> lines.filter { it.isNotBlank() }.toList() }
}
