package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.undercover.UndercoverLanguage
import com.lerchenflo.schneaggchatv3server.games.live.undercover.UndercoverLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.undercover.UndercoverWords
import com.lerchenflo.schneaggchatv3server.games.live.engine.givesAway
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Undercover over the game socket (docs/live-undercover-frames.md). */
class LiveUndercoverTest {

    /** One lobby with [count] players and a spectator, started with [settings]. */
    private class Match(count: Int, settings: String = "") {
        private val definition = UndercoverLiveDefinition()
        val world = LiveWorld(definition).also { world -> definition.now = { world.time } }
        val players = List(count) { world.player("player$it") }
        val watcher = world.player("watcher")
        val host = players.first()

        init {
            val lobbyId = world.lobby("UNDERCOVER_LIVE", *players.toTypedArray())
            host.send("""{"type":"setSettings","settings":{$settings}}""")
            watcher.send("""{"type":"joinLobby","lobbyId":"$lobbyId","asSpectator":true}""")
        }

        fun start() = also { world.start(*players.toTypedArray()) }

        val state: JsonNode get() = watcher.games("state").last()
        val phase: String get() = state.get("phase").stringValue()
        val step: Int get() = state.get("step").intValue()
        val matchEnd: JsonNode? get() = watcher.games("matchEnd").singleOrNull()
        val current: LivePlayer? get() = state.text("currentPlayerId")?.let(::playerOf)
        val alive: List<LivePlayer> get() = state.get("players").toList().filter { it.get("isAlive").booleanValue() }.map { playerOf(it.text("userId")!!) }
        private val words: List<String> get() = players.mapNotNull { it.word }

        /** With at least two civilians and one undercover: whose word is the rare one. */
        val undercovers: List<LivePlayer> get() = players.filter { player -> player.word != null && words.count { it == player.word } < words.size / 2.0 }
        val mrWhites: List<LivePlayer> get() = players.filter { it.word == null }
        val civilians: List<LivePlayer> get() = players - undercovers.toSet() - mrWhites.toSet()

        fun playerOf(id: String) = players.single { it.hex == id }
        val LivePlayer.word: String? get() = games("secret").last().text("word")
        fun LivePlayer.shown(): JsonNode = state.get("players").toList().single { it.text("userId") == hex }

        fun LivePlayer.clue(text: String, at: Int = step) = game("""{"t":"clue","step":$at,"text":"$text"}""")
        fun LivePlayer.vote(target: LivePlayer, at: Int = step) = game("""{"t":"vote","step":$at,"userId":"${target.hex}"}""")
        fun LivePlayer.guess(text: String, at: Int = step) = game("""{"t":"guess","step":$at,"text":"$text"}""")

        fun readWords() = world.pass(8_000)

        fun giveClues() {
            while (phase == "CLUES") assertNull(current!!.clue("clue number $step"))
        }

        /** Everybody votes for [target], who votes for somebody else; ends in the phase after the result. */
        fun voteOut(target: LivePlayer) {
            giveClues()
            alive.forEach { assertNull(it.vote(if (it === target) (alive - target).first() else target)) }
            world.pass(100)
            assertEquals("VOTE_RESULT", phase)
            world.pass(6_000)
        }
    }

    private fun match(count: Int, settings: String = "", test: Match.() -> Unit) = Match(count, settings).start().test()

    // ── Secrets ──

    @Test
    fun `nobody ever gets the word or role of somebody else before the end`() {
        repeat(10) { run ->
            match(count = 6, settings = """"undercovers":"1","mrWhites":"1","mrWhiteTip":${run % 2 == 0}""") {
                val random = Random(run)
                val allWords = players.mapNotNull { it.word }.toSet()
                assertEquals(2, allWords.size)
                readWords()
                var steps = 0
                while (matchEnd == null) {
                    assertTrue(steps++ < 500, "the match doesn't end: $state")
                    when (phase) {
                        "CLUES" -> current!!.clue("hint $step")
                        "VOTING" -> alive.forEach { it.vote((alive - it).random(random)) }
                        // The undercover's word as a wrong guess must not come back to anybody
                        "MR_WHITE_GUESS" -> current!!.guess(undercovers.single().word!!)
                    }
                    if (random.nextInt(4) == 0) players.random(random).let { it.disconnect(); it.connect() }
                    world.pass(500)
                }
                checkSecrets(allWords)
                assertEquals(allWords, setOf(matchEnd!!.text("civilianWord"), matchEnd!!.text("undercoverWord")))
            }
        }
    }

