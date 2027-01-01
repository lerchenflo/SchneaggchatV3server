package com.lerchenflo.schneaggchatv3server.message

import com.lerchenflo.schneaggchatv3server.core.security.requireAuth
import com.lerchenflo.schneaggchatv3server.message.messagemodel.*
import com.lerchenflo.schneaggchatv3server.util.ValidationUtils
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import org.bson.types.ObjectId
import org.springframework.core.io.FileSystemResource
import org.springframework.core.io.Resource
import org.springframework.http.ContentDisposition
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.*
import org.springframework.web.multipart.MultipartFile

@RequestMapping("/messages")
@RestController
class MessageController(
    //private val messageRepository: MessageRepository //only use in the messageservice
    private val messageService: MessageService,
) {

    @PostMapping("/send/text")
    fun sendTextMessage(
        @Valid @RequestBody messageRequest: MessageRequest
    ): MessageResponse {
        require(ValidationUtils.validateObjectId(messageRequest.chatId)) { "Invalid chat ID" }
        if (messageRequest.messageId != null) require(ValidationUtils.validateObjectId(messageRequest.messageId)) { "Invalid message ID" }
        if (messageRequest.answerId != null) require(ValidationUtils.validateObjectId(messageRequest.answerId)) { "Invalid answer ID" }
        require(ValidationUtils.validateClientMessageId(messageRequest.clientMessageId)) { "Invalid client message ID" }

        val requestingUserId = requireAuth()

        if (messageRequest.messageId != null) {
            return messageService.editMessage(ObjectId(messageRequest.messageId), requestingUserId, messageRequest.content)
        }

        //println("Message received: $messageRequest")
        val message = messageService.sendMessage(
            sender = requestingUserId,
            chatId = ObjectId(messageRequest.chatId),
            messageType = MessageType.TEXT,
            content = MessageService.MessageContent.Text(messageRequest.content),
            answerId = if (messageRequest.answerId != null) ObjectId(messageRequest.answerId) else null,
            clientMessageId = messageRequest.clientMessageId,
        )

        return message.toMessageResponse(requestingUserId)
    }



    @PostMapping("/send/image", consumes = [MediaType.MULTIPART_FORM_DATA_VALUE])
    fun sendImageMessage(
        @RequestPart("image") image: MultipartFile,
        @Valid @RequestPart("request") messageRequest: ImageMessageRequest
    ): MessageResponse {
        require(ValidationUtils.validateObjectId(messageRequest.chatId)) { "Invalid chat ID" }
        if (messageRequest.messageId != null) require(ValidationUtils.validateObjectId(messageRequest.messageId)) { "Invalid message ID" }
        if (messageRequest.answerId != null) require(ValidationUtils.validateObjectId(messageRequest.answerId)) { "Invalid answer ID" }
        require(ValidationUtils.validateClientMessageId(messageRequest.clientMessageId)) { "Invalid client message ID" }

        val requestingUserId = requireAuth()

        val message = messageService.sendMessage(
            sender = requestingUserId,
            chatId = ObjectId(messageRequest.chatId),
            messageType = MessageType.IMAGE,
            content = MessageService.MessageContent.Image(image, messageRequest.content),
            answerId = if (messageRequest.answerId != null) ObjectId(messageRequest.answerId) else null,
            clientMessageId = messageRequest.clientMessageId,
        )

        return message.toMessageResponse(requestingUserId)
    }


    @PostMapping("/send/audio", consumes = [MediaType.MULTIPART_FORM_DATA_VALUE])
    fun sendAudioMessage(
        @RequestPart("audio") audio: MultipartFile,
        @Valid @RequestPart("request") messageRequest: AudioMessageRequest
    ): MessageResponse {
        require(ValidationUtils.validateObjectId(messageRequest.chatId)) { "Invalid chat ID" }
        if (messageRequest.messageId != null) require(ValidationUtils.validateObjectId(messageRequest.messageId)) { "Invalid message ID" }
        if (messageRequest.answerId != null) require(ValidationUtils.validateObjectId(messageRequest.answerId)) { "Invalid answer ID" }
        require(ValidationUtils.validateClientMessageId(messageRequest.clientMessageId)) { "Invalid client message ID" }

        val requestingUserId = requireAuth()

        val message = messageService.sendMessage(
            sender = requestingUserId,
            chatId = ObjectId(messageRequest.chatId),
            messageType = MessageType.AUDIO,
            content = MessageService.MessageContent.Audio(audio),
            answerId = if (messageRequest.answerId != null) ObjectId(messageRequest.answerId) else null,
            clientMessageId = messageRequest.clientMessageId,
        )

        return message.toMessageResponse(requestingUserId)
    }


    /**
     * Sends any file with an optional caption. Name and type come from the file part, both only claimed by the sender.
     * Keywords: send, upload, file, document, attachment, caption, message
     */
    @PostMapping("/send/file", consumes = [MediaType.MULTIPART_FORM_DATA_VALUE])
    fun sendFileMessage(
        @RequestPart("file") file: MultipartFile,
        @Valid @RequestPart("request") messageRequest: FileMessageRequest
    ): MessageResponse {
        require(ValidationUtils.validateObjectId(messageRequest.chatId)) { "Invalid chat ID" }
        if (messageRequest.answerId != null) require(ValidationUtils.validateObjectId(messageRequest.answerId)) { "Invalid answer ID" }
        require(ValidationUtils.validateClientMessageId(messageRequest.clientMessageId)) { "Invalid client message ID" }

        val requestingUserId = requireAuth()

        val message = messageService.sendMessage(
            sender = requestingUserId,
            chatId = ObjectId(messageRequest.chatId),
            messageType = MessageType.FILE,
            content = MessageService.MessageContent.File(file, messageRequest.content),
            answerId = if (messageRequest.answerId != null) ObjectId(messageRequest.answerId) else null,
            clientMessageId = messageRequest.clientMessageId,
        )

        return message.toMessageResponse(requestingUserId)
    }


    @PostMapping("/send/poll")
    fun sendPollMessage(
        @Valid @RequestBody pollMessageRequest: PollMessageRequest
    ): MessageResponse {
        require(ValidationUtils.validateObjectId(pollMessageRequest.chatId)) { "Invalid chat ID" }
        if (pollMessageRequest.answerId != null) require(ValidationUtils.validateObjectId(pollMessageRequest.answerId)) { "Invalid answer ID" }
        require(ValidationUtils.validateClientMessageId(pollMessageRequest.clientMessageId)) { "Invalid client message ID" }

        val requestingUserId = requireAuth()

        //println("Message received: $messageRequest")
        val message = messageService.sendMessage(
            sender = requestingUserId,
            chatId = ObjectId(pollMessageRequest.chatId),
            messageType = MessageType.POLL,
            content = MessageService.MessageContent.Poll(
                poll = pollMessageRequest.poll.toPoll(creatorId = requestingUserId)
            ),
            answerId = if (pollMessageRequest.answerId != null) ObjectId(pollMessageRequest.answerId) else null,
            clientMessageId = pollMessageRequest.clientMessageId,
        )

        return message.toMessageResponse(requestingUserId)
    }

    @PostMapping("/pollvote")
    fun pollVote(
        @Valid @RequestBody pollVoteRequest: PollVoteRequest
    ): MessageResponse {
        require(ValidationUtils.validateObjectId(pollVoteRequest.messageId)) { "Invalid message ID" }
        val requestingUserId = requireAuth()

        return messageService.votePoll(
            requestingUserId = requestingUserId,
            pollVoteRequest = pollVoteRequest
        ).toMessageResponse(
                requestingUserId = requestingUserId
            )

    }

    @PostMapping("/polloption/delete")
    fun deletePollOption(
        @Valid @RequestBody request: PollOptionDeleteRequest
    ): MessageResponse {
        require(ValidationUtils.validateObjectId(request.messageId)) { "Invalid message ID" }
        require(ValidationUtils.validateObjectId(request.optionId)) { "Invalid option ID" }
        val requestingUserId = requireAuth()

        return messageService.deletePollOption(
            requestingUserId = requestingUserId,
            request = request
        ).toMessageResponse(requestingUserId = requestingUserId)
    }




    /**
     * Version-based incremental sync: the client sends the cursor it holds and gets every row of its
     * chats changed since then (deletions as tombstone rows), only rows it may see. On the last page
     * `newVersion` is the watermark, the client's next cursor.
     */
    @GetMapping("/sync")
    fun messageSync(
       @RequestParam(value = "since", defaultValue = "0") since: Long,
       @RequestParam(value = "page_size", defaultValue = "400") pageSize: Int,
    ): MessageService.MessageSyncResponse {
        require(ValidationUtils.validateSyncVersion(since)) { "Invalid since version" }
        require(ValidationUtils.validatePaginationPageSize(pageSize)) { "Invalid page size" }

        val requestingUserId = requireAuth()

        return messageService.messageSync(
            since = since,
            requestingUser = requestingUserId,
            pageSize = pageSize,
        )

    }

    /** Marks every unread message of the chat that the caller can see as read. */
    @PostMapping("/setread")
    fun setMessagesRead(
        @RequestParam(value = "chatid") chatId: String,
        @RequestParam(value = "timestamp") timestamp: Long
    ){
        require(ValidationUtils.validateObjectId(chatId)) { "Invalid chat ID" }
        require(ValidationUtils.validateTimestamp(timestamp)) { "Invalid timestamp" }
        val requestingUserId = requireAuth()

        messageService.setMessagesRead(
            readingUser = requestingUserId,
            chatId = ObjectId(chatId),
            timeStamp = timestamp,
        )
    }

    /**
     * Fresh install / wiped client: the sync cursor plus the newest messages of every chat. The
     * client stores the cursor and continues with `/messages/sync`; older messages come per chat
     * from `GET /chats/{id}/messages`.
     */
    @GetMapping("/initial")
    fun initialLoad(): MessageService.InitialLoadResponse {
        val requestingUserId = requireAuth()
        return messageService.initialLoad(requestingUserId)
    }


    data class EditMessageRequest(
        @field:NotBlank(message = "Message ID must not be blank")
        @field:Size(max = 24, message = "Message ID too long")
        val messageId: String,
        @field:NotBlank(message = "Content must not be blank")
        @field:Size(max = 10000, message = "Content too long (max 10000)")
        val newContent: String,
    )

    @PostMapping("/edit")
    fun editMessage(
        @Valid @RequestBody() editMessageRequest: EditMessageRequest
    ) : MessageResponse {
        require(ValidationUtils.validateObjectId(editMessageRequest.messageId)) { "Invalid message ID" }

        val requestingUserId = requireAuth()

        return messageService.editMessage(
            messageId = ObjectId(editMessageRequest.messageId),
            editingUserId = requestingUserId,
            newContent = editMessageRequest.newContent
        )
    }


    @PostMapping("/edit/poll")
    fun editPoll(
        @Valid @RequestBody pollEditRequest: PollEditRequest
    ) : MessageResponse {
        require(ValidationUtils.validateObjectId(pollEditRequest.messageId)) { "Invalid message ID" }

        val requestingUserId = requireAuth()

        return messageService.editPoll(
            editingUserId = requestingUserId,
            request = pollEditRequest
        )
    }


    @PostMapping("/react")
    fun reactToMessage(
        @Valid @RequestBody reactionRequest: ReactionRequest
    ): MessageResponse {
        require(ValidationUtils.validateObjectId(reactionRequest.messageId)) { "Invalid message ID" }

        val requestingUserId = requireAuth()


        return messageService.reactToMessage(
            messageId = ObjectId(reactionRequest.messageId),
            reactingUserId = requestingUserId,
            content = reactionRequest.content,
            add = reactionRequest.add,
        )
    }


    @GetMapping("/images/{id}")
    fun getImage(@PathVariable("id") messageId: String): ResponseEntity<ByteArray> {
        require(ValidationUtils.validateObjectId(messageId)) { "Invalid message ID" }
        val requestingUserId = requireAuth()

        val image = messageService.getImageMessage(
            messageId = ObjectId(messageId),
            requestingUserId = requestingUserId
        )

        // The real format of the stored bytes: as uploaded (usually JPEG), older images are PNG
        return ResponseEntity.ok()
            .contentType(image.format.mediaType)
            .body(image.bytes)
    }

    @GetMapping("/audios/{id}")
    fun getAudio(@PathVariable("id") messageId: String): ResponseEntity<ByteArray> {
        require(ValidationUtils.validateObjectId(messageId)) { "Invalid message ID" }
        val requestingUserId = requireAuth()

        val bytearray = messageService.getAudioMessage(
            messageId = ObjectId(messageId),
            requestingUserId = requestingUserId
        )

        return ResponseEntity.ok()
            .contentType(MediaType.parseMediaType("audio/mp4"))
            .body(bytearray)
    }


    /**
     * The file of a FILE message, sent in pieces. Always as a download of unknown type: a browser must never
     * show or run it on our address, whatever the sender claims it is.
     * Keywords: load, download, file, document, attachment, message
     */
    @GetMapping("/files/{id}")
    fun getFile(@PathVariable("id") messageId: String): ResponseEntity<Resource> {
        require(ValidationUtils.validateObjectId(messageId)) { "Invalid message ID" }
        val requestingUserId = requireAuth()

        val download = messageService.getFileMessage(
            messageId = ObjectId(messageId),
            requestingUserId = requestingUserId
        )

        return ResponseEntity.ok()
            .contentType(MediaType.APPLICATION_OCTET_STREAM)
            .header(
                HttpHeaders.CONTENT_DISPOSITION,
                ContentDisposition.attachment().filename(download.name, Charsets.UTF_8).build().toString(),
            )
            .body(FileSystemResource(download.file))
    }


    @DeleteMapping("/delete")
    fun deleteMessage(
        @RequestParam(value = "messageid") messageId: String
    ): MessageResponse {
        require(ValidationUtils.validateObjectId(messageId)) { "Invalid message ID" }
        val requestingUserId = requireAuth()

        // The tombstone row, like every write answer
        return messageService.deleteMessage(
            messageId = ObjectId(messageId),
            deletingUserId = requestingUserId,
        )
    }

}