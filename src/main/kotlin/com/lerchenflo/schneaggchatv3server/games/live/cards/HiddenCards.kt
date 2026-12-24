package com.lerchenflo.schneaggchatv3server.games.live.cards

import kotlin.random.Random

/** As often a random deal is tried before the restrictions are given up. */
const val DEAL_TRIES = 20

/**
 * Deals the [cards] a computer player can't see to places with [room] for them, only where [isPossible].
 * Null when this try left a card without a place.
 */
fun <C> dealHidden(cards: Collection<C>, room: List<Int>, random: Random, isPossible: (Int, C) -> Boolean): List<List<C>>? {
    val dealt = room.map { ArrayList<C>(it) }
    fun options(card: C) = room.indices.filter { place -> dealt[place].size < room[place] && isPossible(place, card) }
    for (card in cards.shuffled(random).sortedBy { options(it).size }) {
        val options = options(card)
        if (options.isEmpty()) return null
        // Whoever has more room gets it more likely, as with real dealing
        var pick = random.nextInt(options.sumOf { room[it] - dealt[it].size })
        val place = options.first { option ->
            val free = room[option] - dealt[option].size
            (pick < free).also { pick -= free }
        }
        dealt[place] += card
    }
    return dealt
}
