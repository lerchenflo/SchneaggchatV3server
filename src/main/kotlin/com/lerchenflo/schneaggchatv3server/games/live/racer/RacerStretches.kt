package com.lerchenflo.schneaggchatv3server.games.live.racer

import kotlin.random.Random

/** [gap]: factor on the meters between two vehicles. All kinds together come to about 1. */
enum class StretchKind(val gap: Double, val isHard: Boolean) { CALM(1.5, false), MIXED(1.0, false), THICK(0.6, true), TRUCKS(0.8, true) }

/** The road in pieces that feel different: never the same twice in a row, and something easier after a hard one. */
class RacerStretches(private val random: Random) {

    private class Stretch(val from: Double, val to: Double, val kind: StretchKind)

    private val all = mutableListOf(Stretch(Double.NEGATIVE_INFINITY, FIRST_LENGTH, StretchKind.MIXED))

    fun kindAt(place: Double): StretchKind = all[indexAt(place)].kind

    /** Comes softly from the stretch before. */
    fun gapAt(place: Double): Double {
        val index = indexAt(place)
        val kind = all[index].kind
        val before = all.getOrNull(index - 1)?.kind ?: return kind.gap
        return before.gap + (kind.gap - before.gap) * smooth((place - all[index].from) / SOFT_CHANGE)
    }

    private fun indexAt(place: Double): Int {
        while (all.last().to <= place) all += next(all.last())
        return all.indexOfLast { it.from <= place }
    }

    private fun next(last: Stretch): Stretch {
        val kinds = StretchKind.entries.filter { it != last.kind && !(last.kind.isHard && it.isHard) }
        return Stretch(last.to, last.to + random.nextDouble(SHORTEST, LONGEST), kinds.random(random))
    }

    private companion object {
        const val FIRST_LENGTH = 400.0
        const val SHORTEST = 300.0
        const val LONGEST = 900.0
        const val SOFT_CHANGE = 120.0
    }
}
