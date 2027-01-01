@file:OptIn(ExperimentalTime::class)

package com.lerchenflo.schneaggchatv3server.util

import com.lerchenflo.schneaggchatv3server.authentication.AuthController
import com.lerchenflo.schneaggchatv3server.message.MessageLookupService
import com.lerchenflo.schneaggchatv3server.monitoring.ServerMetrics
import com.lerchenflo.schneaggchatv3server.repository.LogRepository
import com.lerchenflo.schneaggchatv3server.repository.MapEntryRepository
import com.lerchenflo.schneaggchatv3server.repository.RefreshTokenRepository
import com.lerchenflo.schneaggchatv3server.repository.UserRepository
import com.lerchenflo.schneaggchatv3server.user.UserLookupService
import org.bson.types.ObjectId
import org.springframework.data.annotation.Id
import org.springframework.data.annotation.TypeAlias
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import org.springframework.data.mongodb.core.index.CompoundIndex
import org.springframework.data.mongodb.core.index.CompoundIndexes
import org.springframework.data.mongodb.core.mapping.Document
import org.springframework.stereotype.Service
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

enum class LogType {
    USER_LOGIN,
    USER_LOGOUT,
    SERVER_START,
    MESSAGE_DELETED,
    POLL_OPTION_DELETED,
    POLL_EDITED,
    GROUP_CREATED,
    GROUP_DELETED,
    FIREBASE_TOKEN_REGISTERED,
    APNS_TOKEN_REGISTERED,
    FRIEND_REQUEST_SENT,
    LOGIN_FAILED,
    EXCEPTION_THROWN,

    //From other repos
    MESSAGE_SENT,
    ACCOUNT_CREATED,


    //Map
    MAP_ENTRY_CREATED,
    MAP_ENTRY_EDITED,
    MAP_ENTRY_DELETED,
    MAP_ENTRY_REVERTED,

    //Group extensions
    CHAT_EXTENSION_CREATED,
    CHAT_EXTENSION_EDITED,
    CHAT_EXTENSION_DELETED,
    CHAT_EXTENSION_ITEM_CREATED,
    CHAT_EXTENSION_ITEM_EDITED,
    CHAT_EXTENSION_ITEM_DELETED,

    //Games
    GAME_SCORE_SUBMITTED,

    //Feedback board
    FEEDBACK_CREATED,
    FEEDBACK_DELETED,
    FEEDBACK_COMMENT_CREATED,
    FEEDBACK_COMMENT_DELETED,
    FEEDBACK_STATUS_CHANGED,
    FEEDBACK_EDITED,
    FEEDBACK_COMMENT_EDITED,

    ACCOUNT_DELETION_EMAIL_SENT,
    EMAIL_VERIFICATION_EMAIL_SENT,
    PASSWORD_RESET_EMAIL_SENT,

    //Wake
    WAKE_SENT,

    // A push to this user failed on the server side (FCM/APNs). Kept apart from EXCEPTION_THROWN,
    // which counts the bugs a user hit (recap beta-tester ranking): a push failure is not their bug.
    PUSH_FAILED
}

/**
 * One thing a user did or that was done for them (login, mail sent, failed push), see [LogType]. Feeds stats and
 * the recap. Technical log lines are [com.lerchenflo.schneaggchatv3server.monitoring.model.AppLog].
 */
@TypeAlias("log")
@Document("server_user_logs")
@CompoundIndexes(
    CompoundIndex(name = "logtype_userid_timestamp_idx", def = "{'logType': 1, 'userId': 1, 'timestamp': -1}"),
    // Backs the admin panel's unfiltered "all logs" view.
    CompoundIndex(name = "timestamp_idx", def = "{'timestamp': -1}"),
    // Backs the admin log viewer's "sort by user" over all log types, which the logType-prefixed
    // index above cannot serve.
    CompoundIndex(name = "userid_timestamp_idx", def = "{'userId': 1, 'timestamp': -1}"),
)
data class Log(
    @Id val id: ObjectId = ObjectId.get(),
    val userId: ObjectId?,
    val logType: LogType,
    val message : String? = null,
    val timestamp: Instant = Clock.System.now(),
)

