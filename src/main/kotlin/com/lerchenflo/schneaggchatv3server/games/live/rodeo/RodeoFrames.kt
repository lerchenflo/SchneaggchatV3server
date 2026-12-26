package com.lerchenflo.schneaggchatv3server.games.live.rodeo

/** Payloads of the `game` frames (docs/live-rodeo-frames.md). Distances and heights in the units of the app's engine. */
sealed class RodeoFrame(val t: String) {

    data class Start(
        val startsAt: Long,
        val endsAt: Long,
        val mode: RodeoMode,
        val level: RodeoLevel,
        val isAttackOn: Boolean,
        val seed: Int,
        val riders: List<Rider>,
    ) : RodeoFrame("start")

    /** Only who changed. */
    data class Riders(val riders: List<Place>) : RodeoFrame("riders")

    /** [strength]: how far the ravens of [toId] come closer. */
    data class Attacked(val id: Int, val fromId: String, val toId: String, val strength: Int) : RodeoFrame("attacked")

    /** Only to the owner. */
    data class Charges(val charges: Int) : RodeoFrame("charges")

    data class Out(val userId: String, val score: Int) : RodeoFrame("out")

    /** [charges] and [pending] are the receiver's own. */
    data class Snapshot(
        val startsAt: Long,
        val endsAt: Long,
        val mode: RodeoMode,
        val level: RodeoLevel,
        val isAttackOn: Boolean,
        val seed: Int,
        val riders: List<Rider>,
        val charges: Int,
        val pending: List<Attacked>,
    ) : RodeoFrame("snapshot")

    data class MatchEnd(val winnerIds: List<String>, val standings: List<Standing>) : RodeoFrame("matchEnd")

    data class Place(val userId: String, val score: Int, val distance: Int, val height: Int, val ride: String, val wounds: Int)

    data class Rider(
        val userId: String,
        val score: Int,
        val distance: Int,
        val height: Int,
        val ride: String,
        val wounds: Int,
        val isOut: Boolean,
        val outAt: Long?,
    )

    /** [received]: attacks that reached the rider. */
    data class Standing(val userId: String, val place: Int, val score: Int, val seconds: Int, val sent: Int, val received: Int)
}

/** LAST_RIDER: the last one in the saddle wins. POINTS: the most points when all are out or the time is up. */
enum class RodeoMode { LAST_RIDER, POINTS }

/** The app's levels, with the values a computer player needs. */
enum class RodeoLevel(val speedFactor: Double, val pointsFactor: Double, val botSeconds: IntRange) {
    LOW(0.85, 0.75, 100..200),
    MEDIUM(1.0, 1.0, 80..160),
    HIGH(1.03, 1.5, 60..130),
}
