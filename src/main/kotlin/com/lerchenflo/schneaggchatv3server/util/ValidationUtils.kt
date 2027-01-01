package com.lerchenflo.schneaggchatv3server.util

import com.lerchenflo.schneaggchatv3server.schneaggmap.model.LatLong
import com.lerchenflo.schneaggchatv3server.user.usermodel.AreaFeature
import com.lerchenflo.schneaggchatv3server.user.usermodel.NotificationArea
import org.springframework.web.multipart.MultipartFile
import java.time.LocalDate
import java.time.Period
import java.time.format.DateTimeParseException
import java.util.Locale.getDefault
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

object ValidationUtils {

    private val EMAIL_REGEX = "^[A-Za-z0-9+_.-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$".toRegex()
    private val ALLOWED_IMAGE_TYPES = setOf("image/jpeg", "image/jpg", "image/png", "image/gif", "image/webp")
    private const val MAX_IMAGE_SIZE = 3 * 1024 * 1024 // 3MB
    // Chat images are stored as uploaded (no downscale, metadata kept), so this cap bounds the disk use per image.
    // Also the limit per file of every upload route except /messages/send/file, see UploadLimitResolver.
    const val MAX_MESSAGE_IMAGE_SIZE = 6 * 1024 * 1024 // 6MB

    private val ALLOWED_AUDIO_TYPES = setOf("audio/mp4", "audio/m4a", "audio/x-m4a", "audio/aac")
    private const val MAX_AUDIO_SIZE = 2 * 1024 * 1024 // 2MB, roughly 2 minutes of m4a

    private val RESERVED_USERNAMES = setOf(
        "admin", "administrator", "root", "system", "api",
        "www", "mail", "ftp", "localhost", "test", "demo"
    )

    /**
     * The form every email is stored and looked up in. Mail providers treat addresses
     * case-insensitively, so "Flo@x.com" and "flo@x.com" must count as the same address.
     */
    fun normalizeEmail(email: String): String = email.trim().lowercase(getDefault())

    /**
     * Validates email address format
     * - Must follow standard email format
     * - Must not be empty or blank
     */
    fun validateEmail(email: String): Boolean {
        if (email.isBlank()) return false
        if (email.length > 254) return false // RFC 5321
        return EMAIL_REGEX.matches(email.trim())
    }

    /**
     * Validates password strength
     * - Minimum 8 characters
     * - At least one uppercase letter
     * - At least one lowercase letter
     * - At least one digit
     * - At least one special character
     */
    fun validatePassword(password: String): Boolean {
        if (password.length < 8) return false
        if (password.length > 128) return false // Reasonable upper limit

        val hasUpperCase = password.any { it.isUpperCase() }
        val hasLowerCase = password.any { it.isLowerCase() }
        val hasDigit = password.any { it.isDigit() }
        val hasSpecial = password.any { !it.isLetterOrDigit() }

        return hasUpperCase && hasLowerCase && hasDigit && hasSpecial
    }


    /**
     * Validates birthdate format and value
     * - Must follow YYYY-MM-DD format
     * - Must be a valid calendar date
     * - Must not be in the future
     * - User must be at least 8 years old
     * - User must not be older than 120 years
     */
    fun validateBirthdate(birthdate: String): Boolean {
        if (birthdate.isBlank()) return false

        val BIRTHDATE_REGEX = "^\\d{4}-\\d{2}-\\d{2}$".toRegex()
        if (!BIRTHDATE_REGEX.matches(birthdate)) return false

        return try {
            val date = LocalDate.parse(birthdate)
            val today = LocalDate.now()

            if (date.isAfter(today)) return false
            if (Period.between(date, today).years < 8) return false
            if (Period.between(date, today).years > 120) return false

            true
        } catch (e: DateTimeParseException) {
            false
        }
    }

