package com.lerchenflo.schneaggchatv3server.games.live.maze

import com.lerchenflo.schneaggchatv3server.games.live.walk.Spot
import com.lerchenflo.schneaggchatv3server.games.live.walk.Walker

/** A runner or a ghost in one round. [userId] is null for a computer ghost. */
class MazeActor(val id: Int, userId: String?, val isRunner: Boolean, val home: Int) {
    var userId: String? = userId
        private set
    val walker = Walker(Maze.spotOf(home), MazeWays(isRunner))
    val spot: Spot get() = walker.spot
    val tile: Int get() = Maze.tileOf(spot)

    /** What everybody was told last, null after a jump back to the start. */
    var toldSpot: Spot? = spot

    /** Of the newest `put`. */
    var putNumber = 0

    /** Only of a computer ghost, with the tile it walks to. */
    var direction = MazeDirection.LEFT
    var nextTile: Int? = null

    /** Caught or eaten: not in the maze before. */
    var awayUntil = 0L
        private set

    /** Nobody can catch this runner before. */
    var safeUntil = 0L
    var lives = MazeRound.LIVES
    val isOut: Boolean get() = isRunner && lives == 0

    fun isThere(time: Long): Boolean = !isOut && time >= awayUntil

    /** A person plays this ghost from now on. */
    fun takeOver(user: String) = changePlayer(user)

    /** The computer plays from now on. */
    fun replace() = changePlayer(null)

    private fun changePlayer(user: String?) {
        userId = user
        nextTile = null
        walker.stop()
    }

    /** Back at the start at [time]. */
    fun sendHome(time: Long) {
        awayUntil = time
        direction = MazeDirection.LEFT
        nextTile = null
        toldSpot = null
        walker.placeAt(Maze.spotOf(home))
    }
}
