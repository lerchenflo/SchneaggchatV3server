package com.lerchenflo.schneaggchatv3server.games.live.schneaggio.bot

import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.IoSlot
import kotlin.random.Random

/** How well a bot plays. Distances in tiles, times in milliseconds, chances per excursion. */
enum class BotSkill(
    val thinkMillis: LongRange,
    /** Largest wrong angle while aiming, in radians. */
    val aimError: Double,
    /** How far an excursion goes out and how wide it gets. */
    val reach: IntRange,
    /** How many excursions it compares before it picks one. */
    val ideas: Int,
    /** Goes home as soon as an enemy would reach its trail this many tiles too early; below 0 it gambles. */
    val caution: Double,
    val huntRange: Double,
    /** How much longer than its own way the prey's way home must be: below 1 it also tries hopeless hunts. */
    val huntPatience: Double,
    /** Chance to not look around at all on an excursion. */
    val carelessness: Double,
    /** Chance to add another corner instead of going home. */
    val greed: Double,
) {
    EASY(300L..600L, 0.30, 4..9, 3, caution = 2.0, huntRange = 9.0, huntPatience = 0.9, carelessness = 0.2, greed = 0.25),
    NORMAL(180L..380L, 0.16, 5..13, 7, caution = 3.5, huntRange = 16.0, huntPatience = 1.0, carelessness = 0.09, greed = 0.2),
    HARD(100L..220L, 0.06, 6..17, 14, caution = 4.5, huntRange = 26.0, huntPatience = 1.15, carelessness = 0.03, greed = 0.12);

    companion object {
        private val MIX = listOf(EASY, NORMAL, NORMAL, HARD)

        /** One skill per slot. Every team gets the same strengths; without teams the bots are simply mixed. */
        fun deal(slots: List<IoSlot>, random: Random): List<BotSkill> {
            val mix = MIX.shuffled(random)
            val hasTeams = slots.any { it.shade > 0 }
            return slots.map { mix[(if (hasTeams) it.shade else it.slot) % mix.size] }
        }
    }
}
