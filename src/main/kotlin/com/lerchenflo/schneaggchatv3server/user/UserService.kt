package com.lerchenflo.schneaggchatv3server.user

import com.lerchenflo.schneaggchatv3server.games.schneaggguess.SchneaggguessDailyService
import com.lerchenflo.schneaggchatv3server.tags.TagService
import com.lerchenflo.schneaggchatv3server.authentication.DeviceSessions
import com.lerchenflo.schneaggchatv3server.core.security.HashEncoder
import com.lerchenflo.schneaggchatv3server.chat.ChatLookupService
import com.lerchenflo.schneaggchatv3server.chat.ChatService
import com.lerchenflo.schneaggchatv3server.events.EventService
import com.lerchenflo.schneaggchatv3server.message.MessageService
import com.lerchenflo.schneaggchatv3server.notifications.NotificationService
import com.lerchenflo.schneaggchatv3server.repository.UserRepository
import com.lerchenflo.schneaggchatv3server.user.friends.FriendsLookupService
import com.lerchenflo.schneaggchatv3server.user.friends.FriendsSettingsService
import com.lerchenflo.schneaggchatv3server.user.friends.friendshipmodel.FriendshipSetting
import com.lerchenflo.schneaggchatv3server.user.friends.friendshipmodel.FriendshipStatus
import com.lerchenflo.schneaggchatv3server.user.usermodel.NewFriendsUserResponse
import com.lerchenflo.schneaggchatv3server.user.usermodel.NavigationBarItem
import com.lerchenflo.schneaggchatv3server.user.usermodel.NotificationArea
import com.lerchenflo.schneaggchatv3server.user.usermodel.PinnedChat
import com.lerchenflo.schneaggchatv3server.user.usermodel.PublicEventPush
import com.lerchenflo.schneaggchatv3server.user.usermodel.ProfileVisibility
import com.lerchenflo.schneaggchatv3server.user.usermodel.SeenStateRequest
import com.lerchenflo.schneaggchatv3server.user.usermodel.allows
import com.lerchenflo.schneaggchatv3server.user.usermodel.User
import com.lerchenflo.schneaggchatv3server.user.usermodel.UserLookupResponse
import com.lerchenflo.schneaggchatv3server.user.usermodel.UserRequest
import com.lerchenflo.schneaggchatv3server.user.usermodel.UserResponse
import com.lerchenflo.schneaggchatv3server.tags.model.UserTagResponse
import com.lerchenflo.schneaggchatv3server.user.usermodel.toFriendUserResponse
import com.lerchenflo.schneaggchatv3server.user.usermodel.toLookedUpUserResponse
import com.lerchenflo.schneaggchatv3server.user.usermodel.toSelfUserResponse
import com.lerchenflo.schneaggchatv3server.user.usermodel.toSimpleUserResponse
import com.lerchenflo.schneaggchatv3server.util.AppLogger
import org.springframework.core.io.ClassPathResource
import javax.imageio.ImageIO
import com.lerchenflo.schneaggchatv3server.util.ImageManager
import com.lerchenflo.schneaggchatv3server.util.ValidationUtils
import com.lerchenflo.schneaggchatv3server.util.refuse
import com.lerchenflo.schneaggchatv3server.util.requireAllowed
import com.lerchenflo.schneaggchatv3server.util.requireOrLog
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size
import org.bson.types.ObjectId
import org.springframework.beans.factory.annotation.Value
import org.springframework.dao.DuplicateKeyException
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.multipart.MultipartFile
import org.springframework.web.server.ResponseStatusException
import java.util.Locale.getDefault
import kotlin.time.Clock

