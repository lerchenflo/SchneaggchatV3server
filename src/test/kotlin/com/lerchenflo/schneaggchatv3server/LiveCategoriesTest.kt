package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.categories.CategoriesLiveDefinition
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Stadt-Land-Fluss over the game socket (docs/live-categories-frames.md). */
class LiveCategoriesTest {

    private val definition = CategoriesLiveDefinition()
    private val world = LiveWorld(definition).also { world -> definition.now = { world.time } }
    private val players = listOf("anna", "ben", "cleo").map(world::player)
    private val anna = players[0]
    private val ben = players[1]
    private val cleo = players[2]
    private val watcher = world.player("watcher")

    private val writeStart: JsonNode get() = watcher.games("writeStart").last()
    private val round: Int get() = writeStart.get("round").intValue()
    private val letter: String get() = writeStart.text("letter")!!
    private val reveal: JsonNode get() = watcher.games("reveal").last()
    private val matchEnd: JsonNode get() = watcher.games("matchEnd").single()
    private val categoryIds: List<String> get() = writeStart.get("categories").toList().map { it.text("id")!! }

    private fun JsonNode.text(name: String): String? = get(name).takeUnless { it.isNull }?.stringValue()
    private fun JsonNode.texts(name: String): List<String> = get(name).toList().map { it.stringValue() }
    private fun JsonNode.presets() = get("categories").toList().map { it.text("preset") ?: it.text("text") }

    private fun LivePlayer.add(preset: String? = null, text: String? = null) =
        game("""{"t":"addCategory","preset":${preset?.let { "\"$it\"" }},"text":${text?.let { "\"$it\"" }}}""")
    private fun LivePlayer.remove(id: String) = game("""{"t":"removeCategory","id":"$id"}""")
    private fun LivePlayer.begin() = game("""{"t":"start"}""")
    private fun LivePlayer.next(number: Int = round) = game("""{"t":"next","round":$number}""")
    private fun LivePlayer.write(vararg words: Pair<String, String>, isDone: Boolean = true, number: Int = round) =
        game("""{"t":"answers","round":$number,"answers":{${words.joinToString { (id, text) -> "\"$id\":\"$text\"" }}},"isDone":$isDone}""")
    private fun LivePlayer.vote(vararg votes: Pair<String, Boolean>, isDone: Boolean = true, number: Int = round) =
        game("""{"t":"votes","round":$number,"votes":{${votes.joinToString { (id, isYes) -> "\"$id\":$isYes" }}},"isDone":$isDone}""")
    private fun LivePlayer.comeBack(): JsonNode {
        disconnect()
        connect()
        return games("snapshot").last()
    }

    private fun word(author: LivePlayer, category: String = "city"): String =
        watcher.games("voteStart").last().get("words").toList().first { it.text("authorId") == author.hex && it.text("categoryId") == category }.text("id")!!

    private fun answerOf(player: LivePlayer, category: String = "city"): JsonNode =
        reveal.get("answers").toList().first { it.text("userId") == player.hex && it.text("categoryId") == category }

    private fun gained(): List<Int> = reveal.get("scores").toList().map { it.get("gained").intValue() }

    private fun openMatch(settings: String = """{"rounds":"3","writeSeconds":"60"}""") {
        val lobbyId = world.lobby("CATEGORIES_LIVE", *players.toTypedArray())
        assertNull(anna.send("""{"type":"setSettings","settings":$settings}"""))
        watcher.send("""{"type":"joinLobby","lobbyId":"$lobbyId","asSpectator":true}""")
        world.start(*players.toTypedArray())
    }

    private fun startWriting(settings: String = """{"rounds":"3","writeSeconds":"60"}""") {
        openMatch(settings)
        assertNull(anna.begin())
        world.pass(3_000)
    }

    /** Anna and Ben have words of their own, Cleo has none. */
    private fun startVoting() {
        startWriting()
        assertNull(anna.write("city" to "${letter}one"))
        assertNull(ben.write("city" to "${letter}two"))
        assertNull(cleo.write())
        world.pass(100)
    }

    private fun finishRound() {
        players.forEach { it.write() }
        world.pass(100)
    }

    // ── Choosing the categories ──

