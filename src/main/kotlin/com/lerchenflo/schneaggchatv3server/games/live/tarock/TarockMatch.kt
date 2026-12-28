package com.lerchenflo.schneaggchatv3server.games.live.tarock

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

data class TarockSetup(
    val rounds: Int,
    val moveMillis: Long,
    val hasMessyPile: Boolean = false,
    val botLevel: TarockBotLevel = TarockBotLevel.MEDIUM,
    val rules: TarockRules = TarockRules(),
)

/** Rounds of Tarock. The rules are in [TarockRound]; this adds the clock, the computer players and what everybody gets to see. */
class TarockMatch(
    context: LiveGameContext,
    /** In playing order; null is a computer player. */
    seatedPlayers: List<ObjectId?>,
    private val setup: TarockSetup,
    random: Random,
    now: () -> Long,
) : CardMatch(context, seatedPlayers, random, now) {

    private val totals = IntArray(TAROCK_SEATS)
    private var roundNumber = 0
    private var dealer = random.nextInt(TAROCK_SEATS)
    private var round = TarockRound.deal(random, forehandOf(dealer), setup.rules)
    private var result: TarockResult? = null
    private val drops = CardDrops<TarockCard>(setup.hasMessyPile)

    /** Null while somebody has to move. */
    private var pause: TarockPhase? = null

    /** Since when everybody sees the talon of this round. */
    private var talonOpenedAt = 0L

    init {
        require(seats.size == TAROCK_SEATS) { "Wrong number of seats" }
    }

    private fun forehandOf(dealer: Int) = (dealer + 1) % TAROCK_SEATS

    override fun start() = startRound()

    // ── Input ──

    override fun onInput(userId: ObjectId, payload: JsonNode) {
        val seat = seatOf(userId) ?: return context.refuseSpectator(userId)
        val fields = FrameFields(payload)
        fun change(move: () -> TarockRound?) = move(seat, userId, fields, move, ::moved)
        when (fields.string("t")) {
            "back" -> comeBack(seat)
            "bid" -> fields.enum<TarockContract>("contract").let { change { round.bid(it) } }
            "pass" -> change { round.pass() }
            "call" -> cardIn(FrameFields(fields.obj("card"))).let { change { round.call(it) } }
            "half" -> fields.int("index").let { change { round.chooseHalf(it) } }
            "giveUp" -> change { round.giveUp() }
            "layAway" -> fields.objects("cards", TarockRound.TALON_CARDS).map(::cardIn).toSet().let { change { round.layAway(it) } }
            "announce" -> {
                val bonuses = fields.strings("bonuses", TarockBonus.entries.size).map(::bonusOf).toSet()
                val targets = fields.strings("doubles", TarockBonus.entries.size + 1).map { if (it == TarockFrame.GAME) null else bonusOf(it) }.toSet()
                change { round.announce(bonuses, round.possibleDoubles.filter { it.bonus in targets }.toSet().takeIf { found -> targets.all { target -> found.any { it.bonus == target } } } ?: return@change null) }
            }
            "play" -> cardIn(FrameFields(fields.obj("card"))).let { card ->
                move(seat, userId, fields, { round.play(card) }) { next ->
                    drops.add(card, fields.cardDrop())
                    moved(next)
                }
            }
            else -> refuse(ErrorCode.BAD_MESSAGE, "Unknown game frame")
        }
    }

    private fun bonusOf(name: String): TarockBonus = TarockBonus.entries.find { it.name == name } ?: refuse(ErrorCode.BAD_MESSAGE, "Unknown bonus")

    private fun cardIn(fields: FrameFields) = TarockCard(fields.enum<TarockSuit>("suit"), fields.int("rank"))

    // ── Computer ──

    /** Somebody who is only too slow or away bids and announces nothing. */
    override fun thinker(random: Random): () -> () -> Unit {
        val current = round
        val isBot = seats[current.currentSeat].userId == null
        return {
            val agent = TarockAgent(setup.botLevel.misjudged, random)
            val next = when {
                isBot -> agent.play(current)
                current.phase == TarockPhase.BIDDING -> if (current.canPass) current.pass() else current.bid(TarockContract.RUFER)
                current.phase == TarockPhase.ANNOUNCING -> current.announce(emptySet(), emptySet())
                else -> agent.play(current)
            };
            { moved(checkNotNull(next) { BROKE_RULES }) }
        }
    }

    // ── Rounds ──

    private fun startRound() {
        if (roundNumber > 0) {
            dealer = forehandOf(dealer)
            round = TarockRound.deal(random, forehandOf(dealer), setup.rules)
        }
        roundNumber++
        result = null
        drops.clear()
        enterMove()
    }

    private fun moved(next: TarockRound) {
        val hasFinishedTrick = next.tricks.size > round.tricks.size
        val isTalonOpened = next.phase == TarockPhase.CHOOSING_TALON
        val isTalonClosed = round.phase == TarockPhase.LAYING_AWAY && round.isTalonOpen
        round = next
        if (isTalonOpened) talonOpenedAt = now()
        val talonMillisLeft = if (isTalonClosed) talonOpenedAt + TALON_SHOWN_MS - now() else 0
        when {
            talonMillisLeft > 0 -> enter(TarockPhase.LAYING_AWAY, talonMillisLeft)
            hasFinishedTrick -> enter(TarockPhase.TRICK_DONE, TRICK_DONE_MS)
            next.isOver -> endRound()
            else -> enterMove()
        }
    }

    private fun enterMove() = enter(null, if (round.phase == TarockPhase.LAYING_AWAY) setup.moveMillis * LAY_AWAY_FACTOR else setup.moveMillis)

    private fun endRound() {
        val score = resultOf(round)
        result = score
        score.changes.forEachIndexed { seat, change -> totals[seat] += change }
        enter(TarockPhase.ROUND_DONE, ROUND_DONE_MS)
    }

    private fun enter(next: TarockPhase?, millis: Long) {
        pause = next
        beginStep(millis)
    }

    override fun endPause() = when {
        pause == TarockPhase.TRICK_DONE -> if (round.isOver) endRound() else enterMove()
        pause == TarockPhase.LAYING_AWAY -> enterMove()
        roundNumber < setup.rounds -> startRound()
        else -> finish()
    }

    private fun finish() {
        val winners = seats.filter { totals[it.index] == totals.max() }.mapNotNull { it.userId?.toHexString() }
        context.finish(TarockFrame.MatchEnd(winners, seats.map(::seatFrame), totals.toList(), roundNumber), winners)
    }

    // ── State ──

    override fun currentSeat(): CardSeat? = if (pause == null) seats[round.currentSeat] else null

    override fun earlyLeader(): CardSeat? = if (pause == TarockPhase.TRICK_DONE && !round.isOver) seats[round.currentSeat] else null

    override fun isLeadAfterPause(): Boolean = pause == null && round.phase == TarockPhase.PLAYING && round.table.isEmpty() && round.tricks.isNotEmpty()

    /** They change with every round. */
    override fun teamOf(seat: CardSeat): Int? = null

    override fun pointsOf(seat: CardSeat): Int = totals[seat.index]

    override fun handFrame(seat: CardSeat): TarockFrame.Hand {
        val own = round.takeIf { seat === (currentSeat() ?: earlyLeader()) }
        return TarockFrame.Hand(
            step = step,
            cards = round.hands[seat.index],
            isPartner = round.calledCard != null && round.partner == seat.index,
            playable = own?.playable.orEmpty(),
            bids = own?.possibleBids.orEmpty(),
            canPass = own?.canPass == true,
            callable = own?.callable.orEmpty(),
            canChooseHalf = own?.phase == TarockPhase.CHOOSING_TALON,
            canGiveUp = own?.canGiveUp == true,
            layAwayCount = own?.layAwayCount ?: 0,
            canLayAway = own?.canLayAway.orEmpty(),
            mustLayAway = own?.mustLayAway.orEmpty(),
            canAnnounce = own?.possibleBonuses.orEmpty(),
            canDouble = own?.possibleDoubles.orEmpty().map { TarockFrame.nameOf(it.bonus) }.distinct(),
        )
    }

    override fun stateFrame(): TarockFrame.State {
        val current = round
        val lastTrick = current.tricks.lastOrNull()
        // The finished trick stays on the table during the pause after it
        val (leader, cards) = if (current.table.isEmpty() && pause == TarockPhase.TRICK_DONE && lastTrick != null) lastTrick.leader to lastTrick.cards else current.leader to current.table
        val phase = pause ?: current.phase
        val isPicking = phase == TarockPhase.CHOOSING_TALON || phase == TarockPhase.LAYING_AWAY
        val isRoundDone = result != null
        val hasCalledCardShown = !current.isFourthKing || current.isPartnerKnown || current.isKnownToBeAlone || isRoundDone
        return TarockFrame.State(
            step = step,
            round = roundNumber,
            rounds = setup.rounds,
            phase = phase,
            phaseEndsAt = phaseEndsAt,
            seats = seats.map(::seatFrame),
            currentSeat = currentSeat()?.index,
            dealerSeat = dealer,
            forehandSeat = current.forehand,
            highestBid = current.highestBid,
            highestSeat = current.highestSeat,
            passedSeats = current.passed.sorted(),
            bids = current.bids,
            contract = current.contract,
            declarerSeat = current.declarer,
            partnerSeat = current.partner.takeIf { current.isPartnerKnown || isRoundDone },
            isAlone = current.isKnownToBeAlone,
            calledCard = current.calledCard.takeIf { hasCalledCardShown },
            isFourthKing = current.isFourthKing,
            talon = if ((isPicking && current.isTalonOpen) || isRoundDone) current.talon else emptyList(),
            chosenHalf = current.chosenHalf,
            laidAwayOpen = current.laidAwayOpen,
            announcements = current.announcements,
            doubles = current.doubles.map { (target, factor) -> TarockFrame.Double(TarockFrame.nameOf(target.bonus), target.seat, factor) },
            table = cards.mapIndexed { index, card -> TarockFrame.PlayedCard((leader + index) % TAROCK_SEATS, card, drops[card]?.x, drops[card]?.y) },
            lastTrick = lastTrick?.let { TarockFrame.LastTrick(it.winner) },
            talonCard = if (pause == TarockPhase.TRICK_DONE) lastTrick?.talonCard else current.talonCard.takeIf { pause == null && current.phase == TarockPhase.PLAYING },
            openHands = if (current.contract?.isOuvert == true && current.tricks.isNotEmpty()) current.hands.mapIndexed(TarockFrame::OpenHand) else emptyList(),
            result = result?.toFrame(),
            totals = totals.toList(),
        )
    }

    private fun seatFrame(seat: CardSeat) = TarockFrame.Seat(
        seat = seat.index,
        userId = seat.userId?.toHexString(),
        cardCount = round.hands[seat.index].size,
        tricks = round.tricksOf(seat.index),
        goneSince = seat.presence.goneSince,
        isAway = seat.isAway,
    )

    companion object {
        /** The result has more to read than in Jass. */
        const val ROUND_DONE_MS = 10_000L
        const val LAY_AWAY_FACTOR = 2

        /** At least, also when the declarer is faster. */
        const val TALON_SHOWN_MS = 8_000L
    }
}
