package com.lerchenflo.schneaggchatv3server.games.live.rodeo

import com.lerchenflo.schneaggchatv3server.games.live.engine.Presence
import org.bson.types.ObjectId

/** What the server knows of one rider, whose run happens on the own phone. */
class RodeoRider(val id: ObjectId) {
    val hex: String = id.toHexString()
    val presence = Presence()

    var score = 0
        private set
    var distance = 0
        private set
    private var height = 0
    private var ride = HORSE
    private var wounds = 0

    /** Of the last report that counted. */
    var reportedAt = 0L

    /** Of the last report at all: the phone is still there. */
    var heardAt = 0L
    var hasChanged = false
        private set

    var outAt: Long? = null
    val isRiding: Boolean get() = outAt == null

    var charges = 0
    var chargesEarned = 0
    var sent = 0
    var received = 0
    var attackedAt: Long? = null

    /** On their way to this rider. */
    val pending = mutableListOf<RodeoFrame.Attacked>()

    /** False when nobody can have earned that many points since the last report. */
    fun mayHaveScored(newScore: Int, now: Long): Boolean {
        val seconds = ((now - reportedAt) / 1000.0).coerceAtLeast(1.0)
        return newScore >= score && newScore - score <= seconds * MAX_POINTS_PER_SECOND
    }

    fun report(place: RodeoFrame.Place, now: Long) {
        score = place.score
        distance = place.distance
        height = place.height
        ride = place.ride
        wounds = place.wounds
        reportedAt = now
        hasChanged = true
    }

    fun takeChange(): RodeoFrame.Place? {
        if (!hasChanged) return null
        hasChanged = false
        return RodeoFrame.Place(hex, score, distance, height, ride, wounds)
    }

    fun keepScore(newScore: Int) {
        score = newScore
    }

    fun toFrame() = RodeoFrame.Rider(hex, score, distance, height, ride, wounds, isOut = !isRiding, outAt)

    companion object {
        const val HORSE = "HORSE"

        /** A single reward can be 2500. */
        private const val MAX_POINTS_PER_SECOND = 6_000
    }
}
