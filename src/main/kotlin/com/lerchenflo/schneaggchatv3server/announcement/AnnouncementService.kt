@file:OptIn(ExperimentalTime::class)

package com.lerchenflo.schneaggchatv3server.announcement

import com.lerchenflo.schneaggchatv3server.announcement.model.Announcement
import com.lerchenflo.schneaggchatv3server.announcement.model.AnnouncementResponse
import com.lerchenflo.schneaggchatv3server.announcement.model.AnnouncementText
import com.lerchenflo.schneaggchatv3server.announcement.model.toAnnouncementResponse
import com.lerchenflo.schneaggchatv3server.authentication.AuthController.DEVICETYPE
import com.lerchenflo.schneaggchatv3server.repository.RefreshTokenRepository
import com.lerchenflo.schneaggchatv3server.user.UserLookupService
import com.lerchenflo.schneaggchatv3server.user.UserService
import com.lerchenflo.schneaggchatv3server.util.ValidationUtils
import org.bson.types.ObjectId
import org.springframework.stereotype.Service
import kotlin.jvm.optionals.getOrNull
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * Admin announcements. No push and no socket message: the app asks for the newest one on start,
 * and a dismissal reaches the user's other devices through the settings update
 * (`UserService.updateSettings` -> `notifyUserUpdate`).
 */
@Service
class AnnouncementService(
    private val announcementLookupService: AnnouncementLookupService,
    private val userLookupService: UserLookupService,
    private val refreshTokenRepository: RefreshTokenRepository,
) {

    /**
     * The newest active announcement for the platform of [deviceId] that [userId] has not
     * dismissed yet, or null. Compared against the stored number on the server, so a second
     * device starting before its settings sync arrived cannot briefly show an announcement
     * already dismissed elsewhere.
     *
     * @param deviceId the session of the request. Without one, or with an unknown platform, only
     * announcements for every platform count.
     */
    fun getLatestFor(userId: ObjectId, deviceId: ObjectId?): AnnouncementResponse? {
        val user = userLookupService.findById(userId) ?: return null

        //App store reviewers never see a notice meant for real users
        if (user.username == UserService.TESTACCOUNT_USERNAME) return null

        val platform = deviceId?.let { refreshTokenRepository.findById(it).getOrNull() }?.deviceType

        return announcementLookupService.findActive(
            aboveId = user.settings.seen.lastDismissedAnnouncementId,
            now = Clock.System.now(),
        )
            .firstOrNull { platform in it.platforms || it.platforms == Announcement.ALL_PLATFORMS }
            ?.toAnnouncementResponse(withCreator = false)
    }

    fun listAll(): List<AnnouncementResponse> {
        val announcements = announcementLookupService.findAllNewestFirst()
        return announcements.map { it.toAnnouncementResponse(withCreator = true) }
    }

    fun create(
        adminId: ObjectId,
        german: AnnouncementText,
        austrian: AnnouncementText?,
        english: AnnouncementText?,
        italian: AnnouncementText?,
        expiresAt: Instant,
        platforms: List<DEVICETYPE?>?,
    ): AnnouncementResponse {
        val now = Clock.System.now()
        require(ValidationUtils.validateAnnouncementExpiry(expiresAt, now)) { "Expiry must be in the future and at most 365 days ahead" }

        val validGerman = validated(german, "German")
        val validAustrian = optionalTranslation(austrian, "Vori")
        val validEnglish = optionalTranslation(english, "English")
        val validItalian = optionalTranslation(italian, "Italian")
        val validPlatforms = validatedPlatforms(platforms)

        //Only take a number once everything is valid - a rejected request must not burn one
        val saved = announcementLookupService.save(
            Announcement(
                id = announcementLookupService.nextId(),
                german = validGerman,
                austrian = validAustrian,
                english = validEnglish,
                italian = validItalian,
                expiresAt = expiresAt,
                platforms = validPlatforms,
                createdBy = adminId,
                createdAt = now,
                updatedAt = now,
            )
        )
        return saved.toAnnouncementResponse(withCreator = true)
    }

    /** Edits texts, expiry and platforms. Keeps the number, so users who dismissed it never see it again. */
    fun update(
        id: Long,
        german: AnnouncementText,
        austrian: AnnouncementText?,
        english: AnnouncementText?,
        italian: AnnouncementText?,
        expiresAt: Instant,
        platforms: List<DEVICETYPE?>?,
    ): AnnouncementResponse {
        val now = Clock.System.now()
        require(ValidationUtils.validateAnnouncementExpiry(expiresAt, now)) { "Expiry must be in the future and at most 365 days ahead" }

        //400, not 404: the app reads a 404 from an admin route as "not an admin"
        val existing = announcementLookupService.findById(id)
            ?: throw IllegalArgumentException("Announcement $id not found")

        val saved = announcementLookupService.save(
            existing.copy(
                german = validated(german, "German"),
                austrian = optionalTranslation(austrian, "Vori"),
                english = optionalTranslation(english, "English"),
                italian = optionalTranslation(italian, "Italian"),
                expiresAt = expiresAt,
                platforms = validatedPlatforms(platforms),
                updatedAt = now,
            )
        )
        return saved.toAnnouncementResponse(withCreator = true)
    }

    /** Hard delete. Deleting an id that is already gone is a no-op, e.g. two admins at once. */
    fun delete(id: Long) {
        announcementLookupService.deleteById(id)
    }

    /** A language counts as filled when its title is filled; anything else is stored as absent. */
    private fun optionalTranslation(text: AnnouncementText?, language: String): AnnouncementText? {
        if (text == null || text.title.isBlank()) return null
        return validated(text, language)
    }

    /** Null (field not sent) means every platform. */
    private fun validatedPlatforms(platforms: List<DEVICETYPE?>?): Set<DEVICETYPE> {
        if (platforms == null) return Announcement.ALL_PLATFORMS
        require(platforms.isNotEmpty()) { "Pick at least one platform" }
        return platforms.map { platform ->
            require(platform != null && platform in Announcement.ALL_PLATFORMS) { "Invalid platform" }
            platform
        }.toSet()
    }

    private fun validated(text: AnnouncementText, language: String): AnnouncementText {
        val trimmed = AnnouncementText(title = text.title.trim(), body = text.body.trim())
        require(ValidationUtils.validateAnnouncementTitle(trimmed.title)) { "Invalid $language title: required, at most 80 characters" }
        require(ValidationUtils.validateAnnouncementBody(trimmed.body)) { "Invalid $language text: at most 500 characters" }
        return trimmed
    }
}
