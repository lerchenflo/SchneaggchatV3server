package com.lerchenflo.schneaggchatv3server.games.live.jass

/** Cards that score by being held: a run in one suit or four of the same rank. [cards] from low to high. */
data class JassWeis(val cards: List<JassCard>, val points: Int) {
    val isRun: Boolean get() = cards.first().suit == cards.last().suit
}

/** What a player said with the first card of the round. */
data class AnnouncedWeis(val seat: Int, val weis: List<JassWeis>)

private const val SHORTEST_RUN = 3

private fun runPoints(length: Int): Int = when (length) {
    3 -> 20
    4 -> 50
    else -> length * 20
}

private fun fourOfAKindPoints(rank: Rank): Int? = when (rank) {
    Rank.UNTER -> 200
    Rank.NINE -> 150
    Rank.TEN, Rank.OBER, Rank.KOENIG, Rank.SAU -> 100
    Rank.SIX, Rank.SEVEN, Rank.EIGHT -> null
}

/**
 * The Weis of [hand] with the most points together. A card counts only once, so four of a kind may
 * break a run and the other way round.
 */
fun findWeis(hand: List<JassCard>): List<JassWeis> {
    val foursOfAKind = hand.groupBy { it.rank }
        .filterValues { it.size == Suit.entries.size }
        .mapNotNull { (rank, cards) -> fourOfAKindPoints(rank)?.let { JassWeis(cards, it) } }
    return subsetsOf(foursOfAKind)
        .map { fours -> fours + findRuns(hand - fours.flatMap { it.cards }.toSet()) }
        .maxWith(compareBy({ weis -> weis.sumOf { it.points } }, { weis -> weis.maxOfOrNull { it.cards.size } ?: 0 }))
}

private fun subsetsOf(weis: List<JassWeis>): List<List<JassWeis>> =
    weis.fold(listOf(emptyList())) { subsets, next -> subsets + subsets.map { it + next } }

private fun findRuns(cards: List<JassCard>): List<JassWeis> = cards.groupBy { it.suit }.values.flatMap { suitCards ->
    val runs = mutableListOf<MutableList<JassCard>>()
    suitCards.sortedBy { it.rank }.forEach { card ->
        val run = runs.lastOrNull()
        if (run != null && run.last().rank.ordinal + 1 == card.rank.ordinal) run += card else runs += mutableListOf(card)
    }
    runs.filter { it.size >= SHORTEST_RUN }.map { JassWeis(it, runPoints(it.size)) }
}

/**
 * The seat with the best single Weis: more points, more cards, the higher card (the lower one when
 * low cards win), trump, and at last who said it first. [announced] is in the order it was said.
 */
fun bestWeisSeat(announced: List<AnnouncedWeis>, call: JassCall): Int? {
    val isLow = call.isLowTrick(0)
    val order = compareBy<JassWeis>(
        { it.points },
        { it.cards.size },
        { if (isLow) -it.cards.first().rank.ordinal else it.cards.last().rank.ordinal },
        { it.isRun && call.isTrump(it.cards.first()) },
    )
    // maxWith keeps the first of equals
    return announced.filter { it.weis.isNotEmpty() }.maxWithOrNull(compareBy(order) { it.weis.maxWith(order) })?.seat
}
