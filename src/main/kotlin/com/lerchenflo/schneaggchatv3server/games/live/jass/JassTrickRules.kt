package com.lerchenflo.schneaggchatv3server.games.live.jass

/** Buur and Nell first, then the plain order. */
private val TRUMP_ORDER = Rank.entries - Rank.NINE - Rank.UNTER + Rank.NINE + Rank.UNTER

private const val TRUMP_STRENGTH = 100

/**
 * How strong [card] is in a trick that was led with [ledSuit]; null when it can't win. Only
 * comparable within one trick.
 */
private fun JassCall.strengthOf(card: JassCard, ledSuit: Suit, trickIndex: Int): Int? = when {
    isTrump(card) -> TRUMP_STRENGTH + TRUMP_ORDER.indexOf(card.rank)
    card.suit != ledSuit -> null
    isLowTrick(trickIndex) -> -card.rank.ordinal
    else -> card.rank.ordinal
}

/** The place of the winning card in [cards], which are in the order they were played. */
fun JassCall.winningIndex(cards: List<JassCard>, trickIndex: Int): Int {
    val ledSuit = cards.first().suit
    return cards.indices.maxBy { strengthOf(cards[it], ledSuit, trickIndex) ?: Int.MIN_VALUE }
}

/** The cards of [hand] that may be played on [trick], the cards on the table so far. */
fun JassCall.playableCards(hand: List<JassCard>, trick: List<JassCard>): List<JassCard> {
    val ledSuit = trick.firstOrNull()?.suit ?: return hand
    val following = hand.filter { it.suit == ledSuit }
    // The Buur never has to be played
    if (ledSuit == trump) return if (following.all { isBuur(it) }) hand else following
    if (hand.all { isTrump(it) }) return hand

    val highestTrump = trick.filter { isTrump(it) }.maxOfOrNull { TRUMP_ORDER.indexOf(it.rank) } ?: -1
    val withoutUndertrump = hand.filter { !isTrump(it) || TRUMP_ORDER.indexOf(it.rank) > highestTrump }
    // Trumping is always allowed, also with the led suit in hand
    return if (following.isEmpty()) withoutUndertrump else withoutUndertrump.filter { it.suit == ledSuit || isTrump(it) }
}
