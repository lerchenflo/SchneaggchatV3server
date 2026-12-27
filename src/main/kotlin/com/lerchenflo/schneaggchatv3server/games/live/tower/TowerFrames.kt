package com.lerchenflo.schneaggchatv3server.games.live.tower

/** Payloads of the `game` frames (docs/live-tower-frames.md). Towers and turns count from 1. */
sealed class TowerFrame(val t: String) {

    /** A new tower, only with its ground block. [order]: who builds after whom, the same in the whole match. */
    data class TowerStart(val tower: Int, val towers: Int, val order: List<String>, val blocks: List<TowerBlock>) : TowerFrame("towerStart")

    /** The next turn. */
    data class NextBar(val tower: Int, val bar: Bar) : TowerFrame("bar")

    /** [droppedPosition] is where on its axis the bar was let go, before the rest was cut off. */
    data class Placed(val tower: Int, val turn: Int, val block: TowerBlock, val droppedPosition: Double) : TowerFrame("placed")

    /** [userId] knocked the tower over. [isTooSlow]: they didn't let go in time. [nextAt] is null after the last tower. */
    data class Fallen(
        val tower: Int,
        val turn: Int,
        val userId: String,
        val droppedPosition: Double,
        val height: Int,
        val isTooSlow: Boolean,
        val standings: List<Standing>,
        val nextAt: Long?,
    ) : TowerFrame("fallen")

    /** [bar] is null while everybody looks at the fallen tower. */
    data class Snapshot(
        val tower: Int,
        val towers: Int,
        val order: List<String>,
        val blocks: List<TowerBlock>,
        val bar: Bar?,
        val standings: List<Standing>,
        val lastFall: Fallen?,
    ) : TowerFrame("snapshot")

    data class MatchEnd(val winnerIds: List<String>, val standings: List<Standing>, val towers: List<TowerResult>) : TowerFrame("matchEnd")

    /** Slides from [startsAt] on, and has to be dropped until [endsAt]. */
    data class Bar(
        val turn: Int,
        val userId: String,
        val axis: Axis,
        val width: Double,
        val depth: Double,
        val speed: Double,
        val fromEnd: Boolean,
        val startsAt: Long,
        val endsAt: Long,
    )

    data class TowerResult(val height: Int, val blamedId: String)

    data class Standing(val userId: String, val place: Int, val falls: Int, val perfects: Int, val blocks: Int)
}
