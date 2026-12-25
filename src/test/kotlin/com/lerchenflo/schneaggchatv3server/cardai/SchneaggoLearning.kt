package com.lerchenflo.schneaggchatv3server.cardai

import com.lerchenflo.schneaggchatv3server.games.live.cards.CardNet
import com.lerchenflo.schneaggchatv3server.games.live.cards.CardNetShape
import com.lerchenflo.schneaggchatv3server.games.live.cards.CardPosition
import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.SchneaggoBot
import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.SchneaggoCard
import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.SchneaggoColor
import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.SchneaggoDecision
import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.SchneaggoKind
import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.SchneaggoMatch
import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.SchneaggoRound
import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.SchneaggoRules
import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.SchneaggoSupply
import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.points
import kotlin.random.Random

/** One round with what everybody could remember about it. Calling, catching and throwing in happen by chance after a move, like in a match. */
class SchneaggoTable(val seatCount: Int, val rules: SchneaggoRules, val withSchneaggCards: Boolean, private val random: Random) {
    val round = SchneaggoRound.deal(seatCount, starter = random.nextInt(seatCount), rules, SchneaggoSupply(random, withSchneaggCards))
    var moveCount = 0
        private set

    /** For every seat the ids of the cards it gave away with its hand, so it knows who holds them. */
    private val given = List(seatCount) { HashSet<Int>() }

    /** For every hand the colors its player didn't play when they were asked for. */
    private var missing = List(seatCount) { mutableSetOf<SchneaggoColor>() }
    private var wished = arrayOfNulls<SchneaggoColor>(seatCount)

    /** Beginners could go on forever. */
    val isOver: Boolean get() = round.winner != null || moveCount >= seatCount * MOST_MOVES

    fun knows(seat: Int, card: SchneaggoCard) = card.id in given[seat]
    fun missing(hand: Int): Set<SchneaggoColor> = missing[hand]
    fun wished(hand: Int): SchneaggoColor? = wished[hand]

    fun play(decision: SchneaggoDecision) {
        moveCount++
        val seat = round.currentSeat
        val sizes = round.hands.map { it.size }
        val isAllowed = when (decision) {
            is SchneaggoDecision.Play -> {
                val passesOn = decision.card.kind == SchneaggoKind.PASS_ON && sizes[seat] > 1
                if (passesOn) round.hands.forEachIndexed { index, hand -> given[index] += hand.map { it.id } }
                remember(seat, decision, passesOn)
                round.play(seat, decision.card.id, decision.color, decision.targetSeat)
            }
            SchneaggoDecision.Draw -> {
                if (round.drawSum == 0) missing[seat] += round.color
                round.draw(seat)
            }
            SchneaggoDecision.Pass -> round.pass(seat)
        }
        check(isAllowed) { "$decision is not allowed" }
        round.hands.forEachIndexed { index, hand -> if (hand.size > sizes[index] + 1) missing[index].clear() }
        interject()
    }

    private fun remember(seat: Int, played: SchneaggoDecision.Play, passesOn: Boolean) {
        val color = played.card.color
        if (color != null) missing[seat] -= color else wished[seat] = played.color
        if (!passesOn) return
        missing = missing.indices.map { missing[(it + seatCount - 1) % seatCount] }
        // The wish was for the hand that is gone now
        wished = arrayOfNulls(seatCount)
    }

    private fun interject() {
        while (true) {
            val forgetful = round.catchableSeat
            if (forgetful != null && random.nextDouble() < CAUGHT) round.catch((forgetful + 1) % seatCount, forgetful)
            if (!rules.throwIn) return
            val seat = round.hands.indices.filter { round.throwable(it).isNotEmpty() && random.nextDouble() < SchneaggoMatch.THROWS_IN }.randomOrNull(random) ?: return
            check(round.throwIn(seat, round.throwable(seat).first().id))
        }
    }

    private companion object {
        const val MOST_MOVES = 150

        /** Forgets to call and is caught. */
        const val CAUGHT = (1 - SchneaggoMatch.CALLS) * SchneaggoMatch.SOMEBODY_CATCHES
    }
}

/** Whose turn it is. The [table] goes on, so only [seat] still holds after the next move. */
class SchneaggoTurn(val table: SchneaggoTable) {
    val seat = table.round.currentSeat

    /** Cards that look alike only once. Drawing is allowed with a fitting card too. */
    val moves: List<SchneaggoDecision> by lazy {
        val round = table.round
        round.playable(seat).distinctBy { it.copy(id = 0) }.flatMap(::waysToPlay) + if (round.canPass) SchneaggoDecision.Pass else SchneaggoDecision.Draw
    }

    private fun waysToPlay(card: SchneaggoCard): List<SchneaggoDecision> {
        val targets = if (card.kind == SchneaggoKind.JUMP) table.round.hands.indices - seat else listOf(null)
        return (card.color?.let(::listOf) ?: SchneaggoColor.entries).flatMap { color -> targets.map { SchneaggoDecision.Play(card, color, it) } }
    }
}

/** Schneaggo for the training. The trainer must not go back to an earlier moment here (its "triesPerRound" has to be 0). */
object SchneaggoLearning : LearnableGame<SchneaggoTurn, SchneaggoDecision> {
    override val shapes = listOf(SchneaggoNetInputs.shape)
    override val bigKinds = setOf(0)
    override val mostSeats = 10

    /** Many moves in a round, and one bad one disturbs what all others can learn. */
    override fun curiosity(kind: Int) = 0.5

    /** Mostly few players, all rules mixed. */
    override fun deal(random: Random): SchneaggoTurn =
        deal(random, seatCount = if (random.nextInt(4) == 0) random.nextInt(5, mostSeats + 1) else random.nextInt(2, 5))

