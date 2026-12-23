package com.lerchenflo.schneaggchatv3server.games.live.wordle

import com.lerchenflo.schneaggchatv3server.games.live.engine.GameResults
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGame
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameContext
import com.lerchenflo.schneaggchatv3server.games.live.engine.Presence
import com.lerchenflo.schneaggchatv3server.games.live.protocol.ErrorCode
import com.lerchenflo.schneaggchatv3server.games.live.protocol.FrameFields
import com.lerchenflo.schneaggchatv3server.games.live.protocol.refuse
import org.bson.types.ObjectId
import tools.jackson.databind.JsonNode

/** Everybody looks for the same word at the same time. Few tries count most, being fast gives a bonus. */
class WordleMatch(
    private val context: LiveGameContext,
    playerIds: List<ObjectId>,
    /** One per round. */
    private val solutions: List<String>,
    private val roundMillis: Long,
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
        val isDone: Boolean get() = solvedMillis != null || rows.size == WORDLE_ROWS

        fun clearBoard() {
            rows.clear()
            solvedMillis = null
        }
    }

    private val players = playerIds.map(::Player)
    private var round = 0
    private var startsAt = 0L
    private var endsAt = 0L

    /** Of the round that ended last. */
    private var lastRoundEnd: WordleFrame.RoundEnd? = null

    private val isRoundOver: Boolean get() = lastRoundEnd?.round == round
    private val solution: String get() = solutions[round - 1]

    override val tickMillis = 100L

    override fun start() = startRound(FIRST_ROUND_MS)

    // ── Input ──

    override fun onInput(userId: ObjectId, payload: JsonNode) {
        val player = playerOf(userId) ?: return context.sendError(userId, NOT_PLAYER, "Only players can do that")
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
            player.solvedMillis = time - startsAt
        }
        context.send(player.id, rowsOf(player))
        context.broadcast(WordleFrame.Progress(round, player.hex, states, player.solvedMillis != null, player.isDone, endsAt))
    }

    // ── Connections ──

    override fun onDisconnect(userId: ObjectId) {
        playerOf(userId)?.presence?.lost(now())
    }

    override fun onLeave(userId: ObjectId) {
        playerOf(userId)?.presence?.left(now())
    }

    override fun onArrive(userId: ObjectId) {
        context.send(userId, WordleFrame.Snapshot(round, solutions.size, startsAt, endsAt, playerFrames(), lastRoundEnd))
        val player = playerOf(userId) ?: return
        player.presence.back()
        context.send(userId, rowsOf(player))
    }

    // ── Rounds ──

    override fun tick(nowMillis: Long) {
        val nextAt = lastRoundEnd?.nextAt
        when {
            // A guess the app sends in the last moment still has to arrive
            !isRoundOver -> if (nowMillis >= endsAt + LATE_GUESS_MS || isEverybodyDone()) endRound()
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
        startsAt = now() + leadMillis
        endsAt = startsAt + roundMillis
        context.broadcast(WordleFrame.RoundStart(round, solutions.size, startsAt, endsAt, playerFrames()))
    }

    private fun endRound() {
        val fastest = players.filter { it.solvedMillis != null }.sortedBy { it.solvedMillis }
        val results = players.map { player ->
            val solvedMillis = player.solvedMillis
            val points = if (solvedMillis == null) 0 else pointsFor(tries = player.rows.size, place = fastest.indexOf(player))
            player.points += points
            player.totalMillis += solvedMillis ?: roundMillis
            WordleFrame.Result(player.hex, player.rows.size.takeIf { solvedMillis != null }, solvedMillis, points)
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
        context.broadcast(matchEnd)
        context.finish(GameResults(matchEnd, scores = emptyList()))
    }

    /** Most points first, then less time; players who are equal in both share a place. */
    private fun standings(): List<WordleFrame.Standing> {
        val order = compareByDescending<Player> { it.points }.thenBy { it.totalMillis }
        return players.sortedWith(order).map { player ->
            WordleFrame.Standing(player.hex, place = 1 + players.count { order.compare(it, player) < 0 }, player.points, player.totalMillis)
        }
    }

    // ── State ──

    private fun playerOf(userId: ObjectId): Player? = players.find { it.id == userId }

    private fun rowsOf(player: Player) = WordleFrame.MyRows(round, player.rows.toList())

    private fun playerFrames() = players.map { player ->
        WordleFrame.Player(player.hex, player.points, player.rows.map { it.states }, player.solvedMillis != null, player.isDone)
    }

    companion object {
        const val FIRST_ROUND_MS = 3_000L
        const val LEAD_MS = 2_000L

        /** Time to look at the solution. */
        const val RESULT_MS = 6_000L
        const val AFTER_FIRST_SOLVED_MS = 60_000L
        const val LATE_GUESS_MS = 1_000L

        private val SPEED_BONUS = listOf(3, 2, 1)
        private val FIVE_LETTERS = Regex("[A-Z]{$WORDLE_LETTERS}")

        const val NOT_PLAYER = "NOT_PLAYER"
        const val WRONG_ROUND = "WRONG_ROUND"
        const val ALREADY_DONE = "ALREADY_DONE"
        const val WRONG_ROW = "WRONG_ROW"
        const val BAD_GUESS = "BAD_GUESS"
    }
}
