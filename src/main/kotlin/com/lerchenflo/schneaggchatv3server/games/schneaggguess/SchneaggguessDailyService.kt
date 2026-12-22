package com.lerchenflo.schneaggchatv3server.games.schneaggguess

import com.lerchenflo.schneaggchatv3server.core.security.ratelimit.RateLimitService
import com.lerchenflo.schneaggchatv3server.core.security.ratelimit.RateLimitTier
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.SchneaggguessPhotoPicker.PickedPhoto
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.DAILY_REGION_ID
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessDaily
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessDailyAttempt
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessDailyGuess
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessDailyGuessResponse
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessDailyPhoto
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessDailyStartResponse
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessPhotoResponse
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessPlayerGuessResponse
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.mapillaryPageUrl
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.toResponse
import com.lerchenflo.schneaggchatv3server.repository.GameScoreRepository
import com.lerchenflo.schneaggchatv3server.repository.SchneaggguessDailyAttemptRepository
import com.lerchenflo.schneaggchatv3server.repository.SchneaggguessDailyRepository
import com.lerchenflo.schneaggchatv3server.repository.SchneaggguessPhotoRepository
import com.lerchenflo.schneaggchatv3server.user.friends.FriendsLookupService
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toLocalDateTime
import org.bson.types.ObjectId
import org.springframework.dao.DuplicateKeyException
import org.springframework.data.mongodb.core.MongoTemplate
import org.springframework.data.mongodb.core.query.Criteria
import org.springframework.data.mongodb.core.query.Query
import org.springframework.data.mongodb.core.query.Update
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
    private val mongoTemplate: MongoTemplate,
    private val friendsLookupService: FriendsLookupService,
    private val gameScoreRepository: GameScoreRepository,
) {

    /** Replaced in tests. */
    internal var clock: Clock = Clock.System
    internal var random: Random = Random.Default

    /** Today's daily with the player's guesses so far; a later start the same day resumes it. */
    fun start(requesterId: ObjectId): SchneaggguessDailyStartResponse {
        rateLimitService.requireWithinUserLimit(requesterId, RateLimitTier.SCHNEAGGGUESS_START)
        val now = clock.now()
        val day = dayOf(now)
        val daily = dailyRepository.findByDay(day) ?: createDaily(day, now)
        val attempt = attemptRepository.findByUserIdAndDay(requesterId, day) ?: createAttempt(requesterId, daily, now)
        return SchneaggguessDailyStartResponse(
            day = day,
            regionId = DAILY_REGION_ID,
            photos = daily.photos.map { it.toResponse() },
            guesses = attempt.guesses.map { it.toResponse() },
            scoreSubmitted = gameScoreRepository.existsByUserIdAndDailyDay(requesterId, day),
        )
    }

    /**
     * Saves the player's guess of [round] (S18): rounds in order, only while the day lasts. The same guess
     * sent again answers like the first time (a retry after a lost answer); another one for a guessed round is refused.
     */
    fun guess(
        requesterId: ObjectId,
        day: Long,
        round: Int,
        lat: Double,
        long: Double,
        points: Int,
        timeMillis: Long,
    ): SchneaggguessDailyGuessResponse {
        val now = clock.now()
        if (day < dayOf(now)) throw ResponseStatusException(HttpStatus.CONFLICT, "The day is over")
        val attempt = attemptRepository.findByUserIdAndDay(requesterId, day)
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "No daily started for that day")
        val guess = SchneaggguessDailyGuess(round, lat, long, points, timeMillis, guessedAt = now)

        attempt.guesses.find { it.round == round }?.let { return sameOrConflict(it, guess) }
        if (round != attempt.guesses.size + 1) {
            throw ResponseStatusException(HttpStatus.CONFLICT, "Guess round ${attempt.guesses.size + 1} first")
        }
        if (pushAsNextGuess(attempt.id, guess)) return guess.toResponse()

        // Another request of the player saved a guess between the read and the write
        val saved = attemptRepository.findByUserIdAndDay(requesterId, day)?.guesses?.find { it.round == round }
            ?: throw ResponseStatusException(HttpStatus.CONFLICT, "Guess the rounds in order")
        return sameOrConflict(saved, guess)
    }

    /**
     * The other players' guesses of [round] on [day], only once the player guessed that round too, so the
     * pins can't give the answer away. Guess positions leave the server only through here. Every
     * friend, then the others with the best points until there are [MAX_PINS] (user 2026-12-22).
     */
    fun othersGuesses(requesterId: ObjectId, day: Long, round: Int): List<SchneaggguessPlayerGuessResponse> {
        val ownGuess = attemptRepository.findByUserIdAndDay(requesterId, day)?.guessOf(round)
        if (ownGuess == null) throw ResponseStatusException(HttpStatus.FORBIDDEN, "Guess this round first")

        val friends = friendsLookupService.getFriends(requesterId).toSet()
        val [ofFriends, ofStrangers] = attemptRepository.findByDay(day)
            .filter { it.userId != requesterId }
            .mapNotNull { attempt -> attempt.guessOf(round)?.let { attempt.userId to it } }
            .partition { (userId, _) -> userId in friends }
        val bestStrangers = ofStrangers
            .sortedWith(compareByDescending<Pair<ObjectId, SchneaggguessDailyGuess>> { it.second.points }.thenBy { it.second.timeMillis })
            .take((MAX_PINS - ofFriends.size).coerceAtLeast(0))
        return (ofFriends + bestStrangers).map { (userId, guess) ->
            SchneaggguessPlayerGuessResponse(
                userId = userId.toHexString(),
                lat = guess.lat,
                long = guess.long,
                points = guess.points,
                timeMillis = guess.timeMillis,
            )
        }
    }

    private fun SchneaggguessDailyAttempt.guessOf(round: Int): SchneaggguessDailyGuess? = guesses.find { it.round == round }

    private fun sameOrConflict(saved: SchneaggguessDailyGuess, sent: SchneaggguessDailyGuess): SchneaggguessDailyGuessResponse {
        if (saved.copy(guessedAt = sent.guessedAt) != sent) {
            throw ResponseStatusException(HttpStatus.CONFLICT, "Round ${sent.round} is already guessed")
        }
        return saved.toResponse()
    }

    /** Only when exactly the earlier rounds are saved, so two requests can't both save a round. */
    private fun pushAsNextGuess(attemptId: ObjectId, guess: SchneaggguessDailyGuess): Boolean =
        mongoTemplate.updateFirst(
            Query(Criteria.where("_id").`is`(attemptId).and("guesses").size(guess.round - 1)),
            Update().push("guesses", guess),
            SchneaggguessDailyAttempt::class.java,
        ).modifiedCount == 1L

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

    private fun SchneaggguessDailyPhoto.toResponse() = SchneaggguessPhotoResponse(
        imageId = imageId,
        url = url,
        lat = lat,
        long = long,
        photographer = photographer,
        mapillaryUrl = mapillaryPageUrl(imageId),
        urlExpiresAt = urlExpiresAt.toEpochMilliseconds(),
        panorama = panorama,
        compassAngle = compassAngle,
    )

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

    /** Account deletion (S19): guesses and the photos a player got are location data. Scores stay, like every game's. */
    fun forgetPlayer(userId: ObjectId) {
        attemptRepository.deleteByUserId(userId)
        photoUpdates.forgetPlayer(userId)
    }

    companion object {
        private val DAILY_ZONE = TimeZone.of("Europe/Vienna")
        private const val MAX_PINS = 50

        /** The day key everywhere in the daily: epoch millis of 00:00 Europe/Vienna. */
        fun dayOf(instant: Instant): Long =
            instant.toLocalDateTime(DAILY_ZONE).date.atStartOfDayIn(DAILY_ZONE).toEpochMilliseconds()
    }
}
