package com.lerchenflo.schneaggchatv3server.games.live.chess

import com.lerchenflo.schneaggchatv3server.games.live.engine.BotMove
import com.lerchenflo.schneaggchatv3server.games.live.engine.BotPlayer
import com.lerchenflo.schneaggchatv3server.games.live.engine.BotSeat
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGame
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameContext
import com.lerchenflo.schneaggchatv3server.games.live.engine.Presence
import com.lerchenflo.schneaggchatv3server.games.live.engine.TAKEOVER_TURN_MS
import com.lerchenflo.schneaggchatv3server.games.live.engine.humanMillis
import com.lerchenflo.schneaggchatv3server.games.live.engine.refuseSpectator
import com.lerchenflo.schneaggchatv3server.games.live.protocol.ErrorCode
import com.lerchenflo.schneaggchatv3server.games.live.protocol.FrameFields
import com.lerchenflo.schneaggchatv3server.games.live.protocol.refuse
import com.lerchenflo.schneaggchatv3server.games.live.turnbased.Cell
import com.lerchenflo.schneaggchatv3server.games.live.turnbased.EndReason
import com.lerchenflo.schneaggchatv3server.games.live.turnbased.TurnMatch
import org.bson.types.ObjectId
import tools.jackson.databind.JsonNode
import kotlin.random.Random

data class ChessSetup(val clockMillis: Long, val bestOf: Int)

/**
 * A series of chess games between two seats, everybody else watches. A chess clock instead of a move timer:
 * it also runs on for a player who lost the connection. The rules are in [ChessPosition] and [ChessGame].
 */