    fun deal(random: Random, seatCount: Int) = SchneaggoTurn(
        SchneaggoTable(
            seatCount,
            SchneaggoRules(stacking = random.nextInt(3) != 0, throwIn = random.nextInt(3) == 0, penaltyCards = if (random.nextBoolean()) 2 else random.nextInt(0, 11)),
            withSchneaggCards = random.nextInt(3) != 0,
            random = Random(random.nextLong()),
        ),
    )

    override fun isOver(state: SchneaggoTurn) = state.table.isOver
    override fun kindOf(state: SchneaggoTurn) = 0
    override fun seat(state: SchneaggoTurn) = state.seat
    override fun moves(state: SchneaggoTurn) = state.moves
    override fun play(state: SchneaggoTurn, move: SchneaggoDecision): SchneaggoTurn = SchneaggoTurn(state.table.also { it.play(move) })
    override fun look(state: SchneaggoTurn, moves: List<SchneaggoDecision>) = SchneaggoNetInputs.of(state, moves)

    /** Half for winning, half for the points, which only the winner gets. The others share the loss. Everybody loses a round that never ends, else it learns to draw cards forever. */
    override fun gains(state: SchneaggoTurn, kind: Int): FloatArray {
        val round = state.table.round
        val seatCount = state.table.seatCount
        val winner = round.winner ?: return FloatArray(seatCount) { if (state.table.isOver) -1f else 0f }
        val won = 0.5f + 0.5f * round.pointsOfWinner() / (USUAL_POINTS * (seatCount - 1))
        return FloatArray(seatCount) { if (it == winner) won else -won / (seatCount - 1) }
    }

    override fun byRules(state: SchneaggoTurn, random: Random): SchneaggoDecision {
        val decision = SchneaggoBot.decide(state.table.round, random)
        // Another card may stand for the ones that look like it
        return if (decision !is SchneaggoDecision.Play) decision else
            state.moves.first { it is SchneaggoDecision.Play && it.card.looksLike(decision.card) && it.color == decision.color && it.targetSeat == decision.targetSeat }
    }

    private fun atRandom(state: SchneaggoTurn, random: Random): SchneaggoDecision = state.moves.let { if (it.size > 1 && random.nextInt(10) != 0) it.dropLast(1) else it }.random(random)

    override val strangers: List<(SchneaggoTurn, Random) -> SchneaggoDecision> =
        List(1) { ::atRandom } + List(2) { { state, random -> if (random.nextInt(4) == 0) atRandom(state, random) else byRules(state, random) } } + List(4) { ::byRules }

    /** Of one loser. */
    private const val USUAL_POINTS = 75f
}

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

    fun of(turn: SchneaggoTurn, moves: List<SchneaggoDecision>): List<CardPosition> {
        var last: CardPosition? = null
        return moves.map { move -> look(Outlook(turn.table, turn.seat, move), last?.suits).also { last = it } }
    }

    /** The table after the [move], as far as its player can tell. */
    private class Outlook(val table: SchneaggoTable, val seat: Int, val move: SchneaggoDecision) {
        val round = table.round
        val card = (move as? SchneaggoDecision.Play)?.card
        private val passesOn = card?.kind == SchneaggoKind.PASS_ON && round.hands[seat].size > 1
        val isClockwise = round.isClockwise != (card?.kind == SchneaggoKind.REVERSE)
        val top = card ?: round.topCard
        val color = (move as? SchneaggoDecision.Play)?.color ?: round.color
        private val rest = round.hands[seat].filter { it.id != card?.id }
        val next: Int
        val drawSum: Int
        val sizes = IntArray(table.seatCount) { if (handOf(it) == seat) rest.size else round.hands[handOf(it)].size }

        init {
            val following = after(seat)
            var sum = round.drawSum
            var mover = following
            when (card?.kind) {
                SchneaggoKind.SKIP -> mover = after(following)
                SchneaggoKind.REVERSE -> if (table.seatCount == 2) mover = seat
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

        fun after(from: Int) = (from + if (isClockwise) 1 else table.seatCount - 1) % table.seatCount
        fun before(from: Int) = (from + if (isClockwise) table.seatCount - 1 else 1) % table.seatCount

        /** Who has the hand now that [owner] will have. */
        fun handOf(owner: Int) = if (passesOn) (owner + table.seatCount - 1) % table.seatCount else owner

        /** The cards of [owner] the player knows about. */
        fun known(owner: Int): List<SchneaggoCard> = handOf(owner).let { hand -> if (hand == seat) rest else round.hands[hand].filter { table.knows(seat, it) } }

        fun fits(card: SchneaggoCard) = when {
            drawSum > 0 -> table.rules.stacking && (card.kind == SchneaggoKind.DRAW_FOUR || card.kind == SchneaggoKind.DRAW_TWO && top.kind == SchneaggoKind.DRAW_TWO)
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
                if (suit != null && suit in table.missing(handOf(other))) on += first
                if (suit != null && suit == table.wished(handOf(other))) on += first + 1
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
        listOf(3, 4, 5, 7, 9).forEach { inputs.flag(table.seatCount >= it) }
        inputs.number(1f / table.seatCount)
        inputs.steps(drawSum / 2, 1..5)
        inputs.number(drawSum / 20f)
        inputs.flag(table.rules.stacking)
        inputs.flag(table.rules.throwIn)
        inputs.flag(table.withSchneaggCards)
        inputs.number(table.rules.penaltyCards / 5f)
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

/** Decides with trained nets. One for each thread. */
fun trainedSchneaggoPlayer(nets: List<CardNet>): (SchneaggoTurn) -> SchneaggoDecision = CardAgent(SchneaggoLearning, nets)::choose
