package com.lerchenflo.schneaggchatv3server.games.live.jass

import com.lerchenflo.schneaggchatv3server.games.live.cards.CardDrops
import com.lerchenflo.schneaggchatv3server.games.live.cards.CardMatch
import com.lerchenflo.schneaggchatv3server.games.live.cards.CardSeat
import com.lerchenflo.schneaggchatv3server.games.live.cards.cardDrop
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameContext
import com.lerchenflo.schneaggchatv3server.games.live.engine.refuseSpectator
import com.lerchenflo.schneaggchatv3server.games.live.protocol.ErrorCode
import com.lerchenflo.schneaggchatv3server.games.live.protocol.FrameFields
import com.lerchenflo.schneaggchatv3server.games.live.protocol.refuse
import org.bson.types.ObjectId
import tools.jackson.databind.JsonNode
import kotlin.random.Random

/** What the host chose. [minBid] is null in Kreuzjass. */
data class JassRules(
    val target: Int,
    val isNoTrumpAllowed: Boolean,
    val moveMillis: Long,
    val minBid: Int?,
    val botLevel: JassBotLevel = JassBotLevel.MEDIUM,
    val isFirstRoundTrumpOnly: Boolean = true,
    val hasMessyPile: Boolean = false,
) {
    fun isNoTrumpAllowedIn(roundNumber: Int): Boolean = isNoTrumpAllowed && (roundNumber > 1 || !isFirstRoundTrumpOnly)
}

/**
 * Rounds of Kreuzjass or Steigern until a team has its goal. The rules are in [JassRound] and
 * [SteigerAuction]; this adds the clock, the computer players and what everybody gets to see.
 */
class JassMatch(
    context: LiveGameContext,
    /** Clockwise; null is a computer player. */
    seatedPlayers: List<ObjectId?>,
    private val rules: JassRules,
    random: Random,
    now: () -> Long,
) : CardMatch(context, seatedPlayers, random, now) {

    private val totals = IntArray(TEAMS)

    /** Null in Kreuzjass. */
    private val steigern = rules.minBid?.let { SteigerCourse(it, random, seatedPlayers.size) }

    /** Null while it is still open who plays alone. */
    private var round: JassRound? = null
    private var roundNumber = 0
    private val roundScores = mutableListOf<JassScore>()

    private val drops = CardDrops<JassCard>(rules.hasMessyPile)

    private var phase = JassPhase.CALLING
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
                move(seat, userId, fields, { round?.play(card, announcesWeis) }) { next ->
                    drops.add(card, fields.cardDrop())
                    roundMoved(next)
                }
            }
            else -> refuse(ErrorCode.BAD_MESSAGE, "Unknown game frame")
        }
    }

    private fun cardIn(fields: FrameFields) = JassCard(fields.enum<Suit>("suit"), fields.enum<Rank>("rank"))

    /** Null once the first round has its cards. */
    private fun auction(): SteigerAuction? = steigern?.auction?.takeIf { round == null }

    // ── Time ──

    override fun thinker(random: Random): () -> () -> Unit {
        val brain = JassBrain(rules.botLevel, random)
        val (openAuction, current) = auction() to round
        return { if (openAuction != null) thinkAbout(openAuction, brain) else thinkAbout(checkNotNull(current), brain) }
    }

    private fun thinkAbout(round: JassRound, brain: JassBrain): () -> Unit {
        val next = if (round.call == null) brain.chooseCall(round)?.let(round::name) ?: round.push() else round.play(brain.chooseCard(round))
        return { roundMoved(checkNotNull(next) { BROKE_RULES }) }
    }

    private fun thinkAbout(auction: SteigerAuction, brain: JassBrain): () -> Unit = when (auction.phase) {
        JassPhase.LAYING_AWAY -> brain.chooseAway(auction).let { cards -> { beginRound(checkNotNull(auction.layAway(cards)) { BROKE_RULES }) } }
        JassPhase.SWAPPING -> SteigerBot.chooseSwap(auction).let { (wished, given) -> { auctionMoved(checkNotNull(auction.swap(wished, given)) { BROKE_RULES }) } }
        JassPhase.CALLING_PARTNER -> { { partnerFound(checkNotNull(auction.callPartner(SteigerBot.choosePartnerCard(auction))) { BROKE_RULES }) } }
        else -> { { auctionMoved(checkNotNull(botBid(auction)) { BROKE_RULES }) } }
    }

    /** For a person who is away it only passes, until too many deals in a row found nobody. */
    private fun botBid(auction: SteigerAuction): SteigerAuction? {
        val passedOutDeals = steigern?.passedOutDeals ?: 0
        val mayBid = seats[auction.currentSeat].userId == null || passedOutDeals >= DEALS_WITHOUT_BID
        val points = if (mayBid) SteigerBot.chooseBid(auction, rules.target, passedOutDeals) else null
        return points?.let(auction::bid) ?: auction.pass()
    }

    override fun endPause() = when (phase) {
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
            steigern == null -> beginRound(JassRound.deal(random, previousStarter = round?.starter, rules.isNoTrumpAllowedIn(roundNumber)))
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
        drops.clear()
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
        beginStep(millis)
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
        context.finish(matchEnd, matchEnd.winnerIds)
    }

    // ── State ──

    override fun currentSeat(): CardSeat? = when (phase) {
        JassPhase.BIDDING -> auction()?.currentSeat
        JassPhase.LAYING_AWAY, JassPhase.SWAPPING, JassPhase.CALLING_PARTNER -> auction()?.highestSeat
        JassPhase.CALLING, JassPhase.PLAYING -> round?.currentSeat
        JassPhase.PASSED_OUT, JassPhase.TRICK_DONE, JassPhase.ROUND_DONE, JassPhase.MATCH_DONE -> null
    }?.let(seats::get)

    override fun earlyLeader(): CardSeat? = round?.takeIf { phase == JassPhase.TRICK_DONE && !it.isOver }?.let { seats[it.currentSeat] }

    override fun isLeadAfterPause(): Boolean = phase == JassPhase.PLAYING && round?.let { it.table.isEmpty() && it.tricks.isNotEmpty() } == true

    override fun teamOf(seat: CardSeat): Int? = teams?.get(seat.index)

    override fun pointsOf(seat: CardSeat): Int = teamOf(seat)?.let(totals::get) ?: 0

    private fun cardsOf(seat: CardSeat): List<JassCard> = (round?.hands ?: auction()?.cardsInHand)?.get(seat.index).orEmpty()

    override fun handFrame(seat: CardSeat): JassFrame.Hand {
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

    override fun stateFrame(): JassFrame.State {
        val current = round
        val lastTrick = current?.lastTrickFrame(drops)
        // The finished trick stays on the table during the pause after it
        val table = current?.tableFrame(drops).orEmpty().ifEmpty { lastTrick?.cards?.takeIf { currentSeat() == null }.orEmpty() }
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

    private fun seatFrame(seat: CardSeat) = JassFrame.Seat(
        seat = seat.index,
        team = teams?.get(seat.index),
        userId = seat.userId?.toHexString(),
        cardCount = cardsOf(seat).size,
        goneSince = seat.presence.goneSince,
        isAway = seat.isAway,
    )

    companion object {
        const val TEAMS = 2
        const val ROUND_DONE_MS = 6_000L
        const val PASSED_OUT_MS = 2_000L

        /** Laying cards away or swapping one takes longer than one move. */
        const val CARD_CHANGE_FACTOR = 2

        /** In a row. After that the computer also bids for people who are away, or they would get new cards forever. */
        const val DEALS_WITHOUT_BID = 3
    }
}
