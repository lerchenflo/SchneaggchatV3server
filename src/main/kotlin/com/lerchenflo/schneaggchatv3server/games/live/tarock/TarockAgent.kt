package com.lerchenflo.schneaggchatv3server.games.live.tarock

import com.lerchenflo.schneaggchatv3server.games.live.cards.CardNet
import kotlin.random.Random
import kotlin.random.asJavaRandom

/** The names are values of a lobby setting. [misjudged]: how wrong it usually is about a move, 1 is what one game is worth. */
enum class TarockBotLevel(val misjudged: Double) { EASY(0.8), MEDIUM(0.3), HARD(0.0) }

/**
 * The computer player: it learned by playing millions of rounds against itself and others, and now only looks once at every
 * possible move. [misjudged] makes it weaker, see [TarockBotLevel]. Has its own memory for calculating, so every decision needs its own one.
 */
class TarockAgent(private val misjudged: Double, private val random: Random) {
    private val workers = NETS.map { it.Worker() }

    /** The round after the next move of its current seat. */
    fun play(round: TarockRound): TarockRound {
        var decision = TarockDecision(round)
        while (decision.round === round) decision = decision.after(choose(decision))
        return decision.round
    }

    private fun choose(decision: TarockDecision): TarockMove {
        val moves = decision.moves
        if (moves.size == 1) return moves.single()
        val kind = TarockNetKind.of(decision.round)
        val guesses = workers[kind.ordinal].guessAll(TarockNetInputs.of(decision, moves))
        val error = if (kind == TarockNetKind.BID || kind == TarockNetKind.ANNOUNCE) misjudged * WHEN_BIDDING else misjudged
        return moves[guesses.indices.maxBy { guesses[it] + if (error == 0.0) 0.0 else random.asJavaRandom().nextGaussian() * error }]
    }

    private companion object {
        /** Of many bids the one with the biggest error would win, and it would bid far too high. */
        const val WHEN_BIDDING = 0.25
        const val FILE = "/games/tarock/nets.bin"
        val NETS: List<CardNet> by lazy {
            CardNet.loadAll(checkNotNull(TarockAgent::class.java.getResourceAsStream(FILE)) { "$FILE is missing" }, TarockNetInputs.shapes)
        }
    }
}
