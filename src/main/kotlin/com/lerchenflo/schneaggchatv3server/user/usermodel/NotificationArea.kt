package com.lerchenflo.schneaggchatv3server.user.usermodel

import com.lerchenflo.schneaggchatv3server.schneaggmap.model.LatLong
import org.bson.types.ObjectId

/**
 * A shape the user drew on the map: pushes of the ticked [features] only come for places inside
 * an enabled area (docs/done/LOCATION_NOTIFICATIONS_SERVER_PLAN.md). Stored in
 * [PersonalUserSettings.notificationAreas], synced to the own devices only, never logged.
 * Same type in the settings request and the own user's settings.
 */
data class NotificationArea(
    val id: String,                 // client-generated UUID, ≤ 36 chars, unique in the list, kept across edits
    val name: String? = null,       // ≤ 40 chars, trimmed, blank = null; named in the push ("New event in Vorarlberg")
    val polygon: List<LatLong>,     // 3..100 points, closed implicitly (last -> first), non-zero area
    val enabled: Boolean = true,
    val features: Set<AreaFeature> = setOf(AreaFeature.RADAR, AreaFeature.EVENTS), // empty = counts for nothing
)

/**
 * Read model of the area queries (UserLookupService): the user id and the areas only. Every field
 * has a default, so the partial document maps (a projection into [User] failed on missing fields).
 */
data class UserAreas(
    val id: ObjectId,
    val settings: Settings = Settings(),
) {
    data class Settings(val notificationAreas: List<NotificationArea> = emptyList())
}

/** What an area counts for. A later feature ("I'm free now") gets its own value. */
enum class AreaFeature { RADAR, EVENTS }