    @Test
    fun `everybody changes the categories, everybody sees it at once`() {
        openMatch()
        val start = watcher.games("pickStart").single()
        assertEquals(listOf("CITY", "COUNTRY", "RIVER", "NAME", "ANIMAL", "JOB"), start.presets())
        assertEquals(90_000, start.get("endsAt").longValue() - start.get("startsAt").longValue())
        assertNull(cleo.add(text = "  Movie "))
        assertNull(ben.add(preset = "SPORT"))
        assertNull(ben.remove("river"))
        assertEquals(listOf("CITY", "COUNTRY", "NAME", "ANIMAL", "JOB", "Movie", "SPORT"), anna.games("categories").last().presets())
        assertEquals(3, watcher.games("categories").size)
        assertNull(anna.begin())
        assertEquals(anna.games("categories").last().get("categories"), writeStart.get("categories"))
        assertEquals(world.time + 3_000, writeStart.get("startsAt").longValue())
    }

    @Test
    fun `refused changes of the categories`() {
        openMatch()
        assertEquals("NOT_PLAYER", watcher.add(text = "Movie"))
        assertEquals("NOT_HOST", ben.begin())
        assertEquals("CATEGORY_EXISTS", ben.add(preset = "CITY"))
        assertEquals("BAD_CATEGORY", ben.add(text = "   "))
        assertEquals("BAD_CATEGORY", ben.add(text = "x".repeat(31)))
        assertEquals("UNKNOWN_CATEGORY", ben.remove("nope"))
        assertEquals("BAD_MESSAGE", ben.add())
        assertEquals("BAD_MESSAGE", ben.add(preset = "PLANT", text = "Plant"))
        assertEquals("BAD_MESSAGE", ben.add(preset = "NOPE"))
        assertEquals("WRONG_PHASE", ben.write(number = 0))
        assertEquals("WRONG_PHASE", anna.next(number = 0))
        assertTrue(watcher.games("categories").isEmpty())
        anna.begin()
        assertEquals("WRONG_PHASE", ben.add(preset = "PLANT"))
        assertEquals("WRONG_PHASE", ben.remove("city"))
        assertEquals("WRONG_PHASE", anna.begin())
    }

    @Test
    fun `after 90 s it goes on by itself`() {
        openMatch()
        world.pass(90_300)
        assertTrue(watcher.games("writeStart").isEmpty())
        world.pass(100)
        assertEquals(1, round)
    }

    @Test
    fun `a rematch begins with the last categories, a new lobby doesn't`() {
        openMatch()
        cleo.add(text = "Movie")
        ben.remove("river")
        val chosen = watcher.games("categories").last().get("categories")
        anna.begin()
        while (watcher.games("matchEnd").isEmpty()) world.pass(1_000)
        players.forEach { it.send("""{"type":"rematch"}""") }
        world.pass(3_100)
        assertEquals(2, watcher.games("pickStart").size)
        assertEquals(chosen, watcher.games("pickStart").last().get("categories"))

        val other = LiveCategoriesTest().also { it.openMatch() }
        assertEquals(6, other.watcher.games("pickStart").last().get("categories").size())
    }

    // ── Writing ──

    @Test
    fun `the first who is done with everything leaves the others 10 s`() {
        startWriting()
        assertNull(ben.write("city" to "${letter}a"))
        assertTrue(watcher.games("hurry").isEmpty(), "not every field is filled")
        val all = categoryIds.map { it to "${letter}word" }.toTypedArray()
        assertNull(anna.write(*all, isDone = false))
        assertTrue(watcher.games("hurry").isEmpty(), "not done")
        assertNull(anna.write(*all))
        val hurry = watcher.games("hurry").single()
        assertEquals(anna.hex, hurry.text("userId"))
        assertEquals(world.time + 10_000, hurry.get("endsAt").longValue())
        world.pass(5_000)
        assertNull(ben.write(*all))
        assertEquals(1, watcher.games("hurry").size, "only the first")
        assertEquals(hurry.get("endsAt"), cleo.comeBack().get("endsAt"))
        assertNull(cleo.write("city" to "${letter}draft", isDone = false))
        world.pass(5_300)
        assertTrue(watcher.games("voteStart").isEmpty())
        world.pass(100)
        assertEquals(listOf("${letter}draft"), watcher.games("voteStart").single().get("words").toList().map { it.text("text") }, "a draft counts")
    }

    @Test
    fun `hurrying never makes the time longer, and can be off`() {
        startWriting()
        val end = writeStart.get("endsAt").longValue()
        world.pass(55_000)
        anna.write(*categoryIds.map { it to letter }.toTypedArray())
        assertEquals(end, watcher.games("hurry").single().get("endsAt").longValue())

        val calm = LiveCategoriesTest().also { it.startWriting("""{"rounds":"3","stopEarly":false}""") }
        calm.anna.write(*calm.categoryIds.map { it to calm.letter }.toTypedArray())
        assertTrue(calm.watcher.games("hurry").isEmpty())
    }

