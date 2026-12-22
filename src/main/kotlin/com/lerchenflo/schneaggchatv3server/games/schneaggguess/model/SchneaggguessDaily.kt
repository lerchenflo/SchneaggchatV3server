package com.lerchenflo.schneaggchatv3server.games.schneaggguess.model

import org.bson.types.ObjectId
import org.springframework.data.annotation.Id
import org.springframework.data.annotation.TypeAlias
import org.springframework.data.mongodb.core.index.CompoundIndex
import org.springframework.data.mongodb.core.index.Indexed
import org.springframework.data.mongodb.core.mapping.Document
import kotlin.time.Instant

/**
 * The daily of one [day]: the same 5 Vorarlberg photos for every player (S16). The URLs are stored too:
 * picked with more than a day of validity, they last until the day is over.
 */
@TypeAlias("schneaggguessdaily")
@Document("games_schneaggguess_dailies")
data class SchneaggguessDaily(
    @Id val id: ObjectId = ObjectId.get(),
    /** Epoch millis of 00:00 Europe/Vienna. */
    @Indexed(unique = true) val day: Long,
    /** In round order. */
    val photos: List<SchneaggguessDailyPhoto>,
    val createdAt: Instant,
)

@TypeAlias("schneaggguessdailyphoto")
data class SchneaggguessDailyPhoto(
    /** The photo in the Vorarlberg pool; it may be gone from there by now. */
    val photoId: ObjectId,
    val imageId: String,
    val lat: Double,
    val long: Double,
    val photographer: String,
    val panorama: Boolean,
    val compassAngle: Double?,
    val url: String,
    val urlExpiresAt: Instant,
)

/** One player's daily of one [day] (S8, S18), created by the player's first daily start that day. */
@TypeAlias("schneaggguessdailyattempt")
@Document("games_schneaggguess_daily_attempts")
// The day first, so the pins of a day (every player's guesses) use it too
@CompoundIndex(name = "day_user_idx", def = "{'day': 1, 'userId': 1}", unique = true)
data class SchneaggguessDailyAttempt(
    @Id val id: ObjectId = ObjectId.get(),
    val userId: ObjectId,
    val day: Long,
    val startedAt: Instant,
    val guesses: List<SchneaggguessDailyGuess> = emptyList(),
)

@TypeAlias("schneaggguessdailyguess")
data class SchneaggguessDailyGuess(
    /** 1 to 5. */
    val round: Int,
    val lat: Double,
    val long: Double,
    val points: Int,
    val timeMillis: Long,
    val guessedAt: Instant,
)
