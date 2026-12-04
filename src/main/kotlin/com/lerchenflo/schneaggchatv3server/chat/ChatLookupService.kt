@file:OptIn(ExperimentalTime::class)

package com.lerchenflo.schneaggchatv3server.chat

import com.lerchenflo.schneaggchatv3server.chat.model.Chat
import com.lerchenflo.schneaggchatv3server.chat.model.ChatMember
import com.lerchenflo.schneaggchatv3server.chat.model.ChatRole
import com.lerchenflo.schneaggchatv3server.chat.model.ChatType
import com.lerchenflo.schneaggchatv3server.chat.model.HistoryVisibility
import com.lerchenflo.schneaggchatv3server.chat.model.directPairKey
import com.lerchenflo.schneaggchatv3server.message.messagemodel.Message
import com.lerchenflo.schneaggchatv3server.repository.ChatMemberRepository
import com.lerchenflo.schneaggchatv3server.repository.ChatRepository
import com.lerchenflo.schneaggchatv3server.user.friends.FriendsLookupService
import org.bson.types.ObjectId
import org.springframework.dao.DuplicateKeyException
import org.springframework.stereotype.Service
import kotlin.jvm.optionals.getOrNull
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * A user's member row in a chat that is not deleted. Every access check starts from one of these,
 * so "member" always means "has a row and the chat is not deleted".
 */
data class ChatAccess(val chat: Chat, val member: ChatMember) {

    /**
     * Visible-to-member: null = the whole history (FULL), else only messages whose `createdVersion`
     * is above this. Always `createdVersion`, never `version`: a reaction on an old message bumps
     * its version and must not reveal it to someone who joined later.
     */
    val visibleAfter: Long? =
        if (chat.historyVisibility == HistoryVisibility.FULL) null else member.joinedAtVersion

    fun canSee(message: Message): Boolean =
        message.chatId == chat.id && (visibleAfter == null || message.createdVersion > visibleAfter)

    /** GROUP-only route or field: [ChatError.CHAT_DIRECT_NOT_ALLOWED] on a DIRECT chat. */
    fun requireGroup(): ChatAccess {
        if (chat.type != ChatType.GROUP) chatError(ChatError.CHAT_DIRECT_NOT_ALLOWED)
        return this
    }

    /** Admin-only action: GROUP chats only, then [ChatError.CHAT_ADMIN_ONLY] for a non-admin. */
    fun requireAdmin(): ChatAccess {
        requireGroup()
        if (member.role != ChatRole.ADMIN) chatError(ChatError.CHAT_ADMIN_ONLY)
        return this
    }
}

/** The other user of a DIRECT chat. */
fun Chat.directPartnerOf(userId: ObjectId): ObjectId {
    val pair = requireNotNull(pairKey) { "Chat $id is not a direct chat" }.split(":").map(::ObjectId)
    return pair.single { it != userId }
}

/**
 * Reads chats and member rows, and answers the access questions (docs/E2E_ROADMAP_SERVER_PLAN.md,
 * section 1.3):
 * - read (sync, backfill, media, settings): [requireMember], then [ChatAccess.canSee] per message;
 * - write (send, react, vote, edit, delete, set read): [requireSender], then [ChatAccess.canSee].
 *
 * Writes that change the member set (and bump `membershipVersion`) belong in the chat service.
 */
