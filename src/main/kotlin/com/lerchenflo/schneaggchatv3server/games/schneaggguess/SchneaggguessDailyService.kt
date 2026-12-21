package com.lerchenflo.schneaggchatv3server.games.schneaggguess

import com.lerchenflo.schneaggchatv3server.core.security.ratelimit.RateLimitService
import com.lerchenflo.schneaggchatv3server.core.security.ratelimit.RateLimitTier
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.SchneaggguessPhotoPicker.PickedPhoto
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.DAILY_REGION_ID
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessDaily
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessDailyAttempt
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessDailyPhoto
import com.lerchenflo.schneaggchatv3server.repository.SchneaggguessDailyAttemptRepository
import com.lerchenflo.schneaggchatv3server.repository.SchneaggguessDailyRepository
import com.lerchenflo.schneaggchatv3server.repository.SchneaggguessPhotoRepository
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toLocalDateTime
import org.bson.types.ObjectId
import org.springframework.dao.DuplicateKeyException
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.server.ResponseStatusException
import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.Instant

/** The daily challenge (docs/schneaggguess-plan.md, S8, S13, S16, S18): the same 5 Vorarlberg photos for everyone per day. */
@Service
class SchneaggguessDailyService(
    private val photoRepository: SchneaggguessPhotoRepository,
    private val dailyRepository: SchneaggguessDailyRepository,
    private val attemptRepository: SchneaggguessDailyAttemptRepository,
    private val photoPicker: SchneaggguessPhotoPicker,
    private val photoUpdates: SchneaggguessPhotoUpdates,
    private val rateLimitService: RateLimitService,
) {

    /** Replaced in tests. */
    internal var clock: Clock = Clock.System
    internal var random: Random = Random.Default

    class DailyGame(val daily: SchneaggguessDaily, val attempt: SchneaggguessDailyAttempt)

    /** Today's daily with the player's guesses so far; a later start the same day resumes it. */
    fun start(requesterId: ObjectId): DailyGame {
        rateLimitService.requireWithinUserLimit(requesterId, RateLimitTier.SCHNEAGGGUESS_START)
        val now = clock.now()
        val day = dayOf(now)
        val daily = dailyRepository.findByDay(day) ?: createDaily(day, now)
        val attempt = attemptRepository.findByUserIdAndDay(requesterId, day) ?: createAttempt(requesterId, daily, now)
        return DailyGame(daily, attempt)
    }

    /** Photos of earlier dailies come back only when the pool has no unused ones left, the oldest first. */
    private fun createDaily(day: Long, now: Instant): SchneaggguessDaily {
        val usedOn = HashMap<String, Instant>()
        dailyRepository.findAll().forEach { earlier ->
            earlier.photos.forEach { usedOn.merge(it.imageId, Instant.fromEpochMilliseconds(earlier.day), ::maxOf) }
        }
        val picked = photoPicker.pick(
            pool = photoRepository.findByRegionId(DAILY_REGION_ID),
            now = now,
            usedLatelyBefore = Instant.DISTANT_PAST,
            lastUsed = { usedOn[it.imageId] },
        ) ?: throw ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Photos can't be loaded right now")

        val daily = SchneaggguessDaily(day = day, photos = picked.shuffled(random).map { it.toDailyPhoto() }, createdAt = now)
        return try {
            dailyRepository.insert(daily)
        } catch (_: DuplicateKeyException) {
            // Another player's first start of the day was faster: everyone plays that one
            dailyRepository.findByDay(day) ?: throw IllegalStateException("Daily of $day vanished after a duplicate key")
        }
    }

    /** Today's photos then count as seen for Vorarlberg region games too (S15, user 2026-12-22). */
    private fun createAttempt(requesterId: ObjectId, daily: SchneaggguessDaily, now: Instant): SchneaggguessDailyAttempt {
        val attempt = try {
            attemptRepository.insert(SchneaggguessDailyAttempt(userId = requesterId, day = daily.day, startedAt = now))
        } catch (_: DuplicateKeyException) {
            // A second start of the same player at the same moment (double tap, retry)
            return attemptRepository.findByUserIdAndDay(requesterId, daily.day)
                ?: throw IllegalStateException("Daily attempt vanished after a duplicate key")
        }
        photoUpdates.markSeen(daily.photos.map { it.photoId }, requesterId, now)
        return attempt
    }

    private fun PickedPhoto.toDailyPhoto() = SchneaggguessDailyPhoto(
        photoId = photo.id,
        imageId = photo.imageId,
        lat = photo.lat,
        long = photo.long,
        photographer = photo.photographer,
        panorama = photo.panorama,
        compassAngle = photo.compassAngle,
        url = url.url,
        urlExpiresAt = url.expiresAt,
    )

    companion object {
        private val DAILY_ZONE = TimeZone.of("Europe/Vienna")

        /** The day key everywhere in the daily: epoch millis of 00:00 Europe/Vienna. */
        fun dayOf(instant: Instant): Long =
            instant.toLocalDateTime(DAILY_ZONE).date.atStartOfDayIn(DAILY_ZONE).toEpochMilliseconds()
    }
}
