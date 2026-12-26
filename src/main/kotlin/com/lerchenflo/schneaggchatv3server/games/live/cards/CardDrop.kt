package com.lerchenflo.schneaggchatv3server.games.live.cards

import com.lerchenflo.schneaggchatv3server.games.live.protocol.FrameFields

/** Where a player let go of a card, from the middle of the table: -1 is the left or upper edge, 1 the right or lower one. */
data class CardDrop(val x: Double, val y: Double)

/** Only for the looks, so a strange value never costs anybody the move. Null: the card was not dropped. */
fun FrameFields.cardDrop(): CardDrop? {
    val x = doubleOrNull("dropX") ?: return null
    val y = doubleOrNull("dropY") ?: return null
    return CardDrop(x.coerceIn(-1.0, 1.0), y.coerceIn(-1.0, 1.0))
}

/** The dropped cards of one round, every card is there only once. [isOn]: the lobby wants a messy pile. */
class CardDrops<Card : Any>(private val isOn: Boolean) {
    private val drops = HashMap<Card, CardDrop>()

    fun add(card: Card, drop: CardDrop?) {
        if (isOn && drop != null) drops[card] = drop
    }

    operator fun get(card: Card): CardDrop? = drops[card]

    fun clear() = drops.clear()
}
