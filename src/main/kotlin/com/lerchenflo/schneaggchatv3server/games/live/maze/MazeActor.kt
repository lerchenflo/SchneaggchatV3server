package com.lerchenflo.schneaggchatv3server.games.live.maze

import kotlin.math.abs
import kotlin.math.hypot

/** From tile to tile; [from] == [to]: stands still. */
data class MazeStep(val id: Int, val from: Int, val to: Int, val at: Long, val millis: Long, val isWrap: Boolean)

/** Not a field of the step: that goes to the apps as it is. */
val MazeStep.endsAt: Long get() = at + millis

/** Row and column, between two tiles on the way. */
fun MazeStep.positionAt(time: Long, columns: Int): Pair<Double, Double> {
    val part = if (millis == 0L) 1.0 else ((time - at).toDouble() / millis).coerceIn(0.0, 1.0)
    val (fromRow, fromColumn) = from / columns to from % columns
    val across = if (isWrap) (if (fromColumn == 0) -1 else 1) else to % columns - fromColumn
    return fromRow + (to / columns - fromRow) * part to fromColumn + across * part
}

/** A runner or a ghost in one round. [userId] is null for a computer ghost. */
class MazeActor(val id: Int, userId: String?, val isRunner: Boolean, val home: Int, startsAt: Long) {
    var userId: String? = userId
        private set
    var direction = MazeDirection.LEFT

    /** Stays until it can be taken. */
    var wanted: MazeDirection? = null
    var step = standing(home, startsAt)

    /** Already told to the apps, begins when [step] ends. */
    var next: MazeStep? = null

    /** Caught or eaten: not in the maze before. */
    var awayUntil = 0L
        private set

    /** Nobody can catch this runner before. */
    var safeUntil = 0L
    var lives = MazeRound.LIVES
    val isOut: Boolean get() = isRunner && lives == 0

    fun isThere(time: Long): Boolean = !isOut && time >= awayUntil

    fun standing(tile: Int, at: Long) = MazeStep(id, tile, tile, at, millis = 0, isWrap = false)

    /** A person plays this ghost from now on. */
    fun takeOver(user: String) {
        userId = user
        wanted = null
    }

    /** The computer plays from now on. */
    fun replace() {
        userId = null
        wanted = null
    }

    /** Back at the start at [time]. */
    fun sendHome(time: Long): MazeStep {
        awayUntil = time
        direction = MazeDirection.LEFT
        wanted = null
        next = null
        return standing(home, time).also { step = it }
    }

    /** In tiles, also through the tunnel. */
    fun distanceTo(other: MazeActor, time: Long): Double {
        val (row, column) = step.positionAt(time, Maze.COLUMNS)
        val (otherRow, otherColumn) = other.step.positionAt(time, Maze.COLUMNS)
        val across = abs(column - otherColumn) % Maze.COLUMNS
        return hypot(row - otherRow, minOf(across, Maze.COLUMNS - across))
    }
}