    private fun Match.checkSecrets(allWords: Set<String>) {
        assertTrue(watcher.games("secret").isEmpty(), "a spectator gets no secret")
        val tipOwners = players.filter { player -> player.games("secret").any { !it.get("tip").isNull } }
        assertTrue(tipOwners.all { it.word == null })
        (players + watcher).forEach { receiver ->
            val ownWord = if (receiver === watcher) null else receiver.word
            val beforeEnd = receiver.received.filter { it.get("payload")?.text("t") != "matchEnd" && it.get("results")?.isNull != false }
            val texts = beforeEnd.flatMap { it.allTexts() }
            assertEquals(emptyList(), texts.filter { it in allWords - setOfNotNull(ownWord) }, receiver.name)
            receiver.games("state").flatMap { it.get("players").toList() }.forEach {
                assertTrue(it.get("role").isNull == it.get("isAlive").booleanValue(), "a role is only shown when the player is out")
            }
        }
    }

    private fun JsonNode.allTexts(): List<String> = if (isString) listOf(stringValue()) else toList().flatMap { it.allTexts() }

    @Test
    fun `only the own word is refused, whatever it looks like`() = match(4, """"undercovers":"1","mrWhites":"1"""") {
        readWords()
        val (civilianWord, undercoverWord) = civilians.first().let { it.word!! } to undercovers.single().word!!
        assertTrue(current !in mrWhites, "Mr. White never starts")
        repeat(4) {
            val player = current!!
            val own = player.word
            if (own != null) {
                listOf(own, "a $own!", own.uppercase(), own.lowercase()).forEach { assertEquals("BAD_CLUE", player.clue(it), it) }
                assertFalse(player.last("error").toString().contains(own))
            }
            assertEquals("BAD_CLUE", player.clue(" \\n "))
            assertEquals("BAD_MESSAGE", player.clue("x".repeat(41)))
            val other = if (own == civilianWord) undercoverWord else civilianWord
            assertNull(player.clue(if (own != null && givesAway(other, own)) "fine" else other))
        }
        assertEquals("VOTING", phase)
    }

    @Test
    fun `which clue gives a word away`() {
        listOf("Käse" to "kase", "Käse" to "Ich mag K Ä S E", "Hund" to "Hundehütte", "U-Boot" to "uboot", "Sun" to "the sun!", "MIT" to "mit Freude", "Tür" to "TÜR", "Sun" to "s u n", "H&M" to "bei h & m!", "Fuß" to "FUSS")
            .forEach { (word, clue) -> assertTrue(givesAway(clue, word), "$word in $clue") }
        listOf("Hund" to "bellt", "MIT" to "Mittag", "Rom" to "Kompromiss", "Tür" to "türkis").forEach { (word, clue) -> assertFalse(givesAway(clue, word), "$word in $clue") }
    }

    @Test
    fun `the words are complete and swap`() {
        UndercoverLanguage.entries.forEach { language ->
            val picked = (0 until 20_000).map { UndercoverWords.pick(language, Random(it)) }.toSet()
            assertTrue(picked.size > 740, "$language: ${picked.size}")
            assertTrue(picked.all { it.civilianWord.isNotBlank() && it.undercoverWord.isNotBlank() && it.mrWhiteTip.isNotBlank() && it.civilianWord != it.undercoverWord })
            assertTrue(picked.all { it.copy(civilianWord = it.undercoverWord, undercoverWord = it.civilianWord) in picked })
        }
    }

    // ── Flow ──

