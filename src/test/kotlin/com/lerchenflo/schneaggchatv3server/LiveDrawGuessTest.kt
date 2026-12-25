package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.drawguess.DrawGuessFrame.Element
import com.lerchenflo.schneaggchatv3server.games.live.drawguess.DrawGuessLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.drawguess.DrawGuessWords
import com.lerchenflo.schneaggchatv3server.games.live.drawguess.DrawKind
import com.lerchenflo.schneaggchatv3server.games.live.drawguess.DrawLanguage
import com.lerchenflo.schneaggchatv3server.games.live.drawguess.DrawTwist
import com.lerchenflo.schneaggchatv3server.games.live.drawguess.Drawing
import com.lerchenflo.schneaggchatv3server.games.live.drawguess.GuessVerdict
import com.lerchenflo.schneaggchatv3server.games.live.drawguess.MaskedWord
import com.lerchenflo.schneaggchatv3server.games.live.drawguess.WordDecks
import com.lerchenflo.schneaggchatv3server.games.live.drawguess.judge
import com.lerchenflo.schneaggchatv3server.games.live.engine.plainText
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Draw and guess over the game socket (docs/live-draw-guess-frames.md). */
class LiveDrawGuessTest {

    private val definition = DrawGuessLiveDefinition()
    private val world = LiveWorld(definition).also { world -> definition.now = { world.time } }
    private val players = listOf("anna", "ben", "cleo").map(world::player)
    private val watcher = world.player("watcher")

    private val turnStart: JsonNode get() = watcher.games("turnStart").last()
    private val drawStart: JsonNode get() = watcher.games("drawStart").last()
    private val turnEnd: JsonNode get() = watcher.games("turnEnd").last()
    private val turn: Int get() = turnStart.number("turn")
    private val drawer: LivePlayer get() = players.first { it.hex == turnStart.text("drawerId") }
    private val guessers: List<LivePlayer> get() = players - drawer
    private val word: String get() = drawer.games("word").last().text("word")!!

    private fun JsonNode.text(name: String): String? = get(name).takeUnless { it.isNull }?.stringValue()
    private fun JsonNode.number(name: String): Int = get(name).intValue()
    private fun JsonNode.texts(name: String): List<String> = get(name).toList().map { it.stringValue() }

    private fun LivePlayer.choose(index: Int = 0, number: Int = turn) = game("""{"t":"choose","turn":$number,"index":$index}""")
    private fun LivePlayer.guess(text: String, number: Int = turn) = game("""{"t":"guess","turn":$number,"text":"$text"}""")
    private fun LivePlayer.like() = game("""{"t":"like","turn":$turn}""")
    private fun LivePlayer.change(type: String) = game("""{"t":"$type","turn":$turn}""")
    private fun LivePlayer.draw(id: Int, kind: String = "PEN", color: Int = 0, points: String = "10,10,20,20", number: Int = turn) =
        game("""{"t":"draw","turn":$number,"id":$id,"kind":"$kind","color":$color,"width":12,"isFilled":false,"points":[$points]}""")

    private fun startMatch(vararg settings: Pair<String, Any>) {
        val lobbyId = world.lobby("DRAW_GUESS_LIVE", *players.toTypedArray())
        val wanted = mapOf<String, Any>("rounds" to "\"1\"", "hints" to false, "twists" to false) + settings
        assertNull(players.first().send("""{"type":"setSettings","settings":{${wanted.entries.joinToString { (key, value) -> "\"$key\":$value" }}}}"""))
        watcher.send("""{"type":"joinLobby","lobbyId":"$lobbyId","asSpectator":true}""")
        world.start(*players.toTypedArray())
        world.pass(3_000)
    }

    private fun startDrawing(vararg settings: Pair<String, Any>) {
        startMatch(*settings)
        assertNull(drawer.choose())
    }

    /** Every frame [player] got so far, as text. */
    private fun everythingFor(player: LivePlayer): String = player.received.joinToString("\n")

    // ── Match ──

