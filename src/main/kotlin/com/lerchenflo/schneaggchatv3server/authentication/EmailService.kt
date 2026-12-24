package com.lerchenflo.schneaggchatv3server.authentication

import com.lerchenflo.schneaggchatv3server.monitoring.ServerMetrics
import com.lerchenflo.schneaggchatv3server.authentication.model.LoginAlert
import com.lerchenflo.schneaggchatv3server.core.security.JwtService
import com.lerchenflo.schneaggchatv3server.notifications.NotificationService
import com.lerchenflo.schneaggchatv3server.repository.RefreshTokenRepository
import com.lerchenflo.schneaggchatv3server.user.UserLookupService
import com.lerchenflo.schneaggchatv3server.user.UserService
import com.lerchenflo.schneaggchatv3server.user.usermodel.User
import com.lerchenflo.schneaggchatv3server.util.AppLogger
import com.lerchenflo.schneaggchatv3server.util.LogType
import com.lerchenflo.schneaggchatv3server.util.LoggingService
import com.lerchenflo.schneaggchatv3server.util.refuse
import org.bson.types.ObjectId
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.HttpStatus
import org.springframework.mail.SimpleMailMessage
import org.springframework.mail.javamail.JavaMailSender
import org.springframework.scheduling.annotation.Async
import org.springframework.stereotype.Service
import org.springframework.web.server.ResponseStatusException
import java.net.InetAddress
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

