package com.lerchenflo.schneaggchatv3server.games.live.yatzi

import kotlin.random.Random

/*
 * One to one the rules of the app (games/domain/yatzi), so both sides agree on every score. Keep them
 * the same. Different here: the dice to keep come together with the roll, and a turn can be passed.
 */

const val YATZI_DICE = 5
private const val ROLLS_PER_TURN = 3
private const val BONUS_THRESHOLD = 63
private const val BONUS_POINTS = 35

/** One row of the scorecard. [face] is the number that counts in the upper section, null in the lower one. */
enum class YatziCategory(val face: Int? = null) {
    ONES(1),
    TWOS(2),
    THREES(3),
    FOURS(4),
    FIVES(5),
    SIXES(6),
    ONE_PAIR,
    TWO_PAIRS,
    THREE_OF_A_KIND,
    FOUR_OF_A_KIND,
    SMALL_STRAIGHT,
    LARGE_STRAIGHT,
    FULL_HOUSE,
    CHANCE,
    YAHTZEE;

    val isUpper: Boolean get() = face != null
}

data class YatziDie(val value: Int, val isKept: Boolean = false)

data class YatziCard(val scores: Map<YatziCategory, Int> = emptyMap()) {
    val upperScore: Int get() = scores.filterKeys { it.isUpper }.values.sum()
    val bonus: Int get() = if (upperScore >= BONUS_THRESHOLD) BONUS_POINTS else 0
    val lowerScore: Int get() = scores.filterKeys { !it.isUpper }.values.sum()
    val totalScore: Int get() = upperScore + bonus + lowerScore
    val free: List<YatziCategory> get() = YatziCategory.entries - scores.keys
}

data class YatziGame(
    val cards: List<YatziCard>,
    val currentPlayer: Int = 0,
    val rollCount: Int = 0,
    /** Empty until the current player has rolled. */
    val dice: List<YatziDie> = emptyList(),
) {
    val rollsLeft: Int get() = ROLLS_PER_TURN - rollCount

    /** What the dice on the table are worth in [category]. */
    fun potentialScore(category: YatziCategory): Int = scoreDice(category, dice.map { it.value })

    /** The free category worth most now; with equal points the one higher up on the card, which is usually worth less later. */
    fun bestCategory(): YatziCategory = cards[currentPlayer].free.maxBy(::potentialScore)

    /** Fresh dice for [player]. */
    fun turnOf(player: Int) = YatziGame(cards, currentPlayer = player)
}

class YatziEngine(private val random: Random) {

    /** Null when the rules don't allow it. All dice are rolled first, so none can be kept before the first roll. */
    fun roll(game: YatziGame, keep: Set<Int>): YatziGame? {
        val isFirst = game.rollCount == 0
        if (game.rollsLeft == 0 || keep.any { it !in 0 until YATZI_DICE } || isFirst && keep.isNotEmpty()) return null
        return game.copy(
            dice = List(YATZI_DICE) { index ->
                if (index in keep) game.dice[index].copy(isKept = true) else YatziDie(random.nextInt(1, 7))
            },
            rollCount = game.rollCount + 1,
        )
    }

    /** The dice stay on the table until [YatziGame.turnOf] the next player. Null when the rules don't allow it. */
    fun score(game: YatziGame, category: YatziCategory): YatziGame? {
        val card = game.cards[game.currentPlayer]
        if (category in card.scores || game.rollCount == 0) return null
        val scored = YatziCard(card.scores + (category to game.potentialScore(category)))
        return game.copy(cards = game.cards.mapIndexed { index, other -> if (index == game.currentPlayer) scored else other })
    }
}

internal fun scoreDice(category: YatziCategory, values: List<Int>): Int {
    val sum = values.sum()
    // How often each number was rolled, most frequent first
    val counts = values.groupingBy { it }.eachCount().values.sortedDescending()
    val mostFrequent = counts.firstOrNull() ?: 0
    val secondMostFrequent = counts.getOrNull(1) ?: 0

    return when (category) {
        YatziCategory.ONES,
        YatziCategory.TWOS,
        YatziCategory.THREES,
        YatziCategory.FOURS,
        YatziCategory.FIVES,
        YatziCategory.SIXES -> values.filter { it == category.face }.sum()

        YatziCategory.ONE_PAIR -> if (mostFrequent >= 2) 10 else 0
        YatziCategory.TWO_PAIRS -> if (secondMostFrequent >= 2) 20 else 0
        YatziCategory.THREE_OF_A_KIND -> if (mostFrequent >= 3) sum else 0
        YatziCategory.FOUR_OF_A_KIND -> if (mostFrequent >= 4) sum else 0
        YatziCategory.FULL_HOUSE -> if (mostFrequent >= 3 && secondMostFrequent >= 2) 25 else 0
        YatziCategory.SMALL_STRAIGHT -> if (hasStraight(values, length = 4)) 30 else 0
        YatziCategory.LARGE_STRAIGHT -> if (hasStraight(values, length = 5)) 40 else 0
        YatziCategory.CHANCE -> sum
        YatziCategory.YAHTZEE -> if (mostFrequent == YATZI_DICE) 50 + sum else 0
    }
}

private fun hasStraight(values: List<Int>, length: Int): Boolean =
    (1..7 - length).any { start -> (start until start + length).all { it in values } }
