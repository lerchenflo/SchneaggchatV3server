package com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim

import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.FeedEvent
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.TrailTiles

/** Collects what happens during a tick. */
class ChangeLog {
    private val addedTrails = sortedMapOf<Int, MutableList<Int>>()
    private val clearedTrails = sortedSetOf<Int>()
    private val changedTiles = sortedSetOf<Int>()
    private val feed = mutableListOf<FeedEvent>()

    class Changes(
        val addedTrails: List<TrailTiles>,
        val clearedTrails: List<Int>,
        val changedTiles: Collection<Int>,
        val feed: List<FeedEvent>,
    )

    fun trailAdded(slot: Int, index: Int) {
        addedTrails.getOrPut(slot) { mutableListOf() }.add(index)
    }

    /** Also forgets what the trail got earlier in this tick: receivers clear before they add. */
    fun trailCleared(slot: Int) {
        addedTrails.remove(slot)
        clearedTrails.add(slot)
    }

    fun ownerChanged(index: Int) {
        changedTiles.add(index)
    }

    fun happened(event: FeedEvent) {
        feed.add(event)
    }

    /** Everything since the last call. */
    fun drain(): Changes {
        val changes = Changes(
            addedTrails = addedTrails.map { (slot, tiles) -> TrailTiles(slot, tiles.toList()) },
            clearedTrails = clearedTrails.toList(),
            changedTiles = changedTiles.toList(),
            feed = feed.toList(),
        )
        addedTrails.clear()
        clearedTrails.clear()
        changedTiles.clear()
        feed.clear()
        return changes
    }
}