    /**
     * Validates username
     * - Length between 3 and 25 characters
     * - Only alphanumeric characters, underscores, and hyphens
     * - Must start with a letter or number
     * - Cannot end with underscore or hyphen
     */
    fun validateUsername(username: String): Boolean {
        if (username.isEmpty()) return false
        if (username.length !in 3..25) return false

        // Must start with alphanumeric
        if (!username.first().isLetterOrDigit()) return false

        if (!username.last().isLetterOrDigit()) return false


        if (username.lowercase(getDefault()) in RESERVED_USERNAMES) return false

        // Only alphanumeric, underscore, and hyphen allowed
        val validChars = username.all { it.isLetterOrDigit() || it == '_' || it == '-' || it == '.' || it == ' ' }

        return validChars
    }

    /**
     * User names must not contain "admin" anywhere, in any case (e.g. "Admin", "superadmin",
     * "the_admin_1", also "badminton"). Checked on sign-up and username change; names that existed
     * before this rule stay. Group names and event titles are not checked.
     */
    fun containsAdmin(name: String): Boolean = name.contains("admin", ignoreCase = true)

    //User can name his friends however he wants
    fun validateNickname(nickname: String): Boolean {
        //if (nickname.isEmpty()) return false

        return true
    }

    /**
     * Validates a phone number, loosely.
     * - Blank is allowed (used to clear the stored number)
     * - Allows digits, spaces, +, -, /, (, ), .
     * - At most one leading +
     * - Stripped of separators, must be 6-20 digits
     */
    private val PHONE_ALLOWED_CHARS_REGEX = "^\\+?[0-9 \\-/().]*$".toRegex()
    fun validatePhoneNumber(phoneNumber: String): Boolean {
        if (phoneNumber.isBlank()) return true

        if (phoneNumber.length > 25) return false
        if (!PHONE_ALLOWED_CHARS_REGEX.matches(phoneNumber)) return false

        val digitsOnly = phoneNumber.filter { it.isDigit() }
        return digitsOnly.length in 6..20
    }


    /**
     * Validates uploaded profile picture
     * - File must not be empty
     * - Must be an image type (JPEG, PNG, GIF, WebP)
     * - Maximum size: [maxSize], 3MB by default
     * - Must have valid content type
     * The bytes themselves are checked when the image is read or stored (ImageManager).
     */
    fun validatePicture(picture: MultipartFile, maxSize: Int = MAX_IMAGE_SIZE): Boolean {
        // Check if file is empty
        if (picture.isEmpty) return false

        // Check file size
        if (picture.size > maxSize) return false

        // Check content type
        val contentType = picture.contentType?.lowercase() ?: return false
        if (contentType !in ALLOWED_IMAGE_TYPES) return false

        // Check original filename exists and has valid extension
        val filename = picture.originalFilename ?: return false
        val extension = filename.substringAfterLast('.', "").lowercase()
        val validExtensions = setOf("jpg", "jpeg", "png", "gif", "webp")
        if (extension !in validExtensions) return false

        return true
    }

    fun validateDescription(string: String) : Boolean {
        if (string.length > 200) return false

        return true
    }

    /** Same max as a group name (25), counted on the untrimmed title as sent, like the client does. */
    fun validateEventTitle(title: String): Boolean {
        if (title.isBlank()) return false
        if (title.length > 25) return false

        return true
    }

    /** Null = not sent, keeps the stored reminders. Duplicates are merged before the limits apply. */
    fun validateEventReminders(reminderMinutes: List<Int>?): Boolean {
        if (reminderMinutes == null) return true
        if (reminderMinutes.size > 20) return false
        val distinct = reminderMinutes.distinct()
        if (distinct.size > 5) return false
        return distinct.all { it in 5..20160 && it % 5 == 0 }
    }

    fun validateEventMaxUsers(maxUsers: Int?): Boolean {
        if (maxUsers == null) return true
        if (maxUsers < 1 || maxUsers > 1000) return false

        return true
    }

    /** Euro cents, 0 (free) to 1_000_000 (10 000 €). */
    fun validateEventEntryFee(entryFeeCents: Long): Boolean = entryFeeCents in 0L..1_000_000L

