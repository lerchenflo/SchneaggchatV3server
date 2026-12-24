@file:OptIn(ExperimentalTime::class)

package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.authentication.AuthController
import com.lerchenflo.schneaggchatv3server.authentication.AuthService
import com.lerchenflo.schneaggchatv3server.authentication.DeviceSessions
import com.lerchenflo.schneaggchatv3server.authentication.EmailService
import com.lerchenflo.schneaggchatv3server.authentication.model.LoginAlert
import com.lerchenflo.schneaggchatv3server.authentication.model.RefreshToken
import com.lerchenflo.schneaggchatv3server.core.security.HashEncoder
import com.lerchenflo.schneaggchatv3server.core.security.JwtService
import com.lerchenflo.schneaggchatv3server.core.security.ratelimit.RateLimitProperties
import com.lerchenflo.schneaggchatv3server.core.security.ratelimit.RateLimitService
import com.lerchenflo.schneaggchatv3server.notifications.push.DeviceDirectory
import com.lerchenflo.schneaggchatv3server.repository.RefreshTokenRepository
import com.lerchenflo.schneaggchatv3server.user.UserLookupService
import com.lerchenflo.schneaggchatv3server.user.usermodel.User
import com.lerchenflo.schneaggchatv3server.util.ImageManager
import com.lerchenflo.schneaggchatv3server.util.Log
import com.lerchenflo.schneaggchatv3server.util.LogType
import com.lerchenflo.schneaggchatv3server.util.LoggingService
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.bson.types.ObjectId
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.data.mongodb.core.MongoTemplate
import org.springframework.data.mongodb.core.query.Update
import org.springframework.web.server.ResponseStatusException
import java.security.MessageDigest
import java.util.*
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * Unit tests for the in-place refresh token rotation in [AuthService]: winner rotates the device's
 * session row atomically, a replaying client (lost response / lost race) recovers the current
 * token via `previousHashedToken`, everything else gets a 401. Uses a real [JwtService] so tokens
 * are actually generated and validated; Mongo access is mocked.
 */
class AuthServiceTokenRotationTest {

    private val oldSecret = "old-unit-test-secret-with-at-least-32-bytes-of-entropy!"
    private val jwtService = JwtService(
        jwtSecret = "unit-test-secret-with-at-least-32-bytes-of-entropy!",
        oldJwtSecret = oldSecret,
        apnsDebug = false,
    )

    /** The server before the secret was changed. */
    private val jwtServiceBefore = JwtService(jwtSecret = oldSecret, oldJwtSecret = "", apnsDebug = false)

    private val userLookupService = mockk<UserLookupService>()
    private val hashEncoder = mockk<HashEncoder>()
    private val refreshTokenRepository = mockk<RefreshTokenRepository>(relaxed = true)
    private val loggingService = mockk<LoggingService>(relaxed = true)
    private val emailService = mockk<EmailService>(relaxed = true)
    private val imageManager = mockk<ImageManager>(relaxed = true)
    private val mongoTemplate = mockk<MongoTemplate>()
    private val rateLimitService = mockk<RateLimitService>(relaxed = true)
    private val deviceSessions = mockk<DeviceSessions>(relaxed = true)
    private val deviceDirectory = mockk<DeviceDirectory>(relaxed = true)

    private val authService = AuthService(
        jwtService = jwtService,
        userLookupService = userLookupService,
        hashEncoder = hashEncoder,
        refreshTokenRepository = refreshTokenRepository,
        loggingService = loggingService,
        emailService = emailService,
        imageManager = imageManager,
        rateLimitService = rateLimitService,
        rateLimitProperties = RateLimitProperties(),
        deviceSessions = deviceSessions,
        deviceDirectory = deviceDirectory,
        mongoTemplate = mongoTemplate,
    )

    private val userId = ObjectId.get()
    private val user = mockk<User> {
        every { id } returns userId
        every { username } returns "testuser"
        every { hashedPassword } returns "hashed-pw"
    }

    private fun hash(token: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        return Base64.getEncoder().encodeToString(digest.digest(token.encodeToByteArray()))
    }

