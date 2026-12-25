package com.lerchenflo.schneaggchatv3server.games.live.wordle

import com.lerchenflo.schneaggchatv3server.games.live.engine.BotMove
import com.lerchenflo.schneaggchatv3server.games.live.engine.BotPlayer
import com.lerchenflo.schneaggchatv3server.games.live.engine.BotSeat
import com.lerchenflo.schneaggchatv3server.games.live.engine.LATE_INPUT_MS
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGame
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameContext
import com.lerchenflo.schneaggchatv3server.games.live.engine.Presence
import com.lerchenflo.schneaggchatv3server.games.live.engine.chance
import com.lerchenflo.schneaggchatv3server.games.live.engine.humanMillis
import com.lerchenflo.schneaggchatv3server.games.live.engine.ranked
import com.lerchenflo.schneaggchatv3server.games.live.engine.refuseSpectator
import com.lerchenflo.schneaggchatv3server.games.live.protocol.ErrorCode
import com.lerchenflo.schneaggchatv3server.games.live.protocol.FrameFields
import com.lerchenflo.schneaggchatv3server.games.live.protocol.refuse
import org.bson.types.ObjectId
import tools.jackson.databind.JsonNode
import kotlin.random.Random

/**
 * Everybody looks for the same word at the same time and helps the others with it: a letter that is in the
 * word is shown to all. Few tries count most, being fast and finding a letter first give a bonus.
 */
