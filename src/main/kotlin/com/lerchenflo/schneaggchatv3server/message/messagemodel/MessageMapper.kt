package com.lerchenflo.schneaggchatv3server.message.messagemodel

import org.bson.types.ObjectId

/**
 * The message as [requestingUserId] gets it. A deleted one is a tombstone: no content, poll, file or
 * reactions, whatever the document still holds.
 * Keywords: map, convert, message, response, dto, tombstone, deleted
 */
fun Message.toMessageResponse(requestingUserId: ObjectId) : MessageResponse {
    return MessageResponse(
        messageId = this.id.toHexString(),
        chatId = this.chatId.toHexString(),
        senderId = this.senderId?.toHexString(),
        createdVersion = this.createdVersion,
        msgType = this.msgType,

        content = if (this.deleted) "" else this.content,

        pollResponse = if (this.deleted) null else this.poll?.toPollMessageResponse(requestingUserId),
        systemEventResponse = this.systemEvent?.toSystemEventResponse(),
        file = if (this.deleted) null else this.file?.toMessageFileResponse(),

        answerId = this.answerId?.toHexString(),
        sendDate = this.sendDate.toEpochMilliseconds(),
        lastChanged = this.lastChanged.toEpochMilliseconds(),
        deleted = this.deleted,
        edited = this.edited,
        mediaExpired = this.mediaExpired,
        version = this.version,
        readers = this.readers.map { it.toReaderResponse() },
        reactions = if (this.deleted) emptyList() else this.reactions.map { it.toReactionResponse() },
        clientMessageId = if (this.senderId != null && this.senderId == requestingUserId) this.clientMessageId else null,
    )
}

/**
 * Name, size and type of a sent file, as the app gets them.
 * Keywords: map, convert, file, response, dto, attachment, document
 */
fun MessageFile.toMessageFileResponse() : MessageFileResponse {
    return MessageFileResponse(
        name = this.name,
        size = this.size,
        mimeType = this.mimeType,
    )
}

fun Reader.toReaderResponse() : ReaderResponse {
    return ReaderResponse(
        userId = this.userId.toHexString(),
        readAt = this.readAt.toEpochMilliseconds()
    )
}

fun Reaction.toReactionResponse() : ReactionResponse {
    return ReactionResponse(
        userId = this.userId.toHexString(),
        content = this.content,
        reactedAt = this.reactedAt.toEpochMilliseconds(),
    )
}
