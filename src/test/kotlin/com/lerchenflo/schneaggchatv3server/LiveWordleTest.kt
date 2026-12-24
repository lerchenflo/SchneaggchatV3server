package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameContext
import com.lerchenflo.schneaggchatv3server.games.live.engine.LobbyPlayer
import com.lerchenflo.schneaggchatv3server.games.live.wordle.WordleLanguage
import com.lerchenflo.schneaggchatv3server.games.live.wordle.WordleLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.wordle.WordleMatch
import com.lerchenflo.schneaggchatv3server.games.live.wordle.WordleWords
import com.lerchenflo.schneaggchatv3server.games.live.wordle.markGuess
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The Wordle race over the game socket (docs/live-wordle-frames.md). */
class LiveWordleTest {

    /** The real game with known words. */
    private val words = listOf("KATZE", "BLUME", "STEIN", "VOGEL", "APFEL")
    private val definition = object : WordleLiveDefinition() {
        override fun create(context: LiveGameContext, players: List<LobbyPlayer>, settings: Map<String, Any>, seed: Long) = WordleMatch(
            context, players.map { it.userId }, words.take((settings.getValue("rounds") as String).toInt()), words, (settings.getValue("roundSeconds") as String).toLong() * 1000, Random(seed),
        ) { world.time }
    }
    private val world: LiveWorld = LiveWorld(definition)
    private val anna = world.player("anna")
    private val ben = world.player("ben")
    private val cleo = world.player("cleo")
    private val watcher = world.player("watcher")
    private lateinit var lobbyId: String

    private val start: JsonNode get() = watcher.games("roundStart").last()
    private val end: JsonNode get() = watcher.games("roundEnd").last()
    private fun JsonNode.of(player: LivePlayer): JsonNode = toList().single { it.get("userId").stringValue() == player.hex }
    private fun JsonNode.colors(): String = toList().joinToString("") { it.stringValue().take(1) }

    private fun startMatch(settings: String = """{"rounds":"3"}""") {
        lobbyId = world.lobby("WORDLE_LIVE", anna, ben, cleo)
        anna.send("""{"type":"setSettings","settings":$settings}""")
        watcher.send("""{"type":"joinLobby","lobbyId":"$lobbyId","asSpectator":true}""")
        world.start(anna, ben, cleo)
        world.pass(3_000)
    }

    private val rowsUsed = HashMap<Pair<LivePlayer, Int>, Int>()
    private fun LivePlayer.guess(word: String, round: Int = start.get("round").intValue(), row: Int = rowsUsed[this to round] ?: 0): String? =
        game("""{"t":"guess","round":$round,"row":$row,"word":"$word"}""").also { if (it == null) rowsUsed[this to round] = row + 1 }

    @Test
    fun `letters only for oneself, colors for everybody, the solution at the end`() {
        startMatch()
        assertNull(anna.guess("kakao"))
        assertNull(anna.guess("TANTE"))
        val mine = anna.games("myRows").last().get("rows").toList()
        assertEquals(listOf("KAKAO", "TANTE"), mine.map { it.get("word").stringValue() })
        assertEquals(listOf("CCAAA", "PCAAC"), mine.map { it.get("states").colors() })
        assertEquals(listOf("CCAAA", "PCAAC"), watcher.games("progress").map { it.get("states").colors() })
        ben.disconnect(); ben.connect()
        cleo.guess("KATZE")
        listOf(ben, cleo, watcher).forEach { player -> assertTrue(player.received.none { "KAKAO" in it.toString() || "TANTE" in it.toString() }, player.name) }
        listOf(anna, ben, watcher).forEach { player -> assertTrue(player.received.none { "KATZE" in it.toString() }, player.name) }
        assertTrue(watcher.games("myRows").isEmpty())
        world.pass(61_000)
        assertEquals("KATZE", end.get("solution").stringValue())
        assertTrue(watcher.received.none { "BLUME" in it.toString() })
    }