    @Test
    fun `refused answers leave the earlier ones standing`() {
        openMatch()
        anna.begin()
        assertEquals("WRONG_PHASE", anna.write("city" to "early"))
        world.pass(3_000)
        assertNull(anna.write("city" to "${letter}good", isDone = false))
        assertEquals("BAD_ANSWER", anna.write("city" to "x".repeat(41)))
        assertEquals("BAD_ANSWER", anna.write("nope" to "a"))
        assertEquals("BAD_MESSAGE", anna.game("""{"t":"answers","round":1,"answers":{"city":5},"isDone":true}"""))
        assertEquals("BAD_MESSAGE", anna.game("""{"t":"answers","round":1,"answers":{}}"""))
        assertEquals("WRONG_ROUND", anna.write(number = 2))
        assertEquals("WRONG_PHASE", anna.vote())
        assertEquals("NOT_PLAYER", watcher.write("city" to "me"))
        assertEquals("${letter}good", anna.comeBack().get("myAnswers").text("city"))
        assertNull(anna.write("city" to "  ${"x".repeat(40)}  "), "40 after the clean-up")
    }

    @Test
    fun `what somebody writes stays secret until the vote`() {
        startWriting()
        val before = players.drop(1).plus(watcher).associateWith { it.received.size }
        anna.write("city" to "${letter}secret", isDone = false)
        before.forEach { (other, count) -> assertEquals(count, other.received.size, "nothing to tell yet") }
        anna.write("city" to "${letter}secret")
        ben.comeBack()
        watcher.comeBack()
        (players.drop(1) + watcher).forEach { other -> assertTrue(other.received.none { "secret" in it.toString() }) }
        assertEquals(setOf("t", "round", "userId", "isDone"), watcher.games("done").single().properties().map { it.key }.toSet())
    }

    @Test
    fun `no letter twice, the rare ones only when wanted`() {
        val seen = mutableSetOf<String>()
        repeat(30) {
            val test = LiveCategoriesTest()
            test.startWriting("""{"rounds":"10","rareLetters":${it % 2 == 0}}""")
            while (test.watcher.games("matchEnd").isEmpty()) test.world.pass(1_000)
            val letters = test.watcher.games("writeStart").map { start -> start.text("letter")!! }
            assertEquals(10, letters.toSet().size)
            if (it % 2 == 0) seen += letters else assertTrue(letters.none { letter -> letter in "QXY" })
        }
        assertTrue(seen.containsAll(listOf("Q", "X", "Y")))
    }

    // ── Voting ──

    @Test
    fun `the same word needs no vote`() {
        startWriting()
        anna.write("city" to "${letter}el-Aviv")
        ben.write("city" to "${letter.lowercase()}ÉL aviv")
        cleo.write("city" to "1wrong")
        world.pass(100)
        assertTrue(watcher.games("voteStart").isEmpty())
        assertEquals(listOf("SHARED", "SHARED", "WRONG_LETTER"), players.map { answerOf(it).text("state") })
        assertEquals(listOf(5, 5, 0), gained())
        assertEquals("EMPTY", answerOf(anna, "river").text("state"))
        assertEquals(world.time + 15_000, reveal.get("nextAt").longValue())
    }

    @Test
    fun `more no than yes refuses a word, a tie doesn't`() {
        startVoting()
        val vote = watcher.games("voteStart").single()
        assertEquals(26_000, vote.get("endsAt").longValue() - vote.get("startsAt").longValue())
        assertNull(ben.vote(word(anna) to false, isDone = false))
        assertNull(ben.vote(word(anna) to true, isDone = false), "can be changed")
        assertNull(ben.vote(word(anna) to false))
        assertNull(cleo.vote(word(anna) to false, word(ben) to false))
        assertNull(anna.vote(word(ben) to true))
        world.pass(100)
        assertEquals(listOf("REFUSED", "ONLY", "EMPTY"), players.map { answerOf(it).text("state") })
        assertEquals(listOf(0, 2), listOf("yes", "no").map { answerOf(anna).get(it).intValue() })
        assertEquals(listOf(1, 1), listOf("yes", "no").map { answerOf(ben).get(it).intValue() })
        assertEquals(listOf(0, 20, 0), gained())
    }