    @Test
    fun `clues in turn, then the vote`() = match(4) {
        assertEquals("READ_WORD", phase)
        val order = state.get("players").toList().map { it.text("userId")!! }
        readWords()
        assertEquals(order.first(), current!!.hex)
        val first = current!!
        assertEquals("NOT_YOUR_TURN", playerOf(order[1]).clue("too early"))
        assertEquals("NOT_YOUR_TURN", first.vote(playerOf(order[1])))
        assertEquals("NOT_PLAYER", watcher.clue("hello"))
        listOf("""{"t":"clue","text":"a"}""", """{"t":"clue","step":1,"text":5}""", """{"t":"vote","step":1,"userId":"x"}""", """{"t":"x"}""", "{}")
            .forEach { assertEquals("BAD_MESSAGE", first.game(it), it) }
        val oldStep = step
        assertNull(first.clue("one\\n two"))
        assertEquals("NOT_YOUR_TURN", first.clue("twice", at = oldStep))
        world.pass(60_900)
        assertEquals(order[1], current!!.hex)
        world.pass(100)
        assertEquals(order[2], current!!.hex)
        assertEquals(listOf("one two", null), state.get("clues").toList().map { it.text("text") })
        giveClues()

        assertEquals("VOTING", phase)
        val (a, b, c, d) = order.map(::playerOf)
        assertEquals("BAD_VOTE", a.vote(a))
        assertEquals("BAD_VOTE", a.vote(watcher))
        assertNull(a.vote(b))
        assertEquals("ALREADY_VOTED", a.vote(c))
        assertEquals(listOf(a.hex), state.get("votedUserIds").toList().map { it.stringValue() })
        assertTrue(state.get("lastVote").isNull)
        b.vote(a)
        c.vote(b)
        world.pass(100)
        assertEquals("VOTING", phase)
        d.vote(a)
        world.pass(100)
        assertEquals("VOTE_RESULT", phase)
        assertTrue(state.get("lastVote").get("outUserId").isNull, "a tie")
        assertEquals(4, state.get("lastVote").get("votes").size())
        world.pass(6_000)
        assertEquals(listOf("CLUES", order[1]), listOf(phase, current!!.hex), "the next round starts one player later")
        assertEquals(2, state.get("round").intValue())
    }

    @Test
    fun `civilians win when the undercover is out, a voted out player can do nothing any more`() = match(5) {
        readWords()
        val (firstOut, lateOut) = civilians.first() to undercovers.single()
        voteOut(firstOut)
        assertEquals("CIVILIAN", firstOut.shown().text("role"))
        assertEquals("OUT", firstOut.clue("still here"))
        assertEquals("OUT", firstOut.vote(lateOut))
        assertEquals("NOT_YOUR_TURN", firstOut.guess("word"))
        assertEquals(4, alive.size)
        voteOut(lateOut)
        val end = matchEnd!!
        assertEquals("CIVILIANS", end.text("winner"))
        assertEquals(civilians.map { it.hex }.toSet(), end.get("winnerIds").toList().map { it.stringValue() }.toSet())
        assertEquals(end, watcher.lobby.get("results"))
        assertEquals("ENDED", watcher.phase)
        assertEquals(0, world.runningTimers)
    }

    @Test
    fun `undercovers win with one civilian left, together with Mr White`() = match(5, """"undercovers":"1","mrWhites":"1"""") {
        readWords()
        civilians.take(2).forEach { voteOut(it) }
        assertEquals("UNDERCOVERS", matchEnd!!.text("winner"))
        assertEquals((undercovers + mrWhites).map { it.hex }.toSet(), matchEnd!!.get("winnerIds").toList().map { it.stringValue() }.toSet())
    }

    /** With many words, because "Fußball" is "FUSSBALL" in capitals. */
    @Test
    fun `Mr White guesses right and wins alone`() = repeat(60) {
        match(4, """"undercovers":"0","mrWhites":"1"""") {
            readWords()
            val white = mrWhites.single()
            voteOut(white)
            assertEquals(listOf("MR_WHITE_GUESS", white.hex), listOf(phase, current!!.hex))
            assertEquals("NOT_YOUR_TURN", civilians.first().guess("word"))
            assertEquals("BAD_CLUE", white.guess(" "))
            val word = civilians.first().word!!
            assertNull(white.guess("  ${word.uppercase()} "))
            assertEquals("MR_WHITE", matchEnd!!.text("winner"), word)
            assertEquals(listOf(white.hex), matchEnd!!.get("winnerIds").toList().map { it.stringValue() })
        }
    }

    @Test
    fun `a wrong guess is shown without its text, the match goes on`() = match(6, """"undercovers":"1","mrWhites":"1"""") {
        readWords()
        val white = mrWhites.single()
        voteOut(white)
        white.guess(undercovers.single().word!!)
        assertEquals("CLUES", phase)
        assertFalse(state.get("lastGuess").get("isRight").booleanValue())
        assertEquals(setOf("userId", "isRight"), state.get("lastGuess").propertyNames().toSet())
        voteOut(undercovers.single())
        assertEquals("CIVILIANS", matchEnd!!.text("winner"))
        assertEquals(undercovers.single().word, matchEnd!!.get("guesses").single().text("text"))
    }