    private fun sessionRow(
        hashedToken: String,
        previousHashedToken: String? = null,
        rawToken: String? = null,
    ) = RefreshToken(
        userId = userId,
        hashedToken = hashedToken,
        previousHashedToken = previousHashedToken,
        rawToken = rawToken,
        expiresAt = Instant.fromEpochMilliseconds(Clock.System.now().toEpochMilliseconds() + 1000L * 60 * 60),
        deviceName = "Test device",
        deviceType = AuthController.DEVICETYPE.ANDROID,
    )

    @BeforeEach
    fun setupUser() {
        every { rateLimitService.availableTokens(any(), any()) } returns 5L
        every { userLookupService.findById(userId.toHexString()) } returns user
        every { userLookupService.findByUsername("testuser") } returns user
    }

    // ------------------------------------------------------------------ refresh

    @Test
    @DisplayName("Refresh with the current token rotates the row in place and returns a new pair")
    fun refreshRotatesInPlace() {
        val oldToken = jwtService.generateRefreshToken(userId.toHexString())
        val updateSlot = slot<Update>()
        val row = sessionRow(hashedToken = hash(oldToken))

        // findAndModify claims the row -> this caller is the winner
        every {
            mongoTemplate.findAndModify(any(), capture(updateSlot), any(), RefreshToken::class.java)
        } returns row

        val pair = authService.refresh(oldToken, "Test device", AuthController.DEVICETYPE.ANDROID)

        assertTrue(jwtService.validateAccessToken(pair.accessToken))
        assertEquals(false, jwtService.readRefreshToken(pair.refreshToken)?.signedWithOldSecret)
        assertNotEquals(oldToken, pair.refreshToken)

        // The rotation must move the presented hash into previousHashedToken and store the new
        // raw token on the same row
        val updated = updateSlot.captured.updateObject.get("\$set", org.bson.Document::class.java)
        assertEquals(hash(oldToken), updated.getString("previousHashedToken"))
        assertEquals(hash(pair.refreshToken), updated.getString("hashedToken"))
        assertEquals(pair.refreshToken, updated.getString("rawToken"))

        // The device keeps its id and its push target across a refresh
        assertEquals(row.id.toHexString(), jwtService.getSessionIdFromToken(pair.accessToken))
        assertFalse(updated.containsKey("pushToken"))
        assertFalse(updated.containsKey("pushProvider"))
    }

    @Test
    @DisplayName("Replaying an already-rotated token returns the stored current token instead of 401")
    fun refreshReplayRecoversCurrentToken() {
        val oldToken = jwtService.generateRefreshToken(userId.toHexString())
        val currentToken = jwtService.generateRefreshToken(userId.toHexString())

        // Row already rotated away from oldToken -> findAndModify matches nothing
        every {
            mongoTemplate.findAndModify(any(), any(), any(), RefreshToken::class.java)
        } returns null

        every {
            refreshTokenRepository.findByUserIdAndPreviousHashedToken(userId, hash(oldToken))
        } returns listOf(
            sessionRow(
                hashedToken = hash(currentToken),
                previousHashedToken = hash(oldToken),
                rawToken = currentToken,
            )
        )

        val pair = authService.refresh(oldToken, "Test device", AuthController.DEVICETYPE.ANDROID)

        // The client stuck on the old token gets the SAME current token back - replay is
        // idempotent, the chain is not advanced
        assertEquals(currentToken, pair.refreshToken)
        assertTrue(jwtService.validateAccessToken(pair.accessToken))
    }

    @Test
    @DisplayName("Refresh with a token no row knows (current or previous) is a 401")
    fun refreshUnknownTokenRejected() {
        val oldToken = jwtService.generateRefreshToken(userId.toHexString())

        every {
            mongoTemplate.findAndModify(any(), any(), any(), RefreshToken::class.java)
        } returns null
        every {
            refreshTokenRepository.findByUserIdAndPreviousHashedToken(userId, hash(oldToken))
        } returns emptyList()

        val ex = assertThrows<ResponseStatusException> {
            authService.refresh(oldToken, "Test device", AuthController.DEVICETYPE.ANDROID)
        }
        assertEquals(401, ex.statusCode.value())
    }

