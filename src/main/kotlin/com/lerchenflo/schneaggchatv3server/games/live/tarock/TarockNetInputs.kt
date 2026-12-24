package com.lerchenflo.schneaggchatv3server.games.live.tarock

import com.lerchenflo.schneaggchatv3server.games.live.cards.CardNetShape
import com.lerchenflo.schneaggchatv3server.games.live.cards.CardPosition
import kotlin.math.ln

/** Every kind of decision has its own net. */
enum class TarockNetKind {
    BID, PREPARE, ANNOUNCE, PLAY, PLAY_COLOR, PLAY_NEGATIVE;

    companion object {
        fun of(round: TarockRound): TarockNetKind = when (round.phase) {
            TarockPhase.BIDDING -> BID
            TarockPhase.CALLING_KING, TarockPhase.CHOOSING_TALON, TarockPhase.LAYING_AWAY -> PREPARE
            TarockPhase.ANNOUNCING -> ANNOUNCE
            else -> when (checkNotNull(round.contract).kind) {
                TarockKind.POSITIVE -> PLAY
                TarockKind.COLOR -> PLAY_COLOR
                TarockKind.NEGATIVE -> PLAY_NEGATIVE
            }
        }
    }
}

/**
 * What a computer player sees and could do, as numbers for its trained nets. Only what its seat knows ([TarockSeatView]).
 * The nets were trained with exactly these numbers: after any change here they have to be trained again.
 */
object TarockNetInputs {
    private const val PLAIN_RANKS = KING
    private const val TAROCK_RANKS = 22

    // Each one for every card. "+ place": next, across, before
    private const val OWN = 0
    private const val THIS_MOVE = 1
    private const val CALLED = 2
    private const val WINS_TABLE = 3
    private const val TALON_TAKEN = 4
    private const val TALON_LEFT = 5
    private const val TALON_WITH_TRICK = 6
    private const val LAID_AWAY = 7
    private const val MAY_BE_GONE = 8
    private const val MAY_HOLD = 9
    private const val ONLY_THERE = 12
    private const val ON_TABLE = 15
    private const val LED_IT = 18
    private const val FOLLOWED = 21
    private const val PLAYED_IN_TRICK = 24
    private const val CARD_INPUTS = PLAYED_IN_TRICK + HAND_CARDS

    // Each one for the whole suit
    private const val LED = 0
    private const val IS_CALLED = 1
    private const val HAS_NONE = 2
    private const val OWN_COUNT = 5
    private const val MOST_COUNTED = 12
    private const val SUIT_FLAGS = OWN_COUNT + MOST_COUNTED + 1

    /** The Tarock have their own weights, the four suits share theirs. */
    private const val PLAIN_INPUTS = CARD_INPUTS * PLAIN_RANKS + SUIT_FLAGS
    private const val TAROCK_INPUTS = CARD_INPUTS * TAROCK_RANKS + SUIT_FLAGS

    /** The current seat itself, after the three places of the others. */
    private const val ME = TAROCK_SEATS - 1
    private const val TABLE_INPUTS = 208

    val shapes: List<CardNetShape> = TarockNetKind.entries.map {
        CardNetShape(suitInputs = PLAIN_INPUTS + TAROCK_INPUTS, roles = 4, tableInputs = TABLE_INPUTS, suitSize = 64, layers = listOf(128, 64))
    }

    /** One for each of [moves], which the current seat may do. */
    fun of(decision: TarockDecision, moves: List<TarockMove>): List<CardPosition> {
        val seen = Seen(decision)
        return moves.map(seen::with)
    }

    private fun input(card: TarockCard, what: Int): Int =
        if (card.isTarock) PLAIN_INPUTS + what * TAROCK_RANKS + card.rank - 1 else what * PLAIN_RANKS + card.rank - 1

    private fun flag(suit: TarockSuit, flag: Int): Int =
        if (suit == TarockSuit.TAROCK) PLAIN_INPUTS + CARD_INPUTS * TAROCK_RANKS + flag else CARD_INPUTS * PLAIN_RANKS + flag

    private class Seen(private val decision: TarockDecision) {
        private val round = decision.round
        private val view = TarockSeatView(round)
        private val me = view.seat
        private val kind = round.contract?.kind
        private val called = round.calledCard?.takeIf { view.knowsCalledCard }
        private val later = if (round.phase == TarockPhase.PLAYING) (1 until TAROCK_SEATS - round.table.size).map { (me + it) % TAROCK_SEATS } else emptyList()
        private val winning = if (round.table.isEmpty() || kind == null) null else winningIndex(round.table, kind)
        private val tablePoints = round.table.sumOf { it.thirds } + (round.talonCard?.thirds ?: 0)

        private fun place(seat: Int): Int = (seat - me).mod(TAROCK_SEATS).let { if (it == 0) ME else it - 1 }