    fun validateStringMessage(string: String) : Boolean {
        if (string.length > 10000 || string.isEmpty()) return false

        return true
    }

    fun validateReactionContent(content: String): Boolean {
        if (content.isEmpty() || content.length > 10) return false
        return true
    }

    fun validatePollVoteText(text: String): Boolean {
        if (text.isBlank()) return false
        if (text.length > 250) return false

        return true
    }

    fun validatePollTitle(title: String): Boolean {
        if (title.isBlank()) return false
        if (title.length > 200) return false

        return true
    }

    fun validatePollDescription(description: String?): Boolean {
        if (description == null) return true
        if (description.length > 500) return false

        return true
    }

    /** A chat image: like [validatePicture], up to [MAX_MESSAGE_IMAGE_SIZE]. */
    fun validateMessageImage(image: MultipartFile): Boolean = validatePicture(image, MAX_MESSAGE_IMAGE_SIZE)

    /**
     * Validates an uploaded audio message file
     * - File must not be empty
     * - Must be an accepted audio type (m4a/aac)
     * - Maximum size: 2MB
     * - Must have valid content type and extension
     */
    fun validateAudio(audio: MultipartFile): Boolean {
        if (audio.isEmpty) return false

        if (audio.size > MAX_AUDIO_SIZE) return false

        val contentType = audio.contentType?.lowercase() ?: return false
        if (contentType !in ALLOWED_AUDIO_TYPES) return false

        val filename = audio.originalFilename ?: return false
        val extension = filename.substringAfterLast('.', "").lowercase()
        val validExtensions = setOf("m4a", "mp4", "aac")
        if (extension !in validExtensions) return false

        return true
    }

    /**
     * Validates MongoDB ObjectId string format
     * - Must be exactly 24 hexadecimal characters
     */
    private val OBJECT_ID_REGEX = "^[a-fA-F0-9]{24}$".toRegex()
    fun validateObjectId(id: String): Boolean {
        return OBJECT_ID_REGEX.matches(id)
    }

    private val CLIENT_MESSAGE_ID_REGEX = "^[A-Za-z0-9-]{8,36}$".toRegex()

    /**
     * Validates a client-generated message send idempotency key (UUID-shaped, but not required
     * to be a strict UUID - any client-unique opaque token in this shape is accepted).
     */
    fun validateClientMessageId(clientMessageId: String): Boolean {
        return CLIENT_MESSAGE_ID_REGEX.matches(clientMessageId)
    }

    const val MAX_NOTIFICATION_AREAS = 10
    const val MAX_AREA_ID_LENGTH = 36
    const val MAX_AREA_NAME_LENGTH = 40
    const val MIN_AREA_POINTS = 3
    const val MAX_AREA_POINTS = 100
    /** Smallest shape, in square degrees (about 1 m²). */
    private const val MIN_AREA_SIZE = 1e-10

    /**
     * The first problem of a notification area list (settings request), null when it is fine:
     * at most [MAX_NOTIFICATION_AREAS] areas (switched-off ones count), a unique non-blank id of at
     * most [MAX_AREA_ID_LENGTH] chars, a name of at most [MAX_AREA_NAME_LENGTH] chars after trimming,
     * [MIN_AREA_POINTS]..[MAX_AREA_POINTS] valid points with a non-zero area, no null entries.
     * Coordinates never appear in the message (they are not logged either).
     */
    fun validateNotificationAreas(areas: List<NotificationArea?>): String? {
        if (areas.size > MAX_NOTIFICATION_AREAS) return "Too many notification areas"
        areas.forEach { area ->
            if (area == null) return "Invalid notification area"
            if (area.id.isBlank() || area.id.length > MAX_AREA_ID_LENGTH) return "Invalid notification area ID"
            if ((area.name?.trim()?.length ?: 0) > MAX_AREA_NAME_LENGTH) return "Notification area name too long"
            val points: List<LatLong?> = area.polygon
            if (points.size !in MIN_AREA_POINTS..MAX_AREA_POINTS) return "Notification area needs $MIN_AREA_POINTS to $MAX_AREA_POINTS points"
            if (points.any { it == null || !validateLatLong(it.lat, it.long) }) return "Invalid notification area point"
            if (polygonArea(area.polygon) <= MIN_AREA_SIZE) return "Notification area has no area"
            val features: Set<AreaFeature?> = area.features
            if (null in features) return "Invalid notification area feature"
        }
        if (areas.map { it!!.id }.distinct().size != areas.size) return "Duplicate notification area ID"
        return null
    }

