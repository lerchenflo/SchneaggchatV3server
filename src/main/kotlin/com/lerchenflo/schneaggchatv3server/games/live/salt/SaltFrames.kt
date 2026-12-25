package com.lerchenflo.schneaggchatv3server.games.live.salt

import com.lerchenflo.schneaggchatv3server.games.live.walk.SnailAt

enum class SaltPhase { PLAY, MEETING, RESULT }

/** Only [DARK] changes something on the server, the others change how the apps draw and steer. */
enum class SaltSabotage { DARK, MIRROR, SAME }

enum class SaltWinner { SNAILS, IMPOSTORS }

enum class SaltEndReason { TASKS, VOTED, SALTED, LEFT }

/**
 * Payloads of the `game` frames (docs/live-salt-frames.md). Nobody may learn a role, or anything about
 * somebody out of sight: what differs between receivers is in a frame of its own for each of them.
 */
sealed class SaltFrame(val t: String) {

    data class Start(
        val startsAt: Long,
        val columns: Int,
        val map: List<String>,
        val players: List<Player>,
        val isImpostor: Boolean,
        val partnerIds: List<Int>,
        val tasks: List<Task>,
        val done: Int,
        val total: Int,
        val saltAt: Long?,
        val ventAt: Long?,
        val sabotageAt: Long?,
        val bellLeft: Int,
        val meetingSeconds: Int,
    ) : SaltFrame("start")

    /** Slime that is new for the receiver. */
    data class Trails(val pieces: List<TrailPiece>) : SaltFrame("trails")

    data class Gone(val ids: List<Int>) : SaltFrame("gone")

    data class Busy(val id: Int, val station: Int?) : SaltFrame("busy")

    /** [id] is who was salted. */
    data class Puddle(val id: Int, val tile: Int) : SaltFrame("puddle")

    data class Progress(val done: Int, val total: Int) : SaltFrame("progress")

    data class TaskDone(val station: Int) : SaltFrame("taskDone")

    /** [id] is out. [byId] is null for spectators, for somebody who left, and for those a new ghost only hears of now. */
    data class Salted(val id: Int, val byId: Int?) : SaltFrame("salted")

    data class SaltAt(val at: Long) : SaltFrame("saltAt")

    /** Only to who is inside. */
    data class Vent(val tile: Int, val until: Long) : SaltFrame("vent")

    data class VentAt(val at: Long) : SaltFrame("ventAt")

    /** Somebody went into the vent on [tile] or came out, who is a secret. */
    data class Lid(val tile: Int) : SaltFrame("lid")

    /** [nextAt] only for impostors. */
    data class Sabotage(val kind: SaltSabotage, val until: Long, val nextAt: Long?) : SaltFrame("sabotage")

    data class Meeting(val byId: Int, val puddleOfId: Int?, val endsAt: Long, val aliveIds: List<Int>, val outIds: List<Int>) : SaltFrame("meeting")

    data class Said(val id: Int, val text: String) : SaltFrame("said")

    data class Voted(val id: Int) : SaltFrame("voted")

    data class VoteEnd(val votes: List<Vote>, val outId: Int?, val wasImpostor: Boolean?, val nextAt: Long) : SaltFrame("voteEnd")

    data class Back(val startsAt: Long, val players: List<SnailAt>, val outIds: List<Int>, val saltAt: Long?, val ventAt: Long?, val bellLeft: Int) : SaltFrame("back")

    /** [aliveIds] is what the receiver may know: the living only hear of a loss at the next meeting. */
    data class Snapshot(
        val phase: SaltPhase,
        val startsAt: Long,
        val columns: Int,
        val map: List<String>,
        val players: List<Player>,
        val isImpostor: Boolean,
        val partnerIds: List<Int>,
        val tasks: List<Task>,
        val done: Int,
        val total: Int,
        val saltAt: Long?,
        val ventAt: Long?,
        val sabotageAt: Long?,
        val bellLeft: Int,
        val meetingSeconds: Int,
        val busy: List<Busy>,
        val aliveIds: List<Int>,
        val puddles: List<Puddle>,
        val trails: Set<TrailPiece>,
        val meeting: Meeting?,
        val said: List<Said>,
        val votedIds: List<Int>,
        val voteEnd: VoteEnd?,
        val sabotage: Sabotage?,
        val vent: Hiding?,
    ) : SaltFrame("snapshot")

    data class MatchEnd(
        val winner: SaltWinner,
        val reason: SaltEndReason,
        val impostorIds: List<String>,
        val winnerIds: List<String>,
        val standings: List<Standing>,
    ) : SaltFrame("matchEnd")

    /** [x] and [y] are null for somebody the receiver does not see. */
    data class Player(val id: Int, val userId: String, val x: Double?, val y: Double?)

    /** Snail [id] has left [tile] towards [to]. */
    data class TrailPiece(val id: Int, val tile: Int, val to: Int, val at: Long)

    data class Hiding(val tile: Int, val until: Long)

    data class Task(val station: Int, val isDone: Boolean)

    /** [forId] is null for "nobody". */
    data class Vote(val id: Int, val forId: Int?)

    data class Standing(val userId: String, val place: Int, val tasks: Int, val salted: Int, val isImpostor: Boolean)
}
