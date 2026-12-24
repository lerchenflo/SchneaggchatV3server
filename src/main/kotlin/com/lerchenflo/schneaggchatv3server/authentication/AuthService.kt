@file:OptIn(ExperimentalTime::class)

package com.lerchenflo.schneaggchatv3server.authentication

import com.lerchenflo.schneaggchatv3server.authentication.model.LoginAlert
import com.lerchenflo.schneaggchatv3server.authentication.model.RefreshToken
import com.lerchenflo.schneaggchatv3server.authentication.model.SessionResponse
import com.lerchenflo.schneaggchatv3server.authentication.model.toSessionResponse
import com.lerchenflo.schneaggchatv3server.core.security.HashEncoder
import com.lerchenflo.schneaggchatv3server.core.security.JwtService
import com.lerchenflo.schneaggchatv3server.core.security.ratelimit.RateLimitProperties
import com.lerchenflo.schneaggchatv3server.core.security.ratelimit.RateLimitService
import com.lerchenflo.schneaggchatv3server.core.security.ratelimit.RateLimitTier
import com.lerchenflo.schneaggchatv3server.notifications.push.DeviceDirectory
import com.lerchenflo.schneaggchatv3server.repository.RefreshTokenRepository
import com.lerchenflo.schneaggchatv3server.user.UserLookupService
import com.lerchenflo.schneaggchatv3server.user.usermodel.PersonalUserSettings
import com.lerchenflo.schneaggchatv3server.user.usermodel.SeenState
import com.lerchenflo.schneaggchatv3server.user.usermodel.User
import com.lerchenflo.schneaggchatv3server.util.*
import org.bson.types.ObjectId
import org.springframework.dao.DuplicateKeyException
import org.springframework.data.mongodb.core.FindAndModifyOptions
import org.springframework.data.mongodb.core.MongoTemplate
import org.springframework.data.mongodb.core.query.Criteria
import org.springframework.data.mongodb.core.query.Query
import org.springframework.data.mongodb.core.query.Update
import org.springframework.http.HttpStatus
import org.springframework.http.HttpStatusCode
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.stereotype.Service
import org.springframework.web.multipart.MultipartFile
import org.springframework.web.server.ResponseStatusException
import java.security.MessageDigest
import java.util.*
import java.util.Locale.getDefault
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

