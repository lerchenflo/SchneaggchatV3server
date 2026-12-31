package com.lerchenflo.schneaggchatv3server.games.live.racer

/** Payloads of the `game` frames (docs/live-racer-frames.md). Times are server time, only those in a [Vehicle] count from the start. */
sealed class RacerFrame(val t: String) {

    /** [road] and [curves] make the same [RacerRoad] on every phone. [endsAt]: at the latest, null in a free ride. [chaser]: only for LAST_DRIVER. [drift]: drifting is allowed. [hasTraffic]: false for a race without other vehicles. [hasRails]: false when cars may leave the road. [surface]: what the road is made of. */
    data class Start(val startsAt: Long, val mode: RacerMode, val finish: Double?, val lanes: Int, val impact: CrashImpact, val drivers: List<Driver>, val vehicles: List<Vehicle>, val road: Long, val curves: RoadCurves, val endsAt: Long?, val chaser: RacerChaser?, val drift: Boolean, val hasTraffic: Boolean, val hasRails: Boolean, val surface: RoadSurface) : RacerFrame("start")

    data class Traffic(val vehicles: List<Vehicle>) : RacerFrame("traffic")

    data class Changed(val vehicles: List<Vehicle>) : RacerFrame("changed")

    /** All as in [CarState]. [drift]: 1 to the right, -1 to the left, 0 for none. */
    data class Driven(
        val userId: String,
        val at: Long,
        val x: Double,
        val place: Double,
        val speed: Double,
        val sideways: Double,
        val steer: Double,
        val gas: Boolean,
        val brake: Boolean,
        val handbrake: Boolean,
        val turn: Double,
        val turnSpeed: Double,
        val drift: Int,
        val wheelie: Double,
        /** Meters above the ground, 0 on it. */
        val air: Double,
        /** The number of the [Trick] of a motorcycle in the air, 0 for none. */
        val trick: Int,
    ) : RacerFrame("driven")

    data class Hit(val userId: String, val at: Long, val kind: HitKind, val id: Int?, val protectedUntil: Long?, val strength: Double, val health: Int, val isOut: Boolean, val wreckId: Int?) : RacerFrame("hit")

    /** [counts]: it is one of the rams in the standings. [isOut]: the pushed one. [wreckId]: the vehicle its car became, as in a [Hit]. [turning]: the pushed one starts to slide with it, 0 for only a push. */
    data class Ram(
        val fromId: String,
        val toId: String,
        val at: Long,
        val sideways: Double,
        val forward: Double,
        val ownSideways: Double,
        val ownForward: Double,
        val counts: Boolean,
        val fromHealth: Int,
        val toHealth: Int,
        val isOut: Boolean,
        val wreckId: Int?,
        val turning: Double,
    ) : RacerFrame("ram")

    /** Comes when the first driver is about 900 m before [from]. */
    data class JamAhead(val at: Long, val from: Double, val to: Double, val isOncoming: Boolean) : RacerFrame("jam")

    data class Horn(val userId: String, val at: Long, val isOn: Boolean) : RacerFrame("horn")

    data class Blink(val userId: String, val side: Blinker) : RacerFrame("blinker")

    data class Boost(val userId: String, val at: Long, val until: Long) : RacerFrame("boost")

    /** [protectedUntil]: null when the car is not protected, or no longer. */
    data class Corrected(val epoch: Int, val at: Long, val x: Double, val place: Double, val speed: Double, val turn: Double, val turnSpeed: Double, val drift: Int, val wheelie: Double, val protectedUntil: Long?) : RacerFrame("corrected")

    /** [endsAt] is sooner from the first one on. */
    data class Finished(val userId: String, val at: Long, val place: Int, val endsAt: Long) : RacerFrame("finished")

    /** By the [RacerChaser], and out. */
    data class Caught(val userId: String, val at: Long) : RacerFrame("caught")

    /** Off a shortcut of the pass. Goes on standing at [x] and [place] with the new [epoch], unless [isOut]. */
    data class Fell(val userId: String, val at: Long, val epoch: Int, val x: Double, val place: Double, val protectedUntil: Long?, val health: Int, val isOut: Boolean) : RacerFrame("fell")

    data class Car(val userId: String, val model: Int, val paint: Int) : RacerFrame("car")

    /** [epoch] is the receiver's own. [burst]: the ids of all hay that is gone already, the land of a phone starts with all of it. */
    data class Snapshot(
        val startsAt: Long,
        val mode: RacerMode,
        val finish: Double?, val lanes: Int, val impact: CrashImpact,
        val drivers: List<Driver>,
        val vehicles: List<Vehicle>,
        val epoch: Int,
        val road: Long, val curves: RoadCurves,
        val endsAt: Long?, val chaser: RacerChaser?,
        val drift: Boolean,
        val hasTraffic: Boolean,
        val hasRails: Boolean,
        val surface: RoadSurface,
        val burst: List<Int>,
    ) : RacerFrame("snapshot")

    /** In a free ride: somebody has got a car and drives along from now on. */
    data class Joined(val driver: Driver) : RacerFrame("joined")

    /** In a free ride: the car of [userId] is gone. */
    data class Left(val userId: String) : RacerFrame("left")

    data class MatchEnd(val winnerIds: List<String>, val standings: List<Standing>) : RacerFrame("matchEnd")

    data class Driver(
        val userId: String,
        val x: Double,
        val place: Double,
        val speed: Double,
        val sideways: Double,
        val model: Int,
        val paint: Int,
        val boostUntil: Long?,
        val protectedUntil: Long?,
        val health: Int,
        val outAt: Long?,
        val finishedAt: Long?,
        val lastNumber: Int,
        val blinker: Blinker,
        val turn: Double,
        val turnSpeed: Double,
        val drift: Int,
        val wheelie: Double,
        /** Meters above the ground, 0 on it. */
        val air: Double,
    )

    data class Standing(
        val userId: String,
        val place: Int,
        val metres: Int,
        val millis: Long?,
        val rams: Int,
        val closePasses: Int,
        val isOut: Boolean,
    )
}

/** The names are the values in the frames. */
enum class Blinker { OFF, LEFT, RIGHT, HAZARD }

/** FINISH: first over the line. LAST_DRIVER: the last one driving. FREE: a free ride without damage and ranking, to join and leave at any time. The names are values of a lobby setting. */
enum class RacerMode { FINISH, LAST_DRIVER, FREE }