/** One row of the admin "error / event logs" view. */
data class LogEntryResponse(
    val id: String,
    val userId: String?,
    val username: String?,
    val logType: LogType,
    val message: String?,
    val timestamp: Long,
)

data class LogPage(
    val entries: List<LogEntryResponse>,
    val moreEntries: Boolean,
)

/** Sortable columns of the admin log viewer. */
enum class LogSort(val field: String) {
    DATE("timestamp"),
    USER("userId"),
    TYPE("logType"),
}

@Service
class LoggingService(
    private val logRepository: LogRepository,
    private val messageLookupService: MessageLookupService,
    private val userRepository: UserRepository,
    private val mapEntryRepository: MapEntryRepository,
    private val refreshTokenRepository: RefreshTokenRepository,
    private val userLookupService: UserLookupService,

    ) {

    init {
        log(
            userId = null,
            logType = LogType.SERVER_START,
        )
    }


    fun log(userId: ObjectId?, logType: LogType, message: String? = null) {
        if (logType == LogType.USER_LOGIN) ServerMetrics.logins.incrementAndGet()
        logRepository.save(
            Log(
                userId = userId,
                logType = logType,
                message = message,
            )
        )
    }

    fun getStats() : Map<String, Long> {
        val stats = LogType.entries.associate { logType ->

            when (logType) {
                LogType.MESSAGE_SENT -> logType.name to messageLookupService.count()
                LogType.ACCOUNT_CREATED -> logType.name to userRepository.count()
                LogType.MAP_ENTRY_CREATED -> logType.name to mapEntryRepository.count()
                else -> logType.name to logRepository.countByLogType(logType)
            }
        }

        return stats
    }

    fun getLastLogByLogtype(logType: LogType, userId: ObjectId?): Log? {
        return logRepository.findFirstByLogTypeAndUserIdOrderByTimestampDesc(logType, userId)
    }

    /**
     * Optionally filtered to one [LogType] and sorted by any [LogSort] column. Powers the admin
     * "logs" tab. Timestamp is always the secondary key so rows of one user (or one type) stay in
     * chronological order within their group.
     */
    fun getLogs(logType: LogType?, sort: LogSort, ascending: Boolean, page: Int, pageSize: Int): LogPage {
        val direction = if (ascending) Sort.Direction.ASC else Sort.Direction.DESC
        val order = if (sort == LogSort.DATE) {
            Sort.by(direction, LogSort.DATE.field)
        } else {
            Sort.by(direction, sort.field).and(Sort.by(Sort.Direction.DESC, LogSort.DATE.field))
        }

        val pageable = PageRequest.of(page, pageSize, order)
        val result = if (logType != null) {
            logRepository.findByLogType(logType, pageable)
        } else {
            logRepository.findAll(pageable)
        }

        // One batched lookup for the whole page instead of one per row.
        val usernames = userLookupService
            .findAllById(result.content.mapNotNull { it.userId }.distinct())
            .associate { it.id to it.username }

        val entries = result.content.map { entry ->
            LogEntryResponse(
                id = entry.id.toHexString(),
                userId = entry.userId?.toHexString(),
                username = entry.userId?.let { usernames[it] },
                logType = entry.logType,
                message = entry.message,
                timestamp = entry.timestamp.toEpochMilliseconds(),
            )
        }

        return LogPage(entries = entries, moreEntries = result.hasNext())
    }

    /**
     * Active devices grouped by [AuthController.DEVICETYPE], keyed by enum name for the same
     * reason [getStats] is String-keyed - it goes straight into a Thymeleaf
     * `${deviceCounts['ANDROID']}` lookup. One unexpired session row = one logged-in device
     * (rotation is in place, login dedups per device - see `RefreshToken`). Tokens issued before
     * `deviceType` existed have it `null`; those are counted under "UNKNOWN" rather than
     * silently dropped.
     */
    fun getActiveDeviceCount(): Map<String, Long> {
        val now = Clock.System.now()

        val byType = AuthController.DEVICETYPE.entries.associate { deviceType ->
            deviceType.name to refreshTokenRepository.countByDeviceTypeAndExpiresAtAfter(deviceType, now)
        }

        return byType + ("UNKNOWN" to refreshTokenRepository.countByDeviceTypeIsNullAndExpiresAtAfter(now))
    }
}