@Service
class ChatLookupService(
    private val chatRepository: ChatRepository,
    private val chatMemberRepository: ChatMemberRepository,
    private val friendsLookupService: FriendsLookupService,
) {

    // ---- Access ----

    /** The user's access to a chat that is not deleted, or null. */
    fun findAccess(userId: ObjectId, chatId: ObjectId): ChatAccess? {
        val chat = chatRepository.findByIdAndDeletedFalse(chatId) ?: return null
        val member = chatMemberRepository.findByChatIdAndUserId(chatId, userId) ?: return null
        return ChatAccess(chat, member)
    }

    /** Read access: [ChatError.CHAT_NOT_FOUND] (unknown or deleted), [ChatError.CHAT_NOT_MEMBER]. */
    fun requireMember(userId: ObjectId, chatId: ObjectId): ChatAccess {
        val chat = chatRepository.findByIdAndDeletedFalse(chatId) ?: chatError(ChatError.CHAT_NOT_FOUND)
        val member = chatMemberRepository.findByChatIdAndUserId(chatId, userId) ?: chatError(ChatError.CHAT_NOT_MEMBER)
        return ChatAccess(chat, member)
    }

    /** Write access: [requireMember], and in a DIRECT chat an ACCEPTED friendship ([ChatError.CHAT_NOT_FRIENDS]). */
    fun requireSender(userId: ObjectId, chatId: ObjectId): ChatAccess {
        val access = requireMember(userId, chatId)
        if (!canSend(access)) chatError(ChatError.CHAT_NOT_FRIENDS)
        return access
    }

    /**
     * GROUP: every member. DIRECT: only while the friendship is ACCEPTED; the chat itself never
     * changes with the friendship (it outlives it, read-only).
     */
    fun canSend(access: ChatAccess): Boolean = when (access.chat.type) {
        ChatType.GROUP -> true
        ChatType.DIRECT -> friendsLookupService.areFriends(
            access.member.userId,
            access.chat.directPartnerOf(access.member.userId),
        )
    }

    fun isMember(userId: ObjectId, chatId: ObjectId): Boolean = findAccess(userId, chatId) != null

    // ---- Chats of a user ----

    /** Every chat [userId] is a member of right now (deleted chats excluded). */
    fun getAccesses(userId: ObjectId): List<ChatAccess> {
        val rows = chatMemberRepository.findByUserId(userId)
        if (rows.isEmpty()) return emptyList()
        val chats = chatRepository.findByIdInAndDeletedFalse(rows.map { it.chatId }).associateBy { it.id }
        return rows.mapNotNull { row -> chats[row.chatId]?.let { ChatAccess(it, row) } }
    }

    fun getChatIds(userId: ObjectId): List<ObjectId> = getAccesses(userId).map { it.chat.id }

    /** Everyone who shares any chat with [userId], without [userId] (`/users/sync` co-members). */
    fun getCoMemberIds(userId: ObjectId): Set<ObjectId> = coMembers(userId, getChatIds(userId))

    /**
     * Everyone who shares a GROUP chat with [userId], without [userId]: "shares a group" of
     * `ProfileVisibility.FRIENDS_AND_GROUPS`. DIRECT chats do not count: they outlive the friendship,
     * so an ex-friend or a blocked user would keep seeing what that setting hides.
     */
    fun getGroupCoMemberIds(userId: ObjectId): Set<ObjectId> =
        coMembers(userId, getAccesses(userId).filter { it.chat.type == ChatType.GROUP }.map { it.chat.id })

    private fun coMembers(userId: ObjectId, chatIds: List<ObjectId>): Set<ObjectId> {
        if (chatIds.isEmpty()) return emptySet()
        return chatMemberRepository.findByChatIdIn(chatIds).map { it.userId }.filter { it != userId }.toSet()
    }

    // ---- Single chats ----

    /** A chat that is not deleted, or null. */
    fun getChat(chatId: ObjectId): Chat? = chatRepository.findByIdAndDeletedFalse(chatId)

    /** The DIRECT chat of two users, deleted or not, or null. */
    fun getDirectChat(a: ObjectId, b: ObjectId): Chat? = chatRepository.findByPairKey(directPairKey(a, b))

    /** For pushes and logs: the GROUP name, `""` for a DIRECT or unknown chat. */
    fun getChatName(chatId: ObjectId): String = chatRepository.findById(chatId).getOrNull()?.name ?: ""

    fun getMembers(chatId: ObjectId): List<ChatMember> = chatMemberRepository.findByChatId(chatId)

    fun getMembersOfChats(chatIds: Collection<ObjectId>): List<ChatMember> =
        if (chatIds.isEmpty()) emptyList() else chatMemberRepository.findByChatIdIn(chatIds)

    /** GROUP chats whose expiry passed (DIRECT chats never expire). */
    fun getExpiredChats(before: Instant): List<Chat> = chatRepository.findByDeletedFalseAndExpiresAtBefore(before)

    // ---- Plain writes (the chat service decides when) ----

    fun saveChat(chat: Chat): Chat = chatRepository.save(chat)

    fun saveMember(member: ChatMember): ChatMember = chatMemberRepository.save(member)

    /** True if a row was deleted. */
    fun removeMember(chatId: ObjectId, userId: ObjectId): Boolean =
        chatMemberRepository.deleteByChatIdAndUserId(chatId, userId) > 0

    /**
     * The DIRECT chat of [a] and [b] with both member rows, created on their first friendship
     * accept. A chat that exists is reused as it is (re-accept after unfriend or block). Safe
     * against a parallel accept: the unique `pairKey` and `(chatId, userId)` indexes let only one
     * insert win, the loser reads the winner's row. DIRECT chats show the whole history (FULL), so
     * `joinedAtVersion` stays 0. Lives here, not in ChatService, because FriendsService calls it and
     * ChatService already depends on FriendsService.
     */
    fun getOrCreateDirectChat(a: ObjectId, b: ObjectId): Chat {
        val pairKey = directPairKey(a, b)
        val now = Clock.System.now()

        val chat = chatRepository.findByPairKey(pairKey) ?: try {
            chatRepository.insert(
                Chat(
                    type = ChatType.DIRECT,
                    pairKey = pairKey,
                    createdAt = now,
                    updatedAt = now,
                    historyVisibility = HistoryVisibility.FULL,
                )
            )
        } catch (e: DuplicateKeyException) {
            chatRepository.findByPairKey(pairKey) ?: throw e
        }

        listOf(a, b).forEach { userId ->
            if (chatMemberRepository.findByChatIdAndUserId(chat.id, userId) != null) return@forEach
            try {
                chatMemberRepository.insert(ChatMember(chatId = chat.id, userId = userId, joinedAt = now))
            } catch (_: DuplicateKeyException) {
                // A parallel accept wrote the same row
            }
        }
        return chat
    }
}
