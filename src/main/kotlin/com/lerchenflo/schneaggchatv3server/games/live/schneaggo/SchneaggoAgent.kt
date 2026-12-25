package com.lerchenflo.schneaggchatv3server.games.live.schneaggo

import com.lerchenflo.schneaggchatv3server.games.live.cards.CardNet
import com.lerchenflo.schneaggchatv3server.games.live.engine.gaussian
import kotlin.random.Random

/** The names are values of a lobby setting. [misjudged]: how wrong it usually is about a move, 1 is about what one round is worth. */
enum class SchneaggoBotLevel(val misjudged: Double) { EASY(1.0), MEDIUM(0.1), HARD(0.0) }

/**
 * The computer player: it learned by playing millions of rounds against itself and others, and now only looks once at every
 * possible move. [misjudged] makes it weaker, see [SchneaggoBotLevel]. Has its own memory for calculating, so every thread needs its own one.
 */
class SchneaggoAgent(private val misjudged: Double, private val withSchneaggCards: Boolean, private val random: Random) {
    private val worker = NET.Worker()

    /** For the current seat. */
    fun decide(round: SchneaggoRound): SchneaggoDecision {
        val all = round.moves()
        // Drawing with a fitting card is a trick for good players, by mistake it only looks stupid
        val moves = if (misjudged == 0.0) all else all.filterIsInstance<SchneaggoDecision.Play>().ifEmpty { all }
        if (moves.size == 1) return moves.single()
        val guesses = worker.guessAll(SchneaggoNetInputs.of(round, withSchneaggCards, moves))
        // One error for all ways to play a card, else black ones would win too often with their many ways
        val errors = HashMap<Int?, Double>()
        fun error(move: SchneaggoDecision) = errors.getOrPut((move as? SchneaggoDecision.Play)?.card?.id) { random.gaussian() * misjudged }
        return moves[guesses.indices.maxBy { guesses[it] + if (misjudged == 0.0) 0.0 else error(moves[it]) }]
    }

    private companion object {
        const val FILE = "/games/schneaggo/nets.bin"
        val NET: CardNet by lazy {
            CardNet.loadAll(checkNotNull(SchneaggoAgent::class.java.getResourceAsStream(FILE)) { "$FILE is missing" }, listOf(SchneaggoNetInputs.shape)).single()
        }
    }
}
