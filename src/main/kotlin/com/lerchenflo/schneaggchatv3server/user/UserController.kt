@file:OptIn(ExperimentalTime::class)

package com.lerchenflo.schneaggchatv3server.user

import com.lerchenflo.schneaggchatv3server.authentication.EmailService
import com.lerchenflo.schneaggchatv3server.core.security.currentDeviceOrNull
import com.lerchenflo.schneaggchatv3server.core.security.requireAuth
import com.lerchenflo.schneaggchatv3server.notifications.push.DeviceDirectory
import com.lerchenflo.schneaggchatv3server.notifications.push.PushProvider
import com.lerchenflo.schneaggchatv3server.user.friends.FriendsService
import com.lerchenflo.schneaggchatv3server.user.usermodel.NewFriendsUserResponse
import com.lerchenflo.schneaggchatv3server.user.usermodel.NavigationBarItem
import com.lerchenflo.schneaggchatv3server.user.usermodel.NotificationArea
import com.lerchenflo.schneaggchatv3server.user.usermodel.PinnedChat
import com.lerchenflo.schneaggchatv3server.user.usermodel.PublicEventPush
import com.lerchenflo.schneaggchatv3server.user.usermodel.ProfileVisibility
import com.lerchenflo.schneaggchatv3server.user.usermodel.SeenStateRequest
import com.lerchenflo.schneaggchatv3server.user.usermodel.UserLookupResponse
import com.lerchenflo.schneaggchatv3server.user.usermodel.UserRequest
import com.lerchenflo.schneaggchatv3server.user.usermodel.UserResponse
import com.lerchenflo.schneaggchatv3server.util.RequestLogContext
import com.lerchenflo.schneaggchatv3server.util.ValidationUtils
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import org.bson.types.ObjectId
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.*
import org.springframework.web.multipart.MultipartFile
import java.util.Locale.getDefault
import kotlin.time.ExperimentalTime
import org.springframework.web.server.ResponseStatusException

