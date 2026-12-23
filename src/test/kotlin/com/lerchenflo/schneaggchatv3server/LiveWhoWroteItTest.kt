package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.whowroteit.WhoWroteItLiveDefinition
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** "Who wrote it" over the game socket (docs/live-who-wrote-it-frames.md). */
class LiveWhoWroteItTest {

    private val definition = WhoWroteItLiveDefinition()
    private val world = LiveWorld(definition).also { world -> definition.now = { world.time } }
    private val players = listOf("anna", "ben", "cleo", "dave").map(world::player)
    private val watcher = world.player("watcher")

    private val writeStart: JsonNode get() = watcher.games("writeStart").last()
    private val round: Int get() = writeStart.get("round").intValue()
    private val reveal: JsonNode get() = watcher.games("reveal").last()
    private val LivePlayer.guessStart: JsonNode get() = games("guessStart").last()
    private fun JsonNode.texts(name: String): List<String> = get(name).toList().map { it.stringValue() }
    private fun JsonNode.text(name: String): String? = get(name).takeUnless { it.isNull }?.stringValue()

    private fun textOf(player: LivePlayer, number: Int = round) = "Text of ${player.name.reversed()} in $number"
    private fun LivePlayer.write(text: String = textOf(this), number: Int = round) = game("""{"t":"write","round":$number,"text":"$text"}""")
    private fun LivePlayer.assign(guesses: Map<String, String>, isDone: Boolean = true, number: Int = round) =
        game("""{"t":"assign","round":$number,"guesses":{${guesses.entries.joinToString { (text, user) -> "\"$text\":\"$user\"" }}},"isDone":$isDone}""")
    private fun LivePlayer.next(number: Int = round) = game("""{"t":"next","round":$number}""")

    /** The id of the text [author] wrote; only the test can know it. */
    private fun idOf(author: LivePlayer): String =
        watcher.guessStart.get("texts").toList().first { it.text("text") == textOf(author) }.text("id")!!

    private fun startMatch(rounds: Int = 1) {
        val lobbyId = world.lobby("WHO_WROTE_IT_LIVE", *players.toTypedArray())
        assertNull(players.first().send("""{"type":"setSettings","settings":{"rounds":"$rounds","writeSeconds":"60","guessSeconds":"60"}}"""))
        watcher.send("""{"type":"joinLobby","lobbyId":"$lobbyId","asSpectator":true}""")
        world.start(*players.toTypedArray())
        world.pass(3_000)
    }

    private fun everybodyWrites() {
        players.forEach { assertNull(it.write()) }
        world.pass(100)
    }

    /** Every frame [to] got from [from] on, as text. */
    private fun framesOf(to: LivePlayer, from: Int = 0) = to.all("game").drop(from).map { it.get("payload") }

    // ── Round ──

    @Test
    fun `write, guess, reveal - points for everybody who was found`() {
        startMatch()
        val (anna, ben, cleo, dave) = players
        assertEquals(world.time + 60_000, writeStart.get("endsAt").longValue())
        everybodyWrites()
        assertEquals(world.time + 60_000, watcher.guessStart.get("endsAt").longValue(), "it goes on early")

        assertNull(anna.assign(mapOf(idOf(ben) to ben.hex, idOf(cleo) to cleo.hex, idOf(dave) to dave.hex)))
        assertNull(ben.assign(mapOf(idOf(anna) to anna.hex, idOf(cleo) to dave.hex, idOf(dave) to cleo.hex)))
        assertNull(cleo.assign(mapOf(idOf(ben) to ben.hex)))
        assertTrue(watcher.games("reveal").isEmpty())
        assertNull(dave.assign(emptyMap()))
        world.pass(100)

        assertEquals(listOf(3, 1, 1, 0), reveal.get("scores").toList().map { it.get("points").intValue() })
        val found = reveal.get("texts").toList().associate { it.text("authorId")!! to it.texts("rightIds").toSet() }
        assertEquals(mapOf(anna.hex to setOf(ben.hex), ben.hex to setOf(anna.hex, cleo.hex), cleo.hex to setOf(anna.hex), dave.hex to setOf(anna.hex)), found)
        assertTrue(reveal.get("texts").toList().all { text -> text.text("text") == textOf(players.first { it.hex == text.text("authorId") }) })
        assertTrue(reveal.get("nextAt").isNull)

        val end = watcher.games("matchEnd").single()
        assertEquals(listOf(anna.hex), end.texts("winnerIds"))
        val standings = end.get("standings").toList()
        assertEquals(listOf(anna, cleo, ben, dave).map { it.hex }, standings.map { it.text("userId") }, "ben was found more often than cleo")
        assertEquals(listOf(1, 1, 2, 1), standings.map { it.get("recognized").intValue() })
        assertEquals(end, watcher.lobby.get("results"))
        assertEquals(0, world.runningTimers)
    }

