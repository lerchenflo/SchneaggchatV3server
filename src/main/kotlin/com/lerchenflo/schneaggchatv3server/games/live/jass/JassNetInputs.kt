package com.lerchenflo.schneaggchatv3server.games.live.jass

import com.lerchenflo.schneaggchatv3server.games.live.cards.CardNetShape
import com.lerchenflo.schneaggchatv3server.games.live.cards.CardPosition

/**
 * What a computer player sees and could do, as numbers for its trained net. Only what its seat knows ([JassSeatView]).
 * The net was trained with exactly these numbers: after any change here it has to be trained again.
 */
object JassNetInputs {
    private const val RANKS = 9
    private val TRUMP_STRENGTH = listOf(Rank.SIX, Rank.SEVEN, Rank.EIGHT, Rank.TEN, Rank.OBER, Rank.KOENIG, Rank.SAU, Rank.NINE, Rank.UNTER)
        .let { order -> IntArray(RANKS) { order.indexOf(Rank.entries[it]) } }

    /** Trump, high cards win, low cards win: every kind of suit has its own weights, always sorted from weak to strong. */
    private const val SUIT_KINDS = 3

    // Each one for every rank
    private const val OWN = 0
    private const val PARTNER_MAY_HOLD = 1
    private const val NEXT_OPPONENT_MAY_HOLD = 2
    private const val OPPONENT_MAY_HOLD = 3
    private const val ON_TABLE_PARTNER = 4
    private const val ON_TABLE_OPPONENT = 5
    private const val WINS_TABLE = 6
    private const val THIS_MOVE = 7
    private const val PARTNER_LED_IT = 8
    private const val PARTNER_FOLLOWED = 9
    private const val OPPONENT_LED_IT = 10
    private const val OPPONENT_FOLLOWED = 11

    // For each of the others by where they sit: next, across, across, before
    private const val SEAT_MAY_HOLD = 12
    private const val SEAT_LED_IT = 16
    private const val SEAT_FOLLOWED = 20
    private const val SEAT_ON_TABLE = 24

    // For each trick
    private const val PLAYED_IN_TRICK = 28
    private const val RANK_INPUTS = 40

    // Each one for the whole suit
    private const val LED = 0
    private const val TRUMP_GAME = 1
    private const val OTHER_WAY_NEXT = 2
    private const val PARTNER_OPENED_LOW = 3
    private const val PARTNER_OPENED_HIGH = 4
    private const val OPPONENT_OPENED_LOW = 5
    private const val OPPONENT_OPENED_HIGH = 6
    private const val PARTNER_THREW_AWAY = 7
    private const val OPPONENT_THREW_AWAY = 8
    private const val PARTNER_HAS_NONE = 9
    private const val OPPONENT_HAS_NONE = 10
    private const val SEAT_HAS_NONE = 11
    private const val SEAT_THREW_AWAY = 15
    private const val SEAT_SHOWED_WEIS = 19
    private const val SUIT_FLAGS = 23
    private const val PLAY_INPUTS = RANK_INPUTS * RANKS + SUIT_FLAGS
    private const val PLAY_TABLE = 53

    /** For naming the trump and for playing a card. */
    val shapes = listOf(
        CardNetShape(suitInputs = SUIT_KINDS * RANKS + SUIT_KINDS + JassCall.entries.size, roles = 1, tableInputs = 9, suitSize = 64, layers = listOf(128, 64)),
        CardNetShape(suitInputs = SUIT_KINDS * PLAY_INPUTS, roles = 3, tableInputs = PLAY_TABLE, suitSize = 192, layers = listOf(384, 128, 64)),
    )

    /** 0: next, 3: before, 1 and 2: across. */
    private fun place(me: Int, seat: Int, seats: Int): Int = ((seat - me).mod(seats) - 1).let { if (it == seats - 2) 3 else it }

    private fun suitKind(call: JassCall, suit: Suit, trick: Int) = if (suit == call.trump) 0 else if (call.isLowTrick(trick)) 2 else 1

    private fun strength(kind: Int, rank: Rank) = when (kind) {
        0 -> TRUMP_STRENGTH[rank.ordinal]
        1 -> rank.ordinal
        else -> RANKS - 1 - rank.ordinal
    }

    /** Who has more of it takes the trick. */
    private fun power(card: JassCard, ledSuit: Suit, kinds: IntArray): Int {
        val kind = kinds[card.suit.ordinal]
        return if (kind == 0) 100 + strength(0, card.rank) else if (card.suit == ledSuit) strength(kind, card.rank) else -1
    }