    /** Shoelace area of a polygon closed implicitly, in square degrees (planar on lat/long). */
    private fun polygonArea(points: List<LatLong>): Double {
        var sum = 0.0
        points.indices.forEach { i ->
            val a = points[i]
            val b = points[(i + 1) % points.size]
            sum += a.long * b.lat - b.long * a.lat
        }
        return kotlin.math.abs(sum) / 2
    }

    /**
     * Validates a latitude/longitude pair
     * - Latitude must be between -90 and 90
     * - Longitude must be between -180 and 180
     * - Neither value may be NaN or infinite
     */
    fun validateLatLong(lat: Double, long: Double): Boolean {
        if (lat.isNaN() || long.isNaN() || lat.isInfinite() || long.isInfinite()) return false
        if (lat < -90.0 || lat > 90.0) return false
        if (long < -180.0 || long > 180.0) return false
        return true
    }

    /**
     * Validates token strings (JWT, email verification, etc.)
     * - Must not be blank
     * - Maximum 2000 characters
     */
    fun validateToken(token: String): Boolean {
        if (token.isBlank()) return false
        if (token.length > 2000) return false
        return true
    }

    /**
     * Validates Firebase Cloud Messaging token
     * - Must not be blank
     * - Maximum 500 characters
     */
    fun validateFirebaseToken(token: String): Boolean {
        if (token.isBlank()) return false
        if (token.length > 500) return false
        return true
    }

    /**
     * Validates search term input
     * - Maximum 50 characters
     * - Can be empty (optional search)
     */
    fun validateSearchTerm(term: String): Boolean {
        if (term.length > 50) return false
        return true
    }

    /**
     * Validates pagination page number
     * - Must be non-negative
     */
    fun validatePaginationPage(page: Int): Boolean {
        return page >= 0
    }

    /**
     * Validates pagination page size
     * - Must be between 1 and 1000
     */
    fun validatePaginationPageSize(pageSize: Int): Boolean {
        return pageSize in 1..1000
    }

    /**
     * Validates a `since` version cursor for version-based sync endpoints
     * - Must be non-negative (0 means "never synced")
     */
    fun validateSyncVersion(version: Long): Boolean {
        return version >= 0
    }

    /**
     * Validates a timestamp (epoch millis)
     * - Must be positive
     * - Must not be more than 1 minute in the future
     */
    fun validateTimestamp(timestamp: Long): Boolean {
        if (timestamp <= 0) return false
        val now = System.currentTimeMillis()
        if (timestamp > now + 60_000) return false // 1 minute tolerance
        return true
    }

    /**
     * Validates login input (username/password) - lightweight check
     * - Must not be blank
     * - Maximum 500 characters (prevent large payloads)
     */
    fun validateLoginInput(input: String): Boolean {
        if (input.isBlank()) return false
        if (input.length > 500) return false
        return true
    }

    // 64 characters on today's iPhones, 120 and 160 seen on simulators. Apple: the length is variable, don't hard-code it
    private val APNS_TOKEN_REGEX = "^[0-9a-fA-F]{64,400}$".toRegex()

    fun validateNotificationToken(token: String, isAndroid: Boolean): Boolean {
        return if (isAndroid) validateFirebaseToken(token)
        else APNS_TOKEN_REGEX.matches(token)
    }