    @Test
    fun `nobody has a point - nobody wins`() {
        startMatch()
        everybodyWrites()
        players.forEach { it.assign(emptyMap()) }
        world.pass(100)
        assertEquals(0, watcher.games("matchEnd").single().get("winnerIds").size())
    }

    @Test
    fun `a text can be replaced, the time is up 300 ms after the end`() {
        startMatch()
        val (anna, ben, cleo) = players
        anna.write("first")
        anna.write()
        assertEquals(1, watcher.games("written").size)
        cleo.write()
        world.time = writeStart.get("endsAt").longValue() + 300
        assertNull(ben.write())
        world.pass(100)
        assertEquals(setOf(anna, ben, cleo).map(::textOf).toSet(), watcher.guessStart.get("texts").toList().map { it.text("text") }.toSet())
        assertEquals(setOf(anna.hex, ben.hex, cleo.hex), watcher.guessStart.texts("authorIds").toSet(), "dave wrote nothing")
        val dave = players[3]
        assertNull(dave.guessStart.text("ownTextId"))
        assertNull(dave.assign(mapOf(idOf(anna) to anna.hex, idOf(ben) to ben.hex, idOf(cleo) to cleo.hex)), "but can guess")
        world.time = watcher.guessStart.get("endsAt").longValue()
        world.pass(400)
        assertEquals(3, reveal.get("scores").get(3).get("gained").intValue())
    }

    @Test
    fun `less than two texts - straight to the reveal`() {
        for (count in 0..1) LiveWhoWroteItTest().playAlmostWithoutTexts(count)
    }

    private fun playAlmostWithoutTexts(count: Int) {
        startMatch(rounds = 2)
        players.take(count).forEach { it.write() }
        world.pass(60_400)
        assertTrue(watcher.games("guessStart").isEmpty())
        assertEquals(count, reveal.get("texts").size())
        assertEquals(world.time + 20_000, reveal.get("nextAt").longValue())
        world.pass(20_000)
        assertEquals(2, round)
    }

    @Test
    fun `the host starts the next round, or 20 s do`() {
        startMatch(rounds = 3)
        val host = players.first()
        assertEquals("WRONG_PHASE", host.next())
        everybodyWrites()
        assertEquals("WRONG_PHASE", host.next())
        players.forEach { it.assign(emptyMap()) }
        world.pass(100)
        assertEquals("NOT_HOST", players[1].next())
        assertEquals("NOT_HOST", watcher.next())
        assertEquals("WRONG_ROUND", host.next(number = 2))
        assertNull(host.next())
        assertEquals(2, round)
        assertEquals("WRONG_ROUND", host.next(number = 1), "two taps are only one round")
        assertEquals(world.time, writeStart.get("startsAt").longValue())

        val snapshot = watcher.also { it.disconnect(); it.connect() }.games("snapshot").last()
        assertEquals("WRITE", snapshot.text("phase"))
        assertTrue(listOf("texts", "authorIds", "writtenIds", "doneIds", "myGuesses").all { snapshot.get(it).size() == 0 }, "nothing is left of the last round")
        assertEquals(1, snapshot.get("lastReveal").get("round").intValue())
        world.pass(60_400 + 20_000)
        assertEquals(3, round)
        world.pass(60_400)
        assertEquals(1, watcher.games("matchEnd").size)
    }

    // ── Secrets ──

    @Test
    fun `nobody can tell an author before the reveal`() {
        for (seed in 1..20) LiveWhoWroteItTest().checkSecrets()
    }