    @Test
    fun `a whole match - choose, draw, guess, points and the most liked drawing`() {
        startMatch()
        val drawers = mutableListOf<String>()
        repeat(3) { index ->
            assertEquals(index + 1, turn)
            assertEquals(3, turnStart.number("turns"))
            drawers += drawer.hex
            val choices = drawer.games("choices").last().get("words").toList()
            assertEquals(listOf(1, 2, 3), choices.map { it.number("level") })
            assertNull(drawer.choose())
            assertEquals(choices.first().text("word"), word)
            assertNull(drawer.draw(1))
            assertNull(drawer.draw(1, points = "30,30"))
            val (first, second) = guessers
            assertEquals(2, first.games("draw").count { it.number("turn") == turn })
            assertNull(first.guess(word))
            assertEquals(1, first.games("guessed").last().number("place"))
            world.pass(40_000)
            assertEquals(index < 2, watcher.hex in watcher.lobby.texts("canJoin"), "nobody can join the last turn")
            assertNull(second.guess(word.uppercase()))
            if (index == 1) guessers.forEach { assertNull(it.like()) }
            world.pass(100)
            assertEquals("ALL_GUESSED", turnEnd.text("reason"))
            assertEquals(word, turnEnd.text("word"))
            val gained = turnEnd.get("scores").toList().associate { it.text("userId") to it.number("gained") }
            assertEquals(mapOf<String?, Int>(first.hex to 120, second.hex to 75, drawer.hex to 98), gained)
            assertEquals(index == 2, turnEnd.get("nextAt").isNull)
            world.pass(6_000)
        }
        assertEquals(players.map { it.hex }.toSet(), drawers.toSet(), "everybody draws once")

        val end = watcher.games("matchEnd").single()
        assertEquals(listOf(2, 2, 2), end.get("standings").toList().map { it.number("guessed") })
        val liked = end.get("mostLiked")
        assertEquals(drawers[1], liked.text("drawerId"))
        assertEquals(2, liked.number("likes"))
        assertEquals("[10,10,20,20,30,30]", liked.get("elements").single().get("points").toString())
        assertTrue(watcher.lobby.get("results").get("mostLiked").isNull, "too big for every lobby state")
        assertEquals(end.get("standings"), watcher.lobby.get("results").get("standings"))
        assertEquals(0, world.runningTimers)
    }

    @Test
    fun `without a choice the middle word is drawn, and the time ends the turn`() {
        startMatch()
        val middle = drawer.games("choices").last().get("words").get(1)
        world.pass(12_000)
        assertEquals(middle.text("word"), word)
        assertEquals(2, drawStart.number("level"))
        world.pass(80_200)
        assertNull(guessers.first().guess(word), "a moment too late still counts")
        assertEquals(83, guessers.first().games("guessed").last().number("points"), "50 for level 2, and the bonus for the first one")
        world.pass(200)
        assertEquals("TIME", turnEnd.text("reason"))
        assertEquals("WRONG_PHASE", guessers.last().guess("x"))
    }

    // ── The secret ──

    @Test
    fun `nobody reads the word before they have it`() {
        startMatch()
        val offered = drawer.games("choices").last().get("words").toList().map { it.text("word")!! }
        assertNull(drawer.choose())
        val (first, second) = guessers
        assertEquals(word.map { if (it.isLetter()) '_' else it }.joinToString(""), drawStart.text("mask"))
        first.disconnect(); first.connect()
        watcher.disconnect(); watcher.connect()
        val almost = word.dropLast(1) + "qq"
        second.guess(almost)
        second.guess("nonsense")
        assertNull(first.guess("a $word maybe"), "the word with more around it is right")
        world.pass(1_000)
        for (outsider in listOf(second, watcher)) {
            offered.forEach { assertFalse("\"$it\"" in everythingFor(outsider), "$it was sent to ${outsider.name}") }
            assertFalse(outsider.games("guess").any { word in it.text("text")!! })
        }
        assertTrue(second.games("snapshot").all { it.get("word").isNull })
        first.disconnect(); first.connect()
        assertEquals(word, first.games("snapshot").last().text("word"), "who has guessed it gets it back")
        drawer.disconnect(); drawer.connect()
        assertEquals(word, drawer.games("snapshot").last().text("word"))
    }

    @Test
    fun `a close guess goes only to its author`() {
        startDrawing()
        val (first, second) = guessers
        val typo = "x" + word.drop(1)
        assertNull(first.guess(typo))
        assertEquals(typo, first.games("close").single().text("text"))
        listOf(drawer, second, watcher).forEach { assertTrue(it.games("close").isEmpty() && it.games("guess").isEmpty()) }
        second.disconnect(); second.connect()
        assertEquals(0, second.games("snapshot").last().get("guesses").size())
    }