    @Test
    fun `points for tries and speed, the others have half a minute after the first one`() {
        startMatch()
        assertEquals(world.time + 120_000, start.get("endsAt").longValue())
        world.pass(10_000)
        ben.guess("HALLO")
        ben.guess("KATZE")
        assertEquals(world.time + 30_000, watcher.games("progress").last().get("endsAt").longValue())
        world.pass(5_000)
        anna.guess("KATZE")
        assertEquals(ben.games("progress").first { it.get("isSolved").booleanValue() }.get("endsAt"), watcher.games("progress").last().get("endsAt"), "only the first one")
        assertEquals("ALREADY_DONE", anna.guess("KATZE"))
        world.pass(25_900)
        assertTrue(watcher.games("roundEnd").isEmpty())
        world.pass(100)
        val results = end.get("results")
        assertEquals(listOf(8, 9, 0), listOf(anna, ben, cleo).map { results.of(it).get("points").intValue() }, "6 + 2, 5 + 3 + the A, not found")
        assertEquals(listOf(1, 2), listOf(anna, ben).map { results.of(it).get("tries").intValue() })
        assertTrue(results.of(cleo).get("tries").isNull)
        assertEquals(15_000, results.of(anna).get("solvedMillis").longValue())
        val standings = end.get("standings")
        assertEquals(listOf(ben, anna, cleo).map { it.hex }, standings.toList().map { it.get("userId").stringValue() })
        assertEquals(120_000, standings.of(cleo).get("totalMillis").longValue())
        world.pass(6_000)
        assertEquals(2, start.get("round").intValue())
        assertEquals(listOf(8, 9, 0), listOf(anna, ben, cleo).map { start.get("players").of(it).get("points").intValue() })
        assertTrue(start.get("players").toList().all { it.get("rows").size() == 0 })
    }

    @Test
    fun `a letter of the word is shown to everybody, all of them mixed after the first one has it`() {
        fun LivePlayer.found() = games("letters").last().get("found").toList().joinToString("") { it.get("letter").stringValue() }
        startMatch()
        anna.guess("KAKAO")
        assertEquals("KA", ben.found(), "the second K and A are not in the word")
        cleo.guess("KASSE")
        assertEquals("KAE", watcher.found())
        val sent = watcher.games("letters").size
        ben.guess("ASSEL")
        assertEquals(sent, watcher.games("letters").size, "nothing new")
        assertTrue(watcher.games("letters").all { it.get("mixed").isNull })
        ben.guess("KATZE")
        val mixed = cleo.games("letters").last().get("mixed").stringValue()
        assertEquals("KATZE".toList().sorted(), mixed.toList().sorted())
        assertFalse(mixed == "KATZE")
        cleo.disconnect(); cleo.connect()
        assertEquals(mixed, cleo.games("snapshot").last().get("letters").get("mixed").stringValue())
        anna.guess("KATZE"); cleo.guess("KATZE")
        world.pass(100)
        assertEquals(listOf(2, 0, 1), listOf(anna, ben, cleo).map { end.get("results").of(it).get("foundLetters").intValue() })
        world.pass(8_000)
        anna.guess("LLAMA", round = 2)
        assertEquals("LM", watcher.found(), "a new word starts without letters")
    }

