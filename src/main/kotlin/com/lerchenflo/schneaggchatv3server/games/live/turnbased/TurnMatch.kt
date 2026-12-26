package com.lerchenflo.schneaggchatv3server.games.live.turnbased

import com.lerchenflo.schneaggchatv3server.games.live.engine.BotMove
import com.lerchenflo.schneaggchatv3server.games.live.engine.BotPlayer
import com.lerchenflo.schneaggchatv3server.games.live.engine.BotSeat
import com.lerchenflo.schneaggchatv3server.games.live.engine.LATE_INPUT_MS
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGame
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameContext
import com.lerchenflo.schneaggchatv3server.games.live.engine.Presence
import com.lerchenflo.schneaggchatv3server.games.live.engine.TAKEOVER_TURN_MS
import com.lerchenflo.schneaggchatv3server.games.live.engine.humanMillis
import com.lerchenflo.schneaggchatv3server.games.live.engine.refuseSpectator
import com.lerchenflo.schneaggchatv3server.games.live.protocol.ErrorCode
import com.lerchenflo.schneaggchatv3server.games.live.protocol.FrameFields
import com.lerchenflo.schneaggchatv3server.games.live.protocol.refuse
import com.lerchenflo.schneaggchatv3server.games.live.turnbased.TurnFrame.RoundOver
import com.lerchenflo.schneaggchatv3server.games.live.turnbased.TurnFrame.SeatState
import org.bson.types.ObjectId
import tools.jackson.databind.JsonNode
import kotlin.random.Random