    @Test
    fun `nobody votes - accepted when the time is up`() {
        startVoting()
        world.pass(26_300)
        assertTrue(watcher.games("reveal").isEmpty())
        world.pass(100)
        assertEquals(listOf(10, 10, 0), gained())
    }

    @Test
    fun `the vote lasts at most 90 s`() {
        startWriting()
        players.forEach { player -> player.write(*categoryIds.map { it to "$letter${player.name}" }.toTypedArray()) }
        world.pass(100)
        val vote = watcher.games("voteStart").single()
        assertEquals(18, vote.get("words").size())
        assertEquals(74_000, vote.get("endsAt").longValue() - vote.get("startsAt").longValue())

        val more = LiveCategoriesTest().also { it.openMatch() }
        listOf("PLANT", "FOOD", "BRAND", "SPORT").forEach { more.anna.add(preset = it) }
        more.anna.begin()
        more.world.pass(3_000)
        more.players.forEach { player -> player.write(*more.categoryIds.map { it to "${more.letter}${player.name}" }.toTypedArray()) }
        more.world.pass(100)
        val longest = more.watcher.games("voteStart").single()
        assertEquals(90_000, longest.get("endsAt").longValue() - longest.get("startsAt").longValue())
    }

    @Test
    fun `refused votes`() {
        startVoting()
        assertNull(anna.vote(word(ben) to false, isDone = false))
        assertEquals("BAD_VOTE", anna.vote(word(anna) to true))
        assertEquals("BAD_VOTE", anna.vote("nope" to true))
        assertEquals("BAD_MESSAGE", anna.game("""{"t":"votes","round":1,"votes":{"${word(ben)}":"yes"},"isDone":true}"""))
        assertEquals("WRONG_ROUND", anna.vote(number = 2))
        assertEquals("WRONG_PHASE", anna.write("city" to "late"))
        assertEquals("NOT_PLAYER", watcher.vote(word(anna) to false))
        assertFalse(anna.comeBack().get("myVotes").get(word(ben)).booleanValue(), "the earlier vote is still there")
    }

    // ── Connections ──

    @Test
    fun `whoever leaves during the vote doesn't count and holds up nobody`() {
        startVoting()
        assertNull(cleo.vote(word(anna) to false, word(ben) to false))
        cleo.send("""{"type":"leaveLobby"}""")
        assertNull(ben.vote(isDone = true))
        assertNull(anna.vote(isDone = true))
        world.pass(100)
        assertEquals(listOf(10, 10, 0), gained(), "without the votes of cleo")
        assertEquals(0, answerOf(anna).get("no").intValue())
    }

    @Test
    fun `the word of somebody who left still counts`() {
        startVoting()
        anna.send("""{"type":"leaveLobby"}""")
        assertNull(ben.vote())
        assertNull(cleo.vote(word(anna) to true))
        world.pass(100)
        assertEquals("UNIQUE", answerOf(anna).text("state"))
    }

    @Test
    fun `coming back in every phase`() {
        openMatch()
        ben.add(text = "Movie")
        val pick = ben.comeBack()
        assertEquals("PICK", pick.text("phase"))
        assertEquals(0, pick.get("round").intValue())
        assertNull(pick.text("letter"))
        assertEquals("Movie", pick.presets().last())

        anna.begin()
        world.pass(3_000)
        anna.write("city" to "${letter}one", isDone = false)
        ben.write("city" to "${letter}two")
        val write = ben.comeBack()
        assertEquals("WRITE", write.text("phase"))
        assertEquals(letter, write.text("letter"))
        assertEquals("${letter}two", write.get("myAnswers").text("city"))
        assertEquals(listOf(ben.hex), write.texts("doneIds"))
        assertEquals(0, write.get("words").size())
        assertEquals(0, watcher.comeBack().get("myAnswers").size())

        anna.write("city" to "${letter}one")
        cleo.write()
        world.pass(100)
        ben.vote(word(anna) to true)
        val vote = ben.comeBack()
        assertEquals("VOTE", vote.text("phase"))
        assertEquals(2, vote.get("words").size())
        assertTrue(vote.get("myVotes").get(word(anna)).booleanValue())
        assertEquals(listOf(ben.hex), vote.texts("doneIds"), "only who is done with voting")

        anna.vote()
        cleo.vote()
        world.pass(100)
        val shown = ben.comeBack()
        assertEquals("REVEAL", shown.text("phase"))
        assertEquals(reveal, shown.get("lastReveal"))
        assertEquals(listOf(10, 10, 0), shown.get("scores").toList().map { it.get("points").intValue() })
    }

