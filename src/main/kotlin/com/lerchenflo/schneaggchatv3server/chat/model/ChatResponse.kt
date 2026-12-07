package com.lerchenflo.schneaggchatv3server.chat.model

/**
 * One chat as the client sees it (`/chats/create`, `/chats/fork`, `/chats/sync`, socket `chatchange`). Built per
 * viewer: [ownMuted] is the viewer's own setting. GROUP-only fields are null on DIRECT chats.
 */
data class ChatResponse(
    val id: String,
    val type: ChatType,
    val name: String?,
    val description: String?,

    val updatedAt: Long,
    val profilePicUpdatedAt: Long?,

    val createdAt: Long,
    val creatorId: String?,
    val expiresAt: Long?,
    /** See Chat.membersCanAdd. */
    val membersCanAdd: Boolean?,
    val membershipVersion: Long,
    val historyVisibility: HistoryVisibility,
    val ownMuted: Boolean,
    val members: List<ChatMemberResponse>,
    /** Null = not a fork. */
    val forkInfo: ForkInfoResponse?,
)

/** See ForkInfo. */
data class ForkInfoResponse(
    val parentChatId: String,
    val parentName: String,
    /** Epoch millis. */
    val forkedAt: Long,
    /** User id. */
    val forkedBy: String,
)

/** Only the user id: the client resolves the name (its user rows, else `/users/lookup`). */
data class ChatMemberResponse(
    val userId: String,
    /** Epoch millis. A changed own `joinedAt` tells the client it rejoined (fresh chat). */
    val joinedAt: Long,
    val role: ChatRole,
    val color: Int?,
)
