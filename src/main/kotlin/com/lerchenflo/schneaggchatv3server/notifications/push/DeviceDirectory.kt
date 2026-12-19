package com.lerchenflo.schneaggchatv3server.notifications.push

import com.lerchenflo.schneaggchatv3server.authentication.model.RefreshToken
import com.lerchenflo.schneaggchatv3server.repository.RefreshTokenRepository
import com.lerchenflo.schneaggchatv3server.util.LogType
import com.lerchenflo.schneaggchatv3server.util.LoggingService
import org.bson.types.ObjectId
import org.springframework.data.mongodb.core.MongoTemplate
import org.springframework.data.mongodb.core.query.Criteria
import org.springframework.data.mongodb.core.query.Query
import org.springframework.data.mongodb.core.query.Update
import org.springframework.stereotype.Service
import kotlin.jvm.optionals.getOrNull

/**
 * Where a user's devices can be reached. A device is one [RefreshToken] row and its push token sits
 * on that row, so ending a session removes its push target with it. This is the only class that
 * touches the push fields.
 */
@Service
class DeviceDirectory(
    private val refreshTokenRepository: RefreshTokenRepository,
    private val mongoTemplate: MongoTemplate,
    private val loggingService: LoggingService,
) {

    fun targetsOf(userId: ObjectId): List<PushTarget> = targetsOf(listOf(userId)).getOrDefault(userId, emptyList())

    fun targetsOf(userIds: Collection<ObjectId>): Map<ObjectId, List<PushTarget>> =
        refreshTokenRepository.findByUserIdInAndPushTokenIsNotNull(userIds).mapNotNull { row ->
            val provider = row.pushProvider ?: return@mapNotNull null
            val token = row.pushToken?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            PushTarget(row.userId, provider, token, deviceId = row.id)
        }.groupBy { it.userId }

    /**
     * Links [token] to the device that sent it. One token sits on one row only: on an account switch
     * without a clean logout it moves here, so the old account's pushes stop reaching this phone.
     *
     * @param deviceId null for an access token without a device (admin panel)
     * @return false without a device, or when its session is gone. Its access token stays valid for
     * some minutes, and without this check an app that just got logged out would register itself again.
     */
    fun registerPushToken(userId: ObjectId, deviceId: ObjectId?, provider: PushProvider, token: String): Boolean {
        (val id, val pushToken) = deviceId?.let { refreshTokenRepository.findById(it).getOrNull() }?.takeIf { it.userId == userId }
            ?: return false

        if (pushToken != token) {
            linkToDevice(id, provider, token)
            loggingService.log(
                userId = userId,
                logType = when (provider) {
                    PushProvider.FCM -> LogType.FIREBASE_TOKEN_REGISTERED
                    PushProvider.APNS -> LogType.APNS_TOKEN_REGISTERED
                },
            )
        }
        return true
    }

    private fun linkToDevice(deviceId: ObjectId, provider: PushProvider, token: String) {
        val onOtherDevices = Query(Criteria.where("pushToken").`is`(token).and("_id").ne(deviceId))
        mongoTemplate.updateMulti(onOtherDevices, UNSET_PUSH_FIELDS, RefreshToken::class.java)

        mongoTemplate.updateFirst(
            Query(Criteria.where("_id").`is`(deviceId)),
            Update().set("pushToken", token).set("pushProvider", provider),
            RefreshToken::class.java,
        )
    }

    /** The push service says this token is dead. */
    fun clearPushToken(token: String) {
        mongoTemplate.updateMulti(Query(Criteria.where("pushToken").`is`(token)), UNSET_PUSH_FIELDS, RefreshToken::class.java)
    }

    /** Logout names the token of its device. Checks the owner: a request must not unregister someone else. */
    fun clearPushToken(userId: ObjectId, token: String) {
        val owned = Query(Criteria.where("userId").`is`(userId).and("pushToken").`is`(token))
        mongoTemplate.updateMulti(owned, UNSET_PUSH_FIELDS, RefreshToken::class.java)
    }

    private companion object {
        val UNSET_PUSH_FIELDS: Update get() = Update().unset("pushToken").unset("pushProvider")
    }
}