    private fun checkSecrets() {
        startMatch()
        everybodyWrites()
        (players.drop(1) + watcher).forEach { it.disconnect(); it.connect() }
        for (receiver in players + watcher) {
            val frames = framesOf(receiver)
            assertTrue(frames.none { it.text("t") == "reveal" })
            assertTrue(frames.filter { it.text("t") == "written" }.all { it.size() == 3 }, "only who, not what")
            val starts = frames.filter { it.text("t") == "guessStart" } + frames.filter { it.text("t") == "snapshot" && it.text("phase") == "GUESS" }
            for (start in starts) {
                val own = start.get("texts").toList().find { it.text("text") == textOf(receiver) }?.text("id")
                assertEquals(own, start.text("ownTextId"))
                assertTrue(start.get("texts").toList().all { it.size() == 2 }, "id and text, nothing else")
                assertEquals(players.map { it.hex }.toSet(), start.texts("authorIds").toSet())
            }
            assertEquals(1, starts.map { it.get("texts") to it.get("authorIds") }.toSet().size, "always the same order")
        }
        assertEquals(watcher.guessStart.get("texts"), players.first().guessStart.get("texts"), "the same for everybody")
    }

    @Test
    fun `order and ids say nothing about the authors`() {
        val sameAsWritten = mutableListOf<Boolean>()
        val sameAsAuthors = mutableListOf<Boolean>()
        val ids = mutableSetOf<String>()
        repeat(200) {
            val test = LiveWhoWroteItTest()
            test.startMatch()
            test.everybodyWrites()
            val start = test.watcher.guessStart
            val authors = start.get("texts").toList().map { text -> test.players.first { test.textOf(it) == text.text("text") }.hex }
            sameAsWritten += authors == test.players.map { it.hex }
            sameAsAuthors += authors == start.texts("authorIds")
            ids += start.get("texts").toList().map { it.text("id")!! }
        }
        // By chance 1 of 24 is the same
        assertTrue(sameAsWritten.count { it } < 30 && sameAsAuthors.count { it } < 30, "${sameAsWritten.count { it }} ${sameAsAuthors.count { it }}")
        assertEquals(800, ids.size)
    }

    @Test
    fun `a guess of somebody is in no frame to others`() {
        startMatch()
        everybodyWrites()
        val (anna, ben) = players
        val before = framesOf(ben).size
        anna.assign(mapOf(idOf(ben) to ben.hex), isDone = false)
        assertEquals(before, framesOf(ben).size, "not done yet: nothing to tell")
        anna.assign(mapOf(idOf(ben) to ben.hex))
        anna.assign(mapOf(idOf(ben) to ben.hex), isDone = false)
        assertEquals(listOf(true, false), ben.games("done").map { it.get("isDone").booleanValue() })
        assertTrue(ben.games("done").all { it.size() == 4 })
        watcher.disconnect(); watcher.connect()
        assertEquals(0, watcher.games("snapshot").last().get("myGuesses").size())
        anna.disconnect(); anna.connect()
        val own = anna.games("snapshot").last()
        assertEquals(ben.hex, own.get("myGuesses").text(idOf(ben)))
        assertEquals(textOf(anna), own.text("myText"))
    }

    // ── Refusals ──

    @Test
    fun `refused texts`() {
        startMatch()
        val anna = players.first()
        listOf("", "   ", "\\u200b\\n", "x".repeat(201), "x".repeat(1_000)).forEach { assertEquals("BAD_TEXT", anna.write(it), "'$it'") }
        assertNull(anna.write("  ${"x".repeat(200)} "), "200 after trimming")
        assertNull(anna.write("one\\ntwo"))
        world.pass(100)
        anna.disconnect(); anna.connect()
        assertEquals("one two", anna.games("snapshot").last().text("myText"))
        assertEquals("NOT_PLAYER", watcher.write("me"))
        assertEquals("WRONG_ROUND", anna.write(number = 2))
        assertEquals("WRONG_PHASE", anna.assign(emptyMap()))
        listOf("""{"t":"write","round":1,"text":5}""", """{"t":"write","text":"a"}""", """{"t":"read"}""").forEach { assertEquals("BAD_MESSAGE", anna.game(it), it) }
    }

