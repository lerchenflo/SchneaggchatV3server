package com.lerchenflo.schneaggchatv3server.games.live.runner

/** Payloads of the `game` frames (docs/live-runner-frames.md). */
sealed class RunnerFrame(val t: String) {

    data class Start(
        val startsAt: Long,
        val endsAt: Long?,
        val mode: RunnerMode,
        val speed: RunnerSpeed,
        val lanes: Int,
        val pushing: Boolean,
        val runners: List<Runner>,
        val sections: List<RunnerSection>,
        val objects: List<RunnerObject>,
    ) : RunnerFrame("start")

    data class Track(val from: Double, val to: Double, val sections: List<RunnerSection>, val objects: List<RunnerObject>) : RunnerFrame("track")

    data class Moved(val userId: String, val number: Int, val at: Long, val kind: MoveKind, val lane: Int) : RunnerFrame("moved")

    /** Unchanged [lives] and [points]: a shield took it. Without an [id] it was the edge of the track. */
    data class Hit(
        val userId: String,
        val at: Long,
        val id: Int?,
        val lives: Int,
        val points: Int,
        val protectedUntil: Long,
        val epoch: Int,
        val isOut: Boolean,
    ) : RunnerFrame("hit")

    /** [lane] is the one the runner is in afterwards. */
    data class Slipped(val userId: String, val at: Long, val id: Int, val lane: Int) : RunnerFrame("slipped")

    data class Collected(val userId: String, val coins: Int, val points: Int) : RunnerFrame("collected")

    data class Took(val userId: String, val id: Int, val item: RunnerItem, val until: Long?) : RunnerFrame("took")

    /**
     * [isHit]: the push ends in a crash, its `hit` comes next. [pushSafeUntil]: until then nobody can push [toId] again, a crash still counts. Null when it
     * was a swing at nobody.
     */
    data class Push(
        val fromId: String,
        val toId: String?,
        val side: PushSide,
        val at: Long,
        val toLane: Int?,
        val epoch: Int?,
        val isHit: Boolean,
        val isBlocked: Boolean,
        val pushSafeUntil: Long?,
    ) : RunnerFrame("push")

    data class Thrown(val userId: String, val `object`: RunnerObject) : RunnerFrame("thrown")

    data class MoveRefused(val number: Int, val lane: Int, val epoch: Int) : RunnerFrame("moveRefused")

    /** [epoch] is the receiver's own. */
    data class Snapshot(
        val startsAt: Long,
        val endsAt: Long?,
        val mode: RunnerMode,
        val speed: RunnerSpeed,
        val lanes: Int,
        val pushing: Boolean,
        val runners: List<Runner>,
        val sections: List<RunnerSection>,
        val objects: List<RunnerObject>,
        val epoch: Int,
    ) : RunnerFrame("snapshot")

    data class MatchEnd(val winnerIds: List<String>, val standings: List<Standing>) : RunnerFrame("matchEnd")

    /** [metresFrom]: with POINTS only the meters after these count, for whoever joined late. */
    data class Runner(
        val userId: String,
        val lane: Int,
        val lives: Int,
        val points: Int,
        val coins: Int,
        val metresFrom: Int,
        val stumbles: List<Long>,
        val protectedUntil: Long?,
        val pushSafeUntil: Long?,
        val shieldUntil: Long?,
        val magnetUntil: Long?,
        val highJumpUntil: Long?,
        val flyUntil: Long?,
        val doubleUntil: Long?,
        val held: RunnerItem?,
        val outAt: Long?,
        val lastMove: LastMove?,
    )

    data class LastMove(val number: Int, val at: Long, val kind: MoveKind, val lane: Int)

    /** [points]: with POINTS also one per meter since they joined, which no other frame counts. [metres]: the whole way. */
    data class Standing(val userId: String, val place: Int, val points: Int, val coins: Int, val pushes: Int, val metres: Int, val lives: Int)
}

/** LAST_RUNNER: the last one running wins. POINTS: the most points when the time is up. */
enum class RunnerMode {
    LAST_RUNNER,
    POINTS;

    /**
     * What lies on the track. Without [isPushing] nothing that is only good for a push.
     * Keywords: items, track, mode, pushing, allowed
     */
    fun items(isPushing: Boolean): List<RunnerItem> = RunnerItem.entries.filter { (it != RunnerItem.DOUBLE_POINTS || this == POINTS) && (it != RunnerItem.STRONG_PUSH || isPushing) }
}

enum class MoveKind { LANE, JUMP, DUCK }

enum class PushSide(val lanes: Int) { LEFT(-1), RIGHT(1) }
