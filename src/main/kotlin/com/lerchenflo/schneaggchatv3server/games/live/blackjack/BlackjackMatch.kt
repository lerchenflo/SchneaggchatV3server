package com.lerchenflo.schneaggchatv3server.games.live.blackjack

import com.lerchenflo.schneaggchatv3server.games.live.engine.BotMove
import com.lerchenflo.schneaggchatv3server.games.live.engine.BotPlayer
import com.lerchenflo.schneaggchatv3server.games.live.engine.BotSeat
import com.lerchenflo.schneaggchatv3server.games.live.engine.LATE_INPUT_MS
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGame
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameContext
import com.lerchenflo.schneaggchatv3server.games.live.engine.Presence
import com.lerchenflo.schneaggchatv3server.games.live.engine.TAKEOVER_TURN_MS
import com.lerchenflo.schneaggchatv3server.games.live.engine.humanMillis
import com.lerchenflo.schneaggchatv3server.games.live.engine.ranked
import com.lerchenflo.schneaggchatv3server.games.live.engine.refuseSpectator
import com.lerchenflo.schneaggchatv3server.games.live.protocol.ErrorCode
import com.lerchenflo.schneaggchatv3server.games.live.protocol.FrameFields
import com.lerchenflo.schneaggchatv3server.games.live.protocol.refuse
import org.bson.types.ObjectId
import tools.jackson.databind.JsonNode
import kotlin.random.Random

