package com.lerchenflo.schneaggchatv3server.games.live.schneaggo

import com.lerchenflo.schneaggchatv3server.games.live.cards.CardDrop
import com.lerchenflo.schneaggchatv3server.games.live.cards.cardDrop
import com.lerchenflo.schneaggchatv3server.games.live.engine.BotMove
import com.lerchenflo.schneaggchatv3server.games.live.engine.BotPlayer
import com.lerchenflo.schneaggchatv3server.games.live.engine.BotSeat
import com.lerchenflo.schneaggchatv3server.games.live.engine.LATE_INPUT_MS
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGame
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameContext
import com.lerchenflo.schneaggchatv3server.games.live.engine.Presence
import com.lerchenflo.schneaggchatv3server.games.live.engine.TAKEOVER_TURN_MS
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

data class SchneaggoSetup(val rounds: Int, val moveMillis: Long, val rules: SchneaggoRules, val withSchneaggCards: Boolean, val hasMessyPile: Boolean)

/** Rounds of Schneaggo. The rules are in [SchneaggoRound]; this adds the clock, the computer players and what everybody gets to see. */
class SchneaggoMatch(
    private val context: LiveGameContext,
    /** Clockwise. */
    playerIds: List<ObjectId>,
    private val setup: SchneaggoSetup,
    private val random: Random,
    private val now: () -> Long,
) : LiveGame {

    private class Seat(val index: Int, val userId: ObjectId) {
        val hex: String = userId.toHexString()
        var points = 0

        /** In a row. */
        var missedMoves = 0

        /** Missed too many moves: the computer plays until the person is back. */
        var isAway = false

        val presence = Presence()

        fun isAbsent(now: Long): Boolean = isAway || !presence.isAwaited(now)

        fun isBack() {
            missedMoves = 0
            isAway = false
        }
    }

    private val seats = playerIds.mapIndexed(::Seat)
    private val botMoveMillis = if (seats.size >= BIG_GROUP) BIG_GROUP_BOT_MOVE_MS else BOT_MOVE_MS
    private var roundNumber = 1
    private var round = deal(starter = random.nextInt(seats.size))
    private var roundPoints: Int? = null
    private var step = 0

    /** Of the newest card, null when it was not dropped. */
    private var lastDrop: CardDrop? = null
    private var phase = SchneaggoPhase.PLAYING
    private var phaseStartedAt = 0L
    private var phaseEndsAt = 0L

    private val current: Seat get() = seats[round.currentSeat]

    override val tickMillis = 100L
    override val botPlayer = Bots()

    override fun start() = enter(SchneaggoPhase.PLAYING, setup.moveMillis)

    private fun deal(starter: Int) = SchneaggoRound.deal(seats.size, starter, setup.rules, SchneaggoSupply(random, setup.withSchneaggCards))

    // ── Input ──

    override fun onInput(userId: ObjectId, payload: JsonNode) {
        val seat = seatOf(userId) ?: return context.refuseSpectator(userId)
        val fields = FrameFields(payload)
        when (fields.string("t")) {
            "play" -> {
                val color = if (fields.has("color")) fields.enum<SchneaggoColor>("color") else null
                val targetSeat = if (fields.has("targetSeat")) fields.int("targetSeat") else null
                val cardId = fields.int("cardId")
                move(seat, fields.int("step"), fields.cardDrop()) { round.play(seat.index, cardId, color, targetSeat) }
            }
            "draw" -> move(seat, fields.int("step")) { round.draw(seat.index) }
            "pass" -> move(seat, fields.int("step")) { round.pass(seat.index) }
            "throwIn" -> throwIn(seat, fields.int("step"), fields.int("cardId"), fields.cardDrop())
            "call" -> interject(seat) { round.call(seat.index) }
            "catch" -> fields.int("seat").let { target -> interject(seat) { round.catch(seat.index, target) } }
            "back" -> comeBack(seat)
            else -> refuse(ErrorCode.BAD_MESSAGE, "Unknown game frame")
        }
    }

    private fun move(seat: Seat, sentStep: Int, drop: CardDrop? = null, change: () -> Boolean) {
        if (phase != SchneaggoPhase.PLAYING || sentStep != step || seat !== current) return context.sendError(seat.userId, NOT_YOUR_TURN, "Not your turn")
        if (!change()) return context.sendError(seat.userId, BAD_MOVE, "This is not allowed")
        seat.isBack()
        moved(drop)
    }

    /** Whoever was too slow gets no error: somebody else was only faster. */
    private fun throwIn(seat: Seat, sentStep: Int, cardId: Int, drop: CardDrop?) {
        if (phase != SchneaggoPhase.PLAYING || sentStep != step) return
        if (!round.throwIn(seat.index, cardId)) return context.sendError(seat.userId, BAD_MOVE, "This is not allowed")
        seat.isBack()
        moved(drop)
    }

    /** Calling and catching don't begin a new step: the move of the current player still counts. Too late is no error. */
    private fun interject(seat: Seat, change: () -> Boolean) {
        if (!change()) return
        seat.isBack()
        broadcastState()
    }

    private fun comeBack(seat: Seat) {
        val wasAway = seat.isAway
        seat.isBack()
        if (wasAway) broadcastState()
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
            seat.isBack()
            broadcastState()
        }
        context.send(userId, stateFrame())
        context.send(userId, handFrame(seat))
    }

    override val botSeats: List<BotSeat> get() = context.botSeats(seats.sortedByDescending { it.points }.map { it.userId })

    override fun onSeatTaken(userId: ObjectId) {
        val seat = seatOf(userId) ?: return
        seat.presence.back()
        seat.isBack()
        if (phase == SchneaggoPhase.PLAYING && seat === current) phaseEndsAt = maxOf(phaseEndsAt, now() + TAKEOVER_TURN_MS)
    }

    // ── Time ──

    override fun tick(nowMillis: Long) {
        if (phase != SchneaggoPhase.PLAYING) {
            if (nowMillis >= phaseEndsAt) endPause()
            return
        }
        val isPlayedForAbsent = !context.isBot(current.userId) && current.isAbsent(nowMillis)
        when {
            isPlayedForAbsent -> if (nowMillis >= phaseStartedAt + botMoveMillis) playForAbsent()
            nowMillis >= phaseEndsAt + LATE_INPUT_MS -> missMove()
        }
    }

    private fun playForAbsent() {
        val seat = round.currentSeat
        round.call(seat)
        val isAllowed = when (val decision = SchneaggoBot.decide(round, random)) {
            is SchneaggoDecision.Play -> round.play(seat, decision.card.id, decision.color, decision.targetSeat)
            SchneaggoDecision.Draw -> round.draw(seat)
            SchneaggoDecision.Pass -> round.pass(seat)
        }
        check(isAllowed) { "The computer broke the rules" }
        moved()
    }

    private fun missMove() {
        val seat = current
        if (!context.isBot(seat.userId) && ++seat.missedMoves >= MAX_MISSED_MOVES) seat.isAway = true
        if (round.canPass) round.pass(seat.index) else round.draw(seat.index, mayPlayIt = false)
        moved()
    }

    // ── Rounds ──

    private fun moved(drop: CardDrop? = null) {
        lastDrop = drop.takeIf { setup.hasMessyPile }
        val winner = round.winner ?: return enter(SchneaggoPhase.PLAYING, setup.moveMillis)
        roundPoints = round.pointsOfWinner().also { seats[winner].points += it }
        if (roundNumber < setup.rounds) enter(SchneaggoPhase.ROUND_DONE, ROUND_DONE_MS) else enter(SchneaggoPhase.MATCH_DONE, MATCH_DONE_MS)
    }

    private fun endPause() {
        if (phase == SchneaggoPhase.MATCH_DONE) return finish()
        roundNumber++
        round = deal(starter = checkNotNull(round.winner))
        roundPoints = null
        enter(SchneaggoPhase.PLAYING, setup.moveMillis)
    }

    private fun enter(next: SchneaggoPhase, millis: Long) {
        phase = next
        phaseStartedAt = now()
        phaseEndsAt = phaseStartedAt + millis
        step++
        broadcastState()
    }

    private fun finish() {
        val places = seats.ranked(compareByDescending { it.points }) { seat, place -> SchneaggoFrame.Place(seat.hex, place, seat.points) }
        context.finish(SchneaggoFrame.MatchEnd(places), winnerIds = places.filter { it.place == 1 }.map { it.userId })
    }

    // ── Bots ──

    private sealed interface BotTask {
        data class Move(val step: Int) : BotTask
        data class Call(val step: Int) : BotTask
        data class ThrowIn(val step: Int) : BotTask
        data class Catch(val step: Int, val target: Int) : BotTask
    }

    /** They need as long as people to call, catch and throw in, and sometimes don't notice at all. */
    inner class Bots : BotPlayer {
        override fun task(botId: ObjectId): Any? {
            val seat = seatOf(botId)?.index ?: return null
            val catchable = round.catchableSeat
            return when {
                phase != SchneaggoPhase.PLAYING -> null
                seat == round.currentSeat -> BotTask.Move(step)
                seat == catchable -> BotTask.Call(step)
                round.throwable(seat).isNotEmpty() -> BotTask.ThrowIn(step)
                catchable != null -> BotTask.Catch(step, catchable)
                else -> null
            }
        }

        override fun plan(botId: ObjectId, random: Random): BotMove? {
            val seat = seatOf(botId)?.index ?: return null
            return when (val task = task(botId) as BotTask?) {
                null -> null
                is BotTask.Move -> BotMove(phaseStartedAt + botMoveMillis) { inputOf(SchneaggoBot.decide(round, random)) }
                is BotTask.Call -> notices(random, CALLS, CALL_MS) { mapOf("t" to "call") }
                is BotTask.ThrowIn -> round.throwable(seat).first().id.let { cardId ->
                    notices(random, THROWS_IN, THROW_IN_MS) { mapOf("t" to "throwIn", "step" to task.step, "cardId" to cardId) }
                }
                is BotTask.Catch -> notices(random, SOMEBODY_CATCHES / seats.count { context.isBot(it.userId) }, CATCH_MS) { mapOf("t" to "catch", "seat" to task.target) }
            }
        }

        private fun notices(random: Random, probability: Double, typicalMillis: Long, input: () -> Map<String, Any?>): BotMove? =
            if (random.chance(probability)) BotMove(now() + random.humanMillis(typicalMillis * botMoveMillis / BOT_MOVE_MS), input) else null

        private fun inputOf(decision: SchneaggoDecision): Map<String, Any?> = when (decision) {
            is SchneaggoDecision.Play -> mapOf("t" to "play", "step" to step, "cardId" to decision.card.id, "color" to decision.color.name, "targetSeat" to decision.targetSeat)
            SchneaggoDecision.Draw -> mapOf("t" to "draw", "step" to step)
            SchneaggoDecision.Pass -> mapOf("t" to "pass", "step" to step)
        }
    }

    // ── State ──

    private fun seatOf(userId: ObjectId): Seat? = seats.find { it.userId == userId }

    private fun broadcastState() {
        context.broadcast(stateFrame())
        seats.filter { it.presence.goneSince == null && !context.isBot(it.userId) }.forEach { context.send(it.userId, handFrame(it)) }
    }

    private fun stateFrame() = SchneaggoFrame.State(
        step = step,
        round = roundNumber,
        rounds = setup.rounds,
        phase = phase,
        phaseEndsAt = phaseEndsAt,
        seats = seats.map(::seatFrame),
        currentSeat = round.currentSeat.takeIf { phase == SchneaggoPhase.PLAYING },
        isClockwise = round.isClockwise,
        topCard = round.topCard,
        color = round.color,
        drawSum = round.drawSum,
        lastMove = round.lastMove?.let { if (it.kind in CARD_LAID) it.copy(dropX = lastDrop?.x, dropY = lastDrop?.y) else it },
        roundWinnerSeat = round.winner,
        roundPoints = roundPoints,
    )

    private fun seatFrame(seat: Seat) = SchneaggoFrame.Seat(
        seat = seat.index,
        userId = seat.hex,
        cardCount = round.hands[seat.index].size,
        points = seat.points,
        goneSince = seat.presence.goneSince,
        isAway = seat.isAway,
        hasCalled = round.hasCalled(seat.index),
        isCatchable = round.catchableSeat == seat.index,
    )

    private fun handFrame(seat: Seat): SchneaggoFrame.Hand {
        val isCurrent = seat.index == round.currentSeat
        return SchneaggoFrame.Hand(
            step = step,
            cards = round.hands[seat.index],
            playable = round.playable(seat.index).map { it.id },
            throwable = round.throwable(seat.index).map { it.id },
            canDraw = isCurrent && round.canDraw,
            canPass = isCurrent && round.canPass,
            canCall = round.canCall(seat.index),
        )
    }

    companion object {
        /** Also the time for people to call, catch and throw in. */
        const val BOT_MOVE_MS = 2_500L

        /** From this many seats on the computer players are faster, else a round takes very long. */
        const val BIG_GROUP = 10
        const val BIG_GROUP_BOT_MOVE_MS = 1_500L

        const val ROUND_DONE_MS = 6_000L
        const val MATCH_DONE_MS = 3_000L

        /** In a row. After that nobody waits for this person any more. */
        const val MAX_MISSED_MOVES = 2

        /** The times are for [BOT_MOVE_MS] and get shorter with it. */
        const val CALLS = 0.85
        const val CALL_MS = 1_200L
        const val THROWS_IN = 0.6
        const val THROW_IN_MS = 1_500L

        /** All computer players together. */
        const val SOMEBODY_CATCHES = 0.7
        const val CATCH_MS = 1_800L

        private val CARD_LAID = setOf(SchneaggoMoveKind.PLAYED, SchneaggoMoveKind.THROWN_IN)

        const val NOT_YOUR_TURN = "NOT_YOUR_TURN"
        const val BAD_MOVE = "BAD_MOVE"
    }
}
