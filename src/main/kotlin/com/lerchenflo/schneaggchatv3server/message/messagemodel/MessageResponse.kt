package com.lerchenflo.schneaggchatv3server.message.messagemodel

data class MessageResponse(
    val messageId: String, //Objectid
    val chatId: String,
    /** Null for a SYSTEM message: it speaks for the chat, the actor is in `systemEventResponse`. */
    val senderId: String?,
    /** The version at insert, never changes: orders a chat by age (backfill, initial load). */
    val createdVersion: Long,
    val msgType: MessageType,
    /** `""` for a deleted message (tombstone). */
    val content: String,
    val pollResponse: PollResponse?,
    val systemEventResponse: SystemEventResponse?,
    /** FILE only: also set when the file has expired, null for a deleted message. */
    val file: MessageFileResponse?,
    val answerId: String?,

    val sendDate: Long,
    val lastChanged: Long,
    val deleted: Boolean,
    val edited: Boolean = false,
    /** IMAGE / AUDIO: the file is gone (retention), /messages/images|audios answer 410 "Media expired". */
    val mediaExpired: Boolean,
    val version: Long,
    val readers: List<ReaderResponse>,
    val reactions: List<ReactionResponse>,

    /**
     * Only populated when the requesting user is this message's own sender - see
     * [com.lerchenflo.schneaggchatv3server.message.messagemodel.toMessageResponse]. Lets the
     * sender's own client reconcile a still-in-flight send against a `/messages/sync`/socket
     * pull of the same message that raced ahead of the send's HTTP response, without exposing
     * the key to any other viewer.
     */
    val clientMessageId: String? = null,
)


/** Name, size and type of the file of a FILE message; the bytes come from `/messages/files/{id}`. */
data class MessageFileResponse(
    val name: String,
    /** In bytes. */
    val size: Long,
    val mimeType: String,
)

data class ReaderResponse(
    val userId: String,
    val readAt: Long
)

data class ReactionResponse(
    val userId: String,
    val content: String,
    val reactedAt: Long,
)