        /** Everything that is the same for all moves, but for the count of the own cards. */
        private val base: List<List<Int>> = List(TarockSuit.entries.size) { mutableListOf<Int>() }.also { on ->
            fun mark(card: TarockCard, what: Int) {
                on[card.suit.ordinal] += input(card, what)
            }
            (view.hand - decision.away).forEach { mark(it, OWN) }
            called?.let { mark(it, CALLED) }
            (view.knownLaidAway + decision.away).forEach { mark(it, LAID_AWAY) }
            if (round.isTalonOpen) round.talon.forEachIndexed { half, cards -> cards.forEach { mark(it, if (half == round.chosenHalf) TALON_TAKEN else TALON_LEFT) } }
            round.talonCard?.let { mark(it, TALON_WITH_TRICK) }
            val others = round.hands.indices - me
            view.hidden.forEach { card ->
                val holders = others.filter { view.canHold(it, card) }
                holders.forEach { mark(card, MAY_HOLD + place(it)) }
                if (view.canBeGone(card)) mark(card, MAY_BE_GONE) else holders.singleOrNull()?.let { mark(card, ONLY_THERE + place(it)) }
            }
            round.table.forEachIndexed { index, card -> mark(card, ON_TABLE + place((round.leader + index) % TAROCK_SEATS)) }
            winning?.let { mark(round.table[it], WINS_TABLE) }
            round.tricks.forEachIndexed { number, trick ->
                trick.talonCard?.let { mark(it, PLAYED_IN_TRICK + number) }
                trick.cards.forEachIndexed { index, card ->
                    mark(card, PLAYED_IN_TRICK + number)
                    val place = place((trick.leader + index) % TAROCK_SEATS)
                    if (place != ME) mark(card, (if (index == 0) LED_IT else FOLLOWED) + place)
                }
            }
            round.table.firstOrNull()?.let { on[it.suit.ordinal] += flag(it.suit, LED) }
            TarockSuit.entries.forEach { suit -> others.filter { view.isMissing(it, suit) }.forEach { on[suit.ordinal] += flag(suit, HAS_NONE + place(it)) } }
        }

        private val counts = IntArray(TarockSuit.entries.size).also { counts -> (view.hand - decision.away).forEach { counts[it.suit.ordinal]++ } }

        private fun ownCount(suit: TarockSuit, count: Int) = flag(suit, OWN_COUNT + count.coerceAtMost(MOST_COUNTED))

        /** Suits no move changes are the same array in every position, so the net calculates them once. */
        private val usual: List<IntArray> = TarockSuit.entries.map { suit -> suitOf(suit, counts[suit.ordinal], emptyList()) }

        private fun suitOf(suit: TarockSuit, count: Int, more: List<Int>, without: Set<Int> = emptySet()): IntArray =
            (base[suit.ordinal].filterNot { it in without } + more + ownCount(suit, count) + listOfNotNull(flag(suit, IS_CALLED).takeIf { suit == called?.suit })).toIntArray()

        fun with(move: TarockMove): CardPosition {
            val suits = usual.toTypedArray()
            fun change(suit: TarockSuit, more: List<Int>, count: Int = counts[suit.ordinal], without: Set<Int> = emptySet()) {
                suits[suit.ordinal] = suitOf(suit, count, more, without)
            }
            var calledSuit = called?.suit
            when (move) {
                is TarockMove.Call -> {
                    calledSuit = move.card.suit
                    change(move.card.suit, listOf(input(move.card, CALLED), input(move.card, THIS_MOVE), flag(move.card.suit, IS_CALLED)))
                }
                is TarockMove.TakeHalf -> move.index?.let { index ->
                    round.talon[index].groupBy { it.suit }.forEach { (suit, cards) ->
                        change(suit, cards.flatMap { listOf(input(it, OWN), input(it, THIS_MOVE)) }, counts[suit.ordinal] + cards.size)
                    }
                }
                is TarockMove.LayAway -> move.card.let { change(it.suit, listOf(input(it, LAID_AWAY), input(it, THIS_MOVE)), counts[it.suit.ordinal] - 1, setOf(input(it, OWN))) }
                is TarockMove.Play -> change(move.card.suit, listOf(input(move.card, THIS_MOVE)))
                else -> {}
            }
            val moved = (move as? TarockMove.Play)?.card ?: (move as? TarockMove.LayAway)?.card
            val roles = intArrayOf(TarockSuit.TAROCK.ordinal, calledSuit?.ordinal ?: -1, round.table.firstOrNull()?.suit?.ordinal ?: -1, moved?.suit?.ordinal ?: -1)
            return CardPosition(suits, roles, common.copyOf().also { putMove(Row(it, commonSize), move) })
        }

        /** Fills a row of numbers from left to right. */
        private class Row(val numbers: FloatArray, var next: Int = 0) {
            fun put(value: Float) {
                numbers[next++] = value
            }

            fun put(value: Boolean) = put(if (value) 1f else 0f)

            /** One of [count] is on, none for null. */
            fun choice(index: Int?, count: Int) {
                index?.let { numbers[next + it] = 1f }
                next += count
            }
        }

