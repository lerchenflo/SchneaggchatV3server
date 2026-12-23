package com.lerchenflo.schneaggchatv3server.games.live.maze

/** Payloads of the `game` frames (docs/live-maze-frames.md). Rounds count from 1, actors from 0. */
sealed class MazeFrame(val t: String) {

    data class RoundStart(
        val round: Int,
        val rounds: Int,
        val startsAt: Long,
        val endsAt: Long,
        val columns: Int,
        val maze: List<String>,
        val lives: Int,
        val actors: List<Actor>,
        val scores: List<Score>,
    ) : MazeFrame("roundStart")

    data class Steps(val steps: List<MazeStep>) : MazeFrame("steps")

    data class Eaten(val id: Int, val tile: Int, val isBig: Boolean, val dotsLeft: Int) : MazeFrame("eaten")

    data class Power(val until: Long) : MazeFrame("power")

    /** [byId] is null for a runner who left. [backAt] is null for one who is out. */
    data class Caught(val id: Int, val byId: Int?, val livesLeft: Int, val backAt: Long?) : MazeFrame("caught")

    data class GhostEaten(val id: Int, val byId: Int, val backAt: Long) : MazeFrame("ghostEaten")

    /** The computer plays this ghost from now on. */
    data class Replaced(val id: Int) : MazeFrame("replaced")

    data class RoundEnd(val round: Int, val winner: MazeWinner, val reason: MazeEndReason, val scores: List<GainedScore>, val nextAt: Long?) : MazeFrame("roundEnd")

    /** [maze] and [actors] as they are now, [steps] the newest one of every actor. With [lastRoundEnd] of the same [round] it is over. */
    data class Snapshot(
        val round: Int,
        val rounds: Int,
        val startsAt: Long,
        val endsAt: Long,
        val columns: Int,
        val maze: List<String>,
        val lives: Int,
        val actors: List<Actor>,
        val scores: List<Score>,
        val steps: List<MazeStep>,
        val powerUntil: Long?,
        val livesById: Map<Int, Int>,
        val outIds: List<Int>,
        val backAtById: Map<Int, Long>,
        val lastRoundEnd: RoundEnd?,
    ) : MazeFrame("snapshot")

    data class MatchEnd(val winnerIds: List<String>, val standings: List<Standing>) : MazeFrame("matchEnd")

    /** [userId] is null for the computer. */
    data class Actor(val id: Int, val userId: String?, val isRunner: Boolean, val tile: Int, val direction: MazeDirection)

    data class Score(val userId: String, val points: Int)

    data class GainedScore(val userId: String, val points: Int, val gained: Int)

    data class Standing(val userId: String, val place: Int, val points: Int, val dots: Int, val catches: Int)
}
