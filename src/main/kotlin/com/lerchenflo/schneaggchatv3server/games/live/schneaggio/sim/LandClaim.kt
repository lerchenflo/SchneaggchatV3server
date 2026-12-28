package com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim

import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.IoTuning

/** Closes a loop: everything enclosed by the team's land and the snail's trail becomes the snail's land, and small gaps beside it. */
class LandClaim(private val world: World) {
    private val reachedFromOutside = BooleanArray(world.map.tileCount)
    private val open = IntArray(world.map.tileCount)

    /**
     * Land of teammates inside the loop stays theirs; blocking and frozen tiles stay as they are. Tells which enemies
     * are inside. Whoever is only in a gap beside it is not.
     */
    fun claim(snail: Snail): List<Snail> {
        floodFromOutside(snail)
        val claimed = reachedFromOutside.indices.filter { !reachedFromOutside[it] && world.teamAt(it) != snail.team }
        val enclosed = world.snails.filter { it.isAlive && it.team != snail.team && world.tileOf(it) in claimed }
        claimed.forEach { world.claimTile(it, snail.slot) }
        world.clearTrail(snail)
        gapsBeside(claimed, snail.team).forEach { world.claimTile(it, snail.slot) }
        return enclosed
    }

    /** Free tiles in a straight line between new land and the team's land. Enemy land and obstacles are no gap. */
    private fun gapsBeside(claimed: List<Int>, team: Int): Set<Int> {
        val size = world.map.size
        return claimed.filter { world.teamAt(it) == team }.flatMapTo(linkedSetOf()) { start ->
            listOf(-1, 1, -size, size).flatMap { step ->
                val gap = generateSequence(start + step) { it + step }.take(IoTuning.SMALL_GAP_TILES + 1).takeWhile(world::isFree).toList()
                val isSmall = gap.size <= IoTuning.SMALL_GAP_TILES && world.teamAt(start + step * (gap.size + 1)) == team
                if (isSmall) gap else emptyList()
            }
        }
    }

    /** Starts at the grid's corner: the border is VOID and connects all sides. */
    private fun floodFromOutside(snail: Snail) {
        val size = world.map.size
        reachedFromOutside.fill(false)
        var count = 0
        fun visit(index: Int) {
            if (reachedFromOutside[index] || isBoundary(index, snail)) return
            reachedFromOutside[index] = true
            open[count++] = index
        }
        visit(0)
        var next = 0
        while (next < count) {
            val index = open[next++]
            if (index % size > 0) visit(index - 1)
            if (index % size < size - 1) visit(index + 1)
            if (index >= size) visit(index - size)
            if (index < size * (size - 1)) visit(index + size)
        }
    }

    private fun isBoundary(index: Int, snail: Snail): Boolean =
        world.teamAt(index) == snail.team || world.hasTrail(index, snail.slot)
}
