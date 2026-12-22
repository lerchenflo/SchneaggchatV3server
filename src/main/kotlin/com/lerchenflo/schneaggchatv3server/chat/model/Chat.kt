@file:OptIn(ExperimentalTime::class)

package com.lerchenflo.schneaggchatv3server.chat.model

import org.bson.types.ObjectId
import org.springframework.data.annotation.Id
import org.springframework.data.annotation.TypeAlias
import org.springframework.data.mongodb.core.index.CompoundIndex
import org.springframework.data.mongodb.core.mapping.Document
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

enum class ChatType { DIRECT, GROUP }

/** Which messages a member sees: all of them, or only those sent after the join. */
enum class HistoryVisibility { FULL, SINCE_JOIN }

/**
 * One conversation. Stored in `chats`, the old `groups` collection renamed in place, so a GROUP
 * chat keeps the old group id (events, group pictures and group extensions still point at it).
 *
 * DIRECT chats are created only by the server (friendship accept, migration), one per pair of
 * users ([pairKey]). A DIRECT chat outlives the friendship: without an ACCEPTED friendship it
 * stays readable but sending is refused.
 */
@TypeAlias("chat")
@Document("chats")
@CompoundIndex(
    name = "pairKey_unique_idx",
    def = "{'pairKey': 1}",
    unique = true,
    partialFilter = "{'pairKey': {'\$type': 'string'}}",
)
data class Chat(
    @Id val id: ObjectId = ObjectId.get(),
    val type: ChatType,

    /** DIRECT only: see [directPairKey]. Null on GROUP chats. */
    val pairKey: String? = null,

    // GROUP only, null on DIRECT chats
    val name: String? = null,
    val description: String? = null,
    val profilePicUpdatedAt: Instant? = null,
    val expiresAt: Instant? = null,
    val creatorId: ObjectId? = null,
    /**
     * True: every member may add their own friends (in an event's chat that only invites them to
     * the event). False or null: only admins add.
     */
    val membersCanAdd: Boolean? = null,

    val createdAt: Instant,
    val updatedAt: Instant,
    val deleted: Boolean = false,

    /**
     * +1 on every member-set change of a GROUP chat (join, leave, remove, account deletion).
     * Friendship changes never touch a DIRECT chat: whether it is writable comes from the
     * friendship status alone.
     */
    val membershipVersion: Long = 0,

    /**
     * Fixed at create, never changed. DIRECT chats and the chat created for an event: FULL. Other GROUP
     * chats: picked by the creator (default SINCE_JOIN); migrated groups: SINCE_JOIN.
     */
    val historyVisibility: HistoryVisibility,

    /** Set when this GROUP chat was forked from another one (`/chats/create` with `parentChatId`), never changed. Null = no fork. */
    val forkInfo: ForkInfo? = null,
)

/** Where a forked GROUP chat comes from: its direct parent, which may be deleted by now. */
data class ForkInfo(
    val parentChatId: ObjectId,
    /** The parent's name at fork time: not every member of the fork can see the parent. */
    val parentName: String,
    val forkedAt: Instant,
    val forkedBy: ObjectId,
)

/**
 * Key of the DIRECT chat between two users: `"<smallerHex>:<largerHex>"`, lowercase hex, the same
 * order as `Friendship.userId1` / `userId2`. A pair of the same user has no chat.
 */
fun directPairKey(a: ObjectId, b: ObjectId): String {
    require(a != b) { "A direct chat needs two different users" }
    val (low, high) = if (a < b) a to b else b to a
    return "${low.toHexString()}:${high.toHexString()}"
}
