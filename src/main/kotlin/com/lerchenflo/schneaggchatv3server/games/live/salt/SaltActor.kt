package com.lerchenflo.schneaggchatv3server.games.live.salt

import com.lerchenflo.schneaggchatv3server.games.live.engine.Presence
import com.lerchenflo.schneaggchatv3server.games.live.walk.Spot
import com.lerchenflo.schneaggchatv3server.games.live.walk.Walker
import org.bson.types.ObjectId

/** Those of an impostor are only for show. */
class SaltTask(val station: Int) {
    var isDone = false
}

class SaltWork(val station: Int, val since: Long)

/** Inside a vent, until [until] at most. */
data class SaltHiding(val tile: Int, val until: Long)

/** One player on the farm. [id] says nothing about the role. */
class SaltActor(val id: Int, val userId: ObjectId, val isImpostor: Boolean, val tasks: List<SaltTask>, home: Int) {
    val hex: String = userId.toHexString()
    val presence = Presence()

    /** Salted, voted out or gone: a ghost from now on. */
    var isOut = false
    var hasLeft = false
    var bellLeft = 1
    var saltAt = Long.MAX_VALUE
    var saltedCount = 0
    var work: SaltWork? = null

    /** Only an impostor, nobody else sees them then. */
    var hiding: SaltHiding? = null
    var ventAt = Long.MAX_VALUE

    val walker = Walker(SaltMap.spotOf(home), SaltWays)
    val spot: Spot get() = walker.spot
    val tile: Int get() = SaltMap.tileOf(spot)

    /** In the last tick. */
    var hasMoved = false

    /** Of the newest `put`. */
    var putNumber = 0

    fun placeAt(tile: Int) {
        work = null
        hiding = null
        walker.placeAt(SaltMap.spotOf(tile))
    }

    /** The app is there, and the server at most one step behind. */
    fun isAt(tile: Int): Boolean = SaltMap.tileOf(walker.goal) == tile && distanceTo(tile) <= 1

    /** In tiles, straight. */
    fun distanceTo(place: Spot): Double = SaltWays.distance(spot, place)

    fun distanceTo(tile: Int): Double = distanceTo(SaltMap.spotOf(tile))

    companion object {
        const val MILLIS_PER_TILE = 210L
    }
}