    @Test
    fun `whoever knows the word can't tell it in the chat`() {
        startMatch()
        val (first, second) = guessers
        drawer.chat("the words are")
        assertNull(drawer.choose())
        first.guess(word)
        first.chat("I have it")
        assertEquals(emptyList(), second.chats)
        assertEquals(listOf("the words are" to true, "I have it" to true), watcher.chats)
        second.chat("what is it")
        assertEquals("what is it" to false, first.chats.last())
        second.guess(word)
        world.pass(100)
        drawer.chat("well done")
        assertEquals("well done" to false, second.chats.last())
    }

    // ── Refused frames ──

    @Test
    fun `everybody may only do what fits the own part`() {
        startMatch()
        val (first, second) = guessers
        assertEquals("NOT_DRAWER", first.choose())
        assertEquals("BAD_CHOICE", drawer.choose(3))
        assertEquals("WRONG_TURN", drawer.choose(number = 2))
        assertEquals("WRONG_PHASE", drawer.draw(1))
        assertEquals("WRONG_PHASE", first.guess("x"))
        assertNull(drawer.choose())
        assertEquals("WRONG_PHASE", drawer.choose())
        assertEquals("NOT_DRAWER", first.draw(1))
        assertEquals("NOT_ALLOWED", drawer.guess(word))
        assertEquals("NOT_ALLOWED", drawer.like())
        assertEquals("NOT_PLAYER", watcher.guess("x"))
        assertEquals("NOT_PLAYER", watcher.like())
        assertEquals("BAD_GUESS", first.guess(" "))
        assertEquals("BAD_GUESS", first.guess("x".repeat(61)))
        assertNull(first.guess(word))
        assertEquals("ALREADY_GUESSED", first.guess(word))
        assertNull(first.like())
        assertNull(first.like())
        assertEquals(1, second.games("liked").size)
        assertEquals("BAD_DRAWING", drawer.draw(1, points = "10"))
        assertEquals("BAD_DRAWING", drawer.change("undo"))
        assertEquals("BAD_MESSAGE", drawer.draw(1, points = List(402) { 1 }.joinToString(",")))
        assertTrue(second.games("draw").isEmpty(), "a refused drawing goes to nobody")
    }

    @Test
    fun `the drawing comes back after a reconnect`() {
        startDrawing()
        assertNull(drawer.draw(1))
        assertNull(drawer.draw(2, kind = "RECT", color = 3))
        assertNull(drawer.draw(3))
        assertNull(drawer.change("undo"))
        assertNull(drawer.game("""{"t":"paper","turn":$turn,"color":5}"""))
        val guesser = guessers.first()
        guesser.disconnect(); guesser.connect()
        val snapshot = guesser.games("snapshot").last()
        assertEquals("DRAW", snapshot.text("phase"))
        assertEquals(listOf("PEN", "RECT"), snapshot.get("elements").toList().map { it.text("kind") })
        assertEquals(5, snapshot.number("paper"))
        assertEquals(drawStart.get("endsAt"), snapshot.get("endsAt"))
        assertNull(drawer.change("clear"))
        assertEquals(1, guesser.games("clear").size)
        assertTrue(drawer.games("draw").isEmpty(), "the drawer doesn't get the own drawing")
    }

    // ── Coming and going ──

    @Test
    fun `without its drawer a turn ends, and who is gone is skipped`() {
        startDrawing()
        val gone = drawer
        val fast = guessers.first()
        fast.guess(word)
        gone.disconnect()
        world.pass(9_000)
        assertTrue(watcher.games("turnEnd").isEmpty())
        world.pass(1_100)
        assertEquals("DRAWER_LEFT", turnEnd.text("reason"))
        val points = turnEnd.get("scores").toList().associate { it.text("userId") to it.number("points") }
        assertTrue(points.getValue(fast.hex) > 0 && points.getValue(gone.hex) == 0)
        world.pass(6_000)
        assertEquals(2, turn)
        drawer.send("""{"type":"leaveLobby"}""")
        world.pass(100)
        assertEquals("DRAWER_LEFT", turnEnd.text("reason"))
        assertNull(turnEnd.text("word"), "nothing was chosen")
    }