        private var commonSize = 0
        private val common = FloatArray(TABLE_INPUTS).also { numbers ->
            val row = Row(numbers)
            row.putGame()
            row.putSeats()
            row.putSaid()
            row.putTrick()
            commonSize = row.next
        }

        private fun Row.putGame() {
            put(1f)
            choice((round.contract ?: round.highestBid)?.ordinal, TarockContract.entries.size)
            choice(round.highestSeat?.let(::place), TAROCK_SEATS)
            choice(place(round.forehand), TAROCK_SEATS)
            put(round.canPass)
            put(round.isFourthKing)
            put(round.calledCard != null)
            put(called != null && called in view.hand)
            put(round.isKnownToBeAlone)
            put(round.partner == me)
            put(round.contract?.talon == TalonUse.HALF)
            put(round.contract?.talon == TalonUse.WHOLE)
            choice(TarockPhase.entries.indexOf(round.phase).takeIf { it <= TarockPhase.PLAYING.ordinal }, TarockPhase.PLAYING.ordinal + 1)
            put((round.layAwayCount - decision.away.size).coerceAtLeast(0) / 6f)
        }

        /** The three others, then the own seat. */
        private fun Row.putSeats() = (0 until TAROCK_SEATS).forEach { place ->
            val seat = (me + place + 1) % TAROCK_SEATS
            put(seat in round.passed)
            put(round.isPartnerKnown && round.partner == seat)
            put(view.mayBePartner(seat))
            put(seat in round.outspoken)
            put(seat in round.spoken)
            put(round.phase == TarockPhase.PLAYING && seat == round.leader)
            put(round.phase == TarockPhase.PLAYING && (seat - round.leader).mod(TAROCK_SEATS) < round.table.size)
            val won = round.tricks.filter { it.winner == seat }
            put(won.size / 6f)
            put(won.isEmpty())
            put(won.size == 1)
            put(won.size == 2)
            put(won.sumOf { trick -> trick.allCards.sumOf { it.thirds } } / 100f)
            put(doubled(round.factorOf(DoubleTarget(null, seat))))
        }

        private fun Row.putSaid() {
            put(doubled(round.factorOf(DoubleTarget(null))))
            TarockBonus.entries.forEach { bonus ->
                choice(round.announcements.find { it.bonus == bonus }?.let { place(it.seat) }, TAROCK_SEATS)
                put(doubled(round.factorOf(DoubleTarget(bonus))))
            }
        }

        private fun Row.putTrick() {
            choice(round.tricks.size.takeIf { round.phase == TarockPhase.PLAYING }, HAND_CARDS)
            put(tablePoints / 30f)
            choice(winning?.let { place((round.leader + it) % TAROCK_SEATS) }, TAROCK_SEATS)
            val winner = winning?.let { (round.leader + it) % TAROCK_SEATS }
            put(winner != null && view.isKnownFriend(winner))
            put(winner != null && view.isKnownEnemy(winner))
            put(later.size / 3f)
            put(later.count(view::isKnownFriend) / 2f)
            put(later.count(view::isKnownEnemy) / 3f)
            put(view.hidden.count { it.isTarock } / 22f)
            put(view.hidden.count { card -> card.isTarock && (round.hands.indices - me).any { view.canHold(it, card) } } / 22f)
            put((view.hand - decision.away).sumOf { it.thirds } / 60f)
            put((view.knownLaidAway + decision.away).sumOf { it.thirds } / 30f)
        }

        private fun doubled(factor: Int): Float = (ln(factor.toDouble()) / ln(8.0)).toFloat()

        private fun putMove(row: Row, move: TarockMove) = row.run {
            choice((move as? TarockMove.Bid)?.contract?.ordinal, TarockContract.entries.size)
            put(move is TarockMove.Bid && move.contract == null)
            put(move is TarockMove.TakeHalf && move.index == null)
            // Everything the seat has in mind to say, with this move
            val bonuses = decision.bonuses + listOfNotNull((move as? TarockMove.Announce)?.bonus)
            val doubles = decision.doubles + listOfNotNull((move as? TarockMove.Double)?.target)
            TarockBonus.entries.forEach { bonus ->
                put(bonus in bonuses)
                put(doubles.any { it.bonus == bonus })
            }
            (0 until TAROCK_SEATS).forEach { place -> put(doubles.any { it.bonus == null && it.seat != null && place(it.seat) == place }) }
            put(DoubleTarget(null) in doubles)
            put(move == TarockMove.Good)
            val card = (move as? TarockMove.Play)?.card
            val takes = card != null && kind != null && winningIndex(round.table + card, kind) == round.table.size
            put(takes)
            put(card != null && takes && kind != null && view.hidden.none { danger -> winningIndex(round.table + card + danger, kind) == round.table.size + 1 && later.any { view.canHold(it, danger) } })
            put(if (card == null) 0f else card.points / 5f)
            put(if (takes) (tablePoints + checkNotNull(card).thirds) / 30f else 0f)
            put(card?.isTarock == true)
            check(next == TABLE_INPUTS) { "$next inputs" }
        }
    }
}
