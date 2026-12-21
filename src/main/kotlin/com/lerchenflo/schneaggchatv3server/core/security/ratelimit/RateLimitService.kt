package com.lerchenflo.schneaggchatv3server.core.security.ratelimit

import io.github.bucket4j.Bandwidth
import io.github.bucket4j.BucketConfiguration
import io.github.bucket4j.ConsumptionProbe
import com.lerchenflo.schneaggchatv3server.util.AppLogger
import io.github.bucket4j.distributed.proxy.ProxyManager
import org.bson.types.ObjectId
import org.springframework.http.HttpStatusCode
import org.springframework.stereotype.Service
import org.springframework.web.server.ResponseStatusException

enum class RateLimitTier {
    IP, USER, AUTH, AUTH_REFRESH, AUTH_USER,

    // Per-user action limits for the feedback board, consumed in FeedbackService.
    FEEDBACK_CREATE, FEEDBACK_COMMENT, FEEDBACK_VOTE, FEEDBACK_EDIT,

    // Schneaggguess game starts (region and daily), consumed in SchneaggguessService.
    SCHNEAGGGUESS_START,
}

@Service
class RateLimitService(
    private val proxyManager: ProxyManager<String>,
    private val properties: RateLimitProperties
) {
    fun tryConsume(key: String, tier: RateLimitTier): ConsumptionProbe =
        proxyManager.builder()
            .build(key) { buildConfig(tier) }
            .tryConsumeAndReturnRemaining(1)

    /**
     * Per-user action limit on top of the global IP/USER tiers in RateLimitFilter. Fails open when
     * Redis is unavailable, matching the filter's behaviour for non-auth paths.
     */
    fun requireWithinUserLimit(userId: ObjectId, tier: RateLimitTier) {
        if (!properties.enabled) return

        val key = "rl:${tier.name.lowercase()}:${userId.toHexString()}"
        val probe = try {
            tryConsume(key, tier)
        } catch (e: Exception) {
            AppLogger.warn("RATELIMIT ${tier.name} unavailable, failing open: ${e.message}", user = userId, tag = "check_user_rate_limit_unavailable")
            return
        }

        if (!probe.isConsumed) {
            val limit = properties.tierConfig(tier)
            AppLogger.warn(
                "RATELIMIT ${tier.name} exceeded (more than ${limit.capacity} per ${limit.refillPeriod}), 429",
                user = userId,
                tag = "exceed_user_rate_limit",
            )
            throw ResponseStatusException(HttpStatusCode.valueOf(429), "Too many requests. Please try again later.")
        }
    }

    /** Reads a bucket without consuming from it - for limits that are only charged on failure. */
    fun availableTokens(key: String, tier: RateLimitTier): Long =
        proxyManager.builder()
            .build(key) { buildConfig(tier) }
            .availableTokens

    private fun buildConfig(tier: RateLimitTier): BucketConfiguration {
        val tc = properties.tierConfig(tier)
        return BucketConfiguration.builder()
            .addLimit(
                Bandwidth.builder()
                    .capacity(tc.capacity)
                    .refillGreedy(tc.capacity, tc.refillPeriod)
                    .build()
            )
            .build()
    }
}