/** A match of several rounds between two seats, one move at a time against the clock. Everybody else watches. */
class TurnMatch<Position : Any>(
    private val context: LiveGameContext,
    playerIds: List<ObjectId>,
    private val rules: TurnRules<Position>,
    private val bestOf: Int,
    private val moveMillis: Long,
    private val random: Random,
    private val now: () -> Long,
) : LiveGame {

    private class Seat(val index: Int, val userId: ObjectId) {
        var wins = 0
        var missedTurns = 0
        var wantsNext = false

        val presence = Presence()
    }

    private val seats = playerIds.mapIndexed(::Seat)
    private val winsNeeded = bestOf / 2 + 1
    private var round = 0
    private var startingSeat = 0
    private var turn = 0
    private var turnEndsAt = 0L
    private var roundOver: RoundOver? = null
    private lateinit var position: Position

    override val tickMillis = 100L
    override val botPlayer = Bots()

    init {
        require(seats.size == 2) { "A turn-based match needs two players" }
    }

    override fun start() = startRound(random.nextInt(seats.size))

    // ── Input ──

    override fun onInput(userId: ObjectId, payload: JsonNode) {
        val seat = seatOf(userId) ?: return context.refuseSpectator(userId)
        val fields = FrameFields(payload)
        when (fields.string("t")) {
            "move" -> move(seat, fields)
            "continue" -> wantNext(seat, fields.int("round"))
            "resign" -> finish(winner = other(seat), EndReason.RESIGNED)
            else -> refuse(ErrorCode.BAD_MESSAGE, "Unknown game frame")
        }
    }

    private fun move(seat: Seat, fields: FrameFields) {
        val moveRound = fields.int("round")
        val moveTurn = fields.int("turn")
        if (moveRound != round || roundOver != null) return context.sendError(seat.userId, WRONG_ROUND, "This round is not running")
        if (moveTurn != turn || rules.currentSeat(position) != seat.index) return context.sendError(seat.userId, NOT_YOUR_TURN, "Not your turn")
        val next = rules.move(position, fields) ?: return context.sendError(seat.userId, BAD_MOVE, "This move is not allowed")
        seat.missedTurns = 0
        play(next)
    }

    private fun wantNext(seat: Seat, number: Int) {
        if (number != round || roundOver == null) return context.sendError(seat.userId, WRONG_ROUND, "This round has not ended")
        seat.wantsNext = true
        if (seats.all { it.wantsNext }) startNextRound()
    }

    // ── Connections ──

    override fun onDisconnect(userId: ObjectId) {
        val seat = seatOf(userId) ?: return
        seat.presence.lost(now())
        context.broadcast(state())
    }

    override fun onArrive(userId: ObjectId) {
        val seat = seatOf(userId)
        if (seat?.presence?.goneSince != null) {
            seat.presence.back()
            context.broadcast(state())
        }
        context.send(userId, state())
    }

    override val botSeats: List<BotSeat> get() = context.botSeats(seats.sortedByDescending { it.wins }.map { it.userId })

    override fun onSeatTaken(userId: ObjectId) {
        if (roundOver == null && seats[rules.currentSeat(position)].userId == userId) turnEndsAt = maxOf(turnEndsAt, now() + TAKEOVER_TURN_MS)
    }

    // ── Time ──

    override fun tick(nowMillis: Long) {
        if (endWhenGoneForTooLong(nowMillis)) return
        val over = roundOver
        when {
            over == null -> if (nowMillis >= turnEndsAt + LATE_INPUT_MS) missTurn()
            over.nextAt != null && nowMillis >= over.nextAt -> startNextRound()
        }
    }

    /** With both players gone, the first one back in time wins or plays on; with nobody back there is no winner. */
    private fun endWhenGoneForTooLong(nowMillis: Long): Boolean {
        val late = seats.filter { it.presence.isGoneForGood(nowMillis) }
        when (late.size) {
            0 -> return false
            1 -> {
                val winner = other(late.single())
                if (winner.presence.goneSince != null) return false
                finish(winner, EndReason.FORFEIT)
            }
            else -> context.abort(ErrorCode.MATCH_ABORTED.name, "Both players are gone")
        }
        return true
    }

    private fun missTurn() {
        val seat = seats[rules.currentSeat(position)]
        seat.missedTurns++
        if (seat.missedTurns >= MAX_MISSED_TURNS) finish(winner = other(seat), EndReason.TIME) else play(rules.skip(position))
    }

    // ── Rounds ──

    private fun startNextRound() {
        val loser = roundOver?.winnerSeat?.let { 1 - it }
        startRound(loser ?: (1 - startingSeat))
    }

    private fun startRound(firstSeat: Int) {
        round++
        startingSeat = firstSeat
        roundOver = null
        seats.forEach { it.wantsNext = false }
        position = rules.newRound(firstSeat)
        startTurn()
    }

    private fun startTurn() {
        turn++
        turnEndsAt = now() + moveMillis
        context.broadcast(state())
    }

    private fun play(next: Position) {
        position = next
        rules.outcome(next)?.let(::endRound) ?: startTurn()
    }

    private fun endRound(outcome: RoundOutcome) {
        outcome.winnerSeat?.let { seats[it].wins++ }
        val isLast = seats.any { it.wins == winsNeeded } || round == bestOf + EXTRA_ROUNDS
        roundOver = RoundOver(outcome.winnerSeat, nextAt = if (isLast) null else now() + BREAK_MS)
        context.broadcast(state())
        if (!isLast) return
        val (first, second) = seats
        if (first.wins == second.wins) finish(winner = null, EndReason.DRAW)
        else finish(winner = if (first.wins > second.wins) first else second, EndReason.WINS)
    }

    private fun finish(winner: Seat?, reason: EndReason) {
        val matchEnd = TurnFrame.MatchEnd(winner?.userId?.toHexString(), reason, seatStates())
        context.finish(matchEnd, listOfNotNull(matchEnd.winnerId))
    }

    // ── Bots ──

    inner class Bots : BotPlayer {
        override fun task(botId: ObjectId): Any? {
            val seat = seatOf(botId) ?: return null
            return when {
                roundOver != null -> "round $round"
                rules.currentSeat(position) == seat.index -> turn
                else -> null
            }
        }

        override fun plan(botId: ObjectId, random: Random): BotMove? {
            if (roundOver != null) return BotMove(now() + BOT_LOOKS_MS) { mapOf("t" to "continue", "round" to round) }
            val move = rules.botMove(position, random) ?: return null
            return BotMove(now() + random.humanMillis(BOT_THINKS_MS).coerceAtMost(moveMillis / 2)) { mapOf("t" to "move", "round" to round, "turn" to turn) + move }
        }
    }

    // ── State ──

    private fun seatOf(userId: ObjectId): Seat? = seats.find { it.userId == userId }

    private fun other(seat: Seat): Seat = seats[1 - seat.index]

    private fun seatStates() = seats.map { SeatState(it.userId.toHexString(), it.index, it.wins, it.presence.goneSince?.plus(Presence.COME_BACK_MS)) }

    private fun state(): TurnFrame.State {
        val isRunning = roundOver == null
        return TurnFrame.State(
            round = round,
            bestOf = bestOf,
            turn = turn,
            seats = seatStates(),
            currentSeat = rules.currentSeat(position).takeIf { isRunning },
            turnEndsAt = turnEndsAt.takeIf { isRunning },
            board = rules.board(position),
            roundOver = roundOver,
        )
    }

    companion object {
        const val BREAK_MS = 6_000L
        const val MAX_MISSED_TURNS = 3
        const val BOT_THINKS_MS = 1_600L

        /** At the board after a round, before a bot is ready for the next one. */
        const val BOT_LOOKS_MS = 1_500L

        /** Draws count for nobody, so a match may take this many rounds more. */
        const val EXTRA_ROUNDS = 2

        const val WRONG_ROUND = "WRONG_ROUND"
        const val NOT_YOUR_TURN = "NOT_YOUR_TURN"
        const val BAD_MOVE = "BAD_MOVE"
    }
}
