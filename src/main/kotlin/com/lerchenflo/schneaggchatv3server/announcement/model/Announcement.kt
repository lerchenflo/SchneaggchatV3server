@file:OptIn(ExperimentalTime::class)

package com.lerchenflo.schneaggchatv3server.announcement.model

import com.lerchenflo.schneaggchatv3server.authentication.AuthController.DEVICETYPE
import org.bson.types.ObjectId
import org.springframework.data.annotation.Id
import org.springframework.data.annotation.TypeAlias
import org.springframework.data.mongodb.core.index.CompoundIndex
import org.springframework.data.mongodb.core.mapping.Document
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * A notice an admin writes in the app's developer settings. Every user except the test account
 * sees the newest active one for their device's platform as a dismissible banner, in their own
 * language.
 *
 * [id] is a running number handed out by [com.lerchenflo.schneaggchatv3server.announcement.AnnouncementLookupService.nextId]
 * and never reused. The read state is only `PersonalUserSettings.lastDismissedAnnouncementId`, so
 * an edit keeps the number: whoever dismissed it never sees it again.
 *
 * German is mandatory because the app falls back to it whenever a translation is missing.
 * `austrian` is the app's Vori.
 */
@TypeAlias("announcement")
@Document("announcements")
@CompoundIndex(name = "id_expiresat_idx", def = "{'_id': -1, 'expiresAt': 1}") // newest active one
data class Announcement(
    @Id val id: Long,

    val german: AnnouncementText,
    val austrian: AnnouncementText? = null,
    val english: AnnouncementText? = null,
    val italian: AnnouncementText? = null,

    val expiresAt: Instant,

    // Never empty. Announcements stored before this field have none and are for everyone
    val platforms: Set<DEVICETYPE> = ALL_PLATFORMS,

    val createdBy: ObjectId,
    val createdAt: Instant,
    val updatedAt: Instant,
) {
    companion object {
        /** The platforms the app runs on. WEB is only the admin panel, which shows no announcements. */
        val ALL_PLATFORMS: Set<DEVICETYPE> = setOf(DEVICETYPE.ANDROID, DEVICETYPE.IOS, DEVICETYPE.DESKTOP)
    }
}

data class AnnouncementText(
    val title: String,
    val body: String,
)