@OptIn(ExperimentalTime::class)
@Service
class EmailService(
    private val jwtService: JwtService,
    private val userService: UserService,
    private val userLookupService: UserLookupService,
    private val mailSender: JavaMailSender,
    private val loggingService: LoggingService,
    private val notificationService: NotificationService,
    private val refreshTokenRepository: RefreshTokenRepository,

    @Value("\${apns.debug}") private val apnsDebug: Boolean
    ) {

    private val baseUrl get() = if (apnsDebug)
        "https://schneaggchattest.lerchenflo.eu"
    else
        "https://schneaggchat.lerchenflo.eu"

    /** Link mails that are being sent right now, see [sendLinkMail]. */
    private val mailsInProgress: MutableSet<Pair<LogType, ObjectId>> = ConcurrentHashMap.newKeySet()


    /**
     * Send a verification email to a client
     */
    fun sendVerificationEmail(userId: ObjectId) {

        val user = userLookupService.findById(userId) ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "User $userId not found")

        if (user.emailVerifiedAt != null) {
            return //Email already verified
        }

        val lastLog = loggingService.getLastLogByLogtype(logType = LogType.EMAIL_VERIFICATION_EMAIL_SENT, userId = userId)
        val emailChanged = lastLog?.message != user.email
        if (!emailChanged && (lastLog.timestamp.plus(Duration.parse("5m")) > Clock.System.now())) {
            refuse(HttpStatus.TOO_MANY_REQUESTS, "You need to wait 5 minutes before sending the next mail")
        }

        val token = jwtService.generateEmailToken(userId.toHexString(), user.email)
        val verificationUrl = "$baseUrl/auth/verify_email?token=$token"

        val mail = SimpleMailMessage()
        mail.setTo(user.email)
        mail.subject = "Schneaggchat email verification"
        mail.text = "Click here to validate your email:\n$verificationUrl"
        try {
            mailSender.send(mail)
            ServerMetrics.emailsSent.incrementAndGet()
            loggingService.log(userId, LogType.EMAIL_VERIFICATION_EMAIL_SENT, user.email)
        } catch (e: Exception) {
            AppLogger.warn("Email verification mail to ${user.email} not sent: ${e.message}", user = userId, tag = "send_verification_mail_failed")
            ServerMetrics.emailsFailed.incrementAndGet()
        }
    }

    /**
     * Client pressed on the link, verify
     */
    fun verifyEmailRequest(token: String) : Boolean {
        val tokenData = jwtService.validateEmailToken(token)
        if (tokenData == null) {
            AppLogger.warn("Email verification failed: invalid or expired token", tag = "verify_email_invalid_token")
            return false
        }
        val (email, userId) = tokenData

        val user = userLookupService.findByEmail(email)
        if (user == null) {
            AppLogger.warn("Email verification failed: no user found for email $email", user = userId, tag = "verify_email_user_not_found")
            return false
        }

        if (user.id != userId) {
            AppLogger.warn("Email verification failed: token does not match ${AppLogger.nameOf(user.id)}, the owner of $email", user = userId, tag = "verify_email_user_mismatch")
            return false
        }

        val now = Clock.System.now()

        val updatedUser = user.copy(
            emailVerifiedAt = now,
            updatedAt = now,
        )
        userLookupService.save(updatedUser)
        notificationService.notifyUserUpdate(updatedUser, deleted = false)
        AppLogger.info("Email verified successfully (${user.email})", user = user.id)
        return true
    }



    /**
     * Mail with the deletion link to the account of [email], if there is one. In the background and
     * without a result: the answer of the route must not tell whether the account exists, neither by
     * its content nor by the time it takes.
     */
    @Async
    fun sendDelAccEmail(email: String) {
        val user = userLookupService.findByEmail(email)
        if (user == null) {
            AppLogger.warn("No user to delete found with email $email", tag = "delete_account_email_not_found")
            return
        }

        sendLinkMail(user, LogType.ACCOUNT_DELETION_EMAIL_SENT, failureTag = "send_account_deletion_mail_failed") {
            val token = jwtService.generateDelAccEmailToken(user.id.toHexString(), user.email)
            val verificationUrl = "$baseUrl/auth/delete_account?token=$token"

            subject = "Schneaggchat account deletion"
            text = "Someone requested to delete your account. If this was not you, please ignore this email.\nIf you really want to delete your account, click the link below to confirm:\n$verificationUrl\n\nNote: You will need to confirm the deletion on the website before your account is permanently deleted."
        }
    }

    /** At most one mail of this kind per account in 15 minutes, a request before that does nothing. */
    private fun sendLinkMail(user: User, logType: LogType, failureTag: String, content: SimpleMailMessage.() -> Unit) {
        // Two requests at the same moment: the log row that blocks the second one is only written after sending
        val key = logType to user.id
        if (!mailsInProgress.add(key)) return

        try {
            val lastSent = getLastEmailTimestamp(user.id, logType)
            if (lastSent != null && lastSent.plus(Duration.parse("15m")) > Clock.System.now()) {
                AppLogger.info("No $logType mail: the last one is less than 15 minutes old", user = user.id)
                return
            }

            val mail = SimpleMailMessage()
            mail.setTo(user.email)
            mail.content()
            mailSender.send(mail)
            ServerMetrics.emailsSent.incrementAndGet()
            loggingService.log(user.id, logType)
        } catch (e: Exception) {
            AppLogger.warn("$logType mail to ${user.email} not sent: ${e.message}", user = user.id, tag = failureTag)
            ServerMetrics.emailsFailed.incrementAndGet()
        } finally {
            mailsInProgress.remove(key)
        }
    }

    /**
     * Generate confirmation token for account deletion (called from confirmation page)
     */
    fun generateDelAccConfirmToken(token: String): String? {
        val (email, userId) = jwtService.validateDelAccEmailToken(token) ?: return null
        
        val user = userLookupService.findByEmail(email) ?: return null
        if (user.id != userId) return null
        
        return jwtService.generateDelAccConfirmToken(userId.toHexString(), email)
    }

    /**
     * Actually delete the account after confirmation
     */
    fun confirmDeleteAccount(confirmToken: String): Boolean {
        val (email, userId) = jwtService.validateDelAccConfirmToken(confirmToken) ?: return false

        val user = userLookupService.findByEmail(email) ?: return false
        if (user.id != userId) return false
        
        userService.deleteAccount(user.id)
        AppLogger.info("Account ${user.username} has been deleted")

        return true
    }


    /**
     * Mail with the reset link to the account of [email], if there is one. Also to an address that is
     * not verified. In the background and without a result, see [sendDelAccEmail].
     */
    @Async
    fun sendPasswordResetEmail(email: String) {
        val user = userLookupService.findByEmail(email)
        if (user == null) {
            AppLogger.warn("No user found with email $email for password reset", tag = "reset_password_email_not_found")
            return
        }

        sendLinkMail(user, LogType.PASSWORD_RESET_EMAIL_SENT, failureTag = "send_password_reset_mail_failed") {
            val token = jwtService.generatePasswordResetToken(user.id.toHexString(), user.email, user.hashedPassword)
            val resetUrl = "$baseUrl/auth/reset_password?token=$token"

            subject = "Schneaggchat password reset"
            text = "Someone requested to reset your password. If this was not you, please ignore this email.\n\nYour Username: ${user.username}\nYou can log in with your username or your email address.\n\nTo reset your password, click the link below:\n$resetUrl\n\nThis link is valid for 1 hour and works only once."
        }
    }

    /**
     * Reset the password using a valid token. False also for a link whose password was changed since.
     */
    fun resetPassword(token: String, newPassword: String): Boolean {
        val claims = jwtService.validatePasswordResetToken(token) ?: return false

        val user = userLookupService.findByEmail(claims.email) ?: return false
        if (user.id != claims.userId) return false
        if (jwtService.passwordFingerprint(user.hashedPassword) != claims.passwordFingerprint) return false

        userService.resetPassword(user.id, newPassword)
        return true
    }


    /**
     * Security alert after every successful `/auth/login`: tells the account owner which device,
     * IP and client just signed in, plus every device currently holding a session, so
     * a stolen password is noticed early. Runs on the async executor so SMTP latency and the
     * reverse-DNS lookup never delay the login response; failures are logged and never surface
     * to the caller.
     *
     * Only verified addresses get it. Until a user proves the address is theirs, the mail would
     * hand their username, device name and IP to whoever actually owns that inbox.
     *
     * Throttled to one mail per [LOGIN_ALERT_MIN_INTERVAL] per account so someone holding the
     * password can't flood the owner's inbox by logging in repeatedly - the first alert is what
     * matters, and it always goes out. The throttle reads the gap to the previous `USER_LOGIN`
     * log ([LoginAlert.previousLoginAt]); sending is deliberately not logged itself.
     */
    @Async
    fun sendLoginAlertEmail(alert: LoginAlert) {
        val user = alert.user
        if (user.emailVerifiedAt == null) return

        val previousLogin = alert.previousLoginAt
        if (previousLogin != null && previousLogin.plus(LOGIN_ALERT_MIN_INTERVAL) > alert.loginTime) {
            return
        }

        val now = Clock.System.now()

        val device = describeDevice(alert.deviceName, alert.deviceType)
        val ip = alert.ip?.let { sanitize(it, 64) }?.ifBlank { null }
        val sessions = try {
            refreshTokenRepository.findByUserIdAndExpiresAtAfterOrderByCreatedAtDesc(user.id, now)
        } catch (e: Exception) {
            AppLogger.warn("Login alert: could not list sessions: ${e.message}", user = user.id, tag = "list_login_alert_sessions_failed")
            emptyList()
        }

        val details = buildList {
            add("Account" to user.username)
            add("Time" to formatTime(alert.loginTime))
            add("Device" to "$device - ${if (alert.newDevice) "NEW device" else "previously used device"}")
            add("IP address" to (ip ?: "unknown"))
            ip?.let(::reverseDns)?.let { add("Hostname" to it) }
            alert.userAgent?.let { sanitize(it, 200) }?.ifBlank { null }?.let { add("Client" to it) }
            alert.acceptLanguage?.let { sanitize(it, 40) }?.ifBlank { null }?.let { add("Language" to it) }
        }
        val labelWidth = details.maxOf { it.first.length } + 1
        val detailBlock = details.joinToString("\n") { (label, value) -> "$label:".padEnd(labelWidth + 1) + value }

        val sessionBlock = if (sessions.isEmpty()) {
            "(no session list available)"
        } else {
            sessions.joinToString("\n") { row ->
                val rowDevice = describeDevice(row.deviceName ?: "", row.deviceType)
                "- $rowDevice, signed in since ${formatTime(row.createdAt)}"
            }
        }

        val mail = SimpleMailMessage()
        mail.setTo(user.email)
        mail.subject = "Schneaggchat: new login to your account"
        mail.text = """
            |Someone just logged in to your Schneaggchat account.
            |
            |$detailBlock
            |
            |Devices currently signed in to your account (including this one):
            |$sessionBlock
            |
            |If this was you, you can ignore this email.
            |
            |If this was NOT you, reset your password right away - that also logs out every device:
            |$baseUrl/reset_password.html
            """.trimMargin()
        try {
            mailSender.send(mail)
            ServerMetrics.emailsSent.incrementAndGet()
        } catch (e: Exception) {
            AppLogger.warn("Login alert mail not sent: ${e.message}", user = user.id, tag = "send_login_alert_mail_failed")
            ServerMetrics.emailsFailed.incrementAndGet()
        }
    }

    /** "Pixel 7 (Android)". Device names are client-supplied, see [sanitize]. */
    private fun describeDevice(deviceName: String, deviceType: AuthController.DEVICETYPE?): String {
        val name = sanitize(deviceName, 80).ifBlank { "Unknown device" }
        val type = deviceType?.name?.lowercase()?.replaceFirstChar { it.uppercase() } ?: "unknown type"
        return "$name ($type)"
    }

    /**
     * Client-supplied text goes into the mail body verbatim otherwise. Control characters (line
     * breaks above all) are stripped so a login with a crafted device name or User-Agent can't
     * inject extra lines - say, a phishing link - into the mail, and everything is length-capped.
     */
    private fun sanitize(value: String, maxLength: Int): String =
        value.replace(CONTROL_CHARS, " ").trim().take(maxLength)

    /**
     * Reverse DNS of the client address, which usually names the ISP ("...a1.net", "...drei.com")
     * and is far easier to judge than a bare IP. Null for private/loopback ranges and when no PTR
     * record exists. Blocking, but this runs on the async executor.
     */
    private fun reverseDns(ip: String): String? = try {
        val address = InetAddress.getByName(ip)
        if (address.isLoopbackAddress || address.isSiteLocalAddress || address.isLinkLocalAddress || address.isAnyLocalAddress) {
            null
        } else {
            address.canonicalHostName.takeIf { it != ip && it != address.hostAddress }
        }
    } catch (e: Exception) {
        AppLogger.warn("Login alert: reverse DNS lookup for $ip failed: ${e.message}", tag = "resolve_reverse_dns_failed")
        null
    }

    private fun formatTime(instant: Instant): String =
        LOGIN_ALERT_TIME_FORMAT.format(java.time.Instant.ofEpochMilli(instant.toEpochMilliseconds()).atZone(LOGIN_ALERT_ZONE))

    fun getLastEmailTimestamp(userId: ObjectId, logType: LogType) : Instant? {
        return loggingService.getLastLogByLogtype(logType = logType, userId = userId)?.timestamp
    }

    companion object {
        /** Minimum gap between two login-alert mails to the same account. */
        private val LOGIN_ALERT_MIN_INTERVAL = Duration.parse("10m")
        private val CONTROL_CHARS = Regex("\\p{Cntrl}+")

        /** Users are in Austria and the server container runs in this zone too (see Dockerfile TZ). */
        private val LOGIN_ALERT_ZONE: ZoneId = ZoneId.of("Europe/Vienna")
        private val LOGIN_ALERT_TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm z")
    }

}
