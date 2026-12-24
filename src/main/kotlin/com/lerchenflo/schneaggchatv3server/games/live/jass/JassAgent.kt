package com.lerchenflo.schneaggchatv3server.games.live.jass

import com.lerchenflo.schneaggchatv3server.games.live.cards.CardNet

/**
 * The strongest computer player: it learned by playing millions of rounds against itself and others, and now only looks once
 * at every possible move. Has its own memory for calculating, so every decision needs its own one.
 */
class JassAgent {
    private val naming = NETS[0].Worker()
    private val playing = NETS[1].Worker()

    /** Null: push to the partner. */
    fun chooseCall(round: JassRound): JassCall? {
        val calls = round.possibleCalls + if (round.canPush) listOf(null) else emptyList()
        return calls[bestOf(naming.guessAll(calls.map { JassNetInputs.ofCall(round, it) }))]
    }

    fun chooseCard(round: JassRound): JassCard {
        val cards = round.playableCards
        return if (cards.size == 1) cards.single() else cards[bestOf(playing.guessAll(JassNetInputs.ofCards(round, cards)))]
    }

    private fun bestOf(guesses: FloatArray): Int = guesses.indices.maxBy(guesses::get)

    private companion object {
        const val FILE = "/games/jass/nets.bin"
        val NETS: List<CardNet> by lazy {
            CardNet.loadAll(checkNotNull(JassAgent::class.java.getResourceAsStream(FILE)) { "$FILE is missing" }, JassNetInputs.shapes)
        }
    }
}
