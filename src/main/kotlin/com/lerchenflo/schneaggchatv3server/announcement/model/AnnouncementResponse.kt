package com.lerchenflo.schneaggchatv3server.announcement.model

import com.lerchenflo.schneaggchatv3server.authentication.AuthController.DEVICETYPE

/** Shapes match the app's `announcement/data/remote/dto/`. Times are epoch millis. */
data class AnnouncementTextResponse(
    val title: String,
    val body: String,
)

data class AnnouncementResponse(
    val id: Long,
    val german: AnnouncementTextResponse,
    val austrian: AnnouncementTextResponse?,
    val english: AnnouncementTextResponse?,
    val italian: AnnouncementTextResponse?,
    val expiresAt: Long,
    // Who sees it, never empty
    val platforms: List<DEVICETYPE>,
    val createdAt: Long,
    val updatedAt: Long,
    // User id of the admin who wrote it. Only filled for the admin endpoints; the client resolves the name
    val creatorId: String?,
)

/** "Nothing to show" is a normal reply with a null [announcement], not an empty body. */
data class LatestAnnouncementResponse(
    val announcement: AnnouncementResponse?,
)
