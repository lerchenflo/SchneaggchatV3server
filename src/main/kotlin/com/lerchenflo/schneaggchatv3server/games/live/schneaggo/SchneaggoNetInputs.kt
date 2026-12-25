package com.lerchenflo.schneaggchatv3server.games.live.schneaggo

import com.lerchenflo.schneaggchatv3server.games.live.cards.CardNetShape
import com.lerchenflo.schneaggchatv3server.games.live.cards.CardPosition

/** What a player may know about a move, for the net. Everything as it is after the move. */
object SchneaggoNetInputs {
    // For each color, and for the black cards as a fifth one
    private const val HAND = 0
    private const val BLACK_HAND = HAND + 2 * 13
    private const val COUNT = BLACK_HAND + 2 * 6
    private const val TOP = COUNT + 6
    private const val BLACK_TOP = TOP + 13
    private const val IS_BLACK = BLACK_TOP + 6
    private const val OTHERS = IS_BLACK + 1
    private const val PER_OTHER = 5
    private const val WATCHED = 4
    private const val TABLE = 109

    /** Roles: the color that counts after the move, and before it. */
    val shape = CardNetShape(suitInputs = OTHERS + WATCHED * PER_OTHER, roles = 2, tableInputs = TABLE, suitSize = 64, layers = listOf(128, 64))

    /** For the current seat of the [round]. */
    fun of(round: SchneaggoRound, withSchneaggCards: Boolean, moves: List<SchneaggoDecision>): List<CardPosition> {
        var last: CardPosition? = null
        return moves.map { move -> look(Outlook(round, withSchneaggCards, move), last?.suits).also { last = it } }
    }

    /** The table after the [move], as far as its player can tell. */
    private class Outlook(val round: SchneaggoRound, val withSchneaggCards: Boolean, val move: SchneaggoDecision) {
        val seat = round.currentSeat
        val seatCount = round.hands.size
        val card = (move as? SchneaggoDecision.Play)?.card
        private val passesOn = card?.kind == SchneaggoKind.PASS_ON && round.hands[seat].size > 1
        val isClockwise = round.isClockwise != (card?.kind == SchneaggoKind.REVERSE)
        val top = card ?: round.topCard
        val color = (move as? SchneaggoDecision.Play)?.color ?: round.color
        private val rest = round.hands[seat].filter { it.id != card?.id }
        val next: Int
        val drawSum: Int
        val sizes = IntArray(seatCount) { if (handOf(it) == seat) rest.size else round.hands[handOf(it)].size }

        init {
            val following = after(seat)
            var sum = round.drawSum
            var mover = following
            when (card?.kind) {
                SchneaggoKind.SKIP -> mover = after(following)
                SchneaggoKind.REVERSE -> if (seatCount == 2) mover = seat
                SchneaggoKind.DRAW_TWO -> sum += 2
                SchneaggoKind.DRAW_FOUR -> sum += 4
                SchneaggoKind.ALL_DRAW -> sizes.indices.forEach { if (it != seat) sizes[it]++ }
                SchneaggoKind.JUMP -> mover = checkNotNull((move as SchneaggoDecision.Play).targetSeat)
                SchneaggoKind.HUNT -> {
                    sizes[following] += USUALLY_HUNTED
                    mover = after(following)
                }
                else -> Unit
            }
            if (move == SchneaggoDecision.Draw) {
                sizes[seat] += sum.coerceAtLeast(1)
                sum = 0
            }
            next = mover
            drawSum = sum
        }

        fun after(from: Int) = (from + if (isClockwise) 1 else seatCount - 1) % seatCount
        fun before(from: Int) = (from + if (isClockwise) seatCount - 1 else 1) % seatCount

        /** Who has the hand now that [owner] will have. */
        fun handOf(owner: Int) = if (passesOn) (owner + seatCount - 1) % seatCount else owner

        /** The cards of [owner] the player knows about. */
        fun known(owner: Int): List<SchneaggoCard> = handOf(owner).let { hand -> if (hand == seat) rest else round.hands[hand].filter { round.memory.knows(seat, it) } }

        fun fits(card: SchneaggoCard) = when {
            drawSum > 0 -> round.rules.stacking && (card.kind == SchneaggoKind.DRAW_FOUR || card.kind == SchneaggoKind.DRAW_TWO && top.kind == SchneaggoKind.DRAW_TWO)
            else -> card.kind.isBlack || card.color == color || card.hasSameSign(top)
        }
    }

