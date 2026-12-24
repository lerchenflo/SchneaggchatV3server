package com.lerchenflo.schneaggchatv3server.games.live.tarock

import com.fasterxml.jackson.annotation.JsonIncludeProperties

enum class TarockSuit { HERZ, KARO, PIK, TREFF, TAROCK }

/** A higher [rank] always wins: 1 to 22 in Tarock; in a suit 8 is the König, 7 Dame, 6 Reiter, 5 Bub, and 4 to 1 the plain cards from high to low. */
@JsonIncludeProperties("suit", "rank")
data class TarockCard(val suit: TarockSuit, val rank: Int) {
    val isTarock: Boolean get() = suit == TarockSuit.TAROCK
    val isKing: Boolean get() = !isTarock && rank == KING
    val isTrull: Boolean get() = this in TRULL

    val points: Int get() = if (isTarock) (if (isTrull) 5 else 1) else (rank - 3).coerceAtLeast(1)

    /** Three cards together count two points less, so each of them two thirds. */
    val thirds: Int get() = points * 3 - 2
}

const val TAROCK_SEATS = 4
const val HAND_CARDS = 12
const val KING = 8
const val QUEEN = 7

val PAGAT = TarockCard(TarockSuit.TAROCK, 1)
val MOND = TarockCard(TarockSuit.TAROCK, 21)
val SKUES = TarockCard(TarockSuit.TAROCK, 22)
val TRULL = setOf(PAGAT, MOND, SKUES)

val PLAIN_SUITS = TarockSuit.entries - TarockSuit.TAROCK
val KINGS = PLAIN_SUITS.map { TarockCard(it, KING) }
val TAROCK_DECK: List<TarockCard> = PLAIN_SUITS.flatMap { suit -> (1..KING).map { TarockCard(suit, it) } } + (1..22).map { TarockCard(TarockSuit.TAROCK, it) }

/** 35 points and two cards, of 70 points. */
const val THIRDS_TO_WIN = 35 * 3 + 2

fun List<TarockCard>.inHandOrder(): List<TarockCard> = sortedWith(compareBy({ it.suit }, { it.rank }))

enum class TarockKind {
    POSITIVE,

    /** Tarock is only a fifth suit that beats nothing. */
    COLOR,

    /** The declarer wants few tricks; everybody has to beat the table if possible. */
    NEGATIVE,
}

/** What happens to the six cards in the middle. */
enum class TalonUse { NONE, HALF, WHOLE }

/** Extra points. [value] when it just happens, twice as much when announced. */
enum class TarockBonus(val value: Int, val bird: Int? = null) {
    /** The Tarock [bird] wins the trick with this number from the end. */
    PAGAT(10, bird = 1),
    UHU(20, bird = 2),
    KAKADU(30, bird = 3),
    QUAPIL(40, bird = 4),

    /** The called card wins the last trick for its side. */
    KOENIG_ULTIMO(10),
    TRULL(10),
    VIER_KOENIGE(10),

    /** All tricks; multiplies the value of the game. */
    VALAT(0),
    ;

    val birdCard: TarockCard? get() = bird?.let { TarockCard(TarockSuit.TAROCK, it) }

    companion object {
        val COLOR = listOf(VIER_KOENIGE, VALAT)

        /** Whoever announces to win every trick can't announce these. */
        val PART_OF_VALAT = setOf(TRULL, VIER_KOENIGE)
    }
}

/** The names are part of the protocol. A contract outbids all with a lower [rank]. */
enum class TarockContract(
    val rank: Int,
    val value: Int,
    val kind: TarockKind,
    val talon: TalonUse = TalonUse.NONE,
    val hasPartner: Boolean = false,
    val bird: TarockBonus? = null,
    /** Only for the forehand, when all others passed. */
    val isForehandOnly: Boolean = false,
    /** Exactly this many tricks win a negative game. */
    val tricksToWin: Int? = null,
    val isOuvert: Boolean = false,
) {
    RUFER(0, 10, TarockKind.POSITIVE, TalonUse.HALF, hasPartner = true, isForehandOnly = true),
    TRISCHAKEN(0, 10, TarockKind.NEGATIVE, isForehandOnly = true),
    SECHSERDREIER(0, 50, TarockKind.POSITIVE, TalonUse.WHOLE, isForehandOnly = true),
    PICCOLO(1, 20, TarockKind.NEGATIVE, tricksToWin = 1),
    ZWICCOLO(1, 20, TarockKind.NEGATIVE, tricksToWin = 2),
    SOLORUFER(2, 20, TarockKind.POSITIVE, hasPartner = true),
    PAGATRUFER(3, 10, TarockKind.POSITIVE, TalonUse.HALF, hasPartner = true, bird = TarockBonus.PAGAT),
    BETTLER(4, 40, TarockKind.NEGATIVE, tricksToWin = 0),
    UHURUFER(5, 10, TarockKind.POSITIVE, TalonUse.HALF, hasPartner = true, bird = TarockBonus.UHU),
    FARBENDREIER(6, 50, TarockKind.COLOR, TalonUse.HALF),
    DREIER(7, 50, TarockKind.POSITIVE, TalonUse.HALF),
    PICCOLO_OUVERT(8, 60, TarockKind.NEGATIVE, tricksToWin = 1, isOuvert = true),
    ZWICCOLO_OUVERT(8, 60, TarockKind.NEGATIVE, tricksToWin = 2, isOuvert = true),
    KAKADURUFER(9, 10, TarockKind.POSITIVE, TalonUse.HALF, hasPartner = true, bird = TarockBonus.KAKADU),
    BETTLER_OUVERT(10, 80, TarockKind.NEGATIVE, tricksToWin = 0, isOuvert = true),
    QUAPILRUFER(11, 10, TarockKind.POSITIVE, TalonUse.HALF, hasPartner = true, bird = TarockBonus.QUAPIL),
    FARBENSOLO(12, 100, TarockKind.COLOR),
    SOLODREIER(13, 100, TarockKind.POSITIVE),
    ;

    /** Without the talon all bonuses count double. */
    val bonusFactor: Int get() = if (talon == TalonUse.NONE) 2 else 1

    /** Lost, the Sechserdreier costs twice as much. */
    val lostValue: Int get() = if (this == SECHSERDREIER) value * 2 else value
}
