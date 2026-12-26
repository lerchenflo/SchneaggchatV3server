package com.lerchenflo.schneaggchatv3server.games.live.blackjack

import kotlin.random.Random

enum class BlackjackSuit { HEARTS, DIAMONDS, CLUBS, SPADES }

/** [id] counts up in a match, so it says nothing about the card. [rank]: "2" to "10", "J", "Q", "K", "A". */
data class BlackjackCard(val id: Int, val suit: BlackjackSuit, val rank: String)

const val ACE = "A"
const val BEST_VALUE = 21

/** An ace counts 1 here. */
fun BlackjackCard.points(): Int = when (rank) {
    ACE -> 1
    "J", "Q", "K" -> 10
    else -> rank.toInt()
}

/** [isSoft]: an ace counts 11. */
data class HandValue(val value: Int, val isSoft: Boolean)

fun List<BlackjackCard>.handValue(): HandValue {
    val low = sumOf { it.points() }
    val isSoft = any { it.rank == ACE } && low + 10 <= BEST_VALUE
    return HandValue(if (isSoft) low + 10 else low, isSoft)
}

fun List<BlackjackCard>.isTwoCardBlackjack(): Boolean = size == 2 && handValue().value == BEST_VALUE

/** Six decks. Its order never leaves the server. [stacked]: ranks that come first, only for tests. */
class BlackjackShoe(private val random: Random, stacked: List<String> = emptyList()) {
    private val cards = ArrayDeque<Pair<BlackjackSuit, String>>()
    private var lastId = 0

    /** From 0 to 1. */
    val share: Double get() = cards.size.toDouble() / FULL_SHOE

    init {
        shuffle()
        cards.addAll(0, stacked.map { BlackjackSuit.SPADES to it })
    }

    /** True: there was too little left for another round. */
    fun shuffleWhenLow(): Boolean = (cards.size < FULL_SHOE / 4).also { if (it) shuffle() }

    fun draw(): BlackjackCard {
        // Only with a full table that splits everything
        if (cards.isEmpty()) shuffle()
        val (suit, rank) = cards.removeFirst()
        return BlackjackCard(++lastId, suit, rank)
    }

    private fun shuffle() {
        cards.clear()
        cards += List(DECKS) { BlackjackSuit.entries.flatMap { suit -> RANKS.map { suit to it } } }.flatten().shuffled(random)
    }

    companion object {
        private const val DECKS = 6
        val RANKS = (2..10).map { it.toString() } + listOf("J", "Q", "K", ACE)
        val FULL_SHOE = DECKS * BlackjackSuit.entries.size * RANKS.size
    }
}