class WordleMatch(
    private val context: LiveGameContext,
    playerIds: List<ObjectId>,
    /** One per round. */
    private val solutions: List<String>,
    /** The words a bot can think of. */
    private val vocabulary: List<String>,
    private val roundMillis: Long,
    private val random: Random,
    private val now: () -> Long,
) : LiveGame {

    private class Player(val id: ObjectId) {
        val hex: String = id.toHexString()
        val presence = Presence()
        var points = 0

        /** Over all rounds, to break ties. A word that was not found takes the whole round. */
        var totalMillis = 0L

        // Of the current round
        val rows = mutableListOf<WordleFrame.Row>()
        var solvedMillis: Long? = null
        var foundLetters = 0
        val isDone: Boolean get() = solvedMillis != null || rows.size == WORDLE_ROWS

        fun clearBoard() {
            rows.clear()
            solvedMillis = null
            foundLetters = 0
        }
    }

    private val players = playerIds.map(::Player)
    private var round = 0
    private var startsAt = 0L
    private var endsAt = 0L

    /** Letters of the word somebody had in a guess, in the order they were found. */
    private val foundLetters = mutableListOf<WordleFrame.FoundLetter>()

    /** All letters of the word out of order, once the first one has solved it. */
    private var mixedLetters: String? = null

    /** Of the round that ended last. */
    private var lastRoundEnd: WordleFrame.RoundEnd? = null

    private val isRoundOver: Boolean get() = lastRoundEnd?.round == round
    private val solution: String get() = solutions[round - 1]

    override val tickMillis = 100L
    override val botPlayer = Bots()

    override fun start() = startRound(FIRST_ROUND_MS)

    // ── Input ──

    override fun onInput(userId: ObjectId, payload: JsonNode) {
        val player = playerOf(userId) ?: return context.refuseSpectator(userId)
        val fields = FrameFields(payload)
        when (fields.string("t")) {
            "guess" -> guess(player, fields.int("round"), fields.int("row"), fields.string("word").uppercase())
            else -> refuse(ErrorCode.BAD_MESSAGE, "Unknown game frame")
        }
    }

    private fun guess(player: Player, number: Int, row: Int, word: String) {
        val time = now()
        when {
            number != round || isRoundOver || time < startsAt -> return context.sendError(player.id, WRONG_ROUND, "This round is not running")
            player.isDone -> return context.sendError(player.id, ALREADY_DONE, "You are done with this word")
            row != player.rows.size -> return context.sendError(player.id, WRONG_ROW, "This is not your next row")
            !FIVE_LETTERS.matches(word) -> return context.sendError(player.id, BAD_GUESS, "A guess has five letters from A to Z")
        }
        val states = markGuess(word, solution)
        player.rows += WordleFrame.Row(word, states)
        if (word == solution) {
            // The first one starts the countdown for the others, the end only ever gets earlier
            endsAt = minOf(endsAt, time + AFTER_FIRST_SOLVED_MS)
            player.solvedMillis = (time - startsAt).coerceAtMost(roundMillis)
        }
        context.send(player.id, rowsOf(player))
        context.broadcast(WordleFrame.Progress(round, player.hex, states, player.solvedMillis != null, player.isDone, endsAt))
        if (shareLetters(player, word, states)) context.broadcast(letters())
    }

    /** True when the others learn something new from this guess. */
    private fun shareLetters(player: Player, word: String, states: List<LetterState>): Boolean {
        if (word == solution) {
            if (mixedLetters != null) return false
            mixedLetters = mix(solution)
            return true
        }
        val inWord = word.filterIndexed { index, _ -> states[index] != LetterState.ABSENT }
        val newLetters = inWord.toSet().flatMap { letter ->
            val known = foundLetters.count { it.letter == letter.toString() }
            List((inWord.count { it == letter } - known).coerceAtLeast(0)) { WordleFrame.FoundLetter(letter.toString(), player.hex) }
        }
        foundLetters += newLetters
        player.foundLetters += newLetters.size
        return newLetters.isNotEmpty()
    }

    /** Never the word itself. */
    private fun mix(word: String): String =
        generateSequence { word.toList().shuffled(random).joinToString("") }.first { it != word }

    // ── Connections ──

    override fun onDisconnect(userId: ObjectId) {
        playerOf(userId)?.presence?.lost(now())
    }

    override fun onLeave(userId: ObjectId) {
        playerOf(userId)?.presence?.left(now())
    }

    override fun onArrive(userId: ObjectId) {
        context.send(userId, WordleFrame.Snapshot(round, solutions.size, startsAt, endsAt, playerFrames(), letters(), lastRoundEnd))
        val player = playerOf(userId) ?: return
        player.presence.back()
        context.send(userId, rowsOf(player))
    }

    override val botSeats: List<BotSeat> get() = context.botSeats(players.sortedWith(ORDER).map { it.id })

    /** Viewers know the letters of everybody. */
    override val canTakeSeatNow: Boolean get() = isRoundOver

    // ── Rounds ──

    override fun tick(nowMillis: Long) {
        val nextAt = lastRoundEnd?.nextAt
        when {
            !isRoundOver -> if (nowMillis >= endsAt + LATE_INPUT_MS || isEverybodyDone()) endRound()
            nextAt != null && nowMillis >= nextAt -> startRound(LEAD_MS)
        }
    }

    /** With nobody there the round runs until its time is up. */
    private fun isEverybodyDone(): Boolean {
        val awaited = players.filter { it.presence.isAwaited(now()) }
        return awaited.isNotEmpty() && awaited.all { it.isDone }
    }

    private fun startRound(leadMillis: Long) {
        round++
        players.forEach { it.clearBoard() }
        foundLetters.clear()
        mixedLetters = null
        startsAt = now() + leadMillis
        endsAt = startsAt + roundMillis
        context.broadcast(WordleFrame.RoundStart(round, solutions.size, startsAt, endsAt, playerFrames()))
    }

    private fun endRound() {
        val fastest = players.filter { it.solvedMillis != null }.sortedBy { it.solvedMillis }
        val results = players.map { player ->
            val solvedMillis = player.solvedMillis
            val solvedPoints = if (solvedMillis == null) 0 else pointsFor(tries = player.rows.size, place = fastest.indexOf(player))
            val points = solvedPoints + player.foundLetters
            player.points += points
            player.totalMillis += solvedMillis ?: roundMillis
            WordleFrame.Result(player.hex, player.rows.size.takeIf { solvedMillis != null }, solvedMillis, player.foundLetters, points)
        }
        val isLast = round == solutions.size
        val end = WordleFrame.RoundEnd(
            round = round,
            solution = solution,
            results = results.sortedByDescending { it.points },
            standings = standings(),
            nextAt = if (isLast) null else now() + RESULT_MS,
        )
        lastRoundEnd = end
        context.broadcast(end)
        if (isLast) finish()
    }

    /** 6 for the first try down to 1 for the last one, and a bonus for the three fastest. [place] counts from 0. */
    private fun pointsFor(tries: Int, place: Int): Int = WORDLE_ROWS + 1 - tries + SPEED_BONUS.getOrElse(place) { 0 }

    private fun finish() {
        val standings = standings()
        val matchEnd = WordleFrame.MatchEnd(standings.filter { it.place == 1 && it.points > 0 }.map { it.userId }, standings)
        context.finish(matchEnd, matchEnd.winnerIds)
    }

    /** Most points first, then less time; players who are equal in both share a place. */
    private fun standings(): List<WordleFrame.Standing> =
        players.ranked(ORDER) { player, place -> WordleFrame.Standing(player.hex, place, player.points, player.totalMillis) }

    // ── Bots ──

    inner class Bots : BotPlayer {
        override fun task(botId: ObjectId): Any? {
            val player = playerOf(botId) ?: return null
            return if (isRoundOver || player.isDone) null else round to player.rows.size
        }

        override fun plan(botId: ObjectId, random: Random): BotMove? {
            val player = playerOf(botId) ?: return null
            val thinking = random.humanMillis(roundMillis / BOT_GUESSES_PER_ROUND)
            return BotMove(maxOf(now(), startsAt) + thinking) {
                mapOf("t" to "guess", "round" to round, "row" to player.rows.size, "word" to thinkOf(player, random))
            }
        }

        /** A word that fits what the bot looks at right now: often not all own rows, and seldom what the others found. */
        private fun thinkOf(player: Player, random: Random): String {
            val rows = if (random.chance(BOT_CARELESS)) player.rows.takeLast(1) else player.rows
            val shown = if (random.chance(BOT_WATCHES_OTHERS)) foundLetters.map { it.letter.single() } else emptyList()
            val mixed = mixedLetters?.takeIf { random.chance(BOT_WATCHES_OTHERS) }?.toList()?.sorted()
            val used = player.rows.map { it.word }.toSet()
            val fitting = vocabulary.filter { word ->
                word !in used &&
                    rows.all { markGuess(it.word, word) == it.states } &&
                    shown.groupingBy { it }.eachCount().all { (letter, count) -> word.count { it == letter } >= count } &&
                    (mixed == null || word.toList().sorted() == mixed)
            }
            return fitting.ifEmpty { vocabulary }.random(random)
        }
    }

    // ── State ──

    private fun playerOf(userId: ObjectId): Player? = players.find { it.id == userId }

    private fun letters() = WordleFrame.Letters(round, foundLetters.toList(), mixedLetters)

    private fun rowsOf(player: Player) = WordleFrame.MyRows(round, player.rows.toList())

    private fun playerFrames() = players.map { player ->
        WordleFrame.Player(player.hex, player.points, player.rows.map { it.states }, player.solvedMillis != null, player.isDone)
    }

    companion object {
        const val FIRST_ROUND_MS = 3_000L
        const val LEAD_MS = 2_000L

        /** Time to look at the solution. */
        const val RESULT_MS = 6_000L
        const val AFTER_FIRST_SOLVED_MS = 30_000L

        private const val BOT_GUESSES_PER_ROUND = 7
        private const val BOT_CARELESS = 0.45
        private const val BOT_WATCHES_OTHERS = 0.12

        private val ORDER = compareByDescending<Player> { it.points }.thenBy { it.totalMillis }
        private val SPEED_BONUS = listOf(3, 2, 1)
        private val FIVE_LETTERS = Regex("[A-Z]{$WORDLE_LETTERS}")

        const val WRONG_ROUND = "WRONG_ROUND"
        const val ALREADY_DONE = "ALREADY_DONE"
        const val WRONG_ROW = "WRONG_ROW"
        const val BAD_GUESS = "BAD_GUESS"
    }
}
