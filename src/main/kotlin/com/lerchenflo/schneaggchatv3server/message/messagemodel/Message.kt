@file:OptIn(ExperimentalTime::class)

package com.lerchenflo.schneaggchatv3server.message.messagemodel

import org.bson.types.ObjectId
import org.springframework.data.annotation.TypeAlias
import org.springframework.data.mongodb.core.index.CompoundIndex
import org.springframework.data.mongodb.core.index.CompoundIndexes
import org.springframework.data.mongodb.core.index.Indexed
import org.springframework.data.mongodb.core.mapping.Document
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

@TypeAlias("message")
@Document("messages")
@CompoundIndexes(
    // Sync: `chatId IN myChats AND version > since`.
    CompoundIndex(name = "chatId_version_idx", def = "{'chatId': 1, 'version': 1}"),
    // Backfill (older messages of one chat by createdVersion) and the visible-to-member filter.
    CompoundIndex(name = "chatId_createdVersion_idx", def = "{'chatId': 1, 'createdVersion': 1}"),
    // Send idempotency: a retried send (offline queue, lost response, replayed auth-refresh
    // request) reuses the client's original `clientMessageId` and must resolve to the SAME
    // document instead of creating a duplicate. Partial on {'$type': 'string'} so SYSTEM
    // messages (never keyed, `senderId` null) and plain nulls don't collide with each other.
    // Keep this definition byte-identical: production already has it.
    CompoundIndex(
        name = "sender_client_message_idx",
        def = "{'senderId': 1, 'clientMessageId': 1}",
        unique = true,
        partialFilter = "{'clientMessageId': {'\$type': 'string'}}"
    ),
)
data class Message(
    val id: ObjectId = ObjectId.get(),

    /** The chat (DIRECT or GROUP) this message belongs to. */
    val chatId: ObjectId,

    /**
     * Null for SYSTEM messages: the chat "speaks for itself", so sync, delete permission and
     * [com.lerchenflo.schneaggchatv3server.recap.RecapService] stats are not affected by who
     * performed the action. The actor is in `systemEvent.actorId`
     * (see [com.lerchenflo.schneaggchatv3server.message.system.SystemMessageService]).
     */
    @Indexed
    val senderId: ObjectId?,

    /**
     * [version] at insert, never changed afterwards. Decides whether a member sees the message
     * (`createdVersion > member.joinedAtVersion` unless the chat is FULL) and pages the backfill.
     * Never use [version] for that: a reaction on an old message would make it visible.
     */
    val createdVersion: Long = 0,

    val msgType: MessageType,
    val answerId: ObjectId?,

    val content: String,
    val poll: PollMessage? = null,
    val systemEvent: SystemEvent? = null,
    /** FILE only, stays when the stored file has expired. */
    val file: MessageFile? = null,

    val sendDate: Instant,
    val lastChanged: Instant,

    val deleted: Boolean,

    val edited: Boolean = false,

    /**
     * IMAGE / AUDIO / FILE only: the file was removed by [com.lerchenflo.schneaggchatv3server.message.MediaRetentionService]
     * after the retention time. The message itself (caption, reactions, replies) stays. Stored
     * messages without the field read as false.
     */
    val mediaExpired: Boolean = false,

    /**
     * Monotonic per-collection version stamped by [com.lerchenflo.schneaggchatv3server.util.VersionCounterService]
     * on every write (send/edit/react/vote/delete/read-receipt). This - not [lastChanged] - is the
     * cursor `/messages/sync` filters and paginates on. Not indexed on
     * its own - every sync query filters by chatId first, so `chatId_version_idx` covers it.
     */
    val version: Long = 0,

    val readers: List<Reader>,

    val reactions: List<Reaction> = emptyList(),

    /**
     * Client-generated idempotency key for a send (not for edit/react/vote/delete). Stable
     * across retries of the same logical message - enforced unique per sender by the
     * `sender_client_message_idx` partial index above. Echoed back in [MessageResponse] only to
     * the sender themselves (see [toMessageResponse]) - every other viewer gets `null`.
     */
    val clientMessageId: String? = null,
)

/**
 * What a FILE [Message] says about its file. The bytes are kept by
 * [com.lerchenflo.schneaggchatv3server.util.FileManager] under the message id, which also cleans both texts.
 */
data class MessageFile(
    val name: String,
    /** In bytes, measured by the server. */
    val size: Long,
    /** What the sender claims, never checked against the content. */
    val mimeType: String,
)

data class Reader(
    val userId: ObjectId,
    val readAt: Instant
)

data class Reaction(
    val userId: ObjectId,
    val content: String,
    val reactedAt: Instant,
)

enum class MessageType {
    TEXT,
    IMAGE,
    POLL,
    AUDIO,
    SYSTEM,
    /** Any file, described by [Message.file]. Apps up to 3.1.2 cannot read it, their sync stops. */
    FILE,
}
