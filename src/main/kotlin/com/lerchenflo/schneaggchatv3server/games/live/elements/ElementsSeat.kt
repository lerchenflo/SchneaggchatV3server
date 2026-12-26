package com.lerchenflo.schneaggchatv3server.games.live.elements

import org.bson.types.ObjectId
import kotlin.math.hypot

/** Where a phone says a figure or a box is. A changed app can't jump through the level: only what can be reached counts. */
class ElementsTrace(x: Double, y: Double, at: Long) {
    var x = x
        private set
    var y = y
        private set
    var at = at
        private set

    /** Fields it may be ahead of the fastest way. A budget, or many small steps would add up to any speed. */
    private var spare = MOST_SPARE

    /** False when it can't be there yet, or when something newer is known. */
    fun moveTo(x: Double, y: Double, at: Long): Boolean {
        if (at < this.at) return false
        val seconds = (at - this.at) / 1000.0
        val tooFar = distanceTo(x, y) - FASTEST * seconds
        if (tooFar > spare) return false
        spare = (spare - tooFar.coerceAtLeast(0.0) + SPARE_PER_SECOND * seconds).coerceAtMost(MOST_SPARE)
        this.x = x
        this.y = y
        this.at = at
        return true
    }

    /** Roughly, for what a phone tells between two places. */
    fun canBeNear(x: Double, y: Double, now: Long): Boolean = distanceTo(x, y) <= NEAR + FASTEST * (now - at).coerceAtLeast(0) / 1000.0

    fun distanceTo(x: Double, y: Double): Double = hypot(x - this.x, y - this.y)

    private companion object {
        /** Falling, running downhill and a lift together, in fields per second. */
        const val FASTEST = 25.0
        const val MOST_SPARE = 2.0
        const val SPARE_PER_SECOND = 1.0
        const val NEAR = 4.0
    }
}

/** One figure of a team. [userId] changes when somebody takes the place of a player who is gone. */
class ElementsSeat(var userId: ObjectId, val element: ElementsElement) {
    val hex: String get() = userId.toHexString()

    var trace = ElementsTrace(0.0, 0.0, 0)
        private set

    /** The last one that was told, null right after a start. */
    var place: ElementsFrame.Place? = null
    var hasMoved = false
    var isInDoor = false
    var diedAt = 0L
    var wantsAgain = false
    var givesUp = false

    /** Null while connected. */
    private var goneSince: Long? = null

    /** A short loss of the connection: nothing gets decided without them. */
    fun isAwaited(now: Long): Boolean = goneSince.let { it == null || now - it < AWAITED_MS }

    /** Gone for so long that the others go on without this figure. */
    fun isStone(now: Long): Boolean = goneSince.let { it != null && now - it >= STONE_AFTER_MS }

    fun lost(now: Long) {
        if (goneSince == null) goneSince = now
    }

    /** Nobody waits for a player who left on purpose. */
    fun left(now: Long) {
        goneSince = now - STONE_AFTER_MS
    }

    fun back() {
        goneSince = null
    }

    fun toStart(level: ElementsLevel, at: Long) {
        val start = level.starts.first { it.element == element }
        trace = ElementsTrace(start.x, start.y, at)
        place = null
        hasMoved = false
        isInDoor = false
    }

    private companion object {
        const val AWAITED_MS = 15_000L
        const val STONE_AFTER_MS = 20_000L
    }
}
