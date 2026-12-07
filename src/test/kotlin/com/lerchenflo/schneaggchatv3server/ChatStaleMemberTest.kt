@file:OptIn(ExperimentalTime::class)

package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.chat.ChatLookupService
import com.lerchenflo.schneaggchatv3server.chat.model.Chat
import com.lerchenflo.schneaggchatv3server.chat.model.ChatMember
import com.lerchenflo.schneaggchatv3server.chat.model.ChatType
import com.lerchenflo.schneaggchatv3server.chat.model.HistoryVisibility
import com.lerchenflo.schneaggchatv3server.repository.ChatMemberRepository
import com.lerchenflo.schneaggchatv3server.repository.ChatRepository
import org.bson.types.ObjectId
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

/**
 * Runs against a real Mongo (scripts/docker-test/run.sh unit): proves that a member row left in a
 * deleted chat is no membership for any access check (E2E plan F15) - not for [ChatLookupService.isMember],
 * not in the user's chat list that sync, initial load and co-members are built from.
 */
@SpringBootTest
class ChatStaleMemberTest {

    @Autowired lateinit var chatLookupService: ChatLookupService
    @Autowired lateinit var chatRepository: ChatRepository
    @Autowired lateinit var chatMemberRepository: ChatMemberRepository

    private val createdChats = mutableListOf<ObjectId>()

    @AfterEach
    fun cleanUp() {
        chatMemberRepository.deleteAll(chatMemberRepository.findByChatIdIn(createdChats))
        chatRepository.deleteAllById(createdChats)
        createdChats.clear()
    }

    @Test
    fun `a member row of a deleted chat is no membership`() {
        val alice = ObjectId()
        val bob = ObjectId()

        val deletedChat = chat(deleted = true)
        val liveChat = chat(deleted = false)

        member(alice, deletedChat)
        member(alice, liveChat)
        member(bob, deletedChat)

        assertTrue(chatLookupService.isMember(alice, liveChat))
        assertFalse(chatLookupService.isMember(alice, deletedChat), "a stale row of a deleted chat is no membership")
        assertEquals(listOf(liveChat), chatLookupService.getChatIds(alice), "a deleted chat is not in the user's chat list")
        assertFalse(bob in chatLookupService.getCoMemberIds(alice), "a deleted chat makes nobody a co-member")
    }

    private fun chat(deleted: Boolean): ObjectId {
        val now = Clock.System.now()
        val chat = chatRepository.save(
            Chat(
                type = ChatType.GROUP,
                name = "stale member test",
                description = "",
                createdAt = now,
                updatedAt = now,
                deleted = deleted,
                creatorId = ObjectId(),
                historyVisibility = HistoryVisibility.SINCE_JOIN,
            )
        )
        createdChats += chat.id
        return chat.id
    }

    private fun member(userId: ObjectId, chatId: ObjectId) {
        chatMemberRepository.save(ChatMember(chatId = chatId, userId = userId, joinedAt = Clock.System.now()))
    }
}
