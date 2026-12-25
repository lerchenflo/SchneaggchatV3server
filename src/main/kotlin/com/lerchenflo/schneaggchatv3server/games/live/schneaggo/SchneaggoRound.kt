package com.lerchenflo.schneaggchatv3server.games.live.schneaggo

import com.lerchenflo.schneaggchatv3server.games.live.cards.CardDrop

/** [penaltyCards] 0: nobody has to call out the last card. */
data class SchneaggoRules(val stacking: Boolean, val throwIn: Boolean, val penaltyCards: Int)

enum class SchneaggoMoveKind { PLAYED, THROWN_IN, DREW, PASSED, CAUGHT }

/** [drawnCount] cards went to [targetSeat], or to [seat] itself when it [SchneaggoMoveKind.DREW]. [dropX] and [dropY]: where [card] was dropped, see [CardDrop]. */
data class SchneaggoMove(
    val seat: Int,
    val kind: SchneaggoMoveKind,
    val card: SchneaggoCard? = null,
    val drawnCount: Int = 0,
    val targetSeat: Int? = null,
    val dropX: Double? = null,
    val dropY: Double? = null,
)

/**
 * The rules of one round, without clock and network. Every move answers whether it was allowed;
 * a refused one changes nothing. Seats count clockwise from 0.
 */
