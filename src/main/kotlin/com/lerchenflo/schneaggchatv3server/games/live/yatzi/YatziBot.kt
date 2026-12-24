package com.lerchenflo.schneaggchatv3server.games.live.yatzi

import com.lerchenflo.schneaggchatv3server.games.live.engine.gaussian
import kotlin.random.Random

sealed interface YatziDecision {
    /** Indices of the dice that stay. */
    data class Roll(val keep: Set<Int>) : YatziDecision
    data class Score(val category: YatziCategory) : YatziDecision
}

/** Tries a few rolls in its head for every choice of dice to keep. Compares every category with what it usually brings. */
object YatziBot {

    fun decide(game: YatziGame, random: Random): YatziDecision {
        if (game.rollCount == 0) return YatziDecision.Roll(emptySet())
        val card = game.cards[game.currentPlayer]
        val dice = game.dice.map { it.value }
        val now = card.free.associateWith { worth(it, dice) + random.gaussian() * MISJUDGES }
        val best = now.maxBy { it.value }
        if (game.rollsLeft == 0) return YatziDecision.Score(best.key)

        val keeps = (0 until (1 shl YATZI_DICE) - 1).map { bits -> dice.indices.filter { bits and (1 shl it) != 0 } }
            .distinctBy { keep -> keep.map(dice::get).sorted() }
        val (keep, value) = keeps.map { keep -> keep to expected(card, keep.map(dice::get), random) }.maxBy { it.second }
        return if (value > best.value) YatziDecision.Roll(keep.toSet()) else YatziDecision.Score(best.key)
    }

    private fun expected(card: YatziCard, kept: List<Int>, random: Random): Double = List(TRIES) {
        val dice = kept + List(YATZI_DICE - kept.size) { random.nextInt(1, 7) }
        card.free.maxOf { worth(it, dice) }
    }.average()

    private fun worth(category: YatziCategory, dice: List<Int>): Double = scoreDice(category, dice) - USUAL.getValue(category)

    private const val TRIES = 4
    private const val MISJUDGES = 4.0

    private val USUAL = mapOf(
        YatziCategory.ONES to 2.0, YatziCategory.TWOS to 5.0, YatziCategory.THREES to 8.0,
        YatziCategory.FOURS to 11.0, YatziCategory.FIVES to 14.0, YatziCategory.SIXES to 17.0,
        YatziCategory.ONE_PAIR to 10.0, YatziCategory.TWO_PAIRS to 16.0,
        YatziCategory.THREE_OF_A_KIND to 19.0, YatziCategory.FOUR_OF_A_KIND to 10.0,
        YatziCategory.SMALL_STRAIGHT to 20.0, YatziCategory.LARGE_STRAIGHT to 16.0,
        YatziCategory.FULL_HOUSE to 16.0, YatziCategory.CHANCE to 22.0, YatziCategory.YAHTZEE to 10.0,
    )
}