    @Test
    fun `refused guesses`() {
        startMatch()
        assertEquals("NOT_PLAYER", watcher.guess("KATZE"))
        listOf("KATZ", "KATZEN", "KATZ1", "KÄTZE", "KA ZE").forEach { assertEquals("BAD_GUESS", anna.guess(it), it) }
        assertEquals("WRONG_ROUND", anna.guess("KATZE", round = 2))
        assertEquals("WRONG_ROW", anna.guess("KATZE", row = 1))
        assertNull(anna.guess("HALLO"))
        assertEquals("WRONG_ROW", anna.guess("HALLO", row = 0), "a double tap counts once")
        listOf("""{"t":"guess","round":1,"row":1}""", """{"t":"guess","round":1,"row":1,"word":5}""", """{"t":"x"}""", "{}").forEach { assertEquals("BAD_MESSAGE", anna.game(it), it) }
        repeat(5) { assertNull(anna.guess("HALLO")) }
        assertTrue(watcher.games("progress").last().get("isDone").booleanValue())
        assertFalse(watcher.games("progress").last().get("isSolved").booleanValue())
        assertEquals("ALREADY_DONE", anna.guess("KATZE"))
        ben.guess("KATZE"); cleo.guess("KATZE")
        world.pass(100)
        assertEquals("WRONG_ROUND", anna.guess("KATZE", round = 1, row = 0), "over")
        world.pass(6_000)
        assertEquals("WRONG_ROUND", anna.guess("BLUME", round = 2), "not started")
        world.pass(2_000)
        assertNull(anna.guess("BLUME", round = 2))
    }

    @Test
    fun `the end - most points win`() {
        startMatch()
        words.take(3).forEachIndexed { index, word ->
            cleo.guess("HALLO")
            listOf(ben, anna, cleo).forEach { assertNull(it.guess(word)); world.time += 1_000 }
            world.pass(if (index < 2) 8_100 else 100)
        }
        assertTrue(end.get("nextAt").isNull)
        val matchEnd = watcher.games("matchEnd").single()
        assertEquals(listOf(ben.hex), matchEnd.get("winnerIds").toList().map { it.stringValue() })
        assertEquals(listOf(27, 24, 20), listOf(ben, anna, cleo).map { matchEnd.get("standings").of(it).get("points").intValue() })
        assertEquals(matchEnd, watcher.lobby.get("results"))
        assertEquals("ENDED", watcher.phase)
        assertEquals(0, world.runningTimers)
    }

    @Test
    fun `a lost player is waited for ten seconds and gets the own rows back, one who left is not`() {
        startMatch()
        anna.guess("HALLO")
        anna.disconnect()
        ben.guess("KATZE")
        cleo.send("""{"type":"leaveLobby"}""")
        world.pass(9_800)
        assertTrue(watcher.games("roundEnd").isEmpty())
        anna.connect()
        assertEquals("HALLO", anna.games("myRows").last().get("rows").get(0).get("word").stringValue())
        val snapshot = anna.games("snapshot").single()
        assertEquals(1, snapshot.get("players").of(anna).get("rows").size())
        assertTrue(snapshot.get("players").of(ben).get("isSolved").booleanValue())
        world.pass(5_000)
        assertTrue(watcher.games("roundEnd").isEmpty())
        anna.guess("KATZE")
        world.pass(100)
        assertEquals(1, watcher.games("roundEnd").size)
        cleo.send("""{"type":"joinLobby","lobbyId":"$lobbyId"}""")
        assertEquals(end, cleo.games("snapshot").single().get("lastRoundEnd"))
    }

    @Test
    fun `nobody finds anything - no winner`() {
        startMatch("""{"rounds":"1","roundSeconds":"120"}""")
        world.pass(121_000)
        assertEquals(0, watcher.games("matchEnd").single().get("winnerIds").size())
    }

    @Test
    fun `marking and words are the app's`() {
        fun mark(guess: String, solution: String) = markGuess(guess, solution).joinToString("") { it.name.take(1) }
        assertEquals("CCCCC", mark("KATZE", "KATZE"))
        assertEquals("ACPAA", mark("TEEEN", "SEIDE"), "two E in the solution, one of them hit: only one more is marked")
        assertEquals("ACPAA", mark("LLAMA", "ALIBI"), "the only L is hit, the other one is absent")
        WordleLanguage.entries.forEach { language ->
            val picked = WordleWords.pick(language, 5, Random(1))
            assertEquals(5, picked.toSet().size)
            assertTrue(WordleWords.pick(language, 2_000, Random(1)).let { all -> all.size > 1_200 && all.all { Regex("[A-Z]{5}").matches(it) } })
        }
    }
}