class SchneaggoRound(
    hands: List<List<SchneaggoCard>>,
    firstCard: SchneaggoCard,
    starter: Int,
    val rules: SchneaggoRules,
    private val nextCard: () -> SchneaggoCard,
) {
    private var ownHands = hands.map { it.toMutableList() }
    val hands: List<List<SchneaggoCard>> get() = ownHands
    private val seats = hands.indices
    val memory = SchneaggoMemory(hands.size)

    var currentSeat = starter
        private set
    var isClockwise = true
        private set
    var topCard = firstCard
        private set

    /** The color to play, picked by a player after a black card. */
    var color = checkNotNull(firstCard.color) { "The first card has no color" }
        private set
    var drawSum = 0
        private set
    var lastMove: SchneaggoMove? = null
        private set
    var winner: Int? = null
        private set

    /** Forgot to call out the last card, until anybody moves. */
    var catchableSeat: Int? = null
        private set
    private val called = HashSet<Int>()

    /** Drawn in this turn and may still be played. */
    private var drawnCard: SchneaggoCard? = null
    private var isThrowInOpen = false

    val canPass: Boolean get() = winner == null && drawnCard != null
    val canDraw: Boolean get() = winner == null && drawnCard == null

    fun hasCalled(seat: Int): Boolean = seat in called

    fun playable(seat: Int): List<SchneaggoCard> {
        if (winner != null || seat != currentSeat) return emptyList()
        return (drawnCard?.let(::listOf) ?: hands[seat]).filter(::fits)
    }

    fun throwable(seat: Int): List<SchneaggoCard> =
        if (winner == null && rules.throwIn && isThrowInOpen && !topCard.kind.isBlack) hands[seat].filter(topCard::looksLike) else emptyList()

    fun canCall(seat: Int): Boolean {
        if (winner != null || rules.penaltyCards == 0 || seat in called) return false
        return seat == catchableSeat || hands[seat].size == 2 && playable(seat).isNotEmpty()
    }

    private fun fits(card: SchneaggoCard): Boolean = when {
        drawSum > 0 -> rules.stacking && (card.kind == SchneaggoKind.DRAW_FOUR || card.kind == SchneaggoKind.DRAW_TWO && topCard.kind == SchneaggoKind.DRAW_TWO)
        else -> card.kind.isBlack || card.color == color || card.hasSameSign(topCard)
    }

    // ── Moves ──

    /** A black card needs the [wishedColor], a jump the [targetSeat]; other cards ignore them. */
    fun play(seat: Int, cardId: Int, wishedColor: SchneaggoColor? = null, targetSeat: Int? = null): Boolean {
        val card = playable(seat).find { it.id == cardId } ?: return false
        val nextColor = card.color ?: wishedColor ?: return false
        if (card.kind == SchneaggoKind.JUMP && (targetSeat == seat || targetSeat !in seats)) return false
        lay(seat, card, nextColor, targetSeat, SchneaggoMoveKind.PLAYED)
        return true
    }

    fun throwIn(seat: Int, cardId: Int): Boolean {
        val card = throwable(seat).find { it.id == cardId } ?: return false
        lay(seat, card, color, targetSeat = null, SchneaggoMoveKind.THROWN_IN)
        return true
    }

    /** One card, or the whole sum, which costs the turn. [mayPlayIt] false: the turn is over in any case. */
    fun draw(seat: Int, mayPlayIt: Boolean = true): Boolean {
        if (seat != currentSeat || !canDraw) return false
        val count = drawSum.coerceAtLeast(1)
        val isSum = drawSum > 0
        if (!isSum) memory.drewInsteadOf(seat, color)
        drawSum = 0
        giveCards(seat, count)
        drawnCard = hands[seat].last().takeIf { mayPlayIt && !isSum && fits(it) }
        if (drawnCard == null) currentSeat = seatAfter(seat)
        moved(SchneaggoMove(seat, SchneaggoMoveKind.DREW, drawnCount = count))
        return true
    }

    fun pass(seat: Int): Boolean {
        if (seat != currentSeat || !canPass) return false
        drawnCard = null
        currentSeat = seatAfter(seat)
        moved(SchneaggoMove(seat, SchneaggoMoveKind.PASSED))
        return true
    }

    fun call(seat: Int): Boolean {
        if (!canCall(seat)) return false
        called += seat
        if (catchableSeat == seat) catchableSeat = null
        return true
    }

    fun catch(seat: Int, target: Int): Boolean {
        if (winner != null || target != catchableSeat || seat == target) return false
        catchableSeat = null
        giveCards(target, rules.penaltyCards)
        lastMove = SchneaggoMove(seat, SchneaggoMoveKind.CAUGHT, drawnCount = rules.penaltyCards, targetSeat = target)
        return true
    }

    fun pointsOfWinner(): Int = hands.sumOf { hand -> hand.sumOf { it.points } }

    // ── Effects ──

    private fun lay(seat: Int, card: SchneaggoCard, nextColor: SchneaggoColor, targetSeat: Int?, kind: SchneaggoMoveKind) {
        ownHands[seat].remove(card)
        val isLastCard = hands[seat].isEmpty()
        topCard = card
        color = nextColor
        drawnCard = null
        memory.played(seat, card, nextColor)
        if (card.kind == SchneaggoKind.REVERSE) isClockwise = !isClockwise
        val next = seatAfter(seat)
        var move = SchneaggoMove(seat, kind, card)
        currentSeat = next
        when (card.kind) {
            SchneaggoKind.NUMBER, SchneaggoKind.WISH -> Unit
            SchneaggoKind.SKIP -> currentSeat = seatAfter(next)
            SchneaggoKind.REVERSE -> if (seats.count() == 2) currentSeat = seat
            SchneaggoKind.DRAW_TWO -> drawSum += 2
            SchneaggoKind.DRAW_FOUR -> drawSum += 4
            SchneaggoKind.ALL_DRAW -> seats.filter { it != seat }.forEach { giveCards(it, 1) }
            SchneaggoKind.PASS_ON -> if (!isLastCard) passHandsOn()
            SchneaggoKind.JUMP -> {
                currentSeat = checkNotNull(targetSeat)
                move = move.copy(targetSeat = targetSeat)
            }
            SchneaggoKind.HUNT -> {
                move = move.copy(drawnCount = hunt(next), targetSeat = next)
                currentSeat = seatAfter(next)
            }
        }
        if (isLastCard) {
            winner = seat
            if (drawSum > 0) {
                giveCards(next, drawSum)
                move = move.copy(drawnCount = drawSum, targetSeat = next)
                drawSum = 0
            }
        }
        moved(move)
        if (hands[seat].size == 1 && card.kind != SchneaggoKind.PASS_ON && rules.penaltyCards > 0 && seat !in called) catchableSeat = seat
    }

    private fun moved(move: SchneaggoMove) {
        lastMove = move
        catchableSeat = null
        isThrowInOpen = move.card != null
        called.removeAll { hands[it].size != 1 }
    }

    private fun giveCards(seat: Int, count: Int) {
        repeat(count) { ownHands[seat] += nextCard() }
        if (count > 1) memory.gotSeveralCards(seat)
    }

    private fun hunt(seat: Int): Int {
        var count = 0
        do {
            giveCards(seat, 1)
            count++
        } while (count < MOST_HUNTED_CARDS && hands[seat].last().color != color)
        if (count > 1) memory.gotSeveralCards(seat)
        return count
    }

    /** Clockwise, whatever the direction is. Nobody has to call out for a hand they were given. */
    private fun passHandsOn() {
        memory.passedOn(hands)
        ownHands = seats.map { ownHands[(it + seats.count() - 1) % seats.count()] }
        called.clear()
    }

    private fun seatAfter(seat: Int): Int = (seat + if (isClockwise) 1 else seats.count() - 1) % seats.count()

    companion object {
        const val START_CARDS = 7
        const val MOST_HUNTED_CARDS = 10

        fun deal(seatCount: Int, starter: Int, rules: SchneaggoRules, supply: SchneaggoSupply) = SchneaggoRound(
            hands = List(seatCount) { List(START_CARDS) { supply.next() } },
            firstCard = supply.nextNumber(),
            starter = starter,
            rules = rules,
            nextCard = supply::next,
        )
    }
}
