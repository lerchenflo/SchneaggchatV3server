package com.lerchenflo.schneaggchatv3server.games.schneaggguess

import com.lerchenflo.schneaggchatv3server.games.schneaggguess.MapillaryClient.PhotoUrl
import com.lerchenflo.schneaggchatv3server.util.AppLogger
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.stereotype.Component
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant
import kotlin.time.toJavaDuration

/**
 * Fresh photo URLs for a game (S3): a URL is reused from Redis for up to [MAX_CACHE_TIME], and never
 * once less than [MIN_VALIDITY_LEFT] of its own life is left, so a saved game can still be resumed.
 * Without Redis every URL comes from Mapillary.
 */
@Component
class SchneaggguessPhotoUrls(
    private val mapillaryClient: MapillaryClient,
    private val redis: StringRedisTemplate,
) {

    /** Replaced in tests. */
    internal var clock: Clock = Clock.System

    /** URLs of the images Mapillary still publishes; null when Mapillary can't be asked. */
    fun urlsFor(imageIds: List<String>): Map<String, PhotoUrl>? {
        val cached = readCache(imageIds)
        val missing = imageIds.filter { it !in cached }
        if (missing.isEmpty()) return cached

        val fetched = mapillaryClient.photoUrls(missing) ?: return null
        fetched.forEach { (imageId, url) -> writeCache(imageId, url) }
        return cached + fetched
    }

    private fun readCache(imageIds: List<String>): Map<String, PhotoUrl> = try {
        val values = redis.opsForValue().multiGet(imageIds.map(::key)).orEmpty()
        imageIds.zip(values).mapNotNull { (imageId, value) -> value?.let(::decode)?.let { imageId to it } }.toMap()
    } catch (e: Exception) {
        AppLogger.warn("Schneaggguess photo URL cache not read: ${e.message}", tag = "schneaggguess_url_cache_failed")
        emptyMap()
    }

    private fun writeCache(imageId: String, url: PhotoUrl) {
        val keepFor = minOf(MAX_CACHE_TIME, url.expiresAt - clock.now() - MIN_VALIDITY_LEFT)
        if (keepFor <= Duration.ZERO) return
        try {
            redis.opsForValue().set(key(imageId), "${url.expiresAt.epochSeconds} ${url.url}", keepFor.toJavaDuration())
        } catch (e: Exception) {
            AppLogger.warn("Schneaggguess photo URL cache not written: ${e.message}", tag = "schneaggguess_url_cache_failed")
        }
    }

    private fun decode(value: String): PhotoUrl? {
        val (expiresAt, url) = value.split(' ', limit = 2).takeIf { it.size == 2 } ?: return null
        return expiresAt.toLongOrNull()?.let { PhotoUrl(url = url, expiresAt = Instant.fromEpochSeconds(it)) }
    }

    private fun key(imageId: String) = "schneaggguess:url:$imageId"

    private companion object {
        val MAX_CACHE_TIME = 20.days
        val MIN_VALIDITY_LEFT = 1.days
    }
}
