package com.lerchenflo.schneaggchatv3server.games.live.schneaggo

/** What everybody at the table could remember about the hands. */
class SchneaggoMemory(private val seatCount: Int) {
    /** For every seat the ids of the cards it gave away with its hand, so it knows who holds them. */
    private val given = List(seatCount) { HashSet<Int>() }

    /** For every hand the colors its player didn't play when they were asked for. */
    private var missing = List(seatCount) { mutableSetOf<SchneaggoColor>() }

    /** For every hand the color its player picked with the last black card. */
    private var wished = arrayOfNulls<SchneaggoColor>(seatCount)

    fun knows(seat: Int, card: SchneaggoCard): Boolean = card.id in given[seat]
    fun missing(hand: Int): Set<SchneaggoColor> = missing[hand]
    fun wished(hand: Int): SchneaggoColor? = wished[hand]

    internal fun played(seat: Int, card: SchneaggoCard, color: SchneaggoColor) {
        if (card.color != null) missing[seat] -= card.color else wished[seat] = color
    }

    internal fun drewInsteadOf(seat: Int, color: SchneaggoColor) {
        missing[seat] += color
    }

    internal fun gotSeveralCards(seat: Int) = missing[seat].clear()

    /** Call it with the [hands] before everybody gives theirs to the next seat clockwise. */
    internal fun passedOn(hands: List<List<SchneaggoCard>>) {
        hands.forEachIndexed { seat, hand -> given[seat] += hand.map { it.id } }
        missing = missing.indices.map { missing[(it + seatCount - 1) % seatCount] }
        // The wishes were for the hands that are gone now
        wished = arrayOfNulls(seatCount)
    }
}