    /** The hand with [call] in mind, null: push. */
    fun ofCall(round: JassRound, call: JassCall?): CardPosition {
        val hand = round.hands[round.currentSeat]
        val suits = Array(Suit.entries.size) { index ->
            val suit = Suit.entries[index]
            val kind = if (call == null) 1 else suitKind(call, suit, 0)
            val own = hand.filter { it.suit == suit }.map { kind * RANKS + strength(kind, it.rank) }
            (own + (SUIT_KINDS * RANKS + kind) + listOfNotNull(call).map { SUIT_KINDS * RANKS + SUIT_KINDS + if (it.trump != null) 0 else it.ordinal }).toIntArray()
        }
        val table = FloatArray(9)
        if (call == null) table[0] = 1f else table[1 + (call.ordinal - 3).coerceAtLeast(0)] = 1f
        table[6] = if (round.isPushed) 1f else 0f
        table[7] = if (round.mayPush) 1f else 0f
        table[8] = 1f
        return CardPosition(suits, intArrayOf(call?.trump?.ordinal ?: -1), table)
    }

    /** One for each of [cards], which the current seat may play. */
    fun ofCards(round: JassRound, cards: List<JassCard>): List<CardPosition> {
        val call = checkNotNull(round.call)
        val view = JassSeatView(round)
        val me = view.seat
        val trick = round.tricks.size
        val seats = round.hands.size
        val partners = (0 until seats).filter { it != me && it !in view.opponents }
        val coming = (1 until seats - round.table.size).map { (me + it) % seats }
        val nextOpponents = coming.filter { it in view.opponents }
        val kinds = IntArray(4) { suitKind(call, Suit.entries[it], trick) }
        val on = Array(4) { ArrayList<Int>(80) }
        val others = (0 until seats).filter { it != me }
        fun flag(suit: Suit, flag: Int) {
            val input = kinds[suit.ordinal] * PLAY_INPUTS + RANK_INPUTS * RANKS + flag
            if (input !in on[suit.ordinal]) on[suit.ordinal] += input
        }
        fun input(card: JassCard, what: Int) = kinds[card.suit.ordinal].let { it * PLAY_INPUTS + what * RANKS + strength(it, card.rank) }
        fun mark(card: JassCard, what: Int) {
            on[card.suit.ordinal] += input(card, what)
        }

        val dangers = ArrayList<JassCard>()
        view.hand.forEach { mark(it, OWN) }
        view.unseen.forEach { card ->
            others.forEach { if (view.canHold(it, card)) mark(card, SEAT_MAY_HOLD + place(me, it, seats)) }
            if (partners.any { view.canHold(it, card) }) mark(card, PARTNER_MAY_HOLD)
            if (view.opponents.any { view.canHold(it, card) }) mark(card, OPPONENT_MAY_HOLD)
            if (nextOpponents.any { view.canHold(it, card) }) {
                mark(card, NEXT_OPPONENT_MAY_HOLD)
                dangers += card
            }
        }
        round.table.forEachIndexed { index, card ->
            val seat = (round.leader + index) % seats
            mark(card, if (seat in view.opponents) ON_TABLE_OPPONENT else ON_TABLE_PARTNER)
            mark(card, SEAT_ON_TABLE + place(me, seat, seats))
        }
        val winning = if (round.table.isEmpty()) -1 else call.winningIndex(round.table, trick)
        if (winning >= 0) mark(round.table[winning], WINS_TABLE)
        round.table.firstOrNull()?.let { flag(it.suit, LED) }
        Suit.entries.forEach { suit ->
            if (call.trump != null) flag(suit, TRUMP_GAME)
            if (call.isLowTrick(trick) != call.isLowTrick(trick + 1)) flag(suit, OTHER_WAY_NEXT)
            others.forEach { if (view.isMissing(it, suit)) flag(suit, SEAT_HAS_NONE + place(me, it, seats)) }
            if (partners.any { view.isMissing(it, suit) }) flag(suit, PARTNER_HAS_NONE)
            if (view.opponents.any { view.isMissing(it, suit) }) flag(suit, OPPONENT_HAS_NONE)
        }
        round.tricks.forEachIndexed { number, past ->
            past.cards.forEachIndexed { index, card ->
                val seat = (past.leader + index) % seats
                mark(card, PLAYED_IN_TRICK + number)
                if (seat == me) return@forEachIndexed
                val place = place(me, seat, seats)
                mark(card, (if (index == 0) SEAT_LED_IT else SEAT_FOLLOWED) + place)
                if (index > 0 && card.suit != past.cards.first().suit && !call.isTrump(card)) flag(card.suit, SEAT_THREW_AWAY + place)
                val isPartner = seat !in view.opponents
                mark(card, if (index == 0) (if (isPartner) PARTNER_LED_IT else OPPONENT_LED_IT) else if (isPartner) PARTNER_FOLLOWED else OPPONENT_FOLLOWED)
                if (index == 0) {
                    val isHigh = strength(suitKind(call, card.suit, number), card.rank) >= RANKS - 3
                    flag(card.suit, if (isPartner) (if (isHigh) PARTNER_OPENED_HIGH else PARTNER_OPENED_LOW) else if (isHigh) OPPONENT_OPENED_HIGH else OPPONENT_OPENED_LOW)
                } else if (card.suit != past.cards.first().suit && !call.isTrump(card)) {
                    flag(card.suit, if (isPartner) PARTNER_THREW_AWAY else OPPONENT_THREW_AWAY)
                }
            }
        }
        // Everybody hears of a Weis; its cards only count here once its team has won and shown them
        round.announced.filter { it.seat != me && round.weisTeam != null && round.teams[it.seat] == round.weisTeam }
            .forEach { said -> said.weis.flatMap { it.cards }.forEach { flag(it.suit, SEAT_SHOWED_WEIS + place(me, said.seat, seats)) } }
        val base = Array(4) { on[it].toIntArray() }
        val table = tableOf(round, call, view, winning, nextOpponents.size)
        val led = round.table.firstOrNull()?.suit?.ordinal ?: -1
        val onTable = round.table.sumOf(call::pointsOf)
        return cards.map { card ->
            val suits = base.copyOf().also { it[card.suit.ordinal] = base[card.suit.ordinal] + input(card, THIS_MOVE) }
            val ledSuit = (round.table.firstOrNull() ?: card).suit
            val power = power(card, ledSuit, kinds)
            val takes = round.table.none { power(it, ledSuit, kinds) > power }
            val isSafe = takes && dangers.none { power(it, ledSuit, kinds) > power }
            val own = table.copyOf()
            own[PLAY_TABLE - 5] = if (takes) 1f else 0f
            own[PLAY_TABLE - 4] = if (isSafe) 1f else 0f
            own[PLAY_TABLE - 3] = call.pointsOf(card) / 20f
            own[PLAY_TABLE - 2] = if (call.isTrump(card)) 1f else 0f
            own[PLAY_TABLE - 1] = if (takes) (onTable + call.pointsOf(card)) / 30f else 0f
            CardPosition(suits, intArrayOf(call.trump?.ordinal ?: -1, card.suit.ordinal, led), own)
        }
    }

