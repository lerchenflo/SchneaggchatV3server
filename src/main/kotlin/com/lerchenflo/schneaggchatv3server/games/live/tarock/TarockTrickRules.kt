package com.lerchenflo.schneaggchatv3server.games.live.tarock

private const val TAROCK_STRENGTH = 100

private fun strengthOf(card: TarockCard, led: TarockSuit, kind: TarockKind): Int = when {
    card.suit == led -> if (card.isTarock) TAROCK_STRENGTH + card.rank else card.rank
    card.isTarock && kind != TarockKind.COLOR -> TAROCK_STRENGTH + card.rank
    else -> -1
}

/** The place of the winning card in [cards], which are in the order they were played. All of the Trull in one trick: the Pagat wins. */
fun winningIndex(cards: List<TarockCard>, kind: TarockKind): Int {
    if (cards.containsAll(TRULL)) return cards.indexOf(PAGAT)
    return cards.indices.maxBy { strengthOf(cards[it], cards.first().suit, kind) }
}

/** The cards of [hand] that may be played on [table], the cards of this trick so far. */
fun playableCards(hand: List<TarockCard>, table: List<TarockCard>, kind: TarockKind): List<TarockCard> {
    val (tarocks, plain) = hand.partition { it.isTarock }
    val led = table.firstOrNull()?.suit ?: return when (kind) {
        TarockKind.POSITIVE -> hand
        TarockKind.COLOR -> plain.ifEmpty { tarocks }
        TarockKind.NEGATIVE -> plain + tarocks.withoutPagat()
    }
    val fitting = hand.filter { it.suit == led }.ifEmpty { tarocks }.ifEmpty { return hand }
    if (kind != TarockKind.NEGATIVE) return fitting
    val beating = fitting.filter { winningIndex(table + it, kind) == table.size }
    return if (PAGAT in beating && table.containsAll(TRULL - PAGAT)) listOf(PAGAT) else beating.withoutPagat().ifEmpty { fitting.withoutPagat() }
}

/** In negative games the Pagat has to be the last Tarock of a hand. */
private fun List<TarockCard>.withoutPagat(): List<TarockCard> = (this - PAGAT).ifEmpty { this }
