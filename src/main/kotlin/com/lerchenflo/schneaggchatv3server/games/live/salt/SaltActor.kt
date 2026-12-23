package com.lerchenflo.schneaggchatv3server.games.live.salt

import com.lerchenflo.schneaggchatv3server.games.live.engine.Presence
import com.lerchenflo.schneaggchatv3server.games.live.maze.MazeDirection
import com.lerchenflo.schneaggchatv3server.games.live.maze.MazeRound
import com.lerchenflo.schneaggchatv3server.games.live.maze.MazeStep
import com.lerchenflo.schneaggchatv3server.games.live.maze.endsAt
import com.lerchenflo.schneaggchatv3server.games.live.maze.positionAt
import org.bson.types.ObjectId
import kotlin.math.hypot

/** Those of an impostor are only for show. */
class SaltTask(val station: Int) {
    var isDone = false
}

class SaltWork(val station: Int, val since: Long)

/** One player on the farm. [id] says nothing about the role. */
class SaltActor(val id: Int, val userId: ObjectId, val isImpostor: Boolean, val tasks: List<SaltTask>, home: Int, startsAt: Long) {
    val hex: String = userId.toHexString()
    val presence = Presence()

    /** Salted, voted out or gone: a ghost from now on. */
    var isOut = false
    var hasLeft = false
    var bellLeft = 1
    var saltAt = Long.MAX_VALUE
    var saltedCount = 0
    var work: SaltWork? = null

    var step: MazeStep = standing(home, startsAt)
        private set

    /** Already told to the apps, begins when [step] ends. */
    var next: MazeStep? = null
        private set
    private var heading: MazeDirection? = null

    /** Stays until it can be taken. */
    private var wanted: MazeDirection? = null

    /** Null: stops at the next tile. */
    fun walk(direction: MazeDirection?) {
        wanted = direction
        if (direction == null) heading = null
    }

    fun placeAt(tile: Int, time: Long) {
        walk(null)
        work = null
        next = null
        step = standing(tile, time)
    }

    fun isStanding(time: Long): Boolean = next == null && time >= step.endsAt

    /** The step that is new at [time], if there is one. Standing still is only told once. */
    fun advance(time: Long): MazeStep? {
        next?.takeIf { time >= it.at }?.let {
            step = it
            next = null
        }
        if (next != null || time < step.endsAt - MazeRound.LEAD_MS) return null
        val tile = step.to
        wanted?.takeIf { SaltMap.neighbour(tile, it) != null }?.let {
            heading = it
            wanted = null
        }
        val target = heading?.let { SaltMap.neighbour(tile, it) }
        val at = maxOf(step.endsAt, time)
        next = when {
            target != null -> MazeStep(id, tile, target, at, STEP_MS, isWrap = false)
            step.from != step.to -> standing(tile, at)
            else -> null
        }
        return next
    }

    /** Row and column, also on the way between two tiles. */
    fun positionAt(time: Long): Pair<Double, Double> = step.positionAt(time, SaltMap.COLUMNS)

    /** In tiles, straight. */
    fun distanceTo(other: SaltActor, time: Long): Double {
        val (row, column) = other.positionAt(time)
        return distanceTo(row, column, time)
    }

    fun distanceTo(tile: Int, time: Long): Double = distanceTo((tile / SaltMap.COLUMNS).toDouble(), (tile % SaltMap.COLUMNS).toDouble(), time)

    private fun distanceTo(otherRow: Double, otherColumn: Double, time: Long): Double {
        val (row, column) = positionAt(time)
        return hypot(row - otherRow, column - otherColumn)
    }

    private fun standing(tile: Int, at: Long) = MazeStep(id, tile, tile, at, millis = 0, isWrap = false)

    companion object {
        const val STEP_MS = 210L
    }
}
