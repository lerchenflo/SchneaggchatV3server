package com.lerchenflo.schneaggchatv3server

import tools.jackson.databind.JsonNode
import kotlin.random.Random
import kotlin.test.assertTrue

/** Values no app would send, as JSON. */
private val HOSTILE_VALUES = listOf(
    "null", "true", "-1", "0", "1", "2", "3", "7", "99", "1.5", "2147483647", "-2147483648", "2147483648", "9223372036854775808",
    "1e400", "-1e400", "1e-400", "9".repeat(400), "-" + "9".repeat(400), "0." + "9".repeat(400), "\"\"", "\"0\"", "\" \"", "\"\\u0000\"", "\"\\uD83D\"",
    "\"" + "x".repeat(3_000) + "\"", "\"ffffffffffffffffffffffff\"", "[]", "{}", "[null]", "[0,0,0,0,0]", "[-1]", "[5]", "[1e400]",
    "[" + "0,".repeat(1_000) + "0]", "[".repeat(200) + "]".repeat(200),
)

internal fun hostileValue(random: Random): String = HOSTILE_VALUES.random(random)

/** One frame of a game: its `t` and for every field what a real app would send right now. */
internal class HostileFrame(private val t: String, vararg fields: Pair<String, (JsonNode) -> List<Any?>>) {
    private val fields = fields.toMap()

    /** Mostly right values, or nobody would ever get past the first check. */
    fun next(state: JsonNode, random: Random): String {
        val values = fields.map { (name, plausible) ->
            val value = if (random.nextInt(4) == 0) hostileValue(random) else plausible(state).random(random).toString()
            "\"$name\":$value"
        }
        return (listOf("\"t\":\"$t\"") + values).joinToString(",", "{", "}")
    }
}

/** Sends thousands of odd frames from everybody. An exception in a game ends the match for all, so none may get through. */
internal fun LiveWorld.surviveHostileInput(gameId: String, players: List<LivePlayer>, watcher: LivePlayer, stateFrame: String, settings: String?, vararg frames: HostileFrame) {
    val random = Random(1)
    val lobbyId = lobby(gameId, *players.toTypedArray())
    settings?.let { players.first().send("""{"type":"setSettings","settings":$it}""") }
    watcher.send("""{"type":"joinLobby","lobbyId":"$lobbyId","asSpectator":true}""")
    start(*players.toTypedArray())
    pass(9_000)
    var accepted = 0
    repeat(6_000) {
        if (watcher.phase == "ENDED") players.first().send("""{"type":"toLobby"}""")
        if (watcher.phase == "LOBBY") start(*players.toTypedArray())
        val frame = frames.random(random).next(watcher.games(stateFrame).lastOrNull() ?: return@repeat pass(100), random)
        if ((players + watcher).random(random).game(frame) == null) accepted++
        // Everybody gets this error when a match ends by an exception
        assertTrue(watcher.all("error").none { it.get("message").stringValue() == "The match had a problem and was ended" }, "ended by ${frame.take(300)}")
        if (random.nextInt(4) == 0) pass(100)
    }
    assertTrue(accepted > 20, "$gameId: only $accepted frames got through, the test is too weak")
}
