package com.lerchenflo.schneaggchatv3server.games.live.cards

import com.lerchenflo.schneaggchatv3server.games.live.engine.BotSeat
import com.lerchenflo.schneaggchatv3server.games.live.engine.LATE_INPUT_MS
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGame
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameContext
import com.lerchenflo.schneaggchatv3server.games.live.engine.Presence
import com.lerchenflo.schneaggchatv3server.games.live.engine.TAKEOVER_TURN_MS
import com.lerchenflo.schneaggchatv3server.games.live.protocol.FrameFields
import org.bson.types.ObjectId
import kotlin.random.Random

/** [userId] is null for a computer player. */
class CardSeat(var index: Int, var userId: ObjectId?) {
    var missedMoves = 0

    /** Missed too many moves: the computer plays until the person is back. */
    var isAway = false

    val presence = Presence()

    fun isPlayedByBot(now: Long): Boolean = userId == null || isAway || !presence.isAwaited(now)
}

/**
 * What all card games at a table share: one seat moves at a time, every change is a new step with an own
 * time limit, and the computer plays for empty seats and for people who are gone or too slow.
 */
abstract class CardMatch(
    protected val context: LiveGameContext,
    seatedPlayers: List<ObjectId?>,
    protected val random: Random,
    protected val now: () -> Long,
) : LiveGame {

    /** What the computer does in one step, thought out in the background. */
    private class BotPlan(val step: Int) {
        var move: (() -> Unit)? = null
    }

    protected var seats = seatedPlayers.mapIndexed(::CardSeat)
    protected var step = 0
        private set
    protected var phaseEndsAt = 0L
        private set
    private var phaseStartedAt = 0L
    private var botPlan: BotPlan? = null

    override val tickMillis = 100L

    /** Null during a pause. */
    protected abstract fun currentSeat(): CardSeat?

    /** Whoever may lead the next trick before the pause is over. The clock and the computer don't. */
    protected abstract fun earlyLeader(): CardSeat?

    /** The first card of a trick after a pause is awaited. */
    protected abstract fun isLeadAfterPause(): Boolean

    protected abstract fun endPause()

    /** Called under the lock; the result thinks without it, and gives back the move to make under it. */
    protected abstract fun thinker(random: Random): () -> () -> Unit

    protected abstract fun stateFrame(): Any

    protected abstract fun handFrame(seat: CardSeat): Any

    protected fun seatOf(userId: ObjectId): CardSeat? = seats.find { it.userId == userId }

    /** Begins the next step. */
    protected fun beginStep(millis: Long) {
        phaseStartedAt = now()
        phaseEndsAt = phaseStartedAt + millis
        step++
        broadcastState()
    }

    // ── Input ──

    /** [change] is null when the rules don't allow it. */
    protected fun <T : Any> move(seat: CardSeat, userId: ObjectId, fields: FrameFields, change: () -> T?, onMoved: (T) -> Unit) {
        if (!isCurrent(fields.int("step")) || seat !== (currentSeat() ?: earlyLeader())) return context.sendError(userId, NOT_YOUR_TURN, "Not your turn")
        val next = change() ?: return context.sendError(userId, BAD_MOVE, "This is not allowed")
        seat.missedMoves = 0
        seat.isAway = false
        onMoved(next)
    }

    /** The step of the pause after a trick counts until the next card lies there: a card led early can arrive just after the pause. */
    private fun isCurrent(sentStep: Int): Boolean = sentStep == step || (isLeadAfterPause() && sentStep == step - 1)

    protected fun comeBack(seat: CardSeat) {
        seat.missedMoves = 0
        if (!seat.isAway) return
        seat.isAway = false
        broadcastState()
    }

    // ── Connections ──

    override fun onDisconnect(userId: ObjectId) = loseSeat(userId) { it.lost(now()) }

    override fun onLeave(userId: ObjectId) = loseSeat(userId) { it.left(now()) }

    private fun loseSeat(userId: ObjectId, change: (Presence) -> Unit) {
        val seat = seatOf(userId) ?: return
        change(seat.presence)
        broadcastState()
    }

    override fun onArrive(userId: ObjectId) {
        val seat = seatOf(userId) ?: return context.send(userId, stateFrame())
        if (seat.presence.goneSince != null) {
            seat.presence.back()
            seat.missedMoves = 0
            seat.isAway = false
            broadcastState()
        }
        context.send(userId, stateFrame())
        context.send(userId, handFrame(seat))
    }

    private fun broadcastState() {
        context.broadcast(stateFrame())
        seats.forEach { seat -> seat.userId?.takeIf { seat.presence.goneSince == null }?.let { context.send(it, handFrame(seat)) } }
    }

    /** Null without teams. */
    protected abstract fun teamOf(seat: CardSeat): Int?

    protected abstract fun pointsOf(seat: CardSeat): Int

    override val botSeats: List<BotSeat> get() = seats.filter { it.userId == null }.sortedByDescending(::pointsOf).map { seat ->
        val team = teamOf(seat)
        BotSeat(team, peopleInTeam = if (team == null) 0 else seats.count { it.userId != null && teamOf(it) == team }) { seat.userId = it }
    }

    override fun onSeatTaken(userId: ObjectId) {
        if (currentSeat()?.userId == userId) phaseEndsAt = maxOf(phaseEndsAt, now() + TAKEOVER_TURN_MS)
    }

    // ── Time ──

    override fun tick(nowMillis: Long) {
        val seat = currentSeat() ?: return if (nowMillis >= phaseEndsAt) endPause() else Unit
        val isBot = seat.isPlayedByBot(nowMillis)
        val isDue = nowMillis >= if (isBot) phaseStartedAt + BOT_THINKS_MS else phaseEndsAt + LATE_INPUT_MS
        if (!isBot && !isDue) return
        val move = planMove().move?.takeIf { isDue } ?: return
        if (!isBot) {
            seat.missedMoves++
            if (seat.missedMoves >= MAX_MISSED_MOVES) seat.isAway = true
        }
        move()
    }

    private fun planMove(): BotPlan = botPlan?.takeIf { it.step == step } ?: BotPlan(step).also { plan ->
        botPlan = plan
        context.runInBackground(work = thinker(Random(random.nextLong())), then = { plan.move = it })
    }

    companion object {
        const val BOT_THINKS_MS = 800L

        /** The cards lie there for 1.5 s, then the app moves them to the winner in about 0.4 s. */
        const val TRICK_DONE_MS = 2_000L

        /** In a row. After that nobody waits for this person any more. */
        const val MAX_MISSED_MOVES = 2

        const val NOT_YOUR_TURN = "NOT_YOUR_TURN"
        const val BAD_MOVE = "BAD_MOVE"
        const val BROKE_RULES = "The computer broke the rules"
    }
}