    @Test
    fun `a drawer who leaves ends the turn in every phase, the others play on`() {
        startMatch("rounds" to "\"2\"")
        val gone = drawer
        assertNull(gone.send("""{"type":"leaveLobby"}"""))
        world.pass(100)
        assertEquals("DRAWER_LEFT", turnEnd.text("reason"))
        assertNull(turnEnd.text("word"), "nothing was chosen")
        val left = players - gone
        assertEquals("WRONG_PHASE", left.first().like(), "there is nothing to like")

        world.pass(6_000)
        assertTrue(drawer in left)
        assertNull(drawer.choose())
        val secondDrawer = drawer
        assertNull((left - secondDrawer).single().guess(word))
        world.pass(100)
        assertEquals("ALL_GUESSED", turnEnd.text("reason"))
        secondDrawer.disconnect()
        world.pass(6_000)
        assertEquals((left - secondDrawer).single(), drawer, "whoever leaves in the reveal is skipped later, not now")
        repeat(60) { if (watcher.games("matchEnd").isEmpty()) world.pass(1_000) }
        assertEquals(3, watcher.games("matchEnd").single().get("standings").size())
        assertTrue(watcher.all("error").isEmpty())
    }

    @Test
    fun `when everybody is gone nothing runs on`() {
        listOf<() -> Unit>({ startMatch() }, { startDrawing() }).forEach { begin ->
            begin()
            (players + watcher).forEach { it.disconnect() }
            world.pass(200_000)
            assertEquals(0, world.runningTimers)
            (players + watcher).forEach {
                it.received.clear()
                it.connect()
            }
        }
    }

    @Test
    fun `a guess that was sent in the last moment counts, a later one does not`() {
        startDrawing()
        val (first, second) = guessers
        world.time = drawStart.get("endsAt").longValue() + 300
        assertNull(first.guess(word))
        assertEquals(first.hex, watcher.games("guessed").single().text("userId"))
        world.time += 1
        assertEquals("WRONG_PHASE", second.guess(word))
        world.pass(100)
        assertEquals("TIME", turnEnd.text("reason"))
        assertEquals("WRONG_PHASE", second.guess(word))
        assertEquals(1, watcher.games("guessed").size)
    }

    @Test
    fun `with one player left the match ends with the points so far`() {
        startDrawing()
        guessers.first().guess(word)
        val stays = guessers.first()
        (players - stays).forEach { it.disconnect() }
        world.pass(30_000)
        assertEquals("ENDED", stays.phase)
        assertEquals(listOf(stays.hex), stays.games("matchEnd").single().texts("winnerIds"))
    }

    @Test
    fun `a watcher joins after the turn and draws at the end of the round`() {
        startDrawing()
        assertEquals(listOf(watcher.hex), watcher.lobby.texts("canJoin"))
        assertNull(watcher.send("""{"type":"joinMatch","join":true}"""))
        world.pass(100)
        assertEquals(listOf(watcher.hex), watcher.lobby.texts("waitsToJoin"))
        assertEquals("NOT_PLAYER", watcher.guess(word), "watchers may have heard the word")
        guessers.forEach { it.guess(word) }
        world.pass(200)
        assertEquals(4, players.first().games("snapshot").last().get("scores").size())
        repeat(3) {
            world.pass(6_000)
            assertEquals(4, turnStart.number("turns"))
            if (turn < 4) {
                assertNull(drawer.choose())
                (guessers + watcher).forEach { it.guess(word) }
                world.pass(200)
            }
        }
        assertEquals(watcher.hex, turnStart.text("drawerId"))
    }

    @Test
    fun `hints uncover a third of the letters at most`() {
        startDrawing("hints" to true)
        world.pass(39_900)
        assertTrue(watcher.games("hint").isEmpty())
        world.pass(40_000)
        val allowed = MaskedWord(word).maxHints.coerceAtMost(2)
        assertEquals(allowed, watcher.games("hint").size)
        if (allowed > 0) {
            val mask = watcher.games("hint").last().text("mask")!!
            assertEquals(allowed, mask.count { it.isLetter() })
            assertTrue(mask.indices.all { mask[it] == '_' || mask[it] == word[it] })
        }
    }

    // ── Rules without a match ──

