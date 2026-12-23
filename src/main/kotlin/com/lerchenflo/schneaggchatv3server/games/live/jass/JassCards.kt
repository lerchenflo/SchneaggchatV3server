package com.lerchenflo.schneaggchatv3server.games.live.jass

enum class Suit { EICHEL, LAUB, HERZ, SCHELLEN }

/** From low to high in a plain suit. */
enum class Rank { SIX, SEVEN, EIGHT, NINE, TEN, UNTER, OBER, KOENIG, SAU }

data class JassCard(val suit: Suit, val rank: Rank)

/** Whoever holds it names the trump of the first round. */
val WELI = JassCard(Suit.SCHELLEN, Rank.SIX)

val JASS_DECK: List<JassCard> = Suit.entries.flatMap { suit -> Rank.entries.map { rank -> JassCard(suit, rank) } }

/** Five players get seven cards each, without the Weli. */
fun jassDeckFor(seatCount: Int): List<JassCard> = if (seatCount == STEIGERN_FIVE_SEATS) JASS_DECK - WELI else JASS_DECK

/** What is played in a round: a trump suit, or no trump with the high (Bock) or the low (Geiss) cards winning. */
enum class JassCall(val trump: Suit?) {
    EICHEL(Suit.EICHEL),
    LAUB(Suit.LAUB),
    HERZ(Suit.HERZ),
    SCHELLEN(Suit.SCHELLEN),
    BOCK(null),
    GEISS(null),

    /** Bock and Geiss in turn from trick to trick, starting with Bock. */
    SLALOM_BOCK(null),
    SLALOM_GEISS(null);

    /** In the trick [trickIndex] (from 0) the low cards win. */
    fun isLowTrick(trickIndex: Int): Boolean = when (this) {
        GEISS -> true
        SLALOM_BOCK -> trickIndex % 2 == 1
        SLALOM_GEISS -> trickIndex % 2 == 0
        else -> false
    }

    fun isTrump(card: JassCard): Boolean = card.suit == trump

    fun isBuur(card: JassCard): Boolean = isTrump(card) && card.rank == Rank.UNTER

    fun pointsOf(card: JassCard): Int = when (card.rank) {
        Rank.SAU -> 11
        Rank.TEN -> 10
        Rank.KOENIG -> 4
        Rank.OBER -> 3
        Rank.UNTER -> if (isTrump(card)) 20 else 2
        Rank.NINE -> if (isTrump(card)) 14 else 0
        Rank.EIGHT -> if (trump == null) 8 else 0
        Rank.SEVEN, Rank.SIX -> 0
    }

    companion object {
        val WITH_TRUMP: List<JassCall> = entries.filter { it.trump != null }
    }
}
