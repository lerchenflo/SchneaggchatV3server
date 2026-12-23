package com.lerchenflo.schneaggchatv3server.games.live.jass

import com.lerchenflo.schneaggchatv3server.games.live.engine.LATE_INPUT_MS
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGame
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameContext
import com.lerchenflo.schneaggchatv3server.games.live.engine.Presence
import com.lerchenflo.schneaggchatv3server.games.live.engine.refuseSpectator
import com.lerchenflo.schneaggchatv3server.games.live.protocol.ErrorCode
import com.lerchenflo.schneaggchatv3server.games.live.protocol.FrameFields
import com.lerchenflo.schneaggchatv3server.games.live.protocol.refuse
import org.bson.types.ObjectId
import tools.jackson.databind.JsonNode
import kotlin.random.Random

/** What the host chose. [minBid] is null in Kreuzjass. */
data class JassRules(val target: Int, val isNoTrumpAllowed: Boolean, val moveMillis: Long, val minBid: Int?)

/**
 * Rounds of Kreuzjass or Steigern until a team has its goal. The rules are in [JassRound] and
 * [SteigerAuction]; this adds the clock, the computer players and what everybody gets to see.
 */
class JassMatch(
    private val context: LiveGameContext,
    /** Clockwise; null is a computer player. */
    seatedPlayers: List<ObjectId?>,
    private val rules: JassRules,
    private val random: Random,
    private val now: () -> Long,
) : LiveGame {

    private class Seat(var index: Int, val userId: ObjectId?) {
        var missedMoves = 0

        /** Missed too many moves: the computer plays until the person is back. */
        var isAway = false

        val presence = Presence()

        fun isPlayedByBot(now: Long): Boolean = userId == null || isAway || !presence.isAwaited(now)
    }

    private var seats = seatedPlayers.mapIndexed(::Seat)
    private val totals = IntArray(TEAMS)

    /** Null in Kreuzjass. */
    private val steigern = rules.minBid?.let { SteigerCourse(it, random, seatedPlayers.size) }

    /** Null while it is still open who plays alone. */
    private var round: JassRound? = null
    private var roundNumber = 0
    private val roundScores = mutableListOf<JassScore>()

    private var phase = JassPhase.CALLING
    private var phaseStartedAt = 0L
    private var phaseEndsAt = 0L
    private var step = 0

    override val tickMillis = 100L

    init {
        require(seats.size in if (steigern == null) setOf(JASS_SEATS) else setOf(STEIGERN_SEATS, STEIGERN_FIVE_SEATS)) { "Wrong number of seats" }
    }

    private val teams: List<Int>? get() = if (steigern == null) KREUZJASS_TEAMS else steigern.teams

    /** What each team has to reach, null until the bidding is over. */
    private val goals: List<Int>? get() = if (steigern == null) List(TEAMS) { rules.target } else steigern.bid?.let { listOf(it, rules.target) }

    override fun start() = startRound()

    // ── Input ──

    override fun onInput(userId: ObjectId, payload: JsonNode) {
        val seat = seatOf(userId) ?: return context.refuseSpectator(userId)
        val fields = FrameFields(payload)
        when (fields.string("t")) {
            "back" -> comeBack(seat)
            "bid" -> fields.int("points").let { points -> move(seat, userId, fields, { auction()?.bid(points) }, ::auctionMoved) }
            "pass" -> move(seat, userId, fields, { auction()?.pass() }, ::auctionMoved)
            "layAway" -> {
                val cards = fields.objects("cards", MIDDLE_CARDS).map(::cardIn).toSet()
                move(seat, userId, fields, { auction()?.layAway(cards) }, ::beginRound)
            }
            "swap" -> {
                val (wished, given) = cardIn(FrameFields(fields.obj("wish"))) to cardIn(FrameFields(fields.obj("give")))
                move(seat, userId, fields, { auction()?.swap(wished, given) }, ::auctionMoved)
            }
            "callPartner" -> cardIn(fields).let { card -> move(seat, userId, fields, { auction()?.callPartner(card) }, ::partnerFound) }
            "push" -> move(seat, userId, fields, { round?.push() }, ::roundMoved)
            "call" -> fields.enum<JassCall>("call").let { call -> move(seat, userId, fields, { round?.name(call) }, ::roundMoved) }
            "play" -> {
                val card = cardIn(fields)
                val announcesWeis = fields.boolean("weis")
                move(seat, userId, fields, { round?.play(card, announcesWeis) }, ::roundMoved)
            }
            else -> refuse(ErrorCode.BAD_MESSAGE, "Unknown game frame")
        }
    }

    private fun cardIn(fields: FrameFields) = JassCard(fields.enum<Suit>("suit"), fields.enum<Rank>("rank"))

    /** Null once the first round has its cards. */
    private fun auction(): SteigerAuction? = steigern?.auction?.takeIf { round == null }

    /** [change] is null when the rules don't allow it. */
    private fun <T : Any> move(seat: Seat, userId: ObjectId, fields: FrameFields, change: () -> T?, onMoved: (T) -> Unit) {
        if (!isCurrent(fields.int("step")) || seat !== (currentSeat() ?: earlyLeader())) return context.sendError(userId, NOT_YOUR_TURN, "Not your turn")
        val next = change() ?: return context.sendError(userId, BAD_MOVE, "This is not allowed")
        seat.missedMoves = 0
        seat.isAway = false
        onMoved(next)
    }

    /** The step of the pause after a trick counts until the next card lies there: a card led early can arrive just after the pause. */
    private fun isCurrent(sentStep: Int): Boolean {
        val isFirstCard = phase == JassPhase.PLAYING && round?.let { it.table.isEmpty() && it.tricks.isNotEmpty() } == true
        return sentStep == step || (isFirstCard && sentStep == step - 1)
    }

    private fun comeBack(seat: Seat) {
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
        val seat = seatOf(userId) ?: return context.send(userId, state())
        if (seat.presence.goneSince != null) {
            seat.presence.back()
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
            nowMillis >= phaseEndsAt + LATE_INPUT_MS -> {
                seat.missedMoves++
                if (seat.missedMoves >= MAX_MISSED_MOVES) seat.isAway = true
                moveForSeat()
            }
        }
    }

    private fun moveForSeat() {
        val auction = auction() ?: return roundMoved(checkNotNull(round?.let(::botMove)) { BROKE_RULES })
        when (auction.phase) {
            JassPhase.LAYING_AWAY -> beginRound(checkNotNull(auction.layAway(SteigerBot.chooseAway(auction))) { BROKE_RULES })
            JassPhase.SWAPPING -> {
                val (wished, given) = SteigerBot.chooseSwap(auction)
                auctionMoved(checkNotNull(auction.swap(wished, given)) { BROKE_RULES })
            }
            JassPhase.CALLING_PARTNER -> partnerFound(checkNotNull(auction.callPartner(SteigerBot.choosePartnerCard(auction))) { BROKE_RULES })
            else -> auctionMoved(checkNotNull(botBid(auction)) { BROKE_RULES })
        }
    }

    private fun botMove(round: JassRound): JassRound? =
        if (round.call == null) JassBot.chooseCall(round)?.let(round::name) ?: round.push() else round.play(JassBot.chooseCard(round))

    /** For a person who is away it only passes, until too many deals in a row found nobody. */
    private fun botBid(auction: SteigerAuction): SteigerAuction? {
        val passedOutDeals = steigern?.passedOutDeals ?: 0
        val mayBid = seats[auction.currentSeat].userId == null || passedOutDeals >= DEALS_WITHOUT_BID
        val points = if (mayBid) SteigerBot.chooseBid(auction, rules.target, passedOutDeals) else null
        return points?.let(auction::bid) ?: auction.pass()
    }

    private fun endPause() = when (phase) {
        JassPhase.PASSED_OUT -> {
            steigern?.dealAgain()
            enter(JassPhase.BIDDING, rules.moveMillis)
        }
        JassPhase.TRICK_DONE -> if (round?.isOver == true) enter(JassPhase.ROUND_DONE, ROUND_DONE_MS) else enter(JassPhase.PLAYING, rules.moveMillis)
        JassPhase.ROUND_DONE -> startRound()
        JassPhase.MATCH_DONE -> finish()
        JassPhase.BIDDING, JassPhase.LAYING_AWAY, JassPhase.SWAPPING, JassPhase.CALLING_PARTNER, JassPhase.CALLING, JassPhase.PLAYING -> Unit
    }

    // ── Rounds ──

    private fun startRound() {
        roundNumber++
        roundScores.clear()
        when {
            steigern == null -> beginRound(JassRound.deal(random, previousStarter = round?.starter, rules.isNoTrumpAllowed))
            roundNumber == 1 -> enter(JassPhase.BIDDING, rules.moveMillis)
            else -> beginRound(steigern.dealRound(roundNumber))
        }
    }

    private fun auctionMoved(next: SteigerAuction) {
        steigern?.auction = next
        val millis = when (next.phase) {
            JassPhase.PASSED_OUT -> PASSED_OUT_MS
            JassPhase.LAYING_AWAY, JassPhase.SWAPPING -> rules.moveMillis * CARD_CHANGE_FACTOR
            else -> rules.moveMillis
        }
        enter(next.phase, millis)
    }

    /** The first round begins, with partners never side by side. */
    private fun partnerFound(call: PartnerCall) {
        steigern?.partnerFound(call)
        seats = call.seatOrder.map(seats::get).onEachIndexed { index, seat -> seat.index = index }
        beginRound(call.round)
    }

    private fun beginRound(dealt: JassRound) {
        round = dealt
        enterMove(dealt)
    }

    /** In the later rounds of Steigern the trump is known from the start. */
    private fun enterMove(current: JassRound) = enter(if (current.call == null) JassPhase.CALLING else JassPhase.PLAYING, rules.moveMillis)

    private fun roundMoved(next: JassRound) {
        val hasFinishedTrick = next.tricks.size > (round?.tricks?.size ?: 0)
        round = next
        next.call?.let { steigern?.named(it) }
        val hasWinner = write(next.scores)
        when {
            hasWinner -> enter(JassPhase.MATCH_DONE, TRICK_DONE_MS)
            hasFinishedTrick -> enter(JassPhase.TRICK_DONE, TRICK_DONE_MS)
            else -> enterMove(next)
        }
    }

    /** One by one: whoever gets to the own goal first has won, the rest doesn't count any more. True when somebody has. */
    private fun write(scores: List<JassScore>): Boolean {
        scores.forEach { score ->
            roundScores += score
            totals[score.team] += score.points
            if (hasWon(score.team)) return true
        }
        return false
    }

    private fun hasWon(team: Int): Boolean = goals?.let { totals[team] >= it[team] } == true

    private fun enter(next: JassPhase, millis: Long) {
        phase = next
        phaseStartedAt = now()
        phaseEndsAt = phaseStartedAt + millis
        step++
        broadcastState()
    }

    private fun finish() {
        val winnerTeam = totals.indices.first(::hasWon)
        val matchEnd = JassFrame.MatchEnd(
            winnerTeam = winnerTeam,
            winnerIds = seats.filter { teams?.get(it.index) == winnerTeam }.mapNotNull { it.userId?.toHexString() },
            totals = totals.toList(),
            goals = goals.orEmpty(),
            rounds = roundNumber,
            seats = seats.map(::seatFrame),
        )
        context.finish(matchEnd)
    }

    // ── State ──

    private fun seatOf(userId: ObjectId): Seat? = seats.find { it.userId == userId }

    /** Null during a pause. */
    private fun currentSeat(): Seat? = when (phase) {
        JassPhase.BIDDING -> auction()?.currentSeat
        JassPhase.LAYING_AWAY, JassPhase.SWAPPING, JassPhase.CALLING_PARTNER -> auction()?.highestSeat
        JassPhase.CALLING, JassPhase.PLAYING -> round?.currentSeat
        JassPhase.PASSED_OUT, JassPhase.TRICK_DONE, JassPhase.ROUND_DONE, JassPhase.MATCH_DONE -> null
    }?.let(seats::get)

    /** Whoever won the trick may lead the next one before the pause is over. The clock and the computer don't. */
    private fun earlyLeader(): Seat? = round?.takeIf { phase == JassPhase.TRICK_DONE && !it.isOver }?.let { seats[it.currentSeat] }

    private fun broadcastState() {
        context.broadcast(state())
        seats.forEach { seat -> if (seat.userId != null && seat.presence.goneSince == null) context.send(seat.userId, handOf(seat)) }
    }

    private fun cardsOf(seat: Seat): List<JassCard> = (round?.hands ?: auction()?.cardsInHand)?.get(seat.index).orEmpty()

    private fun handOf(seat: Seat): JassFrame.Hand {
        val cards = cardsOf(seat)
        val ownTurn = round?.takeIf { (phase == JassPhase.PLAYING && seat === currentSeat()) || seat === earlyLeader() }
        return JassFrame.Hand(
            step = step,
            cards = cards,
            playable = ownTurn?.playableCards.orEmpty(),
            weis = if (ownTurn?.tricks?.isEmpty() == true) findWeis(cards).map { JassFrame.OwnWeis(it.cards, it.points) } else emptyList(),
            laidAway = round?.takeIf { it.starter == seat.index }?.laidAway.orEmpty(),
        )
    }

    private fun state(): JassFrame.State {
        val current = round
        val lastTrick = current?.lastTrickFrame()
        // The finished trick stays on the table during the pause after it
        val table = current?.tableFrame().orEmpty().ifEmpty { lastTrick?.cards?.takeIf { currentSeat() == null }.orEmpty() }
        return JassFrame.State(
            step = step,
            round = roundNumber,
            phase = phase,
            phaseEndsAt = phaseEndsAt,
            seats = seats.map(::seatFrame),
            currentSeat = currentSeat()?.index,
            starterSeat = current?.starter,
            isPushed = current?.isPushed == true,
            canPush = current?.canPush == true,
            possibleCalls = current?.possibleCalls.orEmpty(),
            call = current?.call,
            table = table,
            lastTrick = lastTrick,
            tricksOfTeams = List(TEAMS) { team -> current?.tricks.orEmpty().count { teams?.get(it.winner) == team } },
            weis = current?.weisFrames().orEmpty(),
            roundScores = roundScores.toList(),
            multiplier = current?.multiplier ?: 1,
            totals = totals.toList(),
            target = rules.target,
            goals = goals,
            steigern = steigern?.toFrame(isRoundDealt = current != null),
        )
    }

    private fun seatFrame(seat: Seat) = JassFrame.Seat(
        seat = seat.index,
        team = teams?.get(seat.index),
        userId = seat.userId?.toHexString(),
        cardCount = cardsOf(seat).size,
        goneSince = seat.presence.goneSince,
        isAway = seat.isAway,
    )

    companion object {
        const val TEAMS = 2
        const val BOT_THINKS_MS = 800L

        /** The cards lie there for 1.5 s, then the app moves them to the winner in about 0.4 s. */
        const val TRICK_DONE_MS = 2_000L
        const val ROUND_DONE_MS = 6_000L
        const val PASSED_OUT_MS = 2_000L

        /** Laying cards away or swapping one takes longer than one move. */
        const val CARD_CHANGE_FACTOR = 2

        /** In a row. After that nobody waits for this person any more. */
        const val MAX_MISSED_MOVES = 2

        /** In a row. After that the computer also bids for people who are away, or they would get new cards forever. */
        const val DEALS_WITHOUT_BID = 3

        const val NOT_YOUR_TURN = "NOT_YOUR_TURN"
        const val BAD_MOVE = "BAD_MOVE"

        private const val BROKE_RULES = "The computer broke the rules"
    }
}
