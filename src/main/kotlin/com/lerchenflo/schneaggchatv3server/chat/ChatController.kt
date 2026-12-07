@file:OptIn(ExperimentalTime::class)

package com.lerchenflo.schneaggchatv3server.chat

import com.lerchenflo.schneaggchatv3server.chat.model.ChatMemberActionRequest
import com.lerchenflo.schneaggchatv3server.chat.model.ChatResponse
import com.lerchenflo.schneaggchatv3server.chat.model.ChatSettingsRequest
import com.lerchenflo.schneaggchatv3server.chat.model.HistoryVisibility
import com.lerchenflo.schneaggchatv3server.core.security.requireAuth
import com.lerchenflo.schneaggchatv3server.message.MessageService
import com.lerchenflo.schneaggchatv3server.message.messagemodel.MessageResponse
import com.lerchenflo.schneaggchatv3server.user.UserService
import com.lerchenflo.schneaggchatv3server.util.ValidationUtils
import jakarta.validation.Valid
import org.bson.types.ObjectId
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.*
import org.springframework.web.multipart.MultipartFile
import kotlin.time.ExperimentalTime

/**
 * Chats of both types. Refused actions answer with a `CHAT_*` code as the body ([ChatError]).
 * GROUP only, except `/sync`, `/profilepic/{id}`, `muted` in `/settings` and `/{id}/messages`.
 */
@RestController
@RequestMapping("/chats")
class ChatController(
    private val chatService: ChatService,
    private val messageService: MessageService,
) {

    @PostMapping("/create", consumes = [MediaType.MULTIPART_FORM_DATA_VALUE])
    fun createChat(
        @RequestParam("name") name: String,
        @RequestParam("memberlist") members: String,
        @RequestParam("description") description: String,
        @RequestParam("profilepic") profilePic: MultipartFile,
        /** Required, "true" / "false". See Chat.membersCanAdd. */
        @RequestParam("membersCanAdd") membersCanAdd: Boolean,
        /** Optional, fixed for the chat's lifetime. */
        @RequestParam("historyVisibility", required = false) historyVisibility: HistoryVisibility?,
    ) : ChatResponse {
        val requestingUserId = requireAuth()

        val chat = chatService.createGroupChat(
            name = name,
            members = parseMemberList(members),
            creatorId = requestingUserId,
            profilePic = profilePic,
            description = description,
            createdFromEvent = false,
            membersCanAdd = membersCanAdd,
            historyVisibility = historyVisibility ?: HistoryVisibility.SINCE_JOIN,
        )

        return chatService.getChatResponse(chat.id, requestingUserId)
    }

    /** `/create` with members of the GROUP chat [parentChatId] instead of own friends. */
    @PostMapping("/fork", consumes = [MediaType.MULTIPART_FORM_DATA_VALUE])
    fun forkChat(
        @RequestParam("parentChatId") parentChatId: String,
        @RequestParam("name") name: String,
        @RequestParam("memberlist") members: String,
        @RequestParam("description") description: String,
        @RequestParam("profilepic") profilePic: MultipartFile,
        @RequestParam("membersCanAdd") membersCanAdd: Boolean,
        @RequestParam("historyVisibility", required = false) historyVisibility: HistoryVisibility?,
    ) : ChatResponse {
        val requestingUserId = requireAuth()
        require(ValidationUtils.validateObjectId(parentChatId)) { "Invalid chat ID" }

        val chat = chatService.forkGroupChat(
            parentChatId = ObjectId(parentChatId),
            name = name,
            members = parseMemberList(members),
            creatorId = requestingUserId,
            description = description,
            profilePic = profilePic,
            membersCanAdd = membersCanAdd,
            historyVisibility = historyVisibility ?: HistoryVisibility.SINCE_JOIN,
        )

        return chatService.getChatResponse(chat.id, requestingUserId)
    }

    /** Comma separated user ids: as a string, so the list does not take all request params. */
    private fun parseMemberList(members: String): List<ObjectId> {
        val memberIds = members.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        memberIds.forEach { require(ValidationUtils.validateObjectId(it)) { "Invalid member ID: $it" } }
        return memberIds.map { ObjectId(it) }
    }

    @PostMapping("/sync")
    fun syncChats(
        @RequestBody requestBody: List<UserService.IdTimeStamp>
    ) : ChatService.ChatSyncResponse {
        val requestingUserId = requireAuth()

        return chatService.syncChats(
            userId = requestingUserId,
            ids = requestBody
        )
    }

    /** Backfill: older messages of one chat, newest first by `createdVersion`. */
    @GetMapping("/{id}/messages")
    fun chatMessages(
        @PathVariable("id") chatId: String,
        @RequestParam("beforeVersion", required = false) beforeVersion: Long?,
        @RequestParam("limit", required = false) limit: Int?,
    ): List<MessageResponse> {
        require(ValidationUtils.validateObjectId(chatId)) { "Invalid chat ID" }
        val requestingUserId = requireAuth()

        return messageService.chatMessages(
            requestingUser = requestingUserId,
            chatId = ObjectId(chatId),
            beforeVersion = beforeVersion,
            limit = limit,
        )
    }


    @GetMapping("/profilepic/{id}")
    fun getProfilePic(@PathVariable("id") chatId: String): ResponseEntity<ByteArray> {
        require(ValidationUtils.validateObjectId(chatId)) { "Invalid chat ID" }
        val requestingUserId = requireAuth()

        return chatService.getChatProfilePic(requestingUserId, ObjectId(chatId))
    }

    @PostMapping("/setprofilepic")
    fun setProfilePic(
        @RequestParam("chatid") chatId: String,
        @RequestParam("profilepic") multipartFile: MultipartFile
    ) {
        require(ValidationUtils.validateObjectId(chatId)) { "Invalid chat ID" }
        val requestingUserId = requireAuth()

        chatService.changeChatProfilePic(
            userId = requestingUserId,
            chatId = ObjectId(chatId),
            image = multipartFile
        )
    }


    /**
     * Partial update, like `/users/settings`: a null field is left as it is. All checks run before
     * anything is written, so a rejected request changes nothing.
     */
    @PostMapping("/settings")
    fun updateChatSettings(
        @Valid @RequestBody request: ChatSettingsRequest
    ) {
        require(ValidationUtils.validateObjectId(request.chatId)) { "Invalid chat ID" }
        val requestingUserId = requireAuth()

        chatService.updateChatSettings(
            userId = requestingUserId,
            chatId = ObjectId(request.chatId),
            request = request,
        )
    }


    @DeleteMapping("/delete")
    fun deleteChat(
        @RequestParam("chatid") chatId: String
    ) {
        require(ValidationUtils.validateObjectId(chatId)) { "Invalid chat ID" }
        val requestingUserId = requireAuth()

        chatService.deleteChatAsAdmin(
            userId = requestingUserId,
            chatId = ObjectId(chatId)
        )
    }


    @PostMapping("/changemembers")
    fun changeMembers(
        @Valid @RequestBody request: ChatMemberActionRequest
    ){
        require(ValidationUtils.validateObjectId(request.userId)) { "Invalid user ID" }
        require(ValidationUtils.validateObjectId(request.chatId)) { "Invalid chat ID" }
        val requestingUserId = requireAuth()

        chatService.performUserAction(
            userAction = request.action,
            requestingUser = requestingUserId,
            targetUserId = ObjectId(request.userId),
            chatId = ObjectId(request.chatId)
        )
    }
}