    @Test
    fun `no guess in time counts as wrong`() = match(4, """"undercovers":"0","mrWhites":"1"""") {
        readWords()
        voteOut(mrWhites.single())
        world.pass(31_000)
        assertEquals("CIVILIANS", matchEnd!!.text("winner"))
    }

    // ── Lost players ──

    @Test
    fun `gone for 30 seconds is out, coming back in time brings the own word`() = match(6, """"undercovers":"2"""") {
        readWords()
        val gone = current!!
        val word = gone.word
        gone.disconnect()
        world.pass(29_000)
        gone.connect()
        assertEquals(word, gone.games("secret").last().text("word"))
        assertEquals(gone, current)
        gone.send("""{"type":"leaveLobby"}""")
        world.pass(600)
        assertEquals("PLAYER", gone.joinAs)
        world.pass(30_000)
        assertEquals("SPECTATOR", gone.joinAs)
        assertTrue(current != null && current !== gone)
        assertFalse(gone.shown().get("isAlive").booleanValue())
        gone.send("""{"type":"joinLobby","lobbyId":"${watcher.lobby.text("lobbyId")}"}""")
        assertEquals("OUT", gone.clue("back"))
        assertEquals(gone.word, word)
    }

    @Test
    fun `the vote waits ten seconds for a lost player, but not for one who left`() = match(5) {
        readWords()
        giveClues()
        val (lost, left) = civilians
        lost.disconnect()
        (alive - lost - left).forEach { it.vote(if (it === undercovers.single()) lost else undercovers.single()) }
        left.send("""{"type":"leaveLobby"}""")
        world.pass(9_900)
        assertEquals("VOTING", phase)
        world.pass(100)
        assertEquals("VOTE_RESULT", phase)
    }

    @Test
    fun `two rounds without any vote stop the match`() = match(3, """"clueSeconds":"30","voteSeconds":"30"""") {
        readWords()
        repeat(2) {
            assertEquals("CLUES", phase)
            giveClues()
            world.pass(31_000 + 6_000)
        }
        assertNull(matchEnd)
        assertEquals("MATCH_ABORTED", watcher.last("error").text("code"))
        assertEquals("LOBBY", watcher.phase)
    }

    // ── Settings ──

    @Test
    fun `a start needs a special role and two civilians`() {
        listOf(
            Triple(3, """"undercovers":"0","mrWhites":"0"""", false),
            Triple(3, """"undercovers":"1","mrWhites":"1"""", false),
            Triple(3, "", true),
            Triple(4, """"undercovers":"1","mrWhites":"1"""", true),
            Triple(6, """"undercovers":"3","mrWhites":"2"""", false),
            Triple(7, """"undercovers":"3","mrWhites":"2"""", true),
        ).forEach { (count, settings, canStart) ->
            val match = Match(count, settings)
            match.players.forEach { it.send("""{"type":"setReady","ready":true}""") }
            assertEquals(if (canStart) null else "BAD_SETTINGS", match.host.send("""{"type":"start"}"""), "$count players, $settings")
        }
    }

    @Test
    fun `players who are out and watchers only write to each other until the end`() = match(count = 5) {
        readWords()
        assertNull(watcher.chat("from outside"))
        val out = civilians.first()
        assertNull(out.chat("still in"))
        voteOut(out)
        assertNull(matchEnd)
        assertNull(out.chat("I know it"))
        val living = alive
        assertNull(living.first().chat("who is it"))

        living.forEach { assertEquals(listOf("still in" to false, "who is it" to false), it.chats) }
        assertEquals(listOf("still in" to false, "I know it" to true, "who is it" to false), out.chats)
        assertEquals(listOf("from outside" to true, "still in" to false, "I know it" to true, "who is it" to false), watcher.chats)

        voteOut(undercovers.single())
        assertNotNull(matchEnd)
        assertNull(out.chat("well played"))
        living.forEach { assertEquals("well played" to false, it.chats.last()) }
        assertTrue(living.none { player -> player.chats.any { (text) -> text == "I know it" } }, "nothing comes later")
    }
}

private fun JsonNode.text(name: String): String? = get(name)?.takeUnless { it.isNull }?.stringValue()