    @Test
    @DisplayName("Refresh with a garbage token is a 401 before any database access")
    fun refreshGarbageTokenRejected() {
        val ex = assertThrows<ResponseStatusException> {
            authService.refresh("not-a-jwt", "Test device", AuthController.DEVICETYPE.ANDROID)
        }
        assertEquals(401, ex.statusCode.value())
        verify(exactly = 0) { mongoTemplate.findAndModify(any(), any(), any(), RefreshToken::class.java) }
    }

    @Test
    @DisplayName("An access token can not be used as a refresh token")
    fun refreshRejectsAccessToken() {
        val accessToken = jwtService.generateAccessToken(userId.toHexString())

        val ex = assertThrows<ResponseStatusException> {
            authService.refresh(accessToken, "Test device", AuthController.DEVICETYPE.ANDROID)
        }
        assertEquals(401, ex.statusCode.value())
    }

    // ------------------------------------------------------------------ changed secret

    @Test
    @DisplayName("After a change of the secret a refresh with an old token returns tokens signed with the new one")
    fun refreshAcceptsOldSecret() {
        val oldToken = jwtServiceBefore.generateRefreshToken(userId.toHexString())
        every {
            mongoTemplate.findAndModify(any(), any(), any(), RefreshToken::class.java)
        } returns sessionRow(hashedToken = hash(oldToken))

        val pair = authService.refresh(oldToken, "Test device", AuthController.DEVICETYPE.ANDROID)

        assertTrue(jwtService.validateAccessToken(pair.accessToken))
        assertEquals(false, jwtService.readRefreshToken(pair.refreshToken)?.signedWithOldSecret)
    }

    @Test
    @DisplayName("A token made up with the old secret is refused, no session row knows it")
    fun refreshRejectsForgedOldSecretToken() {
        val forged = jwtServiceBefore.generateRefreshToken(userId.toHexString())
        every { mongoTemplate.findAndModify(any(), any(), any(), RefreshToken::class.java) } returns null
        every { refreshTokenRepository.findByUserIdAndPreviousHashedToken(userId, hash(forged)) } returns emptyList()

        val ex = assertThrows<ResponseStatusException> {
            authService.refresh(forged, "Test device", AuthController.DEVICETYPE.ANDROID)
        }
        assertEquals(401, ex.statusCode.value())
    }

    @Test
    @DisplayName("The old secret counts for refresh tokens only")
    fun oldSecretOnlyForRefreshTokens() {
        val id = userId.toHexString()
        assertFalse(jwtService.validateAccessToken(jwtServiceBefore.generateAccessToken(id)))
        assertNull(jwtService.readRefreshToken(jwtServiceBefore.generateAccessToken(id)))
        assertNull(jwtService.validateEmailToken(jwtServiceBefore.generateEmailToken(id, "a@b.at")))
        assertNull(jwtService.validateDelAccConfirmToken(jwtServiceBefore.generateDelAccConfirmToken(id, "a@b.at")))
        assertNull(jwtService.validatePasswordResetToken(jwtServiceBefore.generatePasswordResetToken(id, "a@b.at", "hashed-pw")))
    }

    @Test
    @DisplayName("Without an old secret its refresh tokens are refused")
    fun oldSecretRemoved() {
        val current = JwtService(jwtSecret = "unit-test-secret-with-at-least-32-bytes-of-entropy!", oldJwtSecret = "", apnsDebug = false)
        assertNull(current.readRefreshToken(jwtServiceBefore.generateRefreshToken(userId.toHexString())))
    }

    @Test
    @DisplayName("Logout with an old secret's token ends sessions only when a session row knows the token")
    fun logoutWithOldSecret() {
        val token = jwtServiceBefore.generateRefreshToken(userId.toHexString())

        every { deviceSessions.hasRefreshToken(userId, hash(token)) } returns false
        authService.logout(token, allDevices = true, notificationToken = null, isAndroid = null, authenticatedUserId = null)
        verify(exactly = 0) { deviceSessions.endAll(any()) }

        every { deviceSessions.hasRefreshToken(userId, hash(token)) } returns true
        authService.logout(token, allDevices = true, notificationToken = null, isAndroid = null, authenticatedUserId = null)
        verify(exactly = 1) { deviceSessions.endAll(userId) }
    }

