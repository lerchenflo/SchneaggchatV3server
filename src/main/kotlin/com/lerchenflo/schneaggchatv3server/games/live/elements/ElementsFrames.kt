package com.lerchenflo.schneaggchatv3server.games.live.elements

/** The names are values of a lobby setting. */
enum class ElementsMode { TOGETHER, RACE }

/** Payloads of the `game` frames (docs/live-elements-frames.md). [epoch][Level.epoch] belongs to one team. */
sealed class ElementsFrame(val t: String) {

    data class Level(
        val epoch: Int,
        val number: Int,
        val levels: Int,
        val startsAt: Long,
        val level: LevelContent,
        val figures: List<Figure>,
        val targetSeconds: Int,
        val mode: ElementsMode,
        val team: Int,
        val isRespawning: Boolean,
        val penaltyMillis: Long,
        val progress: List<TeamProgress>,
    ) : ElementsFrame("level")

    data class Snapshot(
        val level: Level,
        val machines: List<Machine>,
        val activeIds: Set<String>,
        val taken: List<Taken>,
        val boxes: List<BoxPlace>,
        val figures: List<Place>,
        val deaths: Int,
        val stoneIds: List<String>,
        val again: List<String>,
        val giveUp: List<String>,
        val levelEnd: LevelEnd?,
    ) : ElementsFrame("snapshot")

    data class Moved(val epoch: Int, val team: Int, val number: Int, val figures: List<Place>) : ElementsFrame("moved")

    data class Machine(val epoch: Int, val id: String, val from: Double, val to: Double, val startedAt: Long) : ElementsFrame("machine")

    data class Switches(val epoch: Int, val activeIds: Set<String>) : ElementsFrame("switches")

    data class Taken(val epoch: Int, val id: Int, val userId: String) : ElementsFrame("taken")

    data class Died(val epoch: Int, val userId: String, val at: Long, val x: Double, val y: Double, val penaltyMillis: Long) : ElementsFrame("died")

    /** [epoch] is the new one. */
    data class Restart(val epoch: Int, val startsAt: Long, val deaths: Int) : ElementsFrame("restart")

    data class Stones(val epoch: Int, val userIds: List<String>) : ElementsFrame("stones")

    data class Wishes(val epoch: Int, val again: List<String>, val giveUp: List<String>) : ElementsFrame("wishes")

    data class Progress(val teams: List<TeamProgress>) : ElementsFrame("progress")

    /** [nextAt]: when the next `level` comes, null after the last one. */
    data class LevelEnd(val epoch: Int, val stars: Int, val millis: Long, val gems: Int, val nextAt: Long?) : ElementsFrame("levelEnd")

    data class MatchEnd(val winnerIds: List<String>, val levels: List<LevelResult>, val teams: List<TeamResult>) : ElementsFrame("matchEnd")

    data class LevelContent(val name: ElementsLevelName, val rows: List<String>, val machines: List<String>)

    data class Figure(val userId: String, val element: ElementsElement, val team: Int)

    data class BoxPlace(val id: String, val x: Double, val y: Double)

    data class Place(
        val userId: String,
        val at: Long,
        val x: Double,
        val y: Double,
        val vx: Double,
        val vy: Double,
        val isGrounded: Boolean,
        val onLift: String?,
        val box: BoxPlace?,
    )

    /** [number]: levels the team is through with. */
    data class TeamProgress(val team: Int, val number: Int, val stars: Int)

    data class LevelResult(val number: Int, val stars: Int, val millis: Long, val deaths: Int)

    /** [levels]: finished ones, without those the team skipped. */
    data class TeamResult(val team: Int, val userIds: List<String>, val levels: Int, val stars: Int)
}