@RestController
@RequestMapping("/users")
class UserController(
    private val userService: UserService,
    private val friendshipsService: FriendsService,
    private val profileAccessService: ProfileAccessService,
    private val emailService: EmailService,

    private val deviceDirectory: DeviceDirectory,
) {

    @PostMapping("/verificationemail")
    fun sendVerificationEmail(){
        val requestingUserId = requireAuth()

        emailService.sendVerificationEmail(requestingUserId)
    }


    data class NotificationTokenRequest(
        @field:NotBlank(message = "Token must not be blank")
        @field:Size(max = 2000, message = "Token too long")
        val token: String,
        val isAndroid: Boolean
    )

    @PostMapping("/setnotificationtoken")
    fun setNotificationToken(
        @Valid @RequestBody request: NotificationTokenRequest
    ) {
        require(ValidationUtils.validateNotificationToken(request.token, request.isAndroid)) { "Invalid notification token" }

        val requestingUserId = requireAuth()

        val provider = if (request.isAndroid) PushProvider.FCM else PushProvider.APNS
        if (!deviceDirectory.registerPushToken(requestingUserId, currentDeviceOrNull(), provider, request.token)) {
            throw ResponseStatusException(HttpStatus.NOT_FOUND, "Session not found")
        }
    }


    /** Answers with the caller's own row. */
    @PostMapping("/changeusername")
    fun changeUsername(
        @RequestBody(required = true) newUsername: String,
    ): UserResponse {
        val requestingUserId = requireAuth()

        userService.changeUsername(requestingUserId, newUsername.trim().lowercase(getDefault()))
        return profileAccessService.getUserRow(requestingUserId, requestingUserId)
    }

    @PostMapping("/changepassword")
    fun changePassword(
        @Valid @RequestBody(required = true) changeRequest: UserService.PasswordChangeRequest,
    ){
        val requestingUserId = requireAuth()

        userService.changePassword(
            requestingUserId = requestingUserId,
            passwordChangeRequest = changeRequest
        )
    }





    @PostMapping("/sync")
    fun syncUsers(
        @RequestBody requestBody: List<UserService.IdTimeStamp>
    ) : UserService.UserSyncResponse {
        val requestingUserId = requireAuth()

        return userService.userIdSync(
            idTimeStamps = requestBody,
            requesterId = requestingUserId,
        )
    }





    data class UserLookupRequest(
        @field:Size(max = UserService.LOOKUP_MAX_IDS, message = "At most ${UserService.LOOKUP_MAX_IDS} user ids per lookup")
        val userIds: List<String>,
    )

    /** Names and picture timestamps for user ids the client has no user row for. */
    @PostMapping("/lookup")
    fun lookupUsers(
        @Valid @RequestBody request: UserLookupRequest
    ): UserLookupResponse {
        require(request.userIds.all { ValidationUtils.validateObjectId(it) }) { "Invalid user ID" }
        val requestingUserId = requireAuth()

        return userService.lookupUsers(requestingUserId, request.userIds.map { ObjectId(it) })
    }

    @GetMapping("/profilepic/{id}")
    fun getProfilePic(@PathVariable("id") userId: String): ResponseEntity<ByteArray> {
        require(ValidationUtils.validateObjectId(userId)) { "Invalid user ID" }
        val requestingUserId = requireAuth()

        return when (val result = userService.getProfilePic(requestingUserId, ObjectId(userId))) {
            is UserService.ProfilePicResult.Image -> ResponseEntity.ok()
                .contentType(MediaType.IMAGE_JPEG)
                .body(result.bytes)

            UserService.ProfilePicResult.Hidden -> {
                // Hidden by the owner's picture setting: normal behaviour, so no request log row
                RequestLogContext.current()?.expectedFailure = true
                ResponseEntity.status(HttpStatus.FORBIDDEN).build()
            }

            UserService.ProfilePicResult.NotFound -> ResponseEntity.notFound().build()
        }
    }

    /** Answers with the caller's own row (new `profilePicUpdatedAt`). */
    @PostMapping("/setprofilepic")
    fun setProfilePic(
        @RequestParam("profilepic") multipartFile: MultipartFile
    ): UserResponse {
        val requestingUserId = requireAuth()

        userService.changeProfilepic(
            requestingUserId = requestingUserId,
            newPic = multipartFile
        )
        return profileAccessService.getUserRow(requestingUserId, requestingUserId)
    }


    /** Answers with the row of the changed user: the own one, or the friend's as the caller sees it. */
    @PostMapping("/changeprofile")
    fun changeProfile(
        @Valid @RequestBody request: UserRequest
    ): UserResponse {
        val requestingUserId = requireAuth()

        userService.changeUserProfile(
            changingUserId = requestingUserId,
            userRequest = request
        )
        return profileAccessService.getUserRow(requestingUserId, ObjectId(request.userId))
    }


    data class LocationShareRequest(
        val friendId: String,

        val share: Boolean = false,              // share location at all
        val shareSpeedHeading: Boolean = false,  // share speed + heading together
        val shareSnailTrail: Boolean = false,    // share snail trail (full 24h history)
    )

    /** Answers with the friend's row, plus the caller's own row when its `locationShared` flipped. */
    @PostMapping("/sharelocation")
    fun setLocationSharing(
        @RequestBody request: LocationShareRequest
    ): UserService.UserSyncResponse {
        require(ValidationUtils.validateObjectId(request.friendId)) { "Invalid friend ID" }
        val requestingUserId = requireAuth()

        val ownRowChanged = friendshipsService.setLocationSharing(
            userId = requestingUserId,
            friendId = ObjectId(request.friendId),
            share = request.share,
            shareSpeedHeading = request.shareSpeedHeading,
            shareSnailTrail = request.shareSnailTrail,
        )
        return profileAccessService.getUserRows(
            viewerId = requestingUserId,
            userIds = listOfNotNull(ObjectId(request.friendId), requestingUserId.takeIf { ownRowChanged }),
        )
    }


    data class WakePermissionRequest(
        val friendId: String,
        val allowWake: Boolean = false, // may this friend wake the requesting user
    )

    /**
     * Set whether a single friend is allowed to wake the requesting user.
     * The setting always belongs to the caller, so a user can only ever change who may wake
     * themselves - never who may wake someone else. Answers with the friend's row.
     */
    @PostMapping("/setwakepermission")
    fun setWakePermission(
        @RequestBody request: WakePermissionRequest
    ): UserResponse {
        require(ValidationUtils.validateObjectId(request.friendId)) { "Invalid friend ID" }
        val requestingUserId = requireAuth()

        friendshipsService.setWakePermission(
            userId = requestingUserId,
            friendId = ObjectId(request.friendId),
            allowWake = request.allowWake,
        )
        return profileAccessService.getUserRow(requestingUserId, ObjectId(request.friendId))
    }


    data class WakeGlobalRequest(
        val enabled: Boolean = false,
    )

    /**
     * Master switch for the wake feature. While off, nobody can wake the requesting user
     * regardless of the per-friend permissions. Answers with the caller's own row.
     */
    @PostMapping("/setwakeglobal")
    fun setWakeGlobal(
        @RequestBody request: WakeGlobalRequest
    ): UserResponse {
        val requestingUserId = requireAuth()
        userService.setWakeGlobal(requestingUserId, request.enabled)
        return profileAccessService.getUserRow(requestingUserId, requestingUserId)
    }


    /**
     * Partial update of the caller's own [com.lerchenflo.schneaggchatv3server.user.usermodel.PersonalUserSettings].
     * All fields nullable - a null field means "leave unchanged", so a client only ever sends the
     * settings it actually changed. The user id always comes from [requireAuth], never the body.
     */
    data class UserSettingsRequest(
        val mdFormat: Boolean? = null,
        val highlightTodaysMessageTimestamp: Boolean? = null,
        @field:Size(max = 40, message = "Theme too long")
        val theme: String? = null,
        @field:Size(max = 40, message = "Language too long")
        val language: String? = null,
        val mergeMapLocations: Boolean? = null,
        val mergeMapUsers: Boolean? = null,
        val sortMapUsersByPinned: Boolean? = null,
        val mapSightingPush: Boolean? = null,
        @field:Size(max = 40, message = "Map style too long")
        val mapStyle: String? = null,
        val pinnedChats: List<PinnedChat>? = null,
        // Whole list, replaced wholesale like [pinnedChats]. Element length/count are checked in
        // the service, since bean validation can't reach the elements of a List<String>.
        val quickReactions: List<String>? = null,
        // Explicit "back to the app defaults" switch. Needed because a null [quickReactions] already
        // means "leave unchanged" here, while a null stored value means "use the defaults".
        val resetQuickReactions: Boolean? = null,
        // Whole list, replaced wholesale like [quickReactions]; checked in the service
        val navigationBar: List<NavigationBarItem>? = null,
        // Back to the app's default bar, like [resetQuickReactions]
        val resetNavigationBar: Boolean? = null,
        val developerSettings: Boolean? = null,
        // Unknown value: the body can't be read, so 400
        val profilePicVisibility: ProfileVisibility? = null,
        // Who sees the tags of a group, by group id; replaced wholesale like pinnedChats. Same values as
        // profilePicVisibility, unknown value = 400; a key that is not a live group is checked in the service
        val tagVisibility: Map<String, ProfileVisibility>? = null,
        // Whole list, replaced wholesale like pinnedChats ([] = no areas); checked in the service
        val notificationAreas: List<NotificationArea>? = null,
        // Unknown value: the body can't be read, so 400
        val publicEventPush: PublicEventPush? = null,
        // Sent by apps up to 3.1.1, newer ones send both inside [seen]
        val lastContributePopupShown: Long? = null,
        val lastDismissedAnnouncementId: Long? = null,
        // Added to the stored state, never replaces it (see SeenState); checked in the service
        val seen: SeenStateRequest? = null,
    )

    /** Answers with the caller's own row. */
    @PostMapping("/settings")
    fun updateSettings(
        @Valid @RequestBody request: UserSettingsRequest
    ): UserResponse {
        val requestingUserId = requireAuth()

        userService.updateSettings(
            userId = requestingUserId,
            mdFormat = request.mdFormat,
            highlightTodaysMessageTimestamp = request.highlightTodaysMessageTimestamp,
            theme = request.theme,
            language = request.language,
            mergeMapLocations = request.mergeMapLocations,
            mergeMapUsers = request.mergeMapUsers,
            sortMapUsersByPinned = request.sortMapUsersByPinned,
            mapSightingPush = request.mapSightingPush,
            mapStyle = request.mapStyle,
            pinnedChats = request.pinnedChats,
            quickReactions = request.quickReactions,
            resetQuickReactions = request.resetQuickReactions,
            navigationBar = request.navigationBar,
            resetNavigationBar = request.resetNavigationBar,
            developerSettings = request.developerSettings,
            profilePicVisibility = request.profilePicVisibility,
            tagVisibility = request.tagVisibility,
            notificationAreas = request.notificationAreas,
            publicEventPush = request.publicEventPush,
            seenOfOldApp = SeenStateRequest(
                lastContributePopupShown = request.lastContributePopupShown,
                lastDismissedAnnouncementId = request.lastDismissedAnnouncementId,
            ),
            seen = request.seen,
        )
        return profileAccessService.getUserRow(requestingUserId, requestingUserId)
    }


    @GetMapping("/availableusers")
    fun getAvailableUsers(
        @RequestParam("searchterm", required = false) searchTerm: String?,
        // Repeated param (tagids=a&tagids=b): tags and/or categories, at most 20
        @RequestParam("tagids", required = false) tagIds: List<String>?,
    ) : List<NewFriendsUserResponse> {
        if (searchTerm != null) {
            require(ValidationUtils.validateSearchTerm(searchTerm)) { "Search term too long" }
        }

        val requestingUserId = requireAuth()


        return userService.getAvailableUsers(
            searchTerm = searchTerm?.trim()?.lowercase(getDefault()),
            tagIds = tagIds.orEmpty(),
            requestingUserId = requestingUserId
        )

    }


    /** Answers with the other user's row as the caller sees it: pending, or the friend row when this accepted a request. */
    @PostMapping("/addfriend/{id}")
    fun sendFriendRequest(
        @PathVariable("id") touserId: String
    ): UserResponse {
        require(ValidationUtils.validateObjectId(touserId)) { "Invalid user ID" }
        val requestingUserId = requireAuth()

        friendshipsService.sendFriendRequest(
            fromUserId = requestingUserId,
            toUserId = ObjectId(touserId)
        )
        return profileAccessService.getUserRow(requestingUserId, ObjectId(touserId))
    }

    /** Answers with the other user in `deletedUsers`, or their simple row in `updatedUsers` while the two share a chat. */
    @PostMapping("/denyfriend/{id}")
    fun denyFriendRequest(
        @PathVariable("id") touserId: String
    ): UserService.UserSyncResponse {
        require(ValidationUtils.validateObjectId(touserId)) { "Invalid user ID" }
        val requestingUserId = requireAuth()


        friendshipsService.declineFriendRequest(
            requestingUserId,
            ObjectId(touserId)
        )
        return profileAccessService.getUserRows(requestingUserId, listOf(ObjectId(touserId)))
    }

    /** Answers like `/users/denyfriend`. */
    @PostMapping("/removefriend/{id}")
    fun removeFriend(
        @PathVariable("id") removedfriend: String
    ): UserService.UserSyncResponse {
        require(ValidationUtils.validateObjectId(removedfriend)) { "Invalid user ID" }
        val requestingUserId = requireAuth()


        friendshipsService.removeFriend(
            userId = requestingUserId,
            friendId = ObjectId(removedfriend)
        )
        return profileAccessService.getUserRows(requestingUserId, listOf(ObjectId(removedfriend)))
    }

}