    // ------------------------------------------------------------------ login

    @Test
    @DisplayName("Login with a known device rotates the existing session row instead of inserting")
    fun loginDedupsPerDevice() {
        every { hashEncoder.matches("pw", "hashed-pw") } returns true

        val existing = sessionRow(hashedToken = hash("some-old-token"))
        every {
            refreshTokenRepository.findFirstByUserIdAndDeviceNameAndDeviceTypeOrderByCreatedAtDesc(
                userId, "Test device", AuthController.DEVICETYPE.ANDROID
            )
        } returns existing
        every {
            mongoTemplate.findAndModify(any(), any(), any(), RefreshToken::class.java)
        } returns existing

        val pair = authService.login("testuser", "pw", "Test device", AuthController.DEVICETYPE.ANDROID)

        assertEquals(false, jwtService.readRefreshToken(pair.refreshToken)?.signedWithOldSecret)
        // In-place rotation -> no second row for the same device
        verify(exactly = 0) { refreshTokenRepository.save(any()) }
        assertEquals(existing.id.toHexString(), jwtService.getSessionIdFromToken(pair.accessToken))
    }

    @Test
    @DisplayName("Login with an unknown device inserts a new session row")
    fun loginNewDeviceInsertsRow() {
        every { hashEncoder.matches("pw", "hashed-pw") } returns true
        every {
            refreshTokenRepository.findFirstByUserIdAndDeviceNameAndDeviceTypeOrderByCreatedAtDesc(
                userId, "New device", AuthController.DEVICETYPE.IOS
            )
        } returns null

        val savedSlot = slot<RefreshToken>()
        every { refreshTokenRepository.save(capture(savedSlot)) } answers { savedSlot.captured }

        val pair = authService.login("testuser", "pw", "New device", AuthController.DEVICETYPE.IOS)

        assertEquals(hash(pair.refreshToken), savedSlot.captured.hashedToken)
        assertEquals(pair.refreshToken, savedSlot.captured.rawToken)
        assertEquals("New device", savedSlot.captured.deviceName)
        assertEquals(AuthController.DEVICETYPE.IOS, savedSlot.captured.deviceType)
        assertNull(savedSlot.captured.previousHashedToken)
    }

    @Test
    @DisplayName("Login with a blank device name never dedups")
    fun loginBlankDeviceNameAlwaysInserts() {
        every { hashEncoder.matches("pw", "hashed-pw") } returns true

        val savedSlot = slot<RefreshToken>()
        every { refreshTokenRepository.save(capture(savedSlot)) } answers { savedSlot.captured }

        authService.login("testuser", "pw", "", AuthController.DEVICETYPE.DESKTOP)

        verify(exactly = 0) {
            refreshTokenRepository.findFirstByUserIdAndDeviceNameAndDeviceTypeOrderByCreatedAtDesc(any(), any(), any())
        }
        verify(exactly = 1) { refreshTokenRepository.save(any()) }
    }

    @Test
    @DisplayName("Login falls back to inserting when the in-place rotation loses a race")
    fun loginRaceFallsBackToInsert() {
        every { hashEncoder.matches("pw", "hashed-pw") } returns true

        val existing = sessionRow(hashedToken = hash("some-old-token"))
        every {
            refreshTokenRepository.findFirstByUserIdAndDeviceNameAndDeviceTypeOrderByCreatedAtDesc(
                userId, "Test device", AuthController.DEVICETYPE.ANDROID
            )
        } returns existing
        // Concurrent refresh rotated the row between lookup and claim
        every {
            mongoTemplate.findAndModify(any(), any(), any(), RefreshToken::class.java)
        } returns null

        val savedSlot = slot<RefreshToken>()
        every { refreshTokenRepository.save(capture(savedSlot)) } answers { savedSlot.captured }

        val pair = authService.login("testuser", "pw", "Test device", AuthController.DEVICETYPE.ANDROID)

        assertEquals(hash(pair.refreshToken), savedSlot.captured.hashedToken)
    }

