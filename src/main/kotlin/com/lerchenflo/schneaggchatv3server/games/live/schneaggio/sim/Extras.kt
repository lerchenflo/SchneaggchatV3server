package com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim

import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.ExtraEffect
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.ExtraState
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.ExtraType
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.HeldExtra
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.IoTuning
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.Pickup

/**
 * The extras on the ground and in the hands of the snails. [spots]: for every type its places, each as one tile per
 * slice; empty when the round has no extras.
 */
class Extras(private val world: World, spots: Map<ExtraType, List<List<Int>>>) {

    /** One slice's supply of one type: a single pickup at a time, every time at the next of its [tiles]. */
    private class Source(val type: ExtraType, val tiles: List<Int>) {
        var next = 0
        var readyAt = Long.MIN_VALUE
        var pickup: Pickup? = null

        fun pause(now: Long) {
            pickup = null
            readyAt = now + IoTuning.PICKUP_PAUSE_MILLIS
        }
    }

    private val sources = spots.filterValues { it.isNotEmpty() }.flatMap { (type, places) ->
        places.first().indices.map { slice -> Source(type, places.map { it[slice] }) }
    }
    private val dropped = mutableListOf<Pickup>()
    private var lastId = 0

    fun state() = ExtraState(
        pickups = pickups(),
        held = world.snails.mapNotNull { it.held },
        effects = world.snails.flatMap { snail -> snail.effects.map { (type, until) -> ExtraEffect(snail.slot, type, until) } },
    )

    private fun pickups(): List<Pickup> = sources.mapNotNull { it.pickup } + dropped

    /** Takes away what is over and puts new extras on the ground. */
    fun advance(now: Long) {
        world.snails.forEach { snail ->
            if (snail.held?.let { now >= it.expiresAt } == true) snail.held = null
            snail.effects.values.removeIf { now >= it }
        }
        dropped.removeIf { isOver(it, now) }
        sources.forEach { source ->
            if (source.pickup?.let { isOver(it, now) } == true) source.pause(now)
            if (source.pickup == null && now >= source.readyAt) source.pickup = nextPickup(source, now)
        }
    }

    private fun isOver(pickup: Pickup, now: Long): Boolean = now >= pickup.expiresAt || world.isFrozen(pickup.tile)

    /** Null when the zone has taken all its places. */
    private fun nextPickup(source: Source, now: Long): Pickup? {
        val inOrder = source.tiles.indices.map { (source.next + it) % source.tiles.size }
        val place = inOrder.firstOrNull { !world.isFrozen(source.tiles[it]) } ?: return null
        source.next = place + 1
        return newPickup(source.type, source.tiles[place], now)
    }

    private fun newPickup(type: ExtraType, tile: Int, now: Long) = Pickup(++lastId, type, tile, expiresAt = now + IoTuning.PICKUP_MILLIS)

    /** [entered]: the tiles each snail came into. When two come at once, the one nearer to the middle of the tile gets it. */
    fun collect(entered: Map<Snail, List<Int>>, now: Long) = pickups().forEach { pickup ->
        val middle = world.map.geometry.tileMiddle(pickup.tile)
        val finder = entered.filterValues { pickup.tile in it }.keys.minByOrNull { it.pose.point.distanceTo(middle) } ?: return@forEach
        finder.held = HeldExtra(finder.slot, pickup.type, expiresAt = now + IoTuning.HELD_MILLIS)
        dropped.remove(pickup)
        sources.find { it.pickup == pickup }?.pause(now)
    }

    /** False when the snail holds nothing it can use. */
    fun use(snail: Snail, now: Long): Boolean {
        val type = snail.held?.type ?: return false
        val millis = when (type) {
            ExtraType.BOOST -> IoTuning.BOOST_MILLIS
            ExtraType.LANTERN -> IoTuning.LANTERN_MILLIS
            ExtraType.EXTRA_LIFE -> return false
        }
        snail.held = null
        snail.effects[type] = now + millis
        return true
    }

    /** A cut or a loop around it costs only the trail when the snail holds an extra life. True when it did. */
    fun saves(snail: Snail): Boolean {
        if (snail.held?.type != ExtraType.EXTRA_LIFE) return false
        snail.held = null
        world.clearTrail(snail)
        return true
    }

    /** The snail died: what it held lies there for the others. */
    fun drop(snail: Snail, now: Long) {
        snail.effects.clear()
        val held = snail.held ?: return
        snail.held = null
        dropped += newPickup(held.type, world.map.geometry.indexAt(snail.pose.point), now)
    }
}