    private fun tableOf(round: JassRound, call: JassCall, view: JassSeatView, winning: Int, nextOpponents: Int) = FloatArray(PLAY_TABLE).also { table ->
        val seats = round.hands.size
        val ownTeam = round.teams[view.seat]
        var next = 0
        fun put(value: Float) {
            table[next++] = value
        }
        fun put(value: Boolean) = put(if (value) 1f else 0f)
        put(1f)
        put(view.hand.size / 9f)
        put(view.hand.size == 1)
        put(view.hand.size == 2)
        put(round.table.sumOf(call::pointsOf) / 30f)
        put(winning >= 0 && round.teams[(round.leader + winning) % seats] == ownTeam)
        put(round.table.isEmpty())
        put(round.table.size == seats - 1)
        put(nextOpponents / 2f)
        put(seats == 3)
        put(seats == 5)
        put(round.teams.count { it == ownTeam } == 1)
        put(call.trump != null)
        put(call == JassCall.BOCK)
        put(call == JassCall.GEISS)
        put(call.trump == null && call != JassCall.BOCK && call != JassCall.GEISS)
        put(call.isLowTrick(round.tricks.size))
        val caller = if (seats != 4 && round.laidAway.isEmpty()) null else if (round.isPushed) partnerOf(round.starter) else round.starter
        put(caller == view.seat)
        put(caller != null && caller != view.seat && round.teams[caller] == ownTeam)
        put(caller != null && round.teams[caller] != ownTeam)
        put(round.isPushed)
        // A Matsch is still possible
        put(round.tricks.all { round.teams[it.winner] == ownTeam })
        put(round.tricks.none { round.teams[it.winner] == ownTeam })
        put(view.unseen.count(call::isTrump) / 9f)
        put(view.unseen.any { card -> call.isTrump(card) && view.opponents.any { view.canHold(it, card) } })
        put(view.unseen.sumOf(call::pointsOf) / 150f)
        // Who sits where: partner, already played, still to come, tricks won
        (0 until 4).forEach { place ->
            val seat = (0 until seats).find { it != view.seat && place(view.seat, it, seats) == place }
            put(seat != null)
            put(seat != null && round.teams[seat] == ownTeam)
            put(seat != null && (seat - round.leader).mod(seats) < round.table.size)
            put(seat == null || seat == winning.takeIf { it >= 0 }?.let { (round.leader + it) % seats })
            put(if (seat == null) 0f else round.tricks.count { it.winner == seat } / 9f)
        }
        put(round.tricks.count { round.teams[it.winner] == ownTeam } / 9f)
        put(if (caller == null) 0f else 1f)
        check(next == PLAY_TABLE - 5) { "$next inputs" }
    }
}