    // ------------------------------------------------------------------ login alert mail

    @Test
    @DisplayName("Login on an unknown device schedules an alert mail flagged as new device, with the request details")
    fun loginNewDeviceSendsAlert() {
        every { hashEncoder.matches("pw", "hashed-pw") } returns true
        every {
            refreshTokenRepository.findFirstByUserIdAndDeviceNameAndDeviceTypeOrderByCreatedAtDesc(any(), any(), any())
        } returns null
        every { refreshTokenRepository.save(any()) } answers { firstArg() }
        val previousLogin = Instant.fromEpochMilliseconds(Clock.System.now().toEpochMilliseconds() - 1000L * 60 * 60)
        every { loggingService.getLastLogByLogtype(LogType.USER_LOGIN, userId) } returns
            Log(userId = userId, logType = LogType.USER_LOGIN, timestamp = previousLogin)

        val alertSlot = slot<LoginAlert>()
        every { emailService.sendLoginAlertEmail(capture(alertSlot)) } returns Unit

        authService.login(
            "testuser", "pw", "New device", AuthController.DEVICETYPE.IOS,
            ip = "203.0.113.7",
            clientInfo = AuthService.LoginClientInfo(userAgent = "Ktor client", acceptLanguage = "de-AT"),
        )

        val alert = alertSlot.captured
        assertSame(user, alert.user)
        assertTrue(alert.newDevice)
        // Previous login is read before the new USER_LOGIN row is written
        assertEquals(previousLogin, alert.previousLoginAt)
        assertEquals("New device", alert.deviceName)
        assertEquals(AuthController.DEVICETYPE.IOS, alert.deviceType)
        assertEquals("203.0.113.7", alert.ip)
        assertEquals("Ktor client", alert.userAgent)
        assertEquals("de-AT", alert.acceptLanguage)
    }

    @Test
    @DisplayName("Login on a known device schedules an alert mail not flagged as new device")
    fun loginKnownDeviceAlertNotNew() {
        every { hashEncoder.matches("pw", "hashed-pw") } returns true
        val existing = sessionRow(hashedToken = hash("some-old-token"))
        every {
            refreshTokenRepository.findFirstByUserIdAndDeviceNameAndDeviceTypeOrderByCreatedAtDesc(
                userId, "Test device", AuthController.DEVICETYPE.ANDROID
            )
        } returns existing
        every {
            mongoTemplate.findAndModify(any(), any(), any(), RefreshToken::class.java)
        } returns existing

        val alertSlot = slot<LoginAlert>()
        every { emailService.sendLoginAlertEmail(capture(alertSlot)) } returns Unit

        authService.login("testuser", "pw", "Test device", AuthController.DEVICETYPE.ANDROID)

        assertFalse(alertSlot.captured.newDevice)
    }

    @Test
    @DisplayName("A failed login never schedules an alert mail")
    fun failedLoginSendsNoAlert() {
        every { hashEncoder.matches("wrong", "hashed-pw") } returns false

        assertThrows<org.springframework.security.authentication.BadCredentialsException> {
            authService.login("testuser", "wrong", "Test device", AuthController.DEVICETYPE.ANDROID)
        }

        verify(exactly = 0) { emailService.sendLoginAlertEmail(any()) }
    }

    @Test
    @DisplayName("A failing alert mail scheduler never breaks the login")
    fun alertFailureDoesNotBreakLogin() {
        every { hashEncoder.matches("pw", "hashed-pw") } returns true
        every {
            refreshTokenRepository.findFirstByUserIdAndDeviceNameAndDeviceTypeOrderByCreatedAtDesc(any(), any(), any())
        } returns null
        every { refreshTokenRepository.save(any()) } answers { firstArg() }
        every { emailService.sendLoginAlertEmail(any()) } throws IllegalStateException("executor down")

        val pair = authService.login("testuser", "pw", "New device", AuthController.DEVICETYPE.DESKTOP)

        assertTrue(jwtService.validateAccessToken(pair.accessToken))
    }
}
