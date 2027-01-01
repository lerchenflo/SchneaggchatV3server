package com.lerchenflo.schneaggchatv3server.message

import com.lerchenflo.schneaggchatv3server.chat.ChatAccess
import com.lerchenflo.schneaggchatv3server.chat.ChatLookupService
import com.lerchenflo.schneaggchatv3server.message.messagemodel.Message
import com.lerchenflo.schneaggchatv3server.message.messagemodel.MessageType
import com.lerchenflo.schneaggchatv3server.repository.MessageRepository
import com.lerchenflo.schneaggchatv3server.util.AudioManager
import com.lerchenflo.schneaggchatv3server.util.FileManager
import com.lerchenflo.schneaggchatv3server.util.ImageManager
import org.bson.Document
import org.bson.types.ObjectId
import org.springframework.data.domain.Sort
import org.springframework.data.mongodb.core.MongoTemplate
import org.springframework.data.mongodb.core.query.Criteria
import org.springframework.data.mongodb.core.query.Query
import org.springframework.stereotype.Component
import kotlin.jvm.optionals.getOrNull

@Component
class MessageLookupService(
    private val messageRepository: MessageRepository,

    private val mongoTemplate: MongoTemplate,
    private val chatLookupService: ChatLookupService,
    private val imageManager: ImageManager,
    private val audioManager: AudioManager,
    private val fileManager: FileManager,
) {
    companion object {
        /** The types with a file on the disk, see [deleteMedia]. */
        val MEDIA_TYPES = setOf(MessageType.IMAGE, MessageType.AUDIO, MessageType.FILE)
    }

    fun saveMessage(message: Message) : Message {
        return messageRepository.save(message)
    }

    fun findById(messageId: ObjectId) : Message? {
        return messageRepository.findById(messageId).getOrNull()
    }

    fun findByIds(messageIds: Collection<ObjectId>): List<Message> =
        if (messageIds.isEmpty()) emptyList()
        else mongoTemplate.find(Query(Criteria.where("_id").`in`(messageIds)), Message::class.java)

    /**
     * Send idempotency lookup - resolves a retried send (same [senderId], same
     * [clientMessageId]) back to the message that was already created for it.
     */
    fun findByClientMessageId(senderId: ObjectId, clientMessageId: String): Message? {
        val query = Query(
            Criteria.where("senderId").`is`(senderId)
                .and("clientMessageId").`is`(clientMessageId)
        )
        return mongoTemplate.findOne(query, Message::class.java)
    }

    fun count() : Long {
        return messageRepository.count()
    }

    /**
     * Visible-to-member over several chats: whole chats with FULL history, only messages after the
     * join (`createdVersion > joinedAtVersion`) with SINCE_JOIN. Null when there is no chat.
     * Criteria are built fresh on every call: `Criteria.and()` appends to a shared chain.
     */
    private fun visibleIn(accesses: List<ChatAccess>): Criteria? {
        if (accesses.isEmpty()) return null
        val (full, sinceJoin) = accesses.partition { it.visibleAfter == null }
        val branches = mutableListOf<Criteria>()
        if (full.isNotEmpty()) branches += Criteria.where("chatId").`in`(full.map { it.chat.id })
        sinceJoin.forEach { access ->
            branches += Criteria.where("chatId").`is`(access.chat.id).and("createdVersion").gt(access.visibleAfter!!)
        }
        return branches.singleOrNull() ?: Criteria().orOperator(branches)
    }

    /** Every message [userId] can see in the chats they are a member of now, newest first (recap). */
    fun getAllUserMessages(userId: ObjectId, includeDeleted: Boolean = false): List<Message> {
        val visible = visibleIn(chatLookupService.getAccesses(userId)) ?: return emptyList()
        val query = Query(visible)
        if (!includeDeleted) query.addCriteria(Criteria.where("deleted").`is`(false))
        query.with(Sort.by(Sort.Direction.DESC, "sendDate"))
        return mongoTemplate.find(query, Message::class.java)
    }

    /**
     * `/messages/sync`: messages of [accesses] with `since < version <= watermark`, visible to the
     * member, tombstones included (a deleted message is a row with a new version), oldest version
     * first, capped at [limit] + 1 (the extra row only tells "more pages exist").
     *
     * The caller reads the watermark **before** the member list ([accesses]).
     */
    fun getMessagesSince(accesses: List<ChatAccess>, since: Long, watermark: Long, limit: Int): List<Message> {
        val visible = visibleIn(accesses) ?: return emptyList()
        val query = Query(
            Criteria().andOperator(
                visible,
                Criteria.where("version").gt(since).lte(watermark),
            )
        )
            .with(Sort.by(Sort.Direction.ASC, "version"))
            .limit(limit + 1)

        return mongoTemplate.find(query, Message::class.java)
    }

    /**
     * Initial load and backfill: the newest [limit] messages of one chat visible to the member, by
     * `createdVersion` (age), newest first, older than [beforeVersion] (exclusive) when set.
     * Tombstones are left out: a stored tombstone on the client already beats any older copy.
     * Index `chatId_createdVersion_idx`.
     */
    fun getNewestVisible(access: ChatAccess, beforeVersion: Long?, limit: Int): List<Message> {
        val created = Criteria.where("createdVersion")
        access.visibleAfter?.let { created.gt(it) }
        beforeVersion?.let { created.lt(it) }

        val criteria = Criteria.where("chatId").`is`(access.chat.id).and("deleted").`is`(false)
        val query = Query(
            if (access.visibleAfter != null || beforeVersion != null) Criteria().andOperator(criteria, created) else criteria
        )
            .with(Sort.by(Sort.Direction.DESC, "createdVersion"))
            .limit(limit)

        return mongoTemplate.find(query, Message::class.java)
    }

    /** Messages of [userId] that are not tombstones yet (account deletion). */
    fun findUndeletedBySender(userId: ObjectId): List<Message> =
        mongoTemplate.find(
            Query(Criteria.where("senderId").`is`(userId).and("deleted").`is`(false)),
            Message::class.java,
        )

    /**
     * Deletes the picture, voice recording or file of [message] from the disk. Nothing happens for other types.
     * Keywords: delete, remove, media, image, audio, file, disk, message
     */
    fun deleteMedia(message: Message) = deleteMedia(message.id, message.msgType)

    /**
     * Like the other one, for a message that is not loaded.
     * Keywords: delete, remove, media, image, audio, file, disk, type
     */
    fun deleteMedia(messageId: ObjectId, type: MessageType) {
        when (type) {
            MessageType.IMAGE -> imageManager.deleteMessageImage(messageId)
            MessageType.AUDIO -> audioManager.deleteMessageAudio(messageId)
            MessageType.FILE -> fileManager.deleteMessageFile(messageId)
            MessageType.TEXT, MessageType.POLL, MessageType.SYSTEM -> {}
        }
    }

    /**
     * Hard-deletes every message of a chat (its system messages too) together with their
     * media files. Only for a chat that is gone: no member is left to sync tombstones, and
     * clients wipe the chat locally on the delete. Readers, reactions and poll votes live inside
     * the message document and go with it.
     * @return the number of deleted messages
     * Keywords: delete, remove, all, messages, chat, media, files
     */
    fun deleteAllChatMessages(chatId: ObjectId): Long {
        // Only the media messages need their file deleted, so only their id is loaded - a big chat
        // must not pull its whole history into memory. Raw documents, because a projected Message
        // can't be constructed.
        val mediaQuery = Query(
            Criteria.where("chatId").`is`(chatId).and("msgType").`in`(MEDIA_TYPES.map { it.name })
        )
        mediaQuery.fields().include("_id", "msgType")

        mongoTemplate.find(mediaQuery, Document::class.java, mongoTemplate.getCollectionName(Message::class.java))
            .forEach { document ->
                deleteMedia(document.getObjectId("_id"), MessageType.valueOf(document.getString("msgType")))
            }

        return mongoTemplate.remove(Query(Criteria.where("chatId").`is`(chatId)), Message::class.java).deletedCount
    }
}
