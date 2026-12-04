@file:OptIn(ExperimentalTime::class)

package com.lerchenflo.schneaggchatv3server.chat.model

import org.bson.types.ObjectId
import org.springframework.data.annotation.Id
import org.springframework.data.annotation.TypeAlias
import org.springframework.data.mongodb.core.index.CompoundIndex
import org.springframework.data.mongodb.core.index.Indexed
import org.springframework.data.mongodb.core.mapping.Document
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

enum class ChatRole { MEMBER, ADMIN }

/**
 * Membership of one user in one chat. Stored in `chatmembers`, the old `groupmembers` collection
 * renamed in place. A DIRECT chat always has exactly two rows, also after an account deletion
 * (the partner keeps a read-only chat). Leaving or being removed from a GROUP chat deletes the
 * row: access is "has a row in a chat that is not deleted".
 */
@TypeAlias("chatmember")
@Document("chatmembers")
// Also serves "all members of a chat" (prefix chatId).
@CompoundIndex(name = "chatId_userId_idx", def = "{'chatId': 1, 'userId': 1}", unique = true)
data class ChatMember(
    @Id val id: ObjectId = ObjectId.get(),

    val chatId: ObjectId,

    @Indexed // all chats of a user
    val userId: ObjectId,

    val joinedAt: Instant,

    /**
     * The message version counter ([com.lerchenflo.schneaggchatv3server.util.SyncCollection.MESSAGES])
     * at the join. With [HistoryVisibility.SINCE_JOIN] the member sees only messages whose
     * `createdVersion` is greater than this.
     */
    val joinedAtVersion: Long = 0,

    /** DIRECT chats: always MEMBER. */
    val role: ChatRole = ChatRole.MEMBER,

    /** GROUP only: the member's name color, unique within the chat. */
    val color: Int? = null,

    /**
     * Private: only returned to the member itself. While true the server sends no push for this
     * chat to this member. Replaces `FriendshipSetting.muted` for DIRECT chats.
     */
    val muted: Boolean = false,
)
