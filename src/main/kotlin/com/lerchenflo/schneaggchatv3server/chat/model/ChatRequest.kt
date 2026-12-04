package com.lerchenflo.schneaggchatv3server.chat.model

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size

/**
 * Body of `/chats/settings`. Every setting is optional: null = leave it unchanged, so a client
 * only sends what it changed and never overwrites a parallel change of another member.
 * No `historyVisibility`: it is fixed at create.
 */
data class ChatSettingsRequest(
    @field:NotBlank(message = "Chat ID must not be blank")
    @field:Size(max = 24, message = "Chat ID too long")
    val chatId: String,

    /** GROUP, every member. Same rules as a group name at creation. */
    val name: String? = null,

    /** GROUP, every member. Empty is allowed (no description). */
    val description: String? = null,

    /** GROUP, admins only. Epoch millis, must be in the future. To remove the timer use [clearExpiresAt]. */
    val expiresAt: Long? = null,

    /** GROUP, admins only. True removes the delete timer (null [expiresAt] already means "unchanged"). Not together with [expiresAt]. */
    val clearExpiresAt: Boolean? = null,

    /** GROUP, admins only. See [Chat.membersCanAdd]. */
    val membersCanAdd: Boolean? = null,

    /** Both chat types, every member, own row only (private). No push for this chat while true. */
    val muted: Boolean? = null,
)

enum class ChatMemberAction {
    ADD_USER,
    REMOVE_USER,
    MAKE_ADMIN,
    REMOVE_ADMIN,
}

/** Body of `/chats/changemembers` (GROUP chats only). */
data class ChatMemberActionRequest(
    val action: ChatMemberAction,

    @field:NotBlank(message = "Chat ID must not be blank")
    @field:Size(max = 24, message = "Chat ID too long")
    val chatId: String,

    /** The user the action is about (for REMOVE_USER the requester themselves = leave). */
    @field:NotBlank(message = "User ID must not be blank")
    @field:Size(max = 24, message = "User ID too long")
    val userId: String,
)
