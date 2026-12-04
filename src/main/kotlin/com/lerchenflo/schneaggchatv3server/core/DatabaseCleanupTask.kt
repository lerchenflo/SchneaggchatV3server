package com.lerchenflo.schneaggchatv3server.core

import com.lerchenflo.schneaggchatv3server.authentication.DeviceSessions
import com.lerchenflo.schneaggchatv3server.chat.ChatService
import com.lerchenflo.schneaggchatv3server.monitoring.AppLogService
import com.lerchenflo.schneaggchatv3server.monitoring.RequestCountService
import com.lerchenflo.schneaggchatv3server.monitoring.ServerMetricsService
import com.lerchenflo.schneaggchatv3server.repository.UserLocationRepository
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import kotlin.time.Clock

@Component
class DatabaseCleanupTask(
    private val deviceSessions: DeviceSessions,
    private val userLocationRepository: UserLocationRepository,
    private val chatService: ChatService,
    private val appLogService: AppLogService,
    private val serverMetricsService: ServerMetricsService,
    private val requestCountService: RequestCountService,
) {

    /**
     * Runs every minute and clears old database entries for user locations,
     * refresh tokens, and deletes expired GROUP chats (and their connected event, if any)
     * whose expiry timer has passed.
     */
    @Scheduled(fixedDelay = 60_000)
    fun cleanDatabasePeriodically() {
        // Rotated-away tokens need no sweep: rotation happens in place, the old hash just moves to
        // previousHashedToken on the same row. Can't rely on the @Indexed TTL index on expiresAt
        // (see RefreshTokenRepository.deleteByExpiresAtBefore).
        deviceSessions.endExpired()


        val deletedUserlocationsCount = userLocationRepository.deleteByExpiresAtBefore(Clock.System.now())
        /*if (deletedUserlocationsCount > 0) {
            AppLogger.info("Deleted ${deletedUserlocationsCount} user locations")
        }*/

        chatService.deleteExpiredChats()

        //Monitoring dashboard data (31 days)
        appLogService.deleteExpired()
        serverMetricsService.deleteExpired()
        //Request counts per endpoint (90 days)
        requestCountService.deleteExpired()
    }
}