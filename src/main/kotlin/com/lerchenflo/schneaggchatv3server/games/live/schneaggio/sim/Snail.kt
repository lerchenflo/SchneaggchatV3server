package com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim

import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.ExtraType
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.HeldExtra
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.IoTuning

/** One snail with everything that belongs to it, except its land (see [World]). */
class Snail(val slot: Int, val team: Int, val slice: Int, var pose: Pose) {
    var targetAngle: Double = pose.angle
    val reportedPath = ReportedPath()
    var isAlive: Boolean = true
    /** Set while dead when the snail comes back. */
    var respawnAt: Long? = null
    var protectedUntil: Long = 0
    var points: Int = 0
    var kills: Int = 0

    /** Tiles since the snail left its team's land, oldest first. Changed only by [World]. */
    val trail = mutableListOf<Int>()

    var held: HeldExtra? = null

    /** Extras in use, and until when. Expired ones are removed at the start of every tick. */
    val effects = sortedMapOf<ExtraType, Long>()

    val isBoosted: Boolean get() = ExtraType.BOOST in effects
    val speed: Double get() = if (isBoosted) IoTuning.SPEED * IoTuning.BOOST_FACTOR else IoTuning.SPEED

    fun isProtected(now: Long): Boolean = now < protectedUntil

    /** Living or coming back. */
    val isInGame: Boolean get() = isAlive || respawnAt != null
}