    @Test
    fun `nobody waits for who is gone longer than 10 s, the draft counts`() {
        startWriting()
        cleo.write("city" to "${letter}draft", isDone = false)
        cleo.disconnect()
        anna.write()
        ben.write()
        world.pass(9_000)
        assertTrue(watcher.games("voteStart").isEmpty())
        world.pass(1_100)
        assertEquals("${letter}draft", watcher.games("voteStart").single().get("words").get(0).text("text"))
    }

    // ── The whole match ──

    @Test
    fun `the host goes on, or 15 s do, the most points win and equal ones share the place`() {
        startWriting()
        anna.write("city" to "${letter}one", "river" to "${letter}same")
        ben.write("name" to "${letter}two", "river" to "${letter}same")
        cleo.write()
        world.pass(100)
        assertEquals("WRONG_PHASE", anna.next())
        players.forEach { it.vote() }
        world.pass(100)
        assertEquals("NOT_HOST", ben.next())
        assertEquals("WRONG_ROUND", anna.next(number = 2))
        assertNull(anna.next())
        assertEquals(2, round)
        world.pass(3_000)
        finishRound()
        world.pass(15_000)
        assertEquals(3, round)
        world.pass(3_000)
        finishRound()

        assertTrue(reveal.get("nextAt").isNull)
        assertEquals(setOf(anna.hex, ben.hex), matchEnd.texts("winnerIds").toSet())
        val standings = matchEnd.get("standings").toList()
        assertEquals(listOf(1, 1, 3), standings.map { it.get("place").intValue() })
        assertEquals(listOf(25, 25, 0), standings.map { it.get("points").intValue() })
        assertEquals(listOf(1, 1, 0), standings.map { it.get("uniqueWords").intValue() })
        assertEquals(matchEnd, watcher.lobby.get("results"))
        assertEquals(0, world.runningTimers)
    }

    @Test
    fun `nobody has a point - nobody wins`() {
        startWriting()
        while (watcher.games("matchEnd").isEmpty()) world.pass(1_000)
        assertEquals(0, matchEnd.get("winnerIds").size())
    }

    @Test
    fun `no frame of a client ends the match of the others`() {
        val number: Pair<String, (JsonNode) -> List<Any?>> = "round" to { listOf(it.get("round")) }
        val isDone: Pair<String, (JsonNode) -> List<Any?>> = "isDone" to { listOf(true, false) }
        world.surviveHostileInput(
            "CATEGORIES_LIVE", players, watcher, "pickStart", settings = """{"rounds":"3","writeSeconds":"60"}""",
            HostileFrame("addCategory", "text" to { listOf("\"a\"", "\"b\"") }),
            HostileFrame("addCategory", "preset" to { listOf("\"PLANT\"", "\"CITY\"") }),
            HostileFrame("removeCategory", "id" to { listOf("\"city\"", "\"plant\"") }),
        )
        LiveCategoriesTest().hostileRounds(number, isDone)
    }

    private fun hostileRounds(number: Pair<String, (JsonNode) -> List<Any?>>, isDone: Pair<String, (JsonNode) -> List<Any?>>) {
        startWriting("""{"rounds":"10","writeSeconds":"60"}""")
        val random = kotlin.random.Random(2)
        val frames = listOf(
            HostileFrame("answers", number, isDone, "answers" to { listOf("{}", """{"city":"${it.text("letter")}x"}""", """{"city":null}""") }),
            HostileFrame("votes", number, isDone, "votes" to { listOf("{}", """{"w1":true}""", """{"w1":false}""", """{"w1":null}""") }),
            HostileFrame("next", number),
            HostileFrame("start"),
        )
        var accepted = 0
        repeat(6_000) {
            if (watcher.games("matchEnd").isNotEmpty()) return@repeat
            if ((players + watcher).random(random).game(frames.random(random).next(writeStart, random)) == null) accepted++
            assertTrue(watcher.all("error").none { it.text("code") == "MATCH_ABORTED" })
            if (random.nextInt(4) == 0) world.pass(100)
        }
        assertTrue(accepted > 20 && watcher.games("voteStart").isNotEmpty() && watcher.games("reveal").isNotEmpty(), "$accepted")
    }
}