    @Test
    fun `refused guesses leave the earlier ones standing`() {
        startMatch()
        val (anna, ben, cleo) = players
        assertNull(anna.write()); assertNull(ben.write()); assertNull(cleo.write())
        world.pass(60_400)
        val dave = players[3]
        val good = mapOf(idOf(ben) to ben.hex)
        assertNull(anna.assign(good, isDone = false))
        val refused = listOf(
            mapOf(idOf(anna) to ben.hex), mapOf(idOf(ben) to anna.hex), mapOf(idOf(ben) to dave.hex), mapOf(idOf(ben) to watcher.hex),
            mapOf(idOf(ben) to cleo.hex, idOf(cleo) to cleo.hex), mapOf("1" to ben.hex), mapOf(idOf(ben) to ""),
        )
        refused.forEach { assertEquals("BAD_GUESS", anna.assign(it), "$it") }
        assertEquals("WRONG_PHASE", anna.write())
        assertEquals("NOT_PLAYER", watcher.assign(good))
        listOf("""{"t":"assign","round":1,"guesses":[],"isDone":true}""", """{"t":"assign","round":1,"guesses":{"a":1},"isDone":true}""", """{"t":"assign","round":1,"guesses":{}}""")
            .forEach { assertEquals("BAD_MESSAGE", anna.game(it), it) }
        world.pass(60_400)
        assertEquals(1, reveal.get("scores").get(0).get("gained").intValue(), "counts also when not done")
    }

    @Test
    fun `nothing before the first round starts`() {
        world.lobby("WHO_WROTE_IT_LIVE", *players.toTypedArray())
        world.start(*players.toTypedArray())
        assertEquals("WRONG_PHASE", players.first().write("early", number = 1))
    }

    // ── Connections ──

    @Test
    fun `nobody waits for who is gone, but the text stays`() {
        startMatch()
        val (anna, ben, cleo, dave) = players
        anna.write(); ben.write(); cleo.write()
        dave.disconnect()
        world.pass(5_000)
        assertTrue(watcher.games("guessStart").isEmpty(), "maybe dave is back in a moment")
        world.pass(6_000)
        assertEquals(3, watcher.guessStart.get("texts").size())
        cleo.send("""{"type":"leaveLobby"}""")
        assertNull(anna.assign(mapOf(idOf(cleo) to cleo.hex)))
        assertNull(ben.assign(mapOf(idOf(cleo) to cleo.hex)))
        world.pass(100)
        assertEquals(setOf(anna.hex, ben.hex), reveal.get("texts").toList().first { it.text("authorId") == cleo.hex }.texts("rightIds").toSet())
    }

    @Test
    fun `random matches always end with the right sums`() {
        for (seed in 1..40) LiveWhoWroteItTest().playRandomMatch(Random(seed))
    }

    private fun playRandomMatch(random: Random) {
        startMatch(rounds = 3)
        while (watcher.games("matchEnd").isEmpty()) {
            val number = round
            players.filter { random.nextInt(4) > 0 }.forEach { it.write() }
            world.pass(60_400)
            if (watcher.games("guessStart").lastOrNull()?.get("round")?.intValue() == number && watcher.games("reveal").none { it.get("round").intValue() == number }) {
                players.forEach { player ->
                    val ids = player.guessStart.get("texts").toList().map { it.text("id")!! } - setOfNotNull(player.guessStart.text("ownTextId"))
                    val authors = (player.guessStart.texts("authorIds") - player.hex).shuffled(random)
                    assertNull(player.assign(ids.zip(authors).drop(random.nextInt(2)).toMap()))
                }
                world.pass(100)
            }
            assertEquals(reveal.get("texts").toList().sumOf { it.get("rightIds").size() }, reveal.get("scores").toList().sumOf { it.get("gained").intValue() })
            if (watcher.games("matchEnd").isEmpty()) world.pass(20_000)
        }
        val standings = watcher.games("matchEnd").single().get("standings").toList()
        assertEquals(standings.sumOf { it.get("recognized").intValue() }, standings.sumOf { it.get("points").intValue() })
        assertNotEquals(0, standings.size)
        assertEquals(3, watcher.games("reveal").size)
    }

    @Test
    fun `no frame of a client ends the match of the others`() {
        val number: Pair<String, (JsonNode) -> List<Any?>> = "round" to { listOf(it.get("round")) }
        world.surviveHostileInput(
            "WHO_WROTE_IT_LIVE", players, watcher, "writeStart", settings = """{"rounds":"3","writeSeconds":"60"}""",
            HostileFrame("write", number, "text" to { listOf("\"a\"", "\"b\"") }),
            HostileFrame("assign", number, "guesses" to { listOf("{}", """{"a":"b"}""", """{"a":null}""") }, "isDone" to { listOf(true, false) }),
            HostileFrame("next", number),
        )
        assertTrue(watcher.games("reveal").isNotEmpty())
    }
}
