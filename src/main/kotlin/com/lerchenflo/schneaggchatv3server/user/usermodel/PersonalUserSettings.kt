package com.lerchenflo.schneaggchatv3server.user.usermodel

/**
 * Per-user app settings, synced across every device of an account via [User.settings].
 * The server never interprets [theme] / [language] / [mapStyle] itself - they are opaque
 * strings mirroring the client-side enum names, sent as-is in [com.lerchenflo.schneaggchatv3server.user.UserController.UserSettingsRequest]
 * and returned as-is in [UserResponse.SelfUserResponse].
 */
data class PersonalUserSettings(
    val mdFormat: Boolean = true,
    val highlightTodaysMessageTimestamp: Boolean = false,

    val theme: String = "SYSTEM",
    val language: String = "SYSTEM",

    val mergeMapLocations: Boolean = true,
    val mergeMapUsers: Boolean = true,
    val sortMapUsersByPinned: Boolean = true,
    val mapSightingPush: Boolean = false, // opt-in: push when police or a mobile radar is seen
    val mapStyle: String = "LIBERTY",

    val pinnedChats: List<PinnedChat> = emptyList(),

    // Quick reaction emojis offered on a long press of a message. Nullable on purpose:
    // null means "never customised", so the client falls back to its own default set and keeps
    // following it when that set changes in a later app version. An empty list is a deliberate
    // choice ("show no quick reactions") and is stored as such. Reset back to null via
    // [com.lerchenflo.schneaggchatv3server.user.UserController.UserSettingsRequest.resetQuickReactions].
    val quickReactions: List<String>? = null,

    // Screens of the app's bottom navigation in their order, the hidden ones included. Null = never
    // customised, like [quickReactions]. Reset back to null via
    // [com.lerchenflo.schneaggchatv3server.user.UserController.UserSettingsRequest.resetNavigationBar].
    val navigationBar: List<NavigationBarItem>? = null,

    val developerSettings: Boolean = false,

    // Who may see this user's profile picture. Interpreted by the server on every way to the picture
    // (ProfileAccessService). Documents written before this field get the default.
    val profilePicVisibility: ProfileVisibility = ProfileVisibility.FRIENDS_AND_GROUPS,

    // Who may see this user's tags of a group (user sync, popup, tag search), by group id. Same values
    // and rule as the picture. Only the user's own choices: a missing group uses the group's
    // defaultVisibility (catalog data).
    val tagVisibility: Map<String, ProfileVisibility> = emptyMap(),

    // Shapes on the map that limit where pushes come from, per feature (radar, public events).
    // At most 10, switched-off ones count. Own devices only, never part of another user's row.
    val notificationAreas: List<NotificationArea> = emptyList(),

    // Push for a new public event: OFF, HOBBIES (one of the user's tags matches) or ALL (also every
    // public event inside one of the user's EVENTS areas). Replaced tagEventPush (beta only) in 3.1.0.
    val publicEventPush: PublicEventPush = PublicEventPush.ALL,

    // Epoch millis of the last time the contribute popup was shown on any device.
    // 0 means never seeded - a fresh account gets this filled in at registration.
    val lastContributePopupShown: Long = 0L,

    // Number of the newest announcement this user dismissed on any device. 0 = none yet (also for
    // documents written before this field existed). Only ever raised, see UserService.updateSettings.
    // /announcements/latest only returns announcements above it.
    val lastDismissedAnnouncementId: Long = 0L,
)

enum class PublicEventPush { OFF, HOBBIES, ALL }

/** [id]: name of a screen in the app, opaque to the server, so a later app version can add or drop screens. */
data class NavigationBarItem(
    val id: String,
    val visible: Boolean,
)

/** [chatId]: hex id of a chat (DIRECT or GROUP) the user is a member of. */
data class PinnedChat(
    val chatId: String,
    val pinTimePoint: Long
)