    private fun look(outlook: Outlook, lastSuits: Array<IntArray>?): CardPosition = with(outlook) {
        val mine = known(seat)
        val watched = listOf(next, after(next), after(after(next)), before(seat))
        val theirs = watched.map { if (it == seat) emptyList() else known(it) }
        val suits = Array(SchneaggoColor.entries.size + 1) { index ->
            val suit = SchneaggoColor.entries.getOrNull(index)
            val on = ArrayList<Int>()
            val own = mine.filter { it.color == suit }
            own.groupingBy { it.sign }.eachCount().forEach { (sign, count) ->
                val first = (if (suit == null) BLACK_HAND else HAND) + 2 * sign
                on += first
                if (count > 1) on += first + 1
            }
            repeat(minOf(own.size, 6)) { on += COUNT + it }
            if (top.color == suit) on += (if (suit == null) BLACK_TOP else TOP) + top.sign
            if (suit == null) on += IS_BLACK
            watched.forEachIndexed { place, other ->
                if (other == seat) return@forEachIndexed
                val first = OTHERS + place * PER_OTHER
                if (suit != null && suit in round.memory.missing(handOf(other))) on += first
                if (suit != null && suit == round.memory.wished(handOf(other))) on += first + 1
                repeat(minOf(theirs[place].count { it.color == suit }, 3)) { on += first + 2 + it }
            }
            on.toIntArray().let { new -> lastSuits?.get(index)?.takeIf(new::contentEquals) ?: new }
        }
        CardPosition(suits, intArrayOf(color.ordinal, round.color.ordinal), tableOf(this, mine, watched, theirs))
    }

    private fun tableOf(outlook: Outlook, mine: List<SchneaggoCard>, watched: List<Int>, theirs: List<List<SchneaggoCard>>): FloatArray = with(outlook) {
        val inputs = Inputs()
        watched.forEachIndexed { place, other ->
            inputs.flag(other == seat)
            inputs.steps(sizes[other], 1..10)
            inputs.number(sizes[other] / 20f)
            inputs.number(theirs[place].size / sizes[other].coerceAtLeast(1).toFloat())
            inputs.flag(theirs[place].any(::fits))
        }
        inputs.steps(sizes[seat], 1..10)
        inputs.number(sizes[seat] / 20f)
        inputs.number(mine.sumOf { it.points } / 100f)
        inputs.steps(mine.count(::fits), 1..4)
        val others = sizes.filterIndexed { index, _ -> index != seat }
        inputs.steps(others.min(), 2..6)
        inputs.number(others.average().toFloat() / 10)
        listOf(3, 4, 5, 7, 9).forEach { inputs.flag(seatCount >= it) }
        inputs.number(1f / seatCount)
        inputs.steps(drawSum / 2, 1..5)
        inputs.number(drawSum / 20f)
        inputs.flag(round.rules.stacking)
        inputs.flag(round.rules.throwIn)
        inputs.flag(withSchneaggCards)
        inputs.number(round.rules.penaltyCards / 5f)
        SchneaggoKind.entries.forEach { inputs.flag(card?.kind == it) }
        inputs.flag(move == SchneaggoDecision.Draw)
        inputs.flag(move == SchneaggoDecision.Pass)
        inputs.flag(round.canPass)
        inputs.flag(sizes[seat] == 0)
        inputs.flag(isClockwise)
        inputs.all()
    }

    private class Inputs {
        private val values = FloatArray(TABLE)
        private var count = 0

        fun number(value: Float) { values[count++] = value }
        fun flag(isOn: Boolean) = number(if (isOn) 1f else 0f)
        fun steps(value: Int, steps: IntRange) = steps.forEach { flag(value >= it) }
        fun all(): FloatArray = values.also { check(count == TABLE) { "$count inputs" } }
    }

    private val SchneaggoCard.sign: Int get() = number ?: if (kind.isBlack) kind.ordinal - SchneaggoKind.WISH.ordinal else 10 + kind.ordinal - SchneaggoKind.SKIP.ordinal

    /** Until the right color comes. */
    private const val USUALLY_HUNTED = 4
}