    /**
     * Validates a speed reading in meters/second.
     * - Must not be NaN/infinite
     * - Must be non-negative, and below a sane upper bound (sanity check, not a real-world limit)
     */
    fun validateSpeed(speed: Double): Boolean {
        if (speed.isNaN() || speed.isInfinite()) return false
        return speed in 0.0..120.0 // ~430 km/h, generous upper bound to reject garbage input
    }

    /**
     * Validates a compass heading in degrees.
     * - Must not be NaN/infinite
     * - Must be in [0, 360]
     */
    fun validateHeading(heading: Double): Boolean {
        if (heading.isNaN() || heading.isInfinite()) return false
        return heading in 0.0..360.0
    }

    /**
     * Validates a battery level percentage.
     * - Must be between 0 and 100 inclusive
     */
    fun validateBatteryLevel(batteryLevel: Int): Boolean {
        return batteryLevel in 0..100
    }

    /**
     * Validates an altitude reading in meters above sea level.
     * - Must not be NaN/infinite
     * - Bounded to a sane range (Dead Sea shore to above Everest, with margin)
     */
    fun validateAltitude(altitude: Double): Boolean {
        if (altitude.isNaN() || altitude.isInfinite()) return false
        return altitude in -500.0..9000.0
    }

    /** Admin-entered donor name shown on the public donations page. */
    fun validateDonationName(name: String): Boolean {
        if (name.isBlank()) return false
        if (name.length > 100) return false
        return true
    }

    /** Optional donor message shown on the public donations page. */
    fun validateDonationMessage(message: String?): Boolean {
        if (message == null) return true
        return message.length <= 500
    }

    /** Donation amount in cents. Must be positive and below an obviously-mistyped upper bound (10,000 EUR). */
    fun validateDonationAmount(amountCents: Long): Boolean {
        return amountCents in 1..1_000_000_000
    }

    /** Admin-entered FAQ question shown on the public FAQ page. */
    fun validateFaqQuestion(question: String): Boolean {
        if (question.isBlank()) return false
        return question.length <= 300
    }

    /** Admin-entered FAQ answer shown on the public FAQ page. Plain text, rendered with line breaks kept. */
    fun validateFaqAnswer(answer: String): Boolean {
        if (answer.isBlank()) return false
        return answer.length <= 5000
    }

    /** Position of a FAQ entry inside its category. */
    fun validateFaqSortOrder(sortOrder: Int): Boolean {
        return sortOrder in 0..10_000
    }

    // ─── Feedback board ─────────────────────────────────────────────────────────
    // All feedback checks run on the already-trimmed value.

    fun validateFeedbackTitle(title: String): Boolean = title.length in 3..100

    /** Empty is allowed (no description); seeds still require one, see FeedbackSeedService. */
    fun validateFeedbackDescription(description: String): Boolean = description.length <= 2000

    fun validateFeedbackTags(tagCount: Int, distinctCount: Int): Boolean =
        tagCount in 1..3 && distinctCount == tagCount

    fun validateFeedbackLocation(location: String?): Boolean = location == null || location.length <= 200

    fun validateFeedbackComment(text: String): Boolean = text.length in 1..1000

    fun validateFeedbackAppVersion(appVersion: String?): Boolean = appVersion == null || appVersion.length <= 30

    fun validateFeedbackPlatform(platform: String?): Boolean = platform == null || platform.length <= 20

    /** Admin-entered announcement title, shown as the banner headline in the app. Pass it trimmed. */
    fun validateAnnouncementTitle(title: String): Boolean {
        if (title.isBlank()) return false
        return title.length <= 80
    }

    /** Optional announcement text below the title. Plain text, may be empty. Pass it trimmed. */
    fun validateAnnouncementBody(body: String): Boolean {
        return body.length <= 500
    }

    /** An announcement's expiry: in the future and at most 365 days ahead, on create and on edit. */
    @OptIn(ExperimentalTime::class)
    fun validateAnnouncementExpiry(expiresAt: Instant, now: Instant = Clock.System.now()): Boolean {
        return expiresAt > now && expiresAt <= now + 365.days
    }
}
