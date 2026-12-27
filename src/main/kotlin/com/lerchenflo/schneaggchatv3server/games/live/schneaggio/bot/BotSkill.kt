package com.lerchenflo.schneaggchatv3server.games.live.schneaggio.bot

import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.IoBotLevel
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.IoSlot
import kotlin.random.Random

/** How well a bot plays. Distances in tiles, times in milliseconds, chances per excursion. */
enum class BotSkill(
    /** Pause between two decisions. */
    val thinkMillis: LongRange,
    /** Largest wrong angle while aiming, in radians. */
    val aimError: Double,
    /** Longest side of an excursion. */
    val reach: Int,
    /** How many excursions it compares before it picks one. */
    val ideas: Int,
    /** How many tiles earlier than an enemy it wants to be home, see [BotSenses.cautionOf]. */
    val caution: Double,
    val huntRange: Double,
    /** Chance to also consider excursions an enemy could cut off. */
    val boldness: Double,
    /** Chance to not look around at all on an excursion. */
    val carelessness: Double,
    /** Chance to add another corner instead of going home. */
    val greed: Double,
) {
    EASY(
        300L..600L, aimError = 0.30, reach = 9, ideas = 4,
        caution = 5.0, huntRange = 8.0, boldness = 0.3, carelessness = 0.12, greed = 0.25,
    ),
    NORMAL(
        180L..380L, aimError = 0.16, reach = 13, ideas = 8,
        caution = 7.0, huntRange = 13.0, boldness = 0.2, carelessness = 0.06, greed = 0.2,
    ),
    HARD(
        100L..220L, aimError = 0.06, reach = 17, ideas = 16,
        caution = 8.0, huntRange = 18.0, boldness = 0.12, carelessness = 0.02, greed = 0.12,
    );

    companion object {
        /** One skill per slot. Every team gets the same strengths; without teams the bots are simply mixed. */
        fun deal(slots: List<IoSlot>, level: IoBotLevel, random: Random): List<BotSkill> {
            val mix = mixOf(level).shuffled(random)
            val hasTeams = slots.any { it.shade > 0 }
            return slots.map { mix[(if (hasTeams) it.shade else it.slot) % mix.size] }
        }

        private fun mixOf(level: IoBotLevel): List<BotSkill> = when (level) {
            IoBotLevel.EASY -> listOf(EASY)
            IoBotLevel.MEDIUM -> listOf(EASY, NORMAL, NORMAL, HARD)
            IoBotLevel.HARD -> listOf(HARD)
        }
    }
}