class ChessMatch(
    private val context: LiveGameContext,
    playerIds: List<ObjectId>,
    private val setup: ChessSetup,
    private val random: Random,
    private val now: () -> Long,
) : LiveGame {

    private class Seat(val index: Int, val userId: ObjectId) {
        val presence = Presence()
        var wins = 0
        var wantsNext = false

        /** Left at the start of the running turn. */
        var clockMillis = 0L

        /** Since the player's own turn last began. */
        var hasOfferedDraw = false
    }

    private val seats = playerIds.mapIndexed(::Seat)
    private var whiteSeat = random.nextInt(seats.size)
    private var game = ChessGame()
    private var round = 0
    private var turn = 0
    private var turnStartedAt = 0L
    private var drawOfferedBy: Seat? = null
    private var roundOver: ChessFrame.RoundOver? = null

    /** Whose clock runs. */
    private val current: Seat get() = seatOf(game.position.turn)

    override val tickMillis = 100L
    override val botPlayer = Bots()

    init {
        require(seats.size == 2) { "Chess needs two players" }
    }

    override fun start() = startRound()

    // ── Input ──

    override fun onInput(userId: ObjectId, payload: JsonNode) {
        val seat = seatOf(userId) ?: return context.refuseSpectator(userId)
        // A move after the last moment is too late, even when no tick has seen it yet
        endWhenTimeIsOver()
        val fields = FrameFields(payload)
        when (fields.string("t")) {
            "move" -> move(seat, fields)
            "offerDraw" -> if (isThisTurn(seat, fields)) offerDraw(seat)
            "acceptDraw" -> if (isThisTurn(seat, fields)) answerDraw(seat) { endRound(ChessResult(null, ChessEndReason.AGREED)) }
            "declineDraw" -> if (isThisTurn(seat, fields)) answerDraw(seat, ::sendState)
            "resign" -> if (isRunning(seat, fields.int("round"))) endRound(ChessResult(colorOf(other(seat)), ChessEndReason.RESIGNED))
            "continue" -> wantNext(seat, fields.int("round"))
            else -> refuse(ErrorCode.BAD_MESSAGE, "Unknown game frame")
        }
    }

    private fun move(seat: Seat, fields: FrameFields) {
        val from = squareOf(fields, "from")
        val to = squareOf(fields, "to")
        val promoteTo = if (fields.has("promoteTo")) fields.enum<ChessKind>("promoteTo") else null
        val number = fields.int("turn")
        if (!isRunning(seat, fields.int("round"))) return
        if (number != turn || seat !== current) return context.sendError(seat.userId, TurnMatch.NOT_YOUR_TURN, "Not your turn")
        val move = game.position.legalMoves.find { it.from == from && it.to == to && it.promoteTo == promoteTo }
            ?: return context.sendError(seat.userId, TurnMatch.BAD_MOVE, "This move is not allowed")
        play(seat, move)
    }

    /** Null beside the board: no legal move has that. */
    private fun squareOf(fields: FrameFields, name: String): Int? {
        val cell = FrameFields(fields.obj(name))
        val (row, column) = cell.int("row") to cell.int("column")
        return (row * ChessPosition.SIZE + column).takeIf { row in 0 until ChessPosition.SIZE && column in 0 until ChessPosition.SIZE }
    }

    private fun offerDraw(seat: Seat) {
        if (drawOfferedBy != null || seat.hasOfferedDraw) return context.sendError(seat.userId, BAD_OFFER, "No offer is possible now")
        seat.hasOfferedDraw = true
        drawOfferedBy = seat
        sendState()
    }

    private fun answerDraw(seat: Seat, then: () -> Unit) {
        if (drawOfferedBy !== other(seat)) return context.sendError(seat.userId, BAD_OFFER, "There is no offer to answer")
        drawOfferedBy = null
        then()
    }

    private fun wantNext(seat: Seat, number: Int) {
        if (number != round || roundOver == null) return context.sendError(seat.userId, TurnMatch.WRONG_ROUND, "This game has not ended")
        seat.wantsNext = true
        if (seats.all { it.wantsNext }) startRound()
    }

    /** Else the player gets an error. The same for [isThisTurn]. */
    private fun isRunning(seat: Seat, number: Int): Boolean {
        val isRunning = number == round && roundOver == null
        if (!isRunning) context.sendError(seat.userId, TurnMatch.WRONG_ROUND, "This game is not running")
        return isRunning
    }

    private fun isThisTurn(seat: Seat, fields: FrameFields): Boolean {
        val number = fields.int("turn")
        if (!isRunning(seat, fields.int("round"))) return false
        if (number != turn) context.sendError(seat.userId, WRONG_TURN, "There was a move in between")
        return number == turn
    }

    // ── Connections ──

    override fun onDisconnect(userId: ObjectId) {
        val seat = seatOf(userId) ?: return
        seat.presence.lost(now())
        sendState()
    }

    override fun onLeave(userId: ObjectId) {
        val seat = seatOf(userId) ?: return
        seat.presence.left(now())
        finish(winner = other(seat), EndReason.FORFEIT, roundReason = null)
    }

    override fun onArrive(userId: ObjectId) {
        val seat = seatOf(userId)
        if (seat?.presence?.goneSince != null) {
            seat.presence.back()
            sendState()
        }
        context.send(userId, state())
    }

    override val botSeats: List<BotSeat> get() = context.botSeats(seats.sortedByDescending { it.wins }.map { it.userId })

    override fun onSeatTaken(userId: ObjectId) {
        val seat = current
        if (roundOver == null && seat.userId == userId) seat.clockMillis += (TAKEOVER_TURN_MS - clockOf(seat)).coerceAtLeast(0)
    }

    // ── Games ──

    override fun tick(nowMillis: Long) {
        endWhenTimeIsOver()
        val nextAt = roundOver?.nextAt ?: return
        if (nowMillis >= nextAt) startRound()
    }

    private fun endWhenTimeIsOver() {
        if (roundOver == null && clockOf(current) == 0L) endRound(game.timeOver())
    }

    private fun startRound() {
        round++
        whiteSeat = 1 - whiteSeat
        game = ChessGame()
        roundOver = null
        seats.forEach {
            it.wantsNext = false
            it.clockMillis = setup.clockMillis
        }
        startTurn()
        sendState()
    }

    private fun startTurn() {
        turn++
        turnStartedAt = now()
        current.hasOfferedDraw = false
    }

    private fun play(seat: Seat, move: ChessMove) {
        seat.clockMillis = clockOf(seat)
        game.play(move)
        if (drawOfferedBy !== seat) drawOfferedBy = null
        startTurn()
        game.result()?.let(::endRound) ?: sendState()
    }

    private fun endRound(result: ChessResult) {
        current.clockMillis = clockOf(current)
        drawOfferedBy = null
        val winner = result.winner?.let(::seatOf)
        winner?.let { it.wins++ }
        val isLast = round == setup.bestOf || seats.any { it.wins > setup.bestOf / 2 }
        roundOver = ChessFrame.RoundOver(winner?.index, result.reason, nextAt = if (isLast) null else now() + TurnMatch.BREAK_MS)
        sendState()
        if (!isLast) return
        val best = seats.maxBy { it.wins }.takeIf { it.wins > other(it).wins }
        finish(best, if (best == null) EndReason.DRAW else EndReason.WINS, result.reason)
    }

    private fun finish(winner: Seat?, reason: EndReason, roundReason: ChessEndReason?) {
        val matchEnd = ChessFrame.MatchEnd(winner?.userId?.toHexString(), reason, roundReason, seatStates())
        context.finish(matchEnd, listOfNotNull(matchEnd.winnerId))
    }

    // ── Bots ──

    inner class Bots : BotPlayer {
        /** Found in the background for this turn. */
        private var found: Pair<Int, ChessMove?>? = null

        override fun task(botId: ObjectId): Any? {
            val seat = seatOf(botId) ?: return null
            return when {
                roundOver != null -> "round $round"
                drawOfferedBy === other(seat) -> "offer $turn"
                seat === current -> turn
                else -> null
            }
        }

        override fun plan(botId: ObjectId, random: Random): BotMove {
            val seat = checkNotNull(seatOf(botId))
            val (askedRound, askedTurn) = round to turn
            fun action(t: String) = mapOf("t" to t, "round" to askedRound, "turn" to askedTurn)
            if (roundOver != null) return BotMove(now() + TurnMatch.BOT_LOOKS_MS) { action("continue") }
            if (drawOfferedBy === other(seat)) {
                val isLosing = ChessBot.material(game.position, colorOf(seat)) <= BOT_TAKES_DRAW
                return BotMove(now() + random.humanMillis(BOT_THINKS_MS / 2)) { action(if (isLosing) "acceptDraw" else "declineDraw") }
            }
            val position = game.position
            context.runInBackground(work = { ChessBot.choose(position, random) }, then = { found = askedTurn to it })
            val thinking = random.humanMillis(BOT_THINKS_MS).coerceAtMost(clockOf(seat) / BOT_MOVES_LEFT)
            return BotMove(now() + thinking) {
                val move = found?.takeIf { it.first == askedTurn }?.second ?: position.legalMoves.random(random)
                action("move") + mapOf("from" to cellOf(move.from), "to" to cellOf(move.to), "promoteTo" to move.promoteTo)
            }
        }
    }

    // ── State ──

    private fun seatOf(userId: ObjectId): Seat? = seats.find { it.userId == userId }

    private fun seatOf(color: ChessColor): Seat = seats[if (color == ChessColor.WHITE) whiteSeat else 1 - whiteSeat]

    private fun colorOf(seat: Seat): ChessColor = if (seat.index == whiteSeat) ChessColor.WHITE else ChessColor.BLACK

    private fun other(seat: Seat): Seat = seats[1 - seat.index]

    /** What is left right now. */
    private fun clockOf(seat: Seat): Long {
        val isRunning = roundOver == null && seat === current
        return if (isRunning) (seat.clockMillis - (now() - turnStartedAt)).coerceAtLeast(0) else seat.clockMillis
    }

    private fun sendState() = context.broadcast(state())

    private fun seatStates() = seats.map {
        ChessFrame.SeatState(it.userId.toHexString(), it.index, it.wins, colorOf(it), clockOf(it), it.presence.goneSince)
    }

    private fun state(): ChessFrame.State {
        val position = game.position
        val isRunning = roundOver == null
        return ChessFrame.State(
            round = round,
            bestOf = setup.bestOf,
            turn = turn,
            seats = seatStates(),
            currentSeat = current.index.takeIf { isRunning },
            turnEndsAt = (turnStartedAt + current.clockMillis).takeIf { isRunning },
            pieces = position.board.mapIndexedNotNull { square, piece ->
                piece?.let { ChessFrame.Piece(it.id, it.color, it.kind, square / ChessPosition.SIZE, square % ChessPosition.SIZE) }
            },
            moves = if (isRunning) position.legalMoves.map { ChessFrame.Move(cellOf(it.from), cellOf(it.to), it.promoteTo != null) }.distinct() else emptyList(),
            lastMove = game.lastMove?.let { ChessFrame.LastMove(cellOf(it.from), cellOf(it.to)) },
            checkedSeat = current.index.takeIf { position.isInCheck(position.turn) },
            captured = game.captured.map { ChessFrame.Captured(it.color, it.kind) },
            drawOfferedBy = drawOfferedBy?.index,
            roundOver = roundOver,
        )
    }

    private fun cellOf(square: Int) = Cell(square / ChessPosition.SIZE, square % ChessPosition.SIZE)

    companion object {
        const val WRONG_TURN = "WRONG_TURN"
        const val BAD_OFFER = "BAD_OFFER"

        private const val BOT_THINKS_MS = 3_500L

        /** A bot always keeps time for this many moves more. */
        private const val BOT_MOVES_LEFT = 25

        /** A bot this far behind, in hundredths of a pawn, takes a draw. */
        private const val BOT_TAKES_DRAW = -200
    }
}
