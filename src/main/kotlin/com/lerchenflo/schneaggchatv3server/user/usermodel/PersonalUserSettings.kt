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

    // What the user has already seen on any device (tour, changelog, popups, announcements, feedback tabs).
    // Only ever added up, see SeenState.
    val seen: SeenState = SeenState(),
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

/**
 * What the user has already seen on any of their devices, so a new one does not show it again.
 * Stored in [PersonalUserSettings.seen], only part of the own row. Nothing in here ever goes back:
 * every device sends what it knows and [add] puts it on top of what is stored.
 */
data class SeenState(
    /** The app tour was finished or skipped. */
    val onboardingSeen: Boolean = false,
    /** Names of the tour steps that start on their own screen, opaque to the server. */
    val tourTags: List<String> = emptyList(),
    /** App version the privacy setup was last finished at, null = never. */
    val privacySetupVersion: String? = null,
    /** App version whose changelog was shown last, null = none yet. */
    val changelogVersion: String? = null,
    /** Feedback board tab (opaque to the server) to the server time it was last opened at, epoch millis. */
    val feedbackTabs: Map<String, Long> = emptyMap(),
    /** Epoch millis the contribute popup was last shown at. A new account starts with its registration time. */
    val lastContributePopupShown: Long = 0L,
    /** Number of the newest dismissed announcement, 0 = none yet. `/announcements/latest` only returns newer ones. */
    val lastDismissedAnnouncementId: Long = 0L,
) {
    /**
     * This state plus what a device [sent]. A time after [now] (epoch millis) counts as [now]: stored as
     * it is, the account would see nothing as new until then. Returns an equal state when [sent] holds
     * nothing new.
     */
    fun add(sent: SeenStateRequest, now: Long): SeenState = SeenState(
        onboardingSeen = onboardingSeen || sent.onboardingSeen == true,
        tourTags = (tourTags + sent.tourTags.orEmpty()).distinct(),
        privacySetupVersion = higherVersion(privacySetupVersion, sent.privacySetupVersion),
        changelogVersion = higherVersion(changelogVersion, sent.changelogVersion),
        feedbackTabs = feedbackTabs + sent.feedbackTabs.orEmpty().mapValues { (tab, time) ->
            maxOf(feedbackTabs[tab] ?: 0L, minOf(time, now))
        },
        lastContributePopupShown = maxOf(lastContributePopupShown, minOf(sent.lastContributePopupShown ?: 0L, now)),
        lastDismissedAnnouncementId = maxOf(lastDismissedAnnouncementId, sent.lastDismissedAnnouncementId ?: 0L),
    )

    /** The first limit this state breaks, null when it is fine. Checked after [add], the request alone can't tell. */
    fun problem(): String? = when {
        tourTags.size > MAX_TOUR_TAGS -> "Too many tour tags"
        feedbackTabs.size > MAX_FEEDBACK_TABS -> "Too many feedback tabs"
        else -> null
    }

    companion object {
        const val MAX_TOUR_TAGS = 200
        const val MAX_FEEDBACK_TABS = 20

        /** The higher of two app versions, compared number by number (3.10.0 > 3.9.1). Equal ones: [stored]. */
        private fun higherVersion(stored: String?, sent: String?): String? {
            if (stored == null || sent == null) return stored ?: sent
            val storedParts = stored.split('.').map { it.toInt() }
            val sentParts = sent.split('.').map { it.toInt() }
            for (i in 0 until maxOf(storedParts.size, sentParts.size)) {
                val difference = (sentParts.getOrNull(i) ?: 0) - (storedParts.getOrNull(i) ?: 0)
                if (difference != 0) return if (difference > 0) sent else stored
            }
            return stored
        }
    }
}

/** [SeenState] as a device sends it (`seen` of the settings request). A missing or null field changes nothing. */
data class SeenStateRequest(
    val onboardingSeen: Boolean? = null,
    val tourTags: List<String>? = null,
    val privacySetupVersion: String? = null,
    val changelogVersion: String? = null,
    val feedbackTabs: Map<String, Long>? = null,
    val lastContributePopupShown: Long? = null,
    val lastDismissedAnnouncementId: Long? = null,
) {
    /** The first invalid value, null when all are fine. */
    fun problem(): String? = when {
        tourTags.orEmpty().any { it.isBlank() || it.length > 60 } -> "Invalid tour tag"
        listOfNotNull(privacySetupVersion, changelogVersion).any { !VERSION_REGEX.matches(it) } -> "Invalid app version"
        feedbackTabs.orEmpty().keys.any { !TAB_REGEX.matches(it) } -> "Invalid feedback tab"
        feedbackTabs.orEmpty().values.any { it < 0 } -> "Invalid feedback tab time"
        (lastContributePopupShown ?: 0L) < 0 -> "Invalid contribute popup time"
        (lastDismissedAnnouncementId ?: 0L) < 0 -> "Invalid announcement number"
        else -> null
    }

    private companion object {
        val VERSION_REGEX = "^[0-9]{1,6}(\\.[0-9]{1,6}){0,3}$".toRegex()

        // The names become keys in the database, where a dot or a dollar sign would break
        val TAB_REGEX = "^[A-Za-z0-9_-]{1,40}$".toRegex()
    }
}
