package com.lerchenflo.schneaggchatv3server.games.live.schneaggo

import kotlin.random.Random

enum class SchneaggoColor { ORANGE, TEAL, PURPLE, PINK }

enum class SchneaggoKind(val isBlack: Boolean = false, val isSchneaggCard: Boolean = false) {
    NUMBER,
    SKIP,
    REVERSE,
    DRAW_TWO,
    WISH(isBlack = true),
    DRAW_FOUR(isBlack = true),
    ALL_DRAW(isBlack = true, isSchneaggCard = true),
    PASS_ON(isBlack = true, isSchneaggCard = true),
    JUMP(isBlack = true, isSchneaggCard = true),
    HUNT(isBlack = true, isSchneaggCard = true),
}

/** [color] is null for a black card, [number] for everything but a number. */
data class SchneaggoCard(val id: Int, val color: SchneaggoColor?, val kind: SchneaggoKind, val number: Int? = null) {

    fun looksLike(other: SchneaggoCard): Boolean = color == other.color && hasSameSign(other)

    fun hasSameSign(other: SchneaggoCard): Boolean = kind == other.kind && number == other.number
}

val SchneaggoCard.points: Int
    get() = when {
        kind.isBlack -> 50
        else -> number ?: 20
    }

/** Endless random cards, each as likely as in a full deck. Ids are unique within one supply. */
class SchneaggoSupply(private val random: Random, withSchneaggCards: Boolean) {
    private val deck = SCHNEAGGO_DECK.filter { withSchneaggCards || !it.kind.isSchneaggCard }
    private val numbers = deck.filter { it.kind == SchneaggoKind.NUMBER }
    private var lastId = 0

    fun next(): SchneaggoCard = deck.random(random).copy(id = ++lastId)

    fun nextNumber(): SchneaggoCard = numbers.random(random).copy(id = ++lastId)
}

/** What the cards of one deck look like, all without an id. */
val SCHNEAGGO_DECK: List<SchneaggoCard> = buildList {
    fun add(copies: Int, color: SchneaggoColor?, kind: SchneaggoKind, number: Int? = null) = repeat(copies) { add(SchneaggoCard(id = 0, color, kind, number)) }
    SchneaggoColor.entries.forEach { color ->
        add(1, color, SchneaggoKind.NUMBER, 0)
        (1..9).forEach { add(2, color, SchneaggoKind.NUMBER, it) }
        listOf(SchneaggoKind.SKIP, SchneaggoKind.REVERSE, SchneaggoKind.DRAW_TWO).forEach { add(2, color, it) }
    }
    SchneaggoKind.entries.filter { it.isBlack }.forEach { add(if (it.isSchneaggCard) 1 else 4, color = null, it) }
}
