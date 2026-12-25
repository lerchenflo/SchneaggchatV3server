package com.lerchenflo.schneaggchatv3server.cardai

import com.lerchenflo.schneaggchatv3server.games.live.cards.CardNet
import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.SchneaggoDecision
import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.SchneaggoMatch
import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.SchneaggoNetInputs
import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.SchneaggoRound
import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.SchneaggoRules
import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.SchneaggoSupply
import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.make
import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.moves
import kotlin.random.Random

/** One round. Calling, catching and throwing in happen by chance after a move, like in a match. */
class SchneaggoTable(val seatCount: Int, private val rules: SchneaggoRules, val withSchneaggCards: Boolean, private val random: Random) {
    val round = SchneaggoRound.deal(seatCount, starter = random.nextInt(seatCount), rules, SchneaggoSupply(random, withSchneaggCards))
    var moveCount = 0
        private set

    /** Beginners could go on forever. */
    val isOver: Boolean get() = round.winner != null || moveCount >= seatCount * MOST_MOVES

    fun play(decision: SchneaggoDecision) {
        moveCount++
        check(round.make(decision)) { "$decision is not allowed" }
        interject()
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
    val moves: List<SchneaggoDecision> by lazy { table.round.moves() }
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
    override fun look(state: SchneaggoTurn, moves: List<SchneaggoDecision>) = SchneaggoNetInputs.of(state.table.round, state.table.withSchneaggCards, moves)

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

/** Decides with trained nets. One for each thread. */
fun trainedSchneaggoPlayer(nets: List<CardNet>): (SchneaggoTurn) -> SchneaggoDecision = CardAgent(SchneaggoLearning, nets)::choose