/** Rounds of Blackjack against the bank. Everybody bets and plays at the same time, each with an own clock. */
class BlackjackMatch(
    private val context: LiveGameContext,
    playerIds: List<ObjectId>,
    private val rounds: Int,
    private val startChips: Int,
    private val moveMillis: Long,
    private val shoe: BlackjackShoe,
    private val random: Random,
    private val now: () -> Long,
) : LiveGame {

    private val betStep = startChips / BET_STEPS
    private val seats = playerIds.mapIndexed { index, id -> BlackjackSeat(index, id, startChips, betStep) }
    private var isShuffled = true
    private val bank = mutableListOf<BlackjackCard>()
    private var isBankOpen = false
    private var round = 1
    private var step = 0
    private var phase = BlackjackPhase.BETTING
    private var phaseEndsAt = 0L
    private var phaseMillis = 0L

    /** How much of their chips the computer players bet, one of three characters each. */
    private val betShares = playerIds.associateWith { BET_SHARES.random(random) }

    override val tickMillis = 100L
    override val botPlayer = Bots()

    override fun start() = enter(BlackjackPhase.BETTING, moveMillis)

    // ── Input ──

    override fun onInput(userId: ObjectId, payload: JsonNode) {
        val seat = seatOf(userId) ?: return context.refuseSpectator(userId)
        val fields = FrameFields(payload)
        when (fields.string("t")) {
            "bet" -> bet(seat, fields.int("round"), fields.int("amount"))
            "insure" -> insure(seat, fields.int("round"), fields.boolean("isWanted"))
            "move" -> move(seat, fields.int("round"), fields.int("hand"), fields.int("number"), fields.enum<BlackjackMove>("kind"))
            "next" -> wantNextRound(seat, fields.int("round"))
            "back" -> comeBack(seat)
            else -> refuse(ErrorCode.BAD_MESSAGE, "Unknown game frame")
        }
    }

    private fun bet(seat: BlackjackSeat, sentRound: Int, amount: Int) {
        if (seat.isOut || phase != BlackjackPhase.BETTING || sentRound != round) return tooLate(seat)
        if (!seat.mayBet(amount)) return context.sendError(seat.userId, BAD_BET, "This bet is not allowed")
        val isFirst = seat.bet == null
        seat.isBack()
        seat.bet(amount)
        if (isFirst) changed() else showChangedBet(seat)
    }

    /** The others can't see it, and one phone could flood them with changes. */
    private fun showChangedBet(seat: BlackjackSeat) {
        step++
        context.send(seat.userId, stateFrame(viewer = seat))
    }

    private fun insure(seat: BlackjackSeat, sentRound: Int, isWanted: Boolean) {
        if (phase != BlackjackPhase.INSURANCE || sentRound != round || !seat.canInsure) return tooLate(seat)
        seat.isBack()
        seat.insure(isWanted)
        changed()
    }

    /** [number]: how many cards the hand had, so a double tap is no second move. */
    private fun move(seat: BlackjackSeat, sentRound: Int, hand: Int, number: Int, kind: BlackjackMove) {
        val isCurrent = phase == BlackjackPhase.PLAYING && sentRound == round && hand == seat.currentHand && number == seat.hands[hand].cards.size
        if (!isCurrent) return tooLate(seat)
        if (!seat.move(kind, shoe::draw)) return context.sendError(seat.userId, BAD_MOVE, "This is not allowed")
        seat.isBack()
        seat.movedAt = now()
        changed()
    }

    /** Too late or twice is no mistake: the round may just have ended by itself. */
    private fun wantNextRound(seat: BlackjackSeat, sentRound: Int) {
        if (phase != BlackjackPhase.ROUND_DONE || sentRound != round || seat.isOut || seat.isReady) return
        seat.isBack()
        seat.isReady = true
        changed()
    }

    private fun tooLate(seat: BlackjackSeat) = context.sendError(seat.userId, TOO_LATE, "Not possible any more")

    private fun comeBack(seat: BlackjackSeat) {
        val wasAway = seat.isAway
        seat.isBack()
        if (!wasAway) return
        seat.movedAt = now()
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
        val seat = seatOf(userId)
        if (seat?.presence?.goneSince != null) {
            // A short loss gives no new time, or somebody could hold up the table by coming back again and again
            if (seat.isAbsent(now())) seat.movedAt = now()
            seat.presence.back()
            seat.isBack()
            broadcastState()
        }
        context.send(userId, stateFrame(viewer = seat))
    }

    override fun isOut(userId: ObjectId): Boolean = seatOf(userId)?.isOut == true

    override val botSeats: List<BotSeat> get() = context.botSeats(seats.filter { !it.isOut }.sortedBy { it.place }.map { it.userId })

    override fun onSeatTaken(userId: ObjectId) {
        val seat = seatOf(userId) ?: return
        seat.presence.back()
        seat.isBack()
        seat.movedAt = now()
        seat.isReady = false
        if (phase != BlackjackPhase.BETTING && phase != BlackjackPhase.INSURANCE) return
        phaseEndsAt = maxOf(phaseEndsAt, now() + TAKEOVER_TURN_MS)
        phaseMillis = maxOf(phaseMillis, phaseEndsAt - now())
    }

    // ── Time ──

    override fun tick(nowMillis: Long) {
        when (phase) {
            BlackjackPhase.BETTING -> if (isAnswered(nowMillis) { it.isOut || it.bet != null }) endBetting(nowMillis)
            BlackjackPhase.INSURANCE -> if (isAnswered(nowMillis) { !it.canInsure }) endInsurance()
            BlackjackPhase.PLAYING -> playForOthers(nowMillis)
            BlackjackPhase.DEALER -> if (nowMillis >= phaseEndsAt) goOnWithBank()
            BlackjackPhase.ROUND_DONE -> if (nowMillis >= phaseEndsAt || isNextWanted(nowMillis)) endRound()
        }
    }

    /** Nobody waits for those who are gone. */
    private fun isAnswered(nowMillis: Long, hasAnswered: (BlackjackSeat) -> Boolean): Boolean =
        nowMillis >= phaseEndsAt + LATE_INPUT_MS || seats.all { hasAnswered(it) || isPlayedForAbsent(it, nowMillis) }

    /** By everybody who is there. Without anybody to ask, the result stays for its time. */
    private fun isNextWanted(nowMillis: Long): Boolean {
        val asked = seats.filter { !it.isOut && !context.isBot(it.userId) && it.presence.goneSince == null && !it.isAbsent(nowMillis) }
        return asked.isNotEmpty() && asked.all { it.isReady }
    }

    private fun isPlayedForAbsent(seat: BlackjackSeat, nowMillis: Long): Boolean = !context.isBot(seat.userId) && seat.isAbsent(nowMillis)

    private fun playForOthers(nowMillis: Long) {
        var hasChanged = false
        for (seat in seats) {
            val hand = seat.currentHand ?: continue
            if (isPlayedForAbsent(seat, nowMillis)) {
                if (nowMillis < seat.movedAt + BOT_MOVE_MS) continue
                check(seat.move(decide(seat, hand), shoe::draw)) { "The computer broke the rules" }
            } else {
                if (nowMillis < seat.movedAt + moveMillis + LATE_INPUT_MS) continue
                if (!context.isBot(seat.userId)) seat.missMove()
                seat.move(BlackjackMove.STAND, shoe::draw)
            }
            seat.movedAt = nowMillis
            hasChanged = true
        }
        if (hasChanged) changed()
        if (seats.all { it.currentHand == null }) turnHiddenCard()
    }

    private fun decide(seat: BlackjackSeat, hand: Int): BlackjackMove =
        BlackjackStrategy.decide(seat.hands[hand], bank.first(), seat.canDouble(hand), seat.canSplit(hand))

    // ── A round ──

    private fun endBetting(nowMillis: Long) {
        for (seat in seats) {
            if (seat.isOut || seat.bet != null) continue
            if (isPlayedForAbsent(seat, nowMillis)) {
                seat.bet(seat.smallestBet)
            } else {
                if (!context.isBot(seat.userId)) seat.missMove()
                seat.betAsBefore()
            }
        }
        val betting = seats.filter { (it.bet ?: 0) > 0 }
        if (betting.isEmpty()) return showResult()
        // As at a real table: a card for everybody, then one for the bank, and that twice
        val first = betting.map { shoe.draw() }
        bank += shoe.draw()
        val second = betting.map { shoe.draw() }
        bank += shoe.draw()
        betting.forEachIndexed { index, seat -> seat.deal(first[index], second[index]) }
        if (bank.first().rank == ACE && seats.any { it.canInsure }) enter(BlackjackPhase.INSURANCE, maxOf(moveMillis / 2, LEAST_INSURANCE_MS)) else endInsurance()
    }

    /** With an ace or a ten the bank looks at its hidden card. */
    private fun endInsurance() {
        if (phase == BlackjackPhase.INSURANCE) seats.filter { it.canInsure }.forEach { it.insure(isWanted = false) }
        if (bank.isTwoCardBlackjack()) return turnHiddenCard()
        seats.forEach { it.movedAt = now() }
        enter(BlackjackPhase.PLAYING, moveMillis)
    }

    private fun turnHiddenCard() {
        isBankOpen = true
        enter(BlackjackPhase.DEALER, BANK_CARD_MS)
    }

    private fun goOnWithBank() {
        val isNeeded = !bank.isTwoCardBlackjack() && seats.any { seat -> seat.hands.any { !it.needsNoBank } }
        if (!isNeeded || bank.handValue().value >= BANK_STANDS) return showResult()
        bank += shoe.draw()
        enter(BlackjackPhase.DEALER, BANK_CARD_MS)
    }

    private fun showResult() {
        seats.forEach { it.settle(bank, round) }
        ranking { seat, place -> seat.place = place }
        enter(BlackjackPhase.ROUND_DONE, ROUND_DONE_MS)
    }

    private fun endRound() {
        val hasPeopleLeft = seats.any { !it.isOut && !context.isBot(it.userId) }
        if (round >= rounds || !hasPeopleLeft) return finish()
        round++
        bank.clear()
        isBankOpen = false
        isShuffled = shoe.shuffleWhenLow()
        seats.forEach { it.beginRound() }
        enter(BlackjackPhase.BETTING, moveMillis)
    }

    private fun enter(next: BlackjackPhase, millis: Long) {
        phase = next
        phaseMillis = millis
        phaseEndsAt = now() + millis
        changed()
    }

    private fun changed() {
        step++
        broadcastState()
    }

    /** Most chips first, and of those without any whoever lasted longer. */
    private fun <T> ranking(standing: (BlackjackSeat, Int) -> T): List<T> =
        seats.ranked(compareByDescending<BlackjackSeat> { it.chips }.thenByDescending { it.outInRound ?: Int.MAX_VALUE }, standing)

    private fun finish() {
        val places = ranking { seat, place -> BlackjackFrame.Place(seat.hex, place, seat.chips, seat.best, seat.blackjacks) }
        val matchEnd = BlackjackFrame.MatchEnd(places.filter { it.place == 1 }.map { it.userId }, places)
        context.finish(matchEnd, matchEnd.winnerIds)
    }

    // ── Bots ──

    private sealed interface BotTask {
        data class Bet(val round: Int) : BotTask
        data class Insure(val round: Int) : BotTask
        data class Move(val round: Int, val hand: Int, val hands: Int, val number: Int) : BotTask
    }

    inner class Bots : BotPlayer {
        override fun task(botId: ObjectId): Any? {
            val seat = seatOf(botId)?.takeIf { !it.isOut } ?: return null
            return when (phase) {
                BlackjackPhase.BETTING -> BotTask.Bet(round).takeIf { seat.bet == null }
                BlackjackPhase.INSURANCE -> BotTask.Insure(round).takeIf { seat.canInsure }
                BlackjackPhase.PLAYING -> seat.currentHand?.let { BotTask.Move(round, it, seat.hands.size, seat.hands[it].cards.size) }
                BlackjackPhase.DEALER, BlackjackPhase.ROUND_DONE -> null
            }
        }

        override fun plan(botId: ObjectId, random: Random): BotMove? {
            val seat = seatOf(botId) ?: return null
            return when (val task = task(botId) as BotTask?) {
                null -> null
                is BotTask.Bet -> BotMove(now() + random.humanMillis(BOT_BET_MS)) { mapOf("t" to "bet", "round" to task.round, "amount" to wantedBet(seat, random)) }
                // The basic strategy never insures
                is BotTask.Insure -> BotMove(now() + random.humanMillis(BOT_BET_MS)) { mapOf("t" to "insure", "round" to task.round, "isWanted" to false) }
                is BotTask.Move -> BotMove(now() + random.humanMillis(BOT_MOVE_MS)) {
                    mapOf("t" to "move", "round" to task.round, "hand" to task.hand, "number" to task.number, "kind" to decide(seat, task.hand).name)
                }
            }
        }

        private fun wantedBet(seat: BlackjackSeat, random: Random): Int {
            val share = betShares.getValue(seat.userId) * random.nextDouble(0.8, 1.2)
            val steps = (seat.chips * share / betStep).toInt().coerceAtLeast(1)
            return minOf(steps * betStep, seat.chips)
        }
    }

    // ── State ──

    private fun seatOf(userId: ObjectId): BlackjackSeat? = seats.find { it.userId == userId }

    private fun broadcastState() {
        if (phase != BlackjackPhase.BETTING) return context.broadcast(stateFrame(viewer = null))
        val withOwnBet = seats.filter { it.bet != null && it.presence.goneSince == null && !context.isBot(it.userId) }
        val ids = withOwnBet.map { it.userId }.toSet()
        context.broadcastTo(stateFrame(viewer = null)) { it !in ids }
        withOwnBet.forEach { context.send(it.userId, stateFrame(viewer = it)) }
    }

    /** [viewer]: who gets it, null for somebody without an own bet. */
    private fun stateFrame(viewer: BlackjackSeat?) = BlackjackFrame.State(
        step = step,
        round = round,
        rounds = rounds,
        phase = phase,
        phaseEndsAt = if (phase == BlackjackPhase.PLAYING) seats.mapNotNull(::moveEndsAt).maxOrNull() ?: phaseEndsAt else phaseEndsAt,
        phaseMillis = phaseMillis,
        startChips = startChips,
        betStep = betStep,
        dealer = dealerFrame(),
        seats = seats.map { seatFrame(it, showsBet = phase != BlackjackPhase.BETTING || it === viewer) },
        shoeShare = shoe.share,
        isShuffled = isShuffled,
    )

    private fun dealerFrame(): BlackjackFrame.Dealer {
        val open = if (isBankOpen) bank else bank.take(1)
        val (value, isSoft) = open.handValue()
        return BlackjackFrame.Dealer(
            cards = bank.map { card -> card.takeIf { it in open } },
            value = value,
            isSoft = isSoft,
            isBlackjack = open.isTwoCardBlackjack(),
            isBust = value > BEST_VALUE,
        )
    }

    private fun moveEndsAt(seat: BlackjackSeat): Long? = (seat.movedAt + moveMillis).takeIf { phase == BlackjackPhase.PLAYING && seat.currentHand != null }

    private fun seatFrame(seat: BlackjackSeat, showsBet: Boolean) = BlackjackFrame.Seat(
        seat = seat.index,
        userId = seat.hex,
        chips = seat.chips,
        hasBet = seat.bet != null,
        bet = seat.bet.takeIf { showsBet },
        isSittingOut = showsBet && seat.bet == 0,
        insurance = seat.insurance,
        hands = seat.hands.mapIndexed { index, hand -> handFrame(seat, index, hand) },
        moveEndsAt = moveEndsAt(seat),
        currentHand = seat.currentHand.takeIf { phase == BlackjackPhase.PLAYING },
        gained = seat.gained,
        place = seat.place,
        isOut = seat.isOut,
        goneSince = seat.presence.goneSince,
        isAway = seat.isAway,
        isReady = phase == BlackjackPhase.ROUND_DONE && seat.isReady,
    )

    private fun handFrame(seat: BlackjackSeat, index: Int, hand: BlackjackHand): BlackjackFrame.Hand {
        val isPlayable = phase == BlackjackPhase.PLAYING && index == seat.currentHand
        val (value, isSoft) = hand.cards.handValue()
        return BlackjackFrame.Hand(
            cards = hand.cards.toList(),
            bet = hand.bet,
            value = value,
            isSoft = isSoft,
            state = hand.state,
            gained = hand.gained,
            canHit = isPlayable,
            canDouble = isPlayable && seat.canDouble(index),
            canSplit = isPlayable && seat.canSplit(index),
        )
    }

    companion object {
        /** The smallest bet is one of so many parts of the start chips. */
        const val BET_STEPS = 100
        const val LEAST_INSURANCE_MS = 8_000L
        const val BANK_CARD_MS = 1_000L
        const val ROUND_DONE_MS = 8_000L
        const val BANK_STANDS = 17

        const val BOT_MOVE_MS = 1_500L
        const val BOT_BET_MS = 2_000L

        /** Careful, normal, brave. */
        private val BET_SHARES = listOf(0.06, 0.1, 0.125)

        const val TOO_LATE = "TOO_LATE"
        const val BAD_BET = "BAD_BET"
        const val BAD_MOVE = "BAD_MOVE"
    }
}