    @Test
    fun `words are compared without accents, spaces and capitals`() {
        listOf("Bär" to "bar", "Bär" to "BAER", "Fuß" to "fuss", "U-Boot" to "u boot", "Ei" to "ein Ei", "Kühlschrank" to "der kuehlschrank", "falò" to "falo", "Hand" to "die Hand!", "cat" to "a cat", "pupazzo di neve" to "un pupazzo di neve")
            .forEach { (word, guess) -> assertEquals(GuessVerdict.RIGHT, judge(guess, word), "$guess for $word") }
        listOf("Hund" to "hunt", "Bär" to "bir", "Kühlschrank" to "kuhlschrnak").forEach { (word, guess) -> assertEquals(GuessVerdict.CLOSE, judge(guess, word), "$guess for $word") }
        listOf("Ei" to "Kleid", "Hand" to "Handschuh", "Schnee" to "Schneemann", "Hund" to "Katze", "Hund" to "hanb", "Hund" to "🙂").forEach { (word, guess) -> assertEquals(GuessVerdict.WRONG, judge(guess, word), "$guess for $word") }
    }

    @Test
    fun `every language has enough words of every level, none twice`() {
        for (language in DrawLanguage.entries) {
            val words = DrawGuessWords.of(language)
            assertTrue(words.size >= 250, "$language: ${words.size}")
            assertTrue(words.groupingBy { it.level }.eachCount().let { it.keys == setOf(1, 2, 3) && it.values.min() >= 80 })
            assertEquals(words.size, words.map { plainText(it.word) }.toSet().size, "$language")
            val decks = WordDecks(language, Random(1))
            val offered = List(60) { decks.draw() }.flatten()
            assertEquals(offered.size, offered.toSet().size)
        }
    }

    private fun element(id: Int, kind: DrawKind = DrawKind.PEN, color: Int = 0, width: Int = 12, isFilled: Boolean = false, points: List<Int> = listOf(1, 1, 2, 2)) =
        Element(id, kind, color, width, isFilled, points)

    @Test
    fun `only real elements get on the paper`() {
        val drawing = Drawing(DrawTwist.NONE)
        assertTrue(drawing.draw(element(1)))
        val refused = listOf(
            element(1, color = 2), element(1, kind = DrawKind.LINE), element(2, color = 13), element(2, color = -1), element(2, width = 13), element(2, isFilled = true), element(2, points = emptyList()),
            element(2, points = listOf(1001, 0)), element(2, points = listOf(0, 751)), element(2, points = listOf(-1, 0)), element(2, kind = DrawKind.OVAL, points = listOf(1, 1)),
        )
        refused.forEach { assertFalse(drawing.draw(it), "$it") }
        assertTrue(drawing.draw(element(2, kind = DrawKind.OVAL, isFilled = true)))
        assertTrue(drawing.undo())
        assertFalse(drawing.draw(element(2)), "an id is never used again")
        assertFalse(drawing.paint(12))
    }

    @Test
    fun `the paper is full at some time, clearing makes room`() {
        val dots = Drawing(DrawTwist.NONE)
        (1..400).forEach { assertTrue(dots.draw(element(it))) }
        assertFalse(dots.draw(element(401)))
        assertTrue(dots.clear() && dots.draw(element(401)))
        val stroke = Drawing(DrawTwist.NONE)
        repeat(40) { assertTrue(stroke.draw(element(1, points = List(400) { 5 }))) }
        assertFalse(stroke.draw(element(1)))
        assertEquals(1, stroke.elements.size)
    }

    @Test
    fun `twists limit the drawer`() {
        val oneColor = Drawing(DrawTwist.ONE_COLOR)
        assertTrue(oneColor.draw(element(1, color = Drawing.PAPER_COLOR)), "the paper is no color")
        assertTrue(oneColor.draw(element(2, color = 4)))
        assertFalse(oneColor.draw(element(3, color = 5)))
        assertFalse(oneColor.draw(element(3, color = Drawing.WHITE)), "white is a color like the others")
        assertTrue(oneColor.draw(element(3, color = 4)))
        assertTrue(oneColor.draw(element(4, kind = DrawKind.RECT, color = Drawing.PAPER_COLOR)))
        assertFalse(oneColor.paint(Drawing.PAPER_COLOR), "the paper needs a real color")

        val oneLine = Drawing(DrawTwist.ONE_LINE)
        assertFalse(oneLine.draw(element(1, kind = DrawKind.RECT)))
        assertTrue(oneLine.draw(element(1)) && oneLine.draw(element(1)))
        assertFalse(oneLine.draw(element(2)) || oneLine.undo() || oneLine.clear())
    }
}
