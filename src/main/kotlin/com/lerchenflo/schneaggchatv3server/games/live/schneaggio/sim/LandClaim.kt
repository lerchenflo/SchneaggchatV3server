package com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim

/** Closes a loop: everything enclosed by the team's land and the snail's trail becomes the snail's land. */
class LandClaim(private val world: World) {
    private val reachedFromOutside = BooleanArray(world.map.tileCount)
    private val open = IntArray(world.map.tileCount)

    /** Land of teammates inside the loop stays theirs; blocking and frozen tiles stay as they are. */
    fun claim(snail: Snail) {
        floodFromOutside(snail)
        reachedFromOutside.indices
            .filter { !reachedFromOutside[it] && world.teamAt(it) != snail.team }
            .forEach { world.claimTile(it, snail.slot) }
        world.clearTrail(snail)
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