@Service
class AuthService(
    private val jwtService: JwtService,
    private val userLookupService: UserLookupService,

    private val hashEncoder: HashEncoder,
    private val refreshTokenRepository: RefreshTokenRepository,
    private val loggingService: LoggingService,
    private val emailService: EmailService,
    private val imageManager: ImageManager,
    private val rateLimitService: RateLimitService,
    private val rateLimitProperties: RateLimitProperties,
    private val deviceSessions: DeviceSessions,
    private val deviceDirectory: DeviceDirectory,

    private val mongoTemplate: MongoTemplate,
) {

    data class TokenPair(
        val accessToken: String,
        /** Empty only for an admin panel (WEB) login, which gets no session - see [login]. */
        val refreshToken: String,
    )

    /** Request details that only matter for the login-alert mail, kept out of the login signature. */
    data class LoginClientInfo(
        val userAgent: String? = null,
        val acceptLanguage: String? = null,
    )

    fun register(username: String, password: String, email: String, birthdate: String, profilePic: MultipartFile, phoneNumber: String? = null, language: String? = null) : User {

        require(!ValidationUtils.containsAdmin(username)) { "Username must not contain \"admin\"" }
        require(ValidationUtils.validateUsername(username)) { "Username invalid" }
        require(ValidationUtils.validatePassword(password)) { "Password invalid" }
        require(ValidationUtils.validateEmail(email)) { "Email invalid" }
        require(ValidationUtils.validateBirthdate(birthdate)) { "Birthdate invalid" }
        require(ValidationUtils.validatePicture(profilePic)) { "Picture invalid" }
        phoneNumber?.let {
            require(ValidationUtils.validatePhoneNumber(phoneNumber)) { "Phone number invalid" }
        }
        require(language == null || language.length <= 40) { "Language invalid" }

        userLookupService.checkExistingUser(username, email)

        val now = Clock.System.now()

        val user = User(
            username = username.trim().lowercase(getDefault()),
            hashedPassword = hashEncoder.encode(password),
            email = email,
            userDescription = "",
            userStatus = "",
            birthDate = birthdate,
            phoneNumber = phoneNumber?.ifBlank { null },
            createdAt = now,
            updatedAt = now,
            // lastContributePopupShown is seeded to registration time so the contribute popup
            // first appears one full interval (see ChatSelector.CONTRIBUTE_POPUP_INTERVAL_MILLIS)
            // after signup, rather than immediately.
            settings = PersonalUserSettings(
                language = language?.ifBlank { null } ?: PersonalUserSettings().language,
                seen = SeenState(lastContributePopupShown = now.toEpochMilliseconds()),
            )
        )

        //Save users profilepicture
        imageManager.saveProfilePic(
            image = profilePic,
            userId = user.id.toHexString(),
            group = false
        )

        return try {
            userLookupService.save(user)
        } catch (e: DuplicateKeyException) {
            // A second registration got past checkExistingUser at the same moment
            imageManager.deleteProfilePic(user.id.toHexString(), group = false)
            throw ResponseStatusException(HttpStatus.CONFLICT, "A user with this username or email already exists")
        }
    }

    /** @param username the username or the email address of the account, trimmed and in lower case */
    fun login(
        username: String,
        password: String,
        deviceName: String,
        devicetype: AuthController.DEVICETYPE,
        ip: String? = null,
        clientInfo: LoginClientInfo = LoginClientInfo(),
    ) : TokenPair {

        val attempt = "Login attempt: username=${username.take(100)} ip=$ip device=$deviceName ($devicetype)"

        //A username never contains '@' (ValidationUtils.validateUsername), so with one it is an email.
        val user = if ('@' in username) userLookupService.findByEmail(username) else userLookupService.findByUsername(username)

        //Username and email of an account share one throttle, otherwise they would give twice the guesses.
        val throttledName = user?.username ?: username

        try {
            requireLoginAttemptsRemaining(throttledName)
        } catch (e: ResponseStatusException) {
            AppLogger.warn("$attempt | FAILED: ${e.reason}", tag = "login_failed")
            throw e
        }

        //A missing user and a wrong password are one path: both are a failed attempt against this
        //name, and both must answer the same way so the caller can't enumerate accounts.
        if (user == null || !hashEncoder.matches(password, user.hashedPassword)) {
            AppLogger.warn("$attempt | FAILED: ${if (user == null) "unknown username or email" else "wrong password"}", tag = "login_failed")
            recordFailedLogin(throttledName, user?.id, ip)
            throw BadCredentialsException("Invalid credentials")
        }

        //Read before the new login is logged: the alert mail is throttled on the gap between logins.
        val previousLoginAt = loggingService.getLastLogByLogtype(LogType.USER_LOGIN, user.id)?.timestamp

        //Valid credentials entered - log the login only now, otherwise every failed attempt against
        //a real username would be counted as a successful login in stats and the admin log viewer.
        loggingService.log(
            userId = user.id,
            logType = LogType.USER_LOGIN
        )

        //The admin panel keeps only the access token in memory and logs in again once it expires
        //(see chefdev.js), so it gets no refresh token and no session row: nothing long-lived is
        //issued that it would only throw away, and it never shows up in the device list.
        if (devicetype == AuthController.DEVICETYPE.WEB) {
            AppLogger.success("$attempt | SUCCESS (access token only)")
            sendLoginAlert(user, deviceName, devicetype, newDevice = false, ip, clientInfo, previousLoginAt)
            return TokenPair(accessToken = jwtService.generateAccessToken(user.id.toHexString()), refreshToken = "")
        }

        val newRefreshToken = jwtService.generateRefreshToken(user.id.toHexString())

        // Login dedup: reuse this device's existing session row (rotate it in place) instead of
        // inserting a second one, so the collection keeps exactly one row per logged-in device.
        // Blank device names are never dedup'd - they can't identify a device. If the in-place
        // rotation loses a (very unlikely) race with a concurrent refresh of the same row, fall
        // back to inserting a fresh row; the duplicate ages out via the expiresAt sweep.
        val existing = if (deviceName.isNotBlank()) {
            refreshTokenRepository.findFirstByUserIdAndDeviceNameAndDeviceTypeOrderByCreatedAtDesc(
                userId = user.id,
                deviceName = deviceName,
                deviceType = devicetype,
            )
        } else null

        val session = existing?.let { rotateTokenRow(user.id, it.hashedToken, newRefreshToken, deviceName, devicetype) }
            ?: storeRefreshToken(
                userId = user.id,
                rawRefreshToken = newRefreshToken,
                deviceName = deviceName,
                devicetype = devicetype,
            )

        AppLogger.success("$attempt | SUCCESS${if (existing == null) " (new device)" else ""}")

        sendLoginAlert(user, deviceName, devicetype, newDevice = existing == null, ip, clientInfo, previousLoginAt)

        return TokenPair(
            accessToken = jwtService.generateAccessToken(user.id.toHexString(), session.id.toHexString()),
            refreshToken = newRefreshToken
        )
    }

    /**
     * Tells the owner about the sign-in. @Async, so this returns at once; the mail itself is
     * best-effort and must never turn a valid login into an error.
     */
    private fun sendLoginAlert(
        user: User,
        deviceName: String,
        devicetype: AuthController.DEVICETYPE,
        newDevice: Boolean,
        ip: String?,
        clientInfo: LoginClientInfo,
        previousLoginAt: Instant?,
    ) {
        runCatching {
            emailService.sendLoginAlertEmail(
                LoginAlert(
                    user = user,
                    deviceName = deviceName,
                    deviceType = devicetype,
                    newDevice = newDevice,
                    ip = ip,
                    userAgent = clientInfo.userAgent,
                    acceptLanguage = clientInfo.acceptLanguage,
                    loginTime = Clock.System.now(),
                    previousLoginAt = previousLoginAt,
                )
            )
        }.onFailure { AppLogger.warn("Could not schedule login alert mail: ${it.message}", user = user.id, tag = "schedule_login_alert_failed") }
    }

    /**
     * Ends a device session. Idempotent on purpose: a client pressing logout must never be left
     * holding a session it cannot drop, so an unknown, expired or already rotated token is a no-op
     * rather than an error.
     *
     * The session to end is identified by the refresh token itself - it is signed by this server,
     * so presenting it is proof enough to kill it (one signed with the old secret also has to be in the
     * database, see JwtService.readRefreshToken). [authenticatedUserId] only carries an
     * [allDevices] logout whose client no longer has a usable refresh token. The access token
     * already issued stays valid until it expires (see JwtService.accessTokenValidityMs); there is
     * no access token blacklist.
     *
     * The device's push target goes with the session, otherwise a logged out device keeps receiving
     * notifications for the account it just left. [notificationToken] matters when the client has no
     * usable refresh token left: its session row stays then, but stops being a push target.
     */
    fun logout(
        refreshToken: String?,
        allDevices: Boolean,
        notificationToken: String?,
        isAndroid: Boolean?,
        authenticatedUserId: ObjectId?,
    ) {
        val claims = refreshToken?.let { jwtService.readRefreshToken(it) }
            ?.takeIf { (val userId, val signedWithOldSecret) ->
                !signedWithOldSecret || deviceSessions.hasRefreshToken(ObjectId(
                    userId
                ), hashToken(refreshToken)) }
        val validRefreshToken = refreshToken?.takeIf { claims != null }
        val tokenUserId = claims?.let { ObjectId(it.userId) }

        //No credential left: a device whose session already ended, its push target went with it
        val userId = tokenUserId ?: authenticatedUserId ?: return

        val endedSessions = when {
            allDevices -> deviceSessions.endAll(userId)
            validRefreshToken != null -> deviceSessions.endByRefreshToken(userId, hashToken(validRefreshToken))
            else -> 0L
        }

        if (!allDevices && notificationToken != null) {
            deviceDirectory.clearPushToken(userId, notificationToken)
        }

        loggingService.log(
            userId = userId,
            logType = LogType.USER_LOGOUT,
            message = if (allDevices) "all devices | $endedSessions sessions ended" else null,
        )
    }

    /**
     * The user's logged-in devices (unexpired session rows), most recently active first.
     */
    fun getSessions(userId: ObjectId): List<SessionResponse> {
        return refreshTokenRepository.findByUserIdAndExpiresAtAfterOrderByCreatedAtDesc(userId, Clock.System.now())
            .map { it.toSessionResponse() }
            .sortedByDescending { it.lastUsedAt }
    }

    /**
     * Logs one of the user's devices out remotely. The device keeps its current access token until
     * it expires (see JwtService.accessTokenValidityMs), then its refresh is rejected and it logs
     * itself out. Answers 404 for a session that doesn't exist or belongs to someone else.
     */
    fun endSession(userId: ObjectId, sessionId: ObjectId) {
        if (!deviceSessions.endDevice(userId, sessionId)) {
            throw ResponseStatusException(HttpStatusCode.valueOf(404), "Session not found")
        }

        loggingService.log(
            userId = userId,
            logType = LogType.USER_LOGOUT,
            message = "remote | session $sessionId ended from device list",
        )
    }

    private fun loginThrottleKey(username: String) = "rl:auth-user:${username.take(100)}"

    /**
     * Per-account login throttle. The IP tiers in RateLimitFilter can be spread across source
     * addresses, so they alone don't stop a distributed password guessing run against one account -
     * this bucket is keyed on the account being guessed instead.
     *
     * Only failed attempts are charged (see [recordFailedLogin]), so a user who knows their password
     * is never throttled by their own logins. While an account is under a sustained attack its owner
     * is locked out too, for at most one refill period - accepted, because the alternative is
     * leaving the account guessable.
     */
    private fun requireLoginAttemptsRemaining(username: String) {
        if (!rateLimitProperties.enabled) return

        val remaining = try {
            rateLimitService.availableTokens(loginThrottleKey(username), RateLimitTier.AUTH_USER)
        } catch (e: Exception) {
            //Fail closed: without a working limiter there is nothing bounding password guesses.
            AppLogger.warn("Login throttle unavailable, rejecting login: ${e.message}", tag = "check_login_throttle_unavailable")
            throw ResponseStatusException(HttpStatusCode.valueOf(503), "Login temporarily unavailable")
        }

        if (remaining <= 0) {
            val limit = rateLimitProperties.authUser
            AppLogger.warn(
                "RATELIMIT AUTH_USER exceeded, 429 for login | username=${username.take(100)} " +
                        "(more than ${limit.capacity} failed logins per ${limit.refillPeriod})",
                tag = "exceed_login_rate_limit",
            )
            throw ResponseStatusException(
                HttpStatusCode.valueOf(429),
                "Too many failed login attempts for this account. Please try again later."
            )
        }

        if (rateLimitProperties.debugLogging) {
            AppLogger.debug(
                "RATELIMIT AUTH_USER username=${username.take(100)} " +
                        "$remaining/${rateLimitProperties.authUser.capacity} login attempts left"
            )
        }
    }

    private fun recordFailedLogin(username: String, userId: ObjectId?, ip: String?) {
        if (rateLimitProperties.enabled) {
            try {
                val probe = rateLimitService.tryConsume(loginThrottleKey(username), RateLimitTier.AUTH_USER)
                if (rateLimitProperties.debugLogging) {
                    AppLogger.debug(
                        "RATELIMIT AUTH_USER charged a failed login | username=${username.take(100)} " +
                                "${probe.remainingTokens}/${rateLimitProperties.authUser.capacity} attempts left"
                    )
                }
            } catch (e: Exception) {
                AppLogger.warn("Could not record failed login attempt: ${e.message}", tag = "record_failed_login_failed")
            }
        }

        //userId is null when the username doesn't exist - the row is still worth keeping, it is what
        //makes a guessing run visible in the admin log viewer.
        loggingService.log(
            userId = userId,
            logType = LogType.LOGIN_FAILED,
            message = "username=${username.take(100)}${if (ip != null) " | ip=$ip" else ""}",
        )
    }


    fun refresh(refreshToken: String, deviceName: String, devicetype: AuthController.DEVICETYPE) : TokenPair {

        //Check if the token is in a correct format and issued by this server, and get the user it was
        //issued to. Below it only counts when a session row holds its hash, also with the old secret.
        val userId = jwtService.readRefreshToken(refreshToken)?.userId
            ?: throw ResponseStatusException(HttpStatusCode.valueOf(401) ,"Invalid refresh token")

        //find the user to the userid (If no user is found exception is thrown)
        val user = userLookupService.findById(userId)
            ?: throw ResponseStatusException(HttpStatusCode.valueOf(401) ,"Invalid refresh token")

        //Create a hash from the token to compare to the db entry
        val oldTokenHashed = hashToken(refreshToken)

        val newRefreshToken = jwtService.generateRefreshToken(userId)

        // Atomically rotate this device's session row in place: hashedToken -> new hash,
        // previousHashedToken -> the hash just presented. Exactly one concurrent caller can win
        // this findAndModify; everyone else falls through to replay recovery below.
        val claimed = rotateTokenRow(user.id, oldTokenHashed, newRefreshToken, deviceName, devicetype)

        if (claimed != null) {
            return TokenPair(
                accessToken = jwtService.generateAccessToken(userId, claimed.id.toHexString()),
                refreshToken = newRefreshToken
            )
        }

        // No row holds this hash as its current token. Either the client lost a previous refresh
        // response (or lost the race against a concurrent refresh) and is replaying the token
        // that was already rotated away - then a row still holds it as previousHashedToken and we
        // return that row's current raw token - or the token is genuinely dead (logged out,
        // expired row swept, password changed) and the 401 below is correct.
        val recovery = refreshTokenRepository.findByUserIdAndPreviousHashedToken(
            userId = user.id,
            previousHashedToken = oldTokenHashed,
        ).maxByOrNull { it.createdAt }

        if (recovery?.rawToken != null) {
            AppLogger.success("TOKENREFRESH replay: returned current token", user = user.id)

            return TokenPair(
                accessToken = jwtService.generateAccessToken(userId, recovery.id.toHexString()),
                refreshToken = recovery.rawToken
            )
        }

        AppLogger.warn("TOKENREFRESH: Unknown token", user = user.id, tag = "refresh_token_unknown")
        throw ResponseStatusException(HttpStatusCode.valueOf(401), "Invalid refresh token")
    }

    /**
     * Atomic in-place rotation of the session row whose current hash is [expectedCurrentHash].
     * Returns the row as it was BEFORE the update, or null if no row matched (someone else
     * rotated it first, or it never existed). Sliding expiry: every rotation pushes
     * [RefreshToken.expiresAt] out by the full refresh validity.
     */
    private fun rotateTokenRow(
        userId: ObjectId,
        expectedCurrentHash: String,
        newRawToken: String,
        deviceName: String,
        devicetype: AuthController.DEVICETYPE,
    ): RefreshToken? {
        val query = Query().addCriteria(
            Criteria.where("userId").`is`(userId)
                .and("hashedToken").`is`(expectedCurrentHash)
        )

        val update = Update()
            .set("previousHashedToken", expectedCurrentHash)
            .set("hashedToken", hashToken(newRawToken))
            .set("rawToken", newRawToken)
            .set("expiresAt", Instant.fromEpochMilliseconds(Clock.System.now().toEpochMilliseconds() + jwtService.refreshTokenValidityMs))
            .set("deviceName", deviceName)
            .set("deviceType", devicetype)
            .set("lastUsedAt", Clock.System.now())

        return mongoTemplate.findAndModify(
            query,
            update,
            FindAndModifyOptions.options().returnNew(false),
            RefreshToken::class.java
        )
    }


    private fun storeRefreshToken(userId: ObjectId, rawRefreshToken: String, deviceName: String, devicetype: AuthController.DEVICETYPE): RefreshToken {

        val hashed = hashToken(rawRefreshToken)
        val expiryMs = jwtService.refreshTokenValidityMs
        val expiresAt = Clock.System.now().toEpochMilliseconds() + expiryMs

        return refreshTokenRepository.save(
            RefreshToken(
                userId = userId,
                hashedToken = hashed,
                rawToken = rawRefreshToken,
                expiresAt = Instant.fromEpochMilliseconds(expiresAt),
                deviceName = deviceName,
                deviceType = devicetype,
                lastUsedAt = Clock.System.now(),
            )
        )
    }

    private fun hashToken(token: String) : String {
        val digest = MessageDigest.getInstance("SHA-256")
        val hashedBytes = digest.digest(token.encodeToByteArray())
        return Base64.getEncoder().encodeToString(hashedBytes)
    }



}