package com.lerchenflo.schneaggchatv3server.games.live.jass

import com.lerchenflo.schneaggchatv3server.games.live.engine.GameResults
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGame
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameContext
import com.lerchenflo.schneaggchatv3server.games.live.protocol.ErrorCode
import com.lerchenflo.schneaggchatv3server.games.live.protocol.FrameFields
import com.lerchenflo.schneaggchatv3server.games.live.protocol.refuse
import org.bson.types.ObjectId
import tools.jackson.databind.JsonNode
import kotlin.random.Random

/**
 * Rounds of Kreuzjass until a team has [target] points. The rules are in [JassRound]; this adds the
 * clock, the computer players and what everybody gets to see.
 */
class JassMatch(
    private val context: LiveGameContext,
    /** Clockwise; null is a computer player. */
    seatedPlayers: List<ObjectId?>,
    private val target: Int,
    private val isNoTrumpAllowed: Boolean,
    private val moveMillis: Long,
    private val random: Random,
    private val now: () -> Long,
) : LiveGame {

    private class Seat(val index: Int, val userId: ObjectId?) {
        var missedMoves = 0

        /** Missed too many moves: the computer plays until the person is back. */
        var isAway = false

        /** Null while connected. */
        var goneSince: Long? = null

        fun isPlayedByBot(now: Long): Boolean = userId == null || isAway || goneSince.let { it != null && now - it >= GONE_GRACE_MS }
    }

    private val seats = seatedPlayers.mapIndexed(::Seat)
    private val totals = IntArray(TEAMS)
    private lateinit var round: JassRound
    private var roundNumber = 0
    private val roundScores = mutableListOf<JassScore>()

    private var phase = JassPhase.CALLING
    private var phaseStartedAt = 0L
    private var phaseEndsAt = 0L
    private var step = 0

    override val tickMillis = 100L

    init {
        require(seats.size == JASS_SEATS) { "Jass needs four seats" }
    }

    override fun start() = startRound()

    // ── Input ──

    override fun onInput(userId: ObjectId, payload: JsonNode) {
        val seat = seatOf(userId) ?: return context.sendError(userId, NOT_PLAYER, "Only players can do that")
        val fields = FrameFields(payload)
        when (fields.string("t")) {
            "back" -> comeBack(seat)
            "push" -> move(seat, userId, fields) { round.push() }
            "call" -> fields.enum<JassCall>("call").let { call -> move(seat, userId, fields) { round.name(call) } }
            "play" -> {
                val card = JassCard(fields.enum<Suit>("suit"), fields.enum<Rank>("rank"))
                val announcesWeis = fields.boolean("weis")
                move(seat, userId, fields) { round.play(card, announcesWeis) }
            }
            else -> refuse(ErrorCode.BAD_MESSAGE, "Unknown game frame")
        }
    }

    /** [change] is null when the rules don't allow it. */
    private fun move(seat: Seat, userId: ObjectId, fields: FrameFields, change: () -> JassRound?) {
        if (fields.int("step") != step || seat !== currentSeat()) return context.sendError(userId, NOT_YOUR_TURN, "Not your turn")
        val next = change() ?: return context.sendError(userId, BAD_MOVE, "This is not allowed")
        seat.missedMoves = 0
        seat.isAway = false
        moved(next)
    }

    private fun comeBack(seat: Seat) {
        seat.missedMoves = 0
        if (!seat.isAway) return
        seat.isAway = false
        broadcastState()
    }

    // ── Connections ──

    override fun onDisconnect(userId: ObjectId) {
        val seat = seatOf(userId) ?: return
        if (seat.goneSince != null) return
        seat.goneSince = now()
        broadcastState()
    }

    override fun onArrive(userId: ObjectId) {
        val seat = seatOf(userId) ?: return context.send(userId, state())
        if (seat.goneSince != null) {
            seat.goneSince = null
            seat.missedMoves = 0
            seat.isAway = false
            broadcastState()
        }
        context.send(userId, state())
        context.send(userId, handOf(seat))
    }

    // ── Time ──

    override fun tick(nowMillis: Long) {
        val seat = currentSeat() ?: return if (nowMillis >= phaseEndsAt) endPause() else Unit
        when {
            seat.isPlayedByBot(nowMillis) -> if (nowMillis >= phaseStartedAt + BOT_THINKS_MS) moveForSeat()
            // A move the app sends in the last moment still has to arrive
            nowMillis >= phaseEndsAt + LATE_MOVE_MS -> {
                seat.missedMoves++
                if (seat.missedMoves >= MAX_MISSED_MOVES) seat.isAway = true
                moveForSeat()
            }
        }
    }

    private fun moveForSeat() {
        val next = if (round.call == null) {
            JassBot.chooseCall(round)?.let(round::name) ?: round.push()
        } else {
            round.play(JassBot.chooseCard(round))
        }
        moved(checkNotNull(next) { "The computer broke the rules" })
    }

    private fun endPause() = when (phase) {
        JassPhase.TRICK_DONE -> if (round.isOver) enter(JassPhase.ROUND_DONE, ROUND_DONE_MS) else enter(JassPhase.PLAYING, moveMillis)
        JassPhase.ROUND_DONE -> startRound()
        JassPhase.MATCH_DONE -> finish()
        JassPhase.CALLING, JassPhase.PLAYING -> Unit
    }

    // ── Rounds ──

    private fun startRound() {
        round = JassRound.deal(random, previousStarter = if (roundNumber == 0) null else round.starter, isNoTrumpAllowed)
        roundNumber++
        roundScores.clear()
        enter(JassPhase.CALLING, moveMillis)
    }

    private fun moved(next: JassRound) {
        val hasFinishedTrick = next.tricks.size > round.tricks.size
        round = next
        val hasWinner = write(next.scores)
        when {
            hasWinner -> enter(JassPhase.MATCH_DONE, TRICK_DONE_MS)
            hasFinishedTrick -> enter(JassPhase.TRICK_DONE, TRICK_DONE_MS)
            else -> enter(if (next.call == null) JassPhase.CALLING else JassPhase.PLAYING, moveMillis)
        }
    }

    /** One by one: whoever gets to the target first has won, the rest doesn't count any more. True when somebody has. */
    private fun write(scores: List<JassScore>): Boolean {
        scores.forEach { score ->
            roundScores += score
            totals[score.team] += score.points
            if (totals[score.team] >= target) return true
        }
        return false
    }

    private fun enter(next: JassPhase, millis: Long) {
        phase = next
        phaseStartedAt = now()
        phaseEndsAt = phaseStartedAt + millis
        step++
        broadcastState()
    }

    private fun finish() {
        val winnerTeam = totals.indexOfFirst { it >= target }
        val matchEnd = JassFrame.MatchEnd(
            winnerTeam = winnerTeam,
            winnerIds = seats.filter { teamOf(it.index) == winnerTeam }.mapNotNull { it.userId?.toHexString() },
            totals = totals.toList(),
            rounds = roundNumber,
            seats = seats.map(::seatFrame),
        )
        context.broadcast(matchEnd)
        context.finish(GameResults(matchEnd, scores = emptyList()))
    }

    // ── State ──

    private fun seatOf(userId: ObjectId): Seat? = seats.find { it.userId == userId }

    /** Null during a pause. */
    private fun currentSeat(): Seat? = if (phase == JassPhase.CALLING || phase == JassPhase.PLAYING) seats[round.currentSeat] else null

    private fun broadcastState() {
        context.broadcast(state())
        seats.forEach { seat -> if (seat.userId != null && seat.goneSince == null) context.send(seat.userId, handOf(seat)) }
    }

    private fun handOf(seat: Seat): JassFrame.Hand {
        val cards = round.hands[seat.index]
        val canPlay = phase == JassPhase.PLAYING && seat === currentSeat()
        return JassFrame.Hand(
            step = step,
            cards = cards,
            playable = if (canPlay) round.playableCards else emptyList(),
            weis = if (canPlay && round.tricks.isEmpty()) findWeis(cards).map { JassFrame.OwnWeis(it.cards, it.points) } else emptyList(),
        )
    }

    private fun state(): JassFrame.State {
        val lastTrick = round.tricks.lastOrNull()?.let { JassFrame.Trick(playedCards(it.cards, it.leader), it.winner) }
        // The finished trick stays on the table during the pause after it
        val table = playedCards(round.table, round.leader).ifEmpty { lastTrick?.cards?.takeIf { currentSeat() == null }.orEmpty() }
        return JassFrame.State(
            step = step,
            round = roundNumber,
            phase = phase,
            phaseEndsAt = phaseEndsAt,
            seats = seats.map(::seatFrame),
            currentSeat = currentSeat()?.index,
            starterSeat = round.starter,
            isPushed = round.isPushed,
            canPush = round.canPush,
            possibleCalls = round.possibleCalls,
            call = round.call,
            table = table,
            lastTrick = lastTrick,
            tricksOfTeams = List(TEAMS) { team -> round.tricks.count { teamOf(it.winner) == team } },
            weis = round.announced.map(::weisFrame),
            roundScores = roundScores.toList(),
            totals = totals.toList(),
            target = target,
        )
    }

    private fun playedCards(cards: List<JassCard>, leader: Int) = cards.mapIndexed { index, card -> JassFrame.PlayedCard((leader + index) % JASS_SEATS, card) }

    private fun weisFrame(said: AnnouncedWeis) = JassFrame.Weis(
        seat = said.seat,
        points = said.weis.sumOf { it.points },
        cards = said.weis.map { it.cards }.takeIf { teamOf(said.seat) == round.weisTeam },
    )

    private fun seatFrame(seat: Seat) = JassFrame.Seat(
        seat = seat.index,
        team = teamOf(seat.index),
        userId = seat.userId?.toHexString(),
        cardCount = round.hands[seat.index].size,
        goneSince = seat.goneSince,
        isAway = seat.isAway,
    )

    companion object {
        const val TEAMS = 2
        const val BOT_THINKS_MS = 800L
        const val TRICK_DONE_MS = 1_500L
        const val ROUND_DONE_MS = 6_000L
        const val LATE_MOVE_MS = 1_000L

        /** A short connection loss doesn't cost anybody a move. */
        const val GONE_GRACE_MS = 10_000L

        /** In a row. After that nobody waits for this person any more. */
        const val MAX_MISSED_MOVES = 2

        const val NOT_PLAYER = "NOT_PLAYER"
        const val NOT_YOUR_TURN = "NOT_YOUR_TURN"
        const val BAD_MOVE = "BAD_MOVE"
    }
}
