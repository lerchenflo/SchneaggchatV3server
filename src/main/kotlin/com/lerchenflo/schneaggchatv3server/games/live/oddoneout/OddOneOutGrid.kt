package com.lerchenflo.schneaggchatv3server.games.live.oddoneout

import kotlin.random.Random

/** Which trait makes the odd tile stand out. */
enum class OddTileVariant { COLOR, SHAPE }

/** The app maps these to its colors. */
enum class TilePalette { A, B, C, D, E }

/**
 * What the app draws: [size] x [size] equal tiles, except the one at [oddIndex] (row by row). It is
 * lighter or darker ([oddLighten], COLOR only) or has another shape, by the strength [oddDelta].
 */
data class OddOneOutGrid(
    val size: Int,
    val palette: TilePalette,
    val variant: OddTileVariant,
    val oddIndex: Int,
    val oddLighten: Boolean,
    val oddDelta: Float,
) {
    fun isTile(index: Int): Boolean = index in 0 until size * size
}

/**
 * How hard a round is. The numbers and formulas are the app's (games/domain/oddoneout), so a round
 * online feels like one alone. Keep them the same. [roundIndex] counts from 0.
 */
enum class OddOneOutLevel(
    private val gridSize: Int,
    private val startRoundMillis: Long,
    private val minRoundMillis: Long,
    private val roundStepMillis: Long,
    private val startOddDelta: Float,
    private val minOddDelta: Float,
) {
    LOW(3, 6000L, 3200L, 150L, 0.42f, 0.24f),
    MEDIUM(4, 4500L, 2200L, 150L, 0.30f, 0.14f),
    HIGH(5, 3500L, 1500L, 120L, 0.22f, 0.08f);

    fun roundMillis(roundIndex: Int): Long = (startRoundMillis - roundStepMillis * roundIndex).coerceAtLeast(minRoundMillis)

    fun grid(roundIndex: Int, random: Random) = OddOneOutGrid(
        size = gridSize,
        palette = TilePalette.entries.random(random),
        variant = OddTileVariant.entries.random(random),
        oddIndex = random.nextInt(gridSize * gridSize),
        oddLighten = random.nextBoolean(),
        oddDelta = oddDelta(roundIndex),
    )

    /** Smaller = harder to spot. */
    private fun oddDelta(roundIndex: Int): Float {
        val step = (startOddDelta - minOddDelta) / ROUNDS_TO_HARDEST
        return (startOddDelta - step * roundIndex).coerceAtLeast(minOddDelta)
    }

    private companion object {
        const val ROUNDS_TO_HARDEST = 12
    }
}