@Service
class UserService(
    private val userRepository: UserRepository,
    private val userLookupService: UserLookupService,

    private val friendsLookupService: FriendsLookupService,
    private val friendsSettingsService: FriendsSettingsService,

    private val chatService: ChatService,
    private val chatLookupService: ChatLookupService,
    private val eventService: EventService,

    private val messageService: MessageService,

    private val hashEncoder: HashEncoder,
    private val deviceSessions: DeviceSessions,
    private val imageManager: ImageManager,
    private val notificationService: NotificationService,
    private val profileAccessService: ProfileAccessService,
    private val tagService: TagService,
    private val schneaggguessDailyService: SchneaggguessDailyService,

    @Value("\${defaultaccount.password}") private val defaultPassword: String,

    ) {

    companion object {
        /** Username of the Google Play / App Store review account, see [ensureTestaccount]. */
        const val TESTACCOUNT_USERNAME = "testaccount"

        private const val TESTACCOUNT_PICTURE = "static/web_images/Icon.png"

        /** Most ids one `/users/lookup` call may ask for. Part of the client contract. */
        const val LOOKUP_MAX_IDS = 100
    }

    /**
     * One monitor per user (striped, like ChatLocks) around every read and save of the settings. A user
     * is saved as a whole, so of two devices that change settings at the same moment one would
     * otherwise undo the other.
     */
    private val settingsLocks = Array(256) { Any() }

    private fun settingsLock(userId: ObjectId): Any = settingsLocks[Math.floorMod(userId.hashCode(), settingsLocks.size)]

    fun ensureTestaccount(): User {
        val username = TESTACCOUNT_USERNAME
        val testaccount = userLookupService.findByUsername(username) ?: run {

            val now = Clock.System.now()
            userLookupService.save(
                User(
                    username = username,
                    hashedPassword = hashEncoder.encode(defaultPassword),
                    email = "defaultuser@schneaggchat.com",
                    userDescription = "",
                    userStatus = "Default Test Account for Google Play / App store",
                    birthDate = "2000-01-01",
                    createdAt = now,
                    updatedAt = now,
                    emailVerifiedAt = now
                )
            )
        }
        return withTestaccountPicture(testaccount)
    }

    /** The snail of the app icon, also put back when the picture file is gone (e.g. a new images folder). */
    private fun withTestaccountPicture(testaccount: User): User {
        val userId = testaccount.id.toHexString()
        if (imageManager.hasProfilePic(userId, group = false)) return testaccount
        return try {
            val snail = ClassPathResource(TESTACCOUNT_PICTURE).inputStream.use { ImageIO.read(it) }
            imageManager.writeBundledProfilePic(snail, userId, group = false)
            val now = Clock.System.now()
            userLookupService.save(testaccount.copy(profilePicUpdatedAt = now, updatedAt = now))
        } catch (e: Exception) {
            // Outside the container there is no /app/images folder; the account works without a picture
            AppLogger.warn("Test account picture not stored: ${e.message}", tag = "testaccount_picture_failed")
            testaccount
        }
    }



    data class IdTimeStamp(
        @field:NotBlank(message = "ID must not be blank")
        @field:Size(max = 100, message = "ID too long")
        val id: String,
        @field:NotBlank(message = "Timestamp must not be blank")
        @field:Size(max = 30, message = "Timestamp too long")
        val timeStamp: String
    )

    data class UserSyncResponse(val updatedUsers: List<UserResponse>, val deletedUsers: List<String>)
    fun userIdSync(idTimeStamps: List<IdTimeStamp>, requesterId: ObjectId) : UserSyncResponse{
        //Users which the client has on his device
        val clientUsers = idTimeStamps.associate {
            it.id to it.timeStamp
        }

        //All users this current client has interacted with (Friends, requested, blocked etc)
        var allFriendInteractions = friendsLookupService.getAllInteractions(requesterId)

        //Add own user (also needs to be synced)
        allFriendInteractions = allFriendInteractions + FriendsLookupService.UserInteraction(
            userId = requesterId,
            status = FriendshipStatus.ACCEPTED,
            requesterId = requesterId,
        )

        // Create a map for easy lookup
        val interactionMap = allFriendInteractions.associateBy { it.userId }

        //Plus everyone who shares a chat with me (event groups, ex-friends in a read-only DIRECT chat):
        //without a friendship row they get the simple shape, so the client has their name
        val chatPartnerIds = chatLookupService.getCoMemberIds(requesterId) - interactionMap.keys

        //Find all user objects; a deleted account is not found and leaves the client's list
        val currentFriends = userRepository.findAllById(interactionMap.keys + chatPartnerIds).toList()

        val usersToAdd = currentFriends
            .filter { it.id.toHexString() !in clientUsers.keys }

        val usersToUpdate = currentFriends
            .filter { user ->
                clientUsers[user.id.toHexString()]?.toLong()?.let { clientTimestamp ->
                    val changedAt = if (user.id == requesterId) user.ownRowUpdatedAt() else user.updatedAt
                    changedAt.toEpochMilliseconds() > clientTimestamp ||
                            (interactionMap[user.id]?.lastChanged?.toEpochMilliseconds() ?: 0) > clientTimestamp
                } ?: false
            }

        val currentFriendIdStrings = currentFriends.map { it.id.toHexString() }.toSet()
        val usersToRemove = clientUsers.keys.filter { it !in currentFriendIdStrings && it != requesterId.toHexString() } //do not remove own user

        val finalExistingToUpdate = usersToUpdate + usersToAdd

        // Loaded once, and only if a row's picture access depends on a shared group
        val coMembers by lazy { profileAccessService.coMemberIds(requesterId) }
        val tagContext = profileAccessService.tagViewContext(finalExistingToUpdate)

        val addusers = finalExistingToUpdate.map { user ->

            //Calculate newest lastchanged timestamp
            val userTimestamp = user.updatedAt.toEpochMilliseconds()
            val friendshipTimestamp = interactionMap[user.id]?.lastChanged?.toEpochMilliseconds() ?: 0
            val newestTimestamp = maxOf(userTimestamp, friendshipTimestamp)

            serializeSyncUser(
                user = user,
                requestingUserId = requesterId,
                friendshipStatus = interactionMap[user.id]?.status,
                requesterId = interactionMap[user.id]?.requesterId,
                lastChangedAt = newestTimestamp,
                profilePicVisible = profileAccessService.canSee(requesterId, user, interactionMap[user.id]) {
                    user.id in coMembers
                },
                tags = profileAccessService.visibleTags(requesterId, user, interactionMap[user.id], tagContext) {
                    user.id in coMembers
                },
                nickName = interactionMap[user.id]?.nickName,
                shareLocation = interactionMap[user.id]?.shareLocation ?: false,
                shareSpeedHeading = interactionMap[user.id]?.shareSpeedHeading ?: false,
                shareSnailTrail = interactionMap[user.id]?.shareSnailTrail ?: false,
                allowWake = interactionMap[user.id]?.allowWake ?: false,
                otherUserAllowsViewerToWake = interactionMap[user.id]?.otherUserAllowsViewerToWake ?: false,
            )
        }

        return UserSyncResponse(
            updatedUsers = addusers,
            deletedUsers = usersToRemove
        )
    }

    /**
     * New friend search (`/users/availableusers`): everyone without a friendship row with the
     * requester (any status), optionally filtered by username ([searchTerm], already normalized) and
     * by tags ([tagIds]: tags and/or groups, each also matching every tag below it; match rule in
     * TagService.matchesSearch, on the tags the owner shows to the requester). Every result carries
     * those tags; with a filter a matching starred tag first, otherwise by common friends.
     */
    fun getAvailableUsers(
        searchTerm: String?,
        tagIds: List<String>,
        requestingUserId: ObjectId
    ): List<NewFriendsUserResponse> {
        require(tagIds.size <= TagService.MAX_SEARCH_FILTERS) { "Too many tag filters" }

        val filterGroups = if (tagIds.isEmpty()) null else tagService.searchFilterGroups(tagIds.toSet())
        if (filterGroups != null && filterGroups.isEmpty()) return emptyList()
        val matchIds = filterGroups?.values?.flatten()?.toSet()

        val term = searchTerm?.takeIf { it.isNotBlank() }
        val candidates = when {
            matchIds != null -> userLookupService.findWithAnyTag(matchIds, term)
            term != null -> userRepository.findByUsernameContainingIgnoreCase(term)
            else -> userRepository.findAll()
        }

        val interactedUserIds = friendsLookupService.getAllInteractions(requestingUserId).map { it.userId }.toSet()
        // Loaded once, and only if a result's setting depends on a shared group. No friendship row
        // in this pool, so only a public setting or a shared group shows the picture / the tags.
        val coMembers by lazy { profileAccessService.coMemberIds(requestingUserId) }

        val pool = candidates.filter { it.id != requestingUserId && it.id !in interactedUserIds }
        val tagContext = profileAccessService.tagViewContext(pool)
        val results = pool
            .map { user -> user to profileAccessService.visibleTags(requestingUserId, user, null, tagContext) { user.id in coMembers } }
            .filter { (_, tags) -> filterGroups == null || tagService.matchesSearch(tags, filterGroups, tagContext.catalog) }
        if (results.isEmpty()) return emptyList()

        // One query per friend of the requester, instead of one per result
        val commonFriends = friendsLookupService.getUsersWithCommonFriends(requestingUserId)

        val sorted = if (matchIds == null) {
            results.sortedByDescending { (user, _) -> commonFriends[user.id] ?: 0 }
        } else {
            results.sortedWith(
                compareByDescending<Pair<User, List<UserTagResponse>>> { (_, tags) -> tags.any { it.favourite && it.tagId in matchIds } }
                    .thenByDescending { (user, _) -> commonFriends[user.id] ?: 0 }
                    .thenBy { (user, _) -> user.username }
            )
        }

        return sorted.map { (user, tags) ->
            NewFriendsUserResponse(
                id = user.id.toHexString(),
                username = user.username,
                commonFriendCount = commonFriends[user.id] ?: 0,
                profilePicUpdatedAt = searchResultPicTimestamp(user) { user.id in coMembers },
                tags = tags,
            )
        }
    }

    /**
     * Picture timestamp of a search result, null when hidden. Search results never have a friendship
     * row with the requester, so only a public picture or a shared group shows it.
     */
    private fun searchResultPicTimestamp(user: User, sharesGroup: () -> Boolean): Long? {
        val visible = user.settings.profilePicVisibility.allows(
            ownerId = user.id,
            friendshipStatus = null,
            requesterId = null,
            sharesGroup = sharesGroup,
        )
        return user.profilePicUpdatedAt.toEpochMilliseconds().takeIf { visible }
    }


    fun changeUsername(requestingUserId: ObjectId, newName: String) {
        val normalizedNewName = newName.trim().lowercase(getDefault())
        require(!ValidationUtils.containsAdmin(normalizedNewName)) { "Username must not contain \"admin\"" }
        val existingUser = userRepository.findByUsername(normalizedNewName)

        if (existingUser != null) {
            refuse(HttpStatus.CONFLICT, "A user with this username already exists")
        }

        require(ValidationUtils.validateUsername(normalizedNewName)) { "New username is invalid: $normalizedNewName" }

        val user = userRepository.findById(requestingUserId).get()

        val updatedUser = user.copy(
            username = normalizedNewName,
            updatedAt = Clock.System.now()
        )
        userRepository.save(updatedUser)
        //Users with a friendship row get the new name now. Everybody else (group co-members, event
        //participants) knows this user only by id and gets the name from /users/lookup, which the
        //client repeats about once a day per id.
        notificationService.notifyUserUpdate(updatedUser, deleted = false)
    }

    /**
     * Name and picture timestamp for each of [userIds] (`/users/lookup`). In-app data carries user ids
     * instead of names; this resolves the ids a client has no user row for. Any logged-in user may
     * look up any id - names are searchable anyway - but the picture timestamp follows the owner's
     * ProfileVisibility, as on `/users/profilepic/{id}`.
     */
    fun lookupUsers(requesterId: ObjectId, userIds: Collection<ObjectId>): UserLookupResponse {
        val ids = userIds.distinct()
        val users = userRepository.findAllById(ids).toList()
        val visible = profileAccessService.visibleOwnerIds(requesterId, users)
        val foundIds = users.map { it.id }.toSet()

        return UserLookupResponse(
            users = users.map { it.toLookedUpUserResponse(profilePicVisible = it.id in visible) },
            deletedUserIds = ids.filter { it !in foundIds }.map { it.toHexString() },
        )
    }

    sealed interface ProfilePicResult {
        class Image(val bytes: ByteArray) : ProfilePicResult

        /** The owner's picture setting hides it from the requester - expected, never logged. */
        data object Hidden : ProfilePicResult

        /** No such user, or the file is lost (only the lost file is logged). */
        data object NotFound : ProfilePicResult
    }

    fun getProfilePic(requestingUserId: ObjectId, userId: ObjectId): ProfilePicResult {
        val owner = userLookupService.findById(userId) ?: return ProfilePicResult.NotFound

        // The owner's ProfileVisibility decides; a refusal is normal behaviour, not an attack
        if (!profileAccessService.canSee(requestingUserId, owner)) return ProfilePicResult.Hidden

        return try {
            val imageName = imageManager.getProfilePicFileName(userId.toHexString(), false)
            ProfilePicResult.Image(imageManager.loadProfilePicFromFile(imageName))
        } catch (e: IllegalArgumentException) {
            //Every account gets a profile pic at registration, so a missing file is a lost image
            AppLogger.warn("Profile pic missing: ${e.message}", user = userId, tag = "get_user_profilepic_missing")
            ProfilePicResult.NotFound
        }
    }

    fun changeProfilepic(requestingUserId: ObjectId, newPic: MultipartFile){
        val user = userRepository.findById(requestingUserId).get()

        require(ValidationUtils.validatePicture(newPic)) { "New picture is invalid" }

        imageManager.saveProfilePic(
            image = newPic,
            userId = requestingUserId.toHexString(),
            group = false
        )

        val currenttime = Clock.System.now()

        val updatedUser = user.copy(
            updatedAt = currenttime,
            profilePicUpdatedAt = currenttime
        )
        userRepository.save(updatedUser)
        notificationService.notifyUserUpdate(updatedUser, deleted = false)
    }

    fun changeUserProfile(
        changingUserId: ObjectId,
        userRequest: UserRequest
    ) {
        val requestingUser = userLookupService.findById(changingUserId)
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "User not found")

        val user = userLookupService.findById(userRequest.userId)
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "User not found")

        val timeStamp = Clock.System.now()


        //Change something about yourself (Status, email, birthdate)
        if (changingUserId.toHexString() == userRequest.userId) {

            val emailvalid = /* user.emailVerifiedAt != null && */ userRequest.newEmail != null

            //TODO: Send email to the old verified email address
            val somethingChanged = userRequest.newStatus != null || emailvalid || userRequest.newBirthDate != null || userRequest.newPhoneNumber != null

            if (userRequest.newStatus != null) {
                require(ValidationUtils.validateDescription(userRequest.newStatus)) { "New description is invalid" }
            }

            if (userRequest.newEmail != null) {
                require(ValidationUtils.validateEmail(userRequest.newEmail)) { "New email is invalid" }
                if (userLookupService.isEmailTaken(userRequest.newEmail, exceptUserId = user.id)) {
                    refuse(HttpStatus.CONFLICT, "A user with this email already exists")
                }
                AppLogger.info("Setting new Email: ${userRequest.newEmail}", user = user.id)
            }

            if (userRequest.newBirthDate != null) {
                require(ValidationUtils.validateBirthdate(userRequest.newBirthDate)) { "New birthdate is invalid" }
            }

            if (userRequest.newPhoneNumber != null) {
                require(ValidationUtils.validatePhoneNumber(userRequest.newPhoneNumber)) { "New phone number is invalid" }
            }

            val updatedSelf = requestingUser.copy(
                updatedAt = if (somethingChanged) timeStamp else requestingUser.updatedAt,
                userStatus = userRequest.newStatus ?: requestingUser.userStatus,
                birthDate = userRequest.newBirthDate ?: requestingUser.birthDate,
                email = userRequest.newEmail?.let { ValidationUtils.normalizeEmail(it) } ?: requestingUser.email,
                //Blank string clears the stored number, null leaves it unchanged
                phoneNumber = if (userRequest.newPhoneNumber == null) requestingUser.phoneNumber else userRequest.newPhoneNumber.ifBlank { null },
            )
            try {
                userLookupService.save(updatedSelf)
            } catch (e: DuplicateKeyException) {
                // Another account took the address between the isEmailTaken check and this save
                refuse(HttpStatus.CONFLICT, "A user with this email already exists")
            }

            if (somethingChanged) {
                notificationService.notifyUserUpdate(updatedSelf, deleted = false)
            }
        } else {
            //Change something about another user

            requireOrLog(
                "change_friend_settings_not_friends",
                friendsLookupService.areFriends(requestingUser.id, user.id),
                { "Unauthorized user action - user: ${userLookupService.getUsername(requestingUser.id)} is not friends with: ${userLookupService.getUsername(user.id)}" }
            ) { "You are not friends with this user" }

            //Retrieve friendship from db
            val friendshipEntry = friendsLookupService.findFriendship(requestingUser.id, user.id)!!
            val friendshipSetting = friendsSettingsService.getFriendshipSetting(friendshipEntry.id, requestingUser.id)

            //Check if something changed
            val somethingChanged = userRequest.newDescription != null || userRequest.newNickName != null

            if (userRequest.newDescription != null) {
                require(ValidationUtils.validateDescription(userRequest.newDescription)) { "New description is invalid" }
            }

            if (userRequest.newNickName != null) {
                require(ValidationUtils.validateNickname(userRequest.newNickName)) { "New nickname is invalid" }

                //update the nickname (Null or text)
                if (friendshipSetting != null) {
                    friendsSettingsService.saveFriendshipSetting(
                        friendshipSetting.copy(
                            updatedAt = timeStamp,
                            nickName = userRequest.newNickName.ifEmpty { null },
                        )
                    )
                } else {
                    friendsSettingsService.saveFriendshipSetting(
                        FriendshipSetting(
                            friendshipId = friendshipEntry.id,
                            userId = requestingUser.id,
                            nickName = userRequest.newNickName.ifEmpty { null }
                        )
                    )
                }
            }

            val updatedUser = user.copy(
                updatedAt = if (somethingChanged) timeStamp else user.updatedAt,
                userDescription = userRequest.newDescription ?: user.userDescription
            )
            userLookupService.save(updatedUser)
            if (somethingChanged) {
                notificationService.notifyUserUpdate(updatedUser, deleted = false)
            }
        }
    }


    data class PasswordChangeRequest(
        @field:NotBlank(message = "Old password must not be blank")
        @field:Size(max = 128, message = "Old password too long")
        val oldPassword: String,
        @field:NotBlank(message = "New password must not be blank")
        @field:Size(min = 8, max = 128, message = "New password must be between 8 and 128 characters")
        @field:Pattern(
            regexp = "^(?=.*[a-z])(?=.*[A-Z])(?=.*\\d).{8,}\$",
            message = "Password must be at least 8 characters long and contain at least one digit, uppercase and lowercase character."
        )
        val newPassword: String
    )

    fun changePassword(requestingUserId: ObjectId, passwordChangeRequest: PasswordChangeRequest) {
        val user = userRepository.findById(requestingUserId).get()

        require(
            hashEncoder.matches(passwordChangeRequest.oldPassword, user.hashedPassword)
        ) { "Old password does not match"}

        requireAllowed(passwordChangeRequest.oldPassword != passwordChangeRequest.newPassword) { "Password can not be the same"}

        userRepository.save(user.copy(
            hashedPassword = hashEncoder.encode(passwordChangeRequest.newPassword)
        ))

        //All tokens invalidated
        deviceSessions.endAll(user.id)

    }

    /**
     * Master switch for the wake feature. While off, nobody can wake this user regardless of the
     * per-friend permissions in FriendshipSetting.allowWake.
     */
    fun setWakeGlobal(userId: ObjectId, enabled: Boolean) {
        val user = userLookupService.findById(userId)
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "User not found")

        if (user.allowWakeGlobal == enabled) return

        val updatedUser = user.copy(
            allowWakeGlobal = enabled,
            updatedAt = Clock.System.now(),
        )
        userLookupService.save(updatedUser)

        //Bumping updatedAt is what gets this into the next /users/sync for the user's other devices.
        notificationService.notifyUserUpdate(updatedUser, deleted = false)
    }

    /**
     * Partial update of the caller's own [PersonalUserSettings]. Every parameter is nullable and
     * a null means "leave this field unchanged" - mirrors [changeUserProfile]'s [UserRequest]
     * convention, so a client only ever sends the fields it actually changed.
     */
    fun updateSettings(
        userId: ObjectId,
        mdFormat: Boolean?,
        highlightTodaysMessageTimestamp: Boolean?,
        theme: String?,
        language: String?,
        mergeMapLocations: Boolean?,
        mergeMapUsers: Boolean?,
        sortMapUsersByPinned: Boolean?,
        mapSightingPush: Boolean?,
        mapStyle: String?,
        pinnedChats: List<PinnedChat>?,
        quickReactions: List<String>?,
        resetQuickReactions: Boolean?,
        navigationBar: List<NavigationBarItem>?,
        resetNavigationBar: Boolean?,
        developerSettings: Boolean?,
        profilePicVisibility: ProfileVisibility?,
        tagVisibility: Map<String, ProfileVisibility>?,
        notificationAreas: List<NotificationArea>?,
        publicEventPush: PublicEventPush?,
        seen: SeenStateRequest?,
    ): Unit = synchronized(settingsLock(userId)) {
        val user = userLookupService.findById(userId)
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "User not found")

        require(pinnedChats == null || pinnedChats.size <= 200) { "Too many pinned chats" }
        pinnedChats?.forEach {
            require(ValidationUtils.validateObjectId(it.chatId)) { "Invalid pinned chat ID" }
        }

        require(quickReactions == null || quickReactions.size <= 200) { "Too many quick reactions" }
        quickReactions?.forEach {
            //Same bound the reaction endpoint itself enforces, so a stored quick reaction is always sendable
            require(ValidationUtils.validateReactionContent(it)) { "Invalid quick reaction" }
        }
        require(quickReactions == null || quickReactions.distinct().size == quickReactions.size) { "Duplicate quick reaction" }

        if (navigationBar != null) {
            require(navigationBar.size <= 20) { "Too many navigation bar items" }
            require(navigationBar.all { it.id.isNotBlank() && it.id.length <= 40 }) { "Invalid navigation bar item" }
            require(navigationBar.distinctBy { it.id }.size == navigationBar.size) { "Duplicate navigation bar item" }
        }

        tagVisibility?.let { tagService.requireTagGroups(it.keys) }
        val cleanAreas = notificationAreas?.let { areas ->
            ValidationUtils.validateNotificationAreas(areas)?.let { problem -> throw IllegalArgumentException(problem) }
            areas.map { it.copy(name = it.name?.trim()?.ifEmpty { null }) }
        }

        seen?.problem()?.let { problem -> throw IllegalArgumentException(problem) }

        // A pin names one of the user's chats. A pin of a chat the user left, or one that is gone,
        // is dropped instead of failing the request, so a stale pin on the client never blocks saving.
        val ownPins = pinnedChats?.let { pins ->
            val myChats = chatLookupService.getChatIds(userId).toSet()
            pins.map { it.copy(chatId = ObjectId(it.chatId).toHexString()) }.filter { ObjectId(it.chatId) in myChats }
        }

        val current = user.settings
        val now = Clock.System.now()

        val newSeen = seen?.let { current.seen.add(it, now.toEpochMilliseconds()) } ?: current.seen
        newSeen.problem()?.let { problem -> throw IllegalArgumentException(problem) }

        // Spelled out instead of the `?:` the other fields use: null is already taken here
        // ("leave unchanged"), so clearing the list back to the app defaults needs its own flag.
        val newQuickReactions = when {
            resetQuickReactions == true -> null
            quickReactions != null -> quickReactions
            else -> current.quickReactions
        }
        val newNavigationBar = when {
            resetNavigationBar == true -> null
            else -> navigationBar ?: current.navigationBar
        }

        val newSettings = current.copy(
            mdFormat = mdFormat ?: current.mdFormat,
            highlightTodaysMessageTimestamp = highlightTodaysMessageTimestamp
                ?: current.highlightTodaysMessageTimestamp,
            theme = theme ?: current.theme,
            language = language ?: current.language,
            mergeMapLocations = mergeMapLocations ?: current.mergeMapLocations,
            mergeMapUsers = mergeMapUsers ?: current.mergeMapUsers,
            sortMapUsersByPinned = sortMapUsersByPinned ?: current.sortMapUsersByPinned,
            mapSightingPush = mapSightingPush ?: current.mapSightingPush,
            mapStyle = mapStyle ?: current.mapStyle,
            pinnedChats = ownPins ?: current.pinnedChats,
            quickReactions = newQuickReactions,
            navigationBar = newNavigationBar,
            developerSettings = developerSettings ?: current.developerSettings,
            profilePicVisibility = profilePicVisibility ?: current.profilePicVisibility,
            tagVisibility = tagVisibility ?: current.tagVisibility,
            notificationAreas = cleanAreas ?: current.notificationAreas,
            publicEventPush = publicEventPush ?: current.publicEventPush,
            seen = newSeen,
        )

        if (newSettings == current) return

        // Others only see two settings, through what they show or hide on their row of this user: the
        // picture timestamp and the tags. Everything else is private and only reaches the own devices.
        val visibleToOthers = newSettings.profilePicVisibility != current.profilePicVisibility ||
                newSettings.tagVisibility != current.tagVisibility

        // The bumped time gets the change into the next /users/sync of everyone it concerns
        if (visibleToOthers) {
            val updatedUser = userLookupService.save(user.copy(settings = newSettings, updatedAt = now))
            notificationService.notifyUserUpdate(updatedUser, deleted = false)
        } else {
            val updatedUser = userLookupService.save(user.copy(settings = newSettings, ownUpdatedAt = now))
            notificationService.notifyOwnUserUpdate(updatedUser)
        }
    }

    /**
     * Reset password via email token (no old password required)
     */
    fun resetPassword(userId: ObjectId, newPassword: String) {
        val user = userRepository.findById(userId).orElseThrow {
            ResponseStatusException(HttpStatus.NOT_FOUND, "User not found")
        }

        userRepository.save(user.copy(
            hashedPassword = hashEncoder.encode(newPassword),
            updatedAt = Clock.System.now()
        ))

        //All tokens invalidated
        deviceSessions.endAll(user.id)
    }



    /**
     * Serialize a user into a specific response according to the friendship status
     * @param User the user to be serialized
     * @param requestingUserId the user which requested the serialisation
     */
    private fun serializeSyncUser(user: User, requestingUserId : ObjectId, friendshipStatus: FriendshipStatus?, requesterId: ObjectId?, lastChangedAt: Long? = null, profilePicVisible: Boolean, tags: List<UserTagResponse>, nickName: String? = null, shareLocation: Boolean = false, shareSpeedHeading: Boolean = false, shareSnailTrail: Boolean = false, allowWake: Boolean = false, otherUserAllowsViewerToWake: Boolean = false): UserResponse {
        //User requests his own data
        if (requestingUserId == user.id) {
            return user.toSelfUserResponse(locationShared = friendsLookupService.hasActiveLocationSharing(user.id))
        }

        //User requests friends data
        else if (friendshipStatus == FriendshipStatus.ACCEPTED) {
            return user.toFriendUserResponse(
                tags = tags,
                requesterId = requesterId,
                nickName = nickName,
                shareLocation = shareLocation,
                shareSpeedHeading = shareSpeedHeading,
                shareSnailTrail = shareSnailTrail,
                allowWake = allowWake,
                otherUserAllowsViewerToWake = otherUserAllowsViewerToWake,
                updatedAt = lastChangedAt,
            )
        }

        //User requests random other users data
        else {
            return user.toSimpleUserResponse(
                friendShipStatus = friendshipStatus,
                requesterId = requesterId,
                profilePicVisible = profilePicVisible,
                tags = tags,
                updatedAt = lastChangedAt,
            )
        }
    }


    /**
     * Function to delete a user account with all messages etc
     */
    fun deleteAccount(userId: ObjectId) {
        val user = userLookupService.findById(userId) ?: return

        // Notify friends before deleting friendships (list would be empty after)
        notificationService.notifyUserUpdate(user, deleted = true)

        //End every device session, push targets and sockets included
        deviceSessions.endAll(userId)

        //Own events deleted, taken off everyone else's events (F8). Before the friendships go:
        //an event's audience is the creator's friends.
        eventService.removeUser(userId)

        //Delete all friendships, pending, declined and blocked rows included
        friendsLookupService.getAllInteractions(userId).forEach { interaction ->
            val friendship = friendsLookupService.findFriendship(userId, interaction.userId) ?: return@forEach

            friendsSettingsService.deleteFriendshipSettings(friendship.id)
            friendsLookupService.deleteFriendshipEntry(friendship)
        }

        //Partner links of others pointing at this user go away (their rows stop naming the deleted account)
        tagService.removePartnerLinksTo(userId)

        schneaggguessDailyService.forgetPlayer(userId)

        //Every message of the user becomes a tombstone (no content, media gone), sent to the chats'
        //online members. Before leaving the groups, so a group deleted on the way purges them for good.
        messageService.tombstoneAllOf(userId)

        //Leave all GROUP chats - co-members' devices drop the user from the member list right away.
        //DIRECT chats keep both rows: the partner keeps a read-only chat.
        chatService.leaveAllGroupChats(userId)

        //delete profile pic
        imageManager.deleteProfilePic(userId.toHexString(), group = false)

        //delete user
        userLookupService.deleteUser(userId)
    }


}