@file:OptIn(ExperimentalTime::class)

package com.lerchenflo.schneaggchatv3server.message

import com.lerchenflo.schneaggchatv3server.chat.ChatLookupService
import com.lerchenflo.schneaggchatv3server.message.MessageService.MessageContent.Image
import com.lerchenflo.schneaggchatv3server.message.MessageService.MessageContent.Text
import com.lerchenflo.schneaggchatv3server.message.messagemodel.*
import com.lerchenflo.schneaggchatv3server.message.messagemodel.MessageType.*
import com.lerchenflo.schneaggchatv3server.notifications.NotificationService
import com.lerchenflo.schneaggchatv3server.user.UserLookupService
import com.lerchenflo.schneaggchatv3server.util.*
import org.bson.types.ObjectId
import org.springframework.dao.DuplicateKeyException
import org.springframework.dao.OptimisticLockingFailureException
import org.springframework.data.mongodb.core.BulkOperations
import org.springframework.data.mongodb.core.FindAndModifyOptions
import org.springframework.data.mongodb.core.MongoTemplate
import org.springframework.data.mongodb.core.find
import org.springframework.data.mongodb.core.query.Criteria
import org.springframework.data.mongodb.core.query.Query
import org.springframework.data.mongodb.core.query.Update
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Component
import org.springframework.web.multipart.MultipartFile
import org.springframework.web.server.ResponseStatusException
import java.io.File
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

@Component
class MessageService(
    private val mongoTemplate: MongoTemplate,
    private val messageLookupService: MessageLookupService,

    private val chatLookupService: ChatLookupService,
    private val userLookupService: UserLookupService,
    private val imageManager: ImageManager,
    private val audioManager: AudioManager,
    private val fileManager: FileManager,
    private val uploadLimitService: UploadLimitService,
    private val notificationService: NotificationService,
    private val loggingService: LoggingService,
    private val versionCounterService: VersionCounterService,
) {

    companion object {
        private const val POLL_MAX_CREATE_OPTIONS = 20
        //Custom answers added later via votePoll may grow the poll up to this, so edits use it too
        private const val POLL_MAX_TOTAL_OPTIONS = 50

        //Sub polls: the root poll is depth 0, so at most this many poll levels in one message
        private const val POLL_MAX_DEPTH = 5
        //All options of the whole poll tree at creation / including custom answers added later
        private const val POLL_MAX_CREATE_TREE_OPTIONS = 60
        private const val POLL_MAX_TREE_OPTIONS = 150

        /** Initial load: the newest messages per chat (user 2026-12-04; the client shows "100+"). */
        const val INITIAL_MESSAGES_PER_CHAT = 100
        const val BACKFILL_DEFAULT_LIMIT = 50
        const val BACKFILL_MAX_LIMIT = 200

        /** A text, or a caption that belongs to something else. */
        private val EDITABLE_TYPES = setOf(TEXT, IMAGE, FILE)

        /** A bulk change retries the rows another request changed meanwhile at most this often. */
        private const val BULK_CHANGE_ATTEMPTS = 10
    }

    /**
     * Validates one poll level of a new or edited poll and recurses into its sub polls. Close date
     * and visibility are only checked on the root - sub polls inherit them.
     */
    private fun validatePoll(poll: PollMessage, depth: Int, maxOptions: Int = POLL_MAX_CREATE_OPTIONS) {
        require(ValidationUtils.validatePollTitle(poll.title)) { "Invalid poll title" }
        require(ValidationUtils.validatePollDescription(poll.description)) { "Invalid poll description" }
        require(poll.voteOptions.size <= maxOptions) { "Poll can have at most $maxOptions vote options" }
        //A poll needs predefined options unless it's custom-answers-only
        if (!poll.customAnswersEnabled) {
            require(poll.voteOptions.isNotEmpty()) { "Poll must have at least 1 vote option unless custom answers are enabled" }
        }
        poll.maxAnswers?.let {
            require(it in 1..20) { "Invalid maxAnswers" }
            //Without custom answers, users can't select more distinct answers than exist
            if (!poll.customAnswersEnabled) {
                require(it <= poll.voteOptions.size) { "maxAnswers can't exceed the number of vote options" }
            }
        }
        poll.maxAllowedCustomAnswers?.let {
            require(poll.customAnswersEnabled) { "maxAllowedCustomAnswers set but custom answers disabled" }
            require(it in 1..20) { "Invalid maxAllowedCustomAnswers" }
        }

        poll.voteOptions.forEach { voteOption ->
            require(ValidationUtils.validatePollVoteText(voteOption.text)) {"Pollvote option text in wrong format"}
        }

        //A list-mode poll (no checkboxes) does not vote, so answer limits are meaningless
        if (!poll.showCheckboxes) {
            require(poll.maxAnswers == null) { "maxAnswers is not allowed on a list poll" }
            require(poll.voteOptions.none { it.maxVoters != null }) { "maxVoters is not allowed on a list poll" }
        }

        poll.voteOptions.forEach { voteOption ->
            val subPoll = voteOption.subPoll ?: return@forEach
            //A sub poll opens by picking its option, which a list poll can't do
            require(poll.showCheckboxes) { "Sub polls are not allowed on a list poll" }
            require(depth + 1 < POLL_MAX_DEPTH) { "Sub polls are nested too deep" }
            validatePoll(subPoll, depth + 1, maxOptions)
        }
    }

    sealed class MessageContent {
        data class Text(val message: String) : MessageContent()
        data class Image(val image: MultipartFile, val text: String) : MessageContent()
        data class Audio(val audio: MultipartFile) : MessageContent()
        data class File(val file: MultipartFile, val text: String) : MessageContent()

        data class Poll(val poll: PollMessage) : MessageContent()
    }

    fun sendMessage(sender: ObjectId, chatId: ObjectId, messageType: MessageType, content: MessageContent, answerId: ObjectId?, clientMessageId: String) : Message {

        val access = chatLookupService.requireSender(sender, chatId)

        // Idempotency: a retried send (offline queue, lost response, replayed auth-refresh
        // request) carries the same clientMessageId as the original attempt. Resolve it to the
        // already-created message before doing any validation or writing any media to disk -
        // an orphaned image/audio file keyed on a discarded ObjectId is otherwise unrecoverable.
        messageLookupService.findByClientMessageId(sender, clientMessageId)?.let { return it }



        when (messageType) {
            TEXT -> {
                require(content is Text) { "Message type must be Text" }

                require(ValidationUtils.validateStringMessage(content.message)) { "Invalid text message" }
            }
            IMAGE -> {

                require(content is Image) { "Image message type must be Image" }

                if (content.text.isNotEmpty()) {
                    require(ValidationUtils.validateStringMessage(content.text)) { "Invalid text message" }
                }

                // The bytes are checked by ImageManager.checkMessageImage when stored below, before the message is saved
                require(ValidationUtils.validateMessageImage(content.image)) { "Invalid image" }
            }
            POLL -> {
                require(content is MessageContent.Poll) { "Pollmessage with empty poll" }

                if (content.poll.closeDate != null) {
                    require(content.poll.closeDate > Clock.System.now()) { "Poll closedate is in the past" }
                }

                //Pass depth specific to current poll
                validatePoll(content.poll, depth = 0)
                require(content.poll.totalOptionCount() <= POLL_MAX_CREATE_TREE_OPTIONS) { "Poll has too many options in total" }
            }
            AUDIO -> {

                require(content is MessageContent.Audio) { "Audio message type must be Audio" }

                require(ValidationUtils.validateAudio(content.audio)) { "Invalid audio" }
            }
            FILE -> {
                require(content is MessageContent.File) { "File message type must be File" }

                if (content.text.isNotEmpty()) {
                    require(ValidationUtils.validateStringMessage(content.text)) { "Invalid text message" }
                }

                // Every type is allowed; the upper limit is spring.servlet.multipart.max-file-size
                require(!content.file.isEmpty) { "Empty file" }
            }

            SYSTEM -> {
                //User can not send system messages
                throw ResponseStatusException(HttpStatus.BAD_REQUEST, "A user can not send a SYSTEM message!")
            }
        }

        // F4: an answer points to a message of the same chat that the sender can see. A foreign or
        // invisible one answers like a missing one (404), so nothing tells it exists.
        if (answerId != null) {
            val answered = messageLookupService.findById(answerId)
            if (answered == null || !access.canSee(answered)) {
                throw ResponseStatusException(HttpStatus.NOT_FOUND, "Answered message not found")
            }
        }



        val savedObjectId = ObjectId()
        val upload = uploadOf(content)
        if (upload != null) uploadLimitService.reserve(sender, savedObjectId, upload.size)

        val [message, deduped] = try {
            store(savedObjectId, sender, chatId, messageType, content, answerId, clientMessageId)
        } catch (e: Exception) {
            if (upload != null) uploadLimitService.release(savedObjectId)
            throw e
        }

        // A dedup hit is not a new message: no version was allocated for it, so re-notifying
        // would fire a socket/push frame with no corresponding sync-cursor advance.
        if (!deduped) {
            notificationService.notifyMessageUpdate(
                message = message,
                newMessage = true,
                deleted = false,
                changingUserId = sender
            )
        }

        return message
    }

    /**
     * The uploaded part of a message, null for text and polls.
     * Keywords: upload, media, image, audio, file, content
     */
    private fun uploadOf(content: MessageContent): MultipartFile? = when (content) {
        is Image -> content.image
        is MessageContent.Audio -> content.audio
        is MessageContent.File -> content.file
        is Text, is MessageContent.Poll -> null
    }

    /**
     * Writes the media of a checked message to the disk and the message to the database. When the same one
     * was sent twice at once, the slower call gets the message of the faster one and true.
     * Keywords: store, save, send, message, media, duplicate
     */
    private fun store(
        savedObjectId: ObjectId,
        sender: ObjectId,
        chatId: ObjectId,
        messageType: MessageType,
        content: MessageContent,
        answerId: ObjectId?,
        clientMessageId: String,
    ): Pair<Message, Boolean> {
        val storedContent = when(content) {
            is Image -> {
                //Save image to file
                imageManager.saveImageMessage(
                    image = content.image,
                    messageId = savedObjectId,
                )

                //Save the text as content
                content.text
            }
            is MessageContent.Audio -> {
                //Save image to file
                audioManager.saveAudioMessage(
                    audio = content.audio,
                    messageId = savedObjectId,
                )
                ""
            }
            is MessageContent.File -> {
                fileManager.saveMessageFile(file = content.file, messageId = savedObjectId)

                //Save the caption as content
                content.text
            }
            is Text -> {
                content.message
            }

            is MessageContent.Poll -> {
                ""
            }
        }


        val sendDate = Clock.System.now()

        // Two retries of the same send can both pass the pre-check above concurrently; the
        // unique index is the actual race guard, this just resolves the loser back to the
        // winner's document instead of surfacing a 500.
        return try {
            versionCounterService.withVersion(SyncCollection.MESSAGES) { version ->
                messageLookupService.saveMessage(Message(
                    id = savedObjectId,
                    chatId = chatId,
                    senderId = sender,
                    msgType = messageType,
                    content = storedContent,
                    poll = if (content is MessageContent.Poll) content.poll else null,
                    file = if (content is MessageContent.File) describeFile(content.file) else null,
                    answerId = answerId,
                    sendDate = sendDate,
                    lastChanged = sendDate,
                    deleted = false,
                    version = version,
                    // Equal only until the first change: the client tells a new message by it.
                    createdVersion = version,
                    readers = listOf(Reader(
                        userId = sender,
                        readAt = sendDate
                    )),
                    clientMessageId = clientMessageId,
                ))
            } to false
        } catch (e: DuplicateKeyException) {
            // The loser's media file was written under an id that never became a message
            when (content) {
                is Image -> imageManager.deleteMessageImage(savedObjectId)
                is MessageContent.Audio -> audioManager.deleteMessageAudio(savedObjectId)
                is MessageContent.File -> fileManager.deleteMessageFile(savedObjectId)
                else -> {}
            }
            uploadLimitService.release(savedObjectId)
            val existing = messageLookupService.findByClientMessageId(sender, clientMessageId) ?: throw e
            existing to true
        }
    }

    /**
     * Name, size and type of an uploaded file, as they are stored in its message.
     * Keywords: describe, file, name, size, type, upload, attachment
     */
    private fun describeFile(file: MultipartFile) = MessageFile(
        name = fileManager.cleanFileName(file.originalFilename),
        size = file.size,
        mimeType = fileManager.cleanMimeType(file.contentType),
    )


    fun votePoll(requestingUserId: ObjectId, pollVoteRequest: PollVoteRequest) : Message {
        return withOptimisticRetry {
            val message = requireWritable(
                messageId = ObjectId(pollVoteRequest.messageId),
                userId = requestingUserId
            )

            //Throw if the message is not a poll
            require(message.msgType == MessageType.POLL && message.poll != null) { "This is not a poll message" }
            requireAllowed(!message.deleted) { "This poll was deleted" }

            //Validate pollrequest

            //Create a new option
            if (pollVoteRequest.id == null) {
                require(pollVoteRequest.text != null && ValidationUtils.validatePollVoteText(pollVoteRequest.text)) { "Poll text invalid" }
            }


            val rootPoll = message.poll

            //Resolve which poll level this request is about: the poll holding the voted option, or for a
            //new custom option the sub poll of parentOptionId (null = root poll)
            val votedPath = pollVoteRequest.id?.let {
                // An unknown option is refused before anything changes: with maxAnswers the vote
                // below would otherwise drop the voter's oldest vote for an option that is not there
                rootPoll.optionPath(it) ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "Vote option not found")
            }
            val parentPath: List<PollVoteOption> = when {
                votedPath != null -> votedPath.dropLast(1)
                pollVoteRequest.parentOptionId != null -> rootPoll.optionPath(pollVoteRequest.parentOptionId)
                    ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "Parent vote option not found")
                else -> emptyList()
            }
            val parentOptionId = parentPath.lastOrNull()?.id
            var poll = parentPath.lastOrNull()?.let { parent ->
                parent.subPoll ?: throw ResponseStatusException(HttpStatus.BAD_REQUEST, "This option has no sub poll")
            } ?: rootPoll

            //A sub poll only takes answers from users who picked every option leading to it
            requireAllowed(parentPath.all { it.hasVoter(requestingUserId) }) { "Pick the parent option first" }

            val timeStamp = Clock.System.now()

            //Block custom answers if not allowed
            if (pollVoteRequest.id == null || poll.voteOptions.none { it.id == pollVoteRequest.id }) {
                requireAllowed(poll.customAnswersEnabled) { "Custom answers are not allowed for this poll" }
            }

            //A list-mode poll (no checkboxes) only accepts new custom options, never a vote on an existing one
            if (!poll.showCheckboxes) {
                requireAllowed(pollVoteRequest.id == null) { "This poll does not accept votes" }
            }

            val targetOption = poll.voteOptions.find { it.id == pollVoteRequest.id }

            //A repeated select (double tap, network retry) or an unselect of an option the user never
            //picked changes nothing - return before the answer limit below drops the user's oldest
            //vote (and with it their sub poll answers) for no reason. Before the close check, so a
            //resent vote that already counted is not refused once the poll closed
            if (targetOption != null && pollVoteRequest.selected == targetOption.hasVoter(requestingUserId)) {
                return@withOptimisticRetry message
            }

            //Block answers after expiry - sub polls share the root poll's close date
            if (rootPoll.closeDate != null) {
                requireAllowed(Clock.System.now() < rootPoll.closeDate) { "Poll is closed" }
            }

            //Block new selections on a full entry (unselecting your own claim is always allowed)
            if (pollVoteRequest.selected && targetOption?.maxVoters != null) {
                val claimedByOthers = targetOption.voters.count { it.userId != requestingUserId }
                requireAllowed(claimedByOthers < targetOption.maxVoters) { "This entry is full" }
            }

            //Check max answer limit for this poll
            if (poll.maxAnswers != null) {
                val thisUserVoteCount = poll.getVoteCountForUser(requestingUserId)

                if (pollVoteRequest.selected && thisUserVoteCount >= poll.maxAnswers) {
                    val oldestVote = poll.voteOptions
                        .flatMap { option -> option.voters.map { voter -> option to voter } }
                        .filter { (_, voter) -> voter.userId == requestingUserId }
                        .minByOrNull { (_, voter) -> voter.votedAt }

                    if (oldestVote != null) {
                        val (optionToModify, _) = oldestVote
                        //Dropping the vote also drops the user's answers in that option's sub poll
                        poll = poll.copy(
                            voteOptions = poll.voteOptions.map { option ->
                                if (option.id == optionToModify.id) {
                                    option.clearVotesOf(requestingUserId)
                                } else {
                                    option
                                }
                            }
                        )
                    }
                }
            }

            //Ready for poll voting, no illegal states

            if (pollVoteRequest.id == null) {

                //Check if user created the max allowed custom answers
                val userCreatedCustomPollCount = poll.getCustomVoteCountForUser(requestingUserId)

                //Not unlimited custom answers allowed
                if (poll.maxAllowedCustomAnswers != null) {
                    requireAllowed(userCreatedCustomPollCount < poll.maxAllowedCustomAnswers) { "You already made the max amount of custom answers allowed" }
                }

                //Hard cap on total options regardless of per-user limits
                requireAllowed(poll.voteOptions.size < POLL_MAX_TOTAL_OPTIONS) { "This poll has reached the maximum number of options" }
                requireAllowed(rootPoll.totalOptionCount() < POLL_MAX_TREE_OPTIONS) { "This poll has reached the maximum number of options" }

                //If atleast one of the options has a limit set, the user can set a limit for voters on his custom entry
                val newPollOptionMaxAnswers = if (poll.voteOptions.any { it.maxVoters != null }) {
                    pollVoteRequest.maxAllowedAnswers
                } else null

                //User created a new option
                poll = poll.copy(
                    voteOptions = poll.voteOptions + PollVoteOption(
                        id = ObjectId.get().toHexString(),
                        text = pollVoteRequest.text!!,
                        custom = true,
                        creatorId = requestingUserId,
                        maxVoters = newPollOptionMaxAnswers,

                        //User automatically votes for his created item, unless this is a list-mode poll (no voting)
                        voters = if (poll.showCheckboxes) listOf(PollVoter(
                            userId = requestingUserId,
                            votedAt = timeStamp
                        )) else emptyList()
                    )
                )
            } else {

                //Option selected
                poll = poll.copy(
                    voteOptions = poll.voteOptions.map { option ->
                        if (option.id == pollVoteRequest.id) {

                            //User selected this option, add him as voter
                            if (pollVoteRequest.selected) {
                                // Prevent double voting on same option
                                if (option.voters.none { it.userId == requestingUserId }) {
                                    option.copy(
                                        voters = option.voters + PollVoter(
                                            userId = requestingUserId,
                                            votedAt = timeStamp
                                        )
                                    )
                                } else {
                                    option // Already voted, return unchanged
                                }
                            } else {

                                //User unselected this option, remove him as voter (and his sub poll answers)
                                option.clearVotesOf(requestingUserId)
                            }
                        } else {
                            option
                        }
                    }
                )
            }

            val updatedPoll = poll
            val newRootPoll = rootPoll.updatePoll(parentOptionId) { updatedPoll }

            val query = Query(
                Criteria.where("_id").`is`(message.id)
                    .and("version").`is`(message.version)
            )

            val savedMessage = versionCounterService.withVersion(SyncCollection.MESSAGES) { version ->
                val update = Update()
                    .set("lastChanged", timeStamp)
                    .set("poll", newRootPoll)
                    .set("version", version)

                mongoTemplate.findAndModify(
                    query,
                    update,
                    FindAndModifyOptions.options().returnNew(true),
                    Message::class.java
                )
            } ?: throw OptimisticLockingFailureException("Message was modified by another request")


            notificationService.notifyMessageUpdate(
                message = savedMessage,
                newMessage = false,
                deleted = false,
                changingUserId = requestingUserId
            )

            //Poll update is finished(test with beta users) save and return
            savedMessage
        }
    }


    fun deletePollOption(requestingUserId: ObjectId, request: PollOptionDeleteRequest): Message {
        return withOptimisticRetry {
            val message = requireWritable(
                messageId = ObjectId(request.messageId),
                userId = requestingUserId
            )

            require(message.msgType == MessageType.POLL && message.poll != null) { "This is not a poll message" }
            requireAllowed(!message.deleted) { "This poll was deleted" }

            val rootPoll = message.poll

            //The option may sit in a sub poll - its own poll level decides whether deleting is allowed
            val path = rootPoll.optionPath(request.optionId)
                ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "Vote option not found")
            val option = path.last()
            val parentOptionId = path.dropLast(1).lastOrNull()?.id
            val poll = path.dropLast(1).lastOrNull()?.subPoll ?: rootPoll

            requireAllowed(poll.allowDeleteOptions) { "Deleting options is not allowed for this poll" }

            if (rootPoll.closeDate != null) {
                requireAllowed(Clock.System.now() < rootPoll.closeDate) { "Poll is closed" }
            }

            requireOrLog(
                "delete_poll_option_not_creator",
                poll.canUserDeleteOption(requestingUserId, option),
                { "Poll option deletion denied - user: ${userLookupService.getUsername(requestingUserId)}, messageId: ${request.messageId}, optionId: ${request.optionId}" }
            ) { "You can only delete options you created" }

            val timeStamp = Clock.System.now()
            //Removing the option removes its sub poll with it
            val newPoll = rootPoll.updatePoll(parentOptionId) { level ->
                level.copy(voteOptions = level.voteOptions.filterNot { it.id == request.optionId })
            }

            val query = Query(
                Criteria.where("_id").`is`(message.id)
                    .and("version").`is`(message.version)
            )

            val savedMessage = versionCounterService.withVersion(SyncCollection.MESSAGES) { version ->
                val update = Update()
                    .set("lastChanged", timeStamp)
                    .set("poll", newPoll)
                    .set("version", version)

                mongoTemplate.findAndModify(
                    query,
                    update,
                    FindAndModifyOptions.options().returnNew(true),
                    Message::class.java
                )
            } ?: throw OptimisticLockingFailureException("Message was modified by another request")

            loggingService.log(
                userId = requestingUserId,
                logType = LogType.POLL_OPTION_DELETED
            )

            notificationService.notifyMessageUpdate(
                message = savedMessage,
                newMessage = false,
                deleted = false,
                changingUserId = requestingUserId
            )

            savedMessage
        }
    }


    /**
     * Replaces a poll with the creator's edited version, see [toEditedPoll] for what happens to
     * votes. The edit is merged into the stored poll on every retry, so votes cast meanwhile stay.
     */
    fun editPoll(editingUserId: ObjectId, request: PollEditRequest): MessageResponse {
        return withOptimisticRetry {
            val message = requireWritable(ObjectId(request.messageId), editingUserId)

            require(message.msgType == MessageType.POLL && message.poll != null) { "This is not a poll message" }
            requireAllowed(!message.deleted) { "This poll was deleted" }
            requireOrLog(
                "edit_poll_not_creator",
                message.poll.creatorId == editingUserId,
                { "Poll edit denied - user: ${userLookupService.getUsername(editingUserId)}, messageId: ${request.messageId}" }
            ) { "Only the poll creator can edit a poll" }

            val editedPoll = request.poll.toEditedPoll(message.poll, request.deletedOptionIds.toSet())

            //A closed poll stays editable: an unchanged past close date is fine, a new one must reopen it
            if (editedPoll.closeDate != null && editedPoll.closeDate != message.poll.closeDate) {
                require(editedPoll.closeDate > Clock.System.now()) { "Poll closedate is in the past" }
            }
            validatePoll(editedPoll, depth = 0, maxOptions = POLL_MAX_TOTAL_OPTIONS)
            require(editedPoll.totalOptionCount() <= POLL_MAX_TREE_OPTIONS) { "Poll has too many options in total" }

            val savedMessage = saveIfUnchanged(message, Update().set("poll", editedPoll).set("edited", true))

            loggingService.log(
                userId = editingUserId,
                logType = LogType.POLL_EDITED
            )

            notificationService.notifyMessageUpdate(
                message = savedMessage,
                newMessage = false,
                deleted = false,
                changingUserId = editingUserId
            )

            savedMessage.toMessageResponse(editingUserId)
        }
    }


    fun editMessage(messageId: ObjectId, editingUserId: ObjectId, newContent: String) : MessageResponse {


        require(ValidationUtils.validateStringMessage(newContent)) { "Invalid new content"}

        return withOptimisticRetry {
            val message = requireWritable(messageId, editingUserId)

            require(message.msgType in EDITABLE_TYPES) { "You can not edit a ${message.msgType} message" }
            requireAllowed(!message.deleted) { "You can not edit a deleted message" }
            requireOrLog(
                "edit_message_not_sender",
                message.senderId == editingUserId,
                { "Message edit denied - user: ${userLookupService.getUsername(editingUserId)}, messageId: ${messageId.toHexString()}, sender: ${message.senderId?.let(userLookupService::getUsername) ?: "system"}" }
            ) { "Only the sender can edit a message" }

            // The same text again (a resent offline edit): nothing saved, no second "edited" update
            if (message.content == newContent) return@withOptimisticRetry message.toMessageResponse(editingUserId)

            val newmessage =saveIfUnchanged(message, Update().set("content", newContent).set("edited", true))

            notificationService.notifyMessageUpdate(
                message = newmessage,
                newMessage = false,
                deleted = false,
                changingUserId = editingUserId
            )

            newmessage.toMessageResponse(editingUserId)
        }
    }


    /**
     * Writes [changes] unless another request changed [message] since it was read. The caller
     * retries through [withOptimisticRetry], so concurrent votes and reactions are not overwritten.
     */
    private fun saveIfUnchanged(message: Message, changes: Update): Message {
        val query = Query(
            Criteria.where("_id").`is`(message.id)
                .and("version").`is`(message.version)
        )

        return versionCounterService.withVersion(SyncCollection.MESSAGES) { version ->
            mongoTemplate.findAndModify(
                query,
                changes.set("lastChanged", Clock.System.now()).set("version", version),
                FindAndModifyOptions.options().returnNew(true),
                Message::class.java
            )
        } ?: throw OptimisticLockingFailureException("Message was modified by another request")
    }


    /**
     * [add] true: the caller's [content] reaction exists afterwards, false: it is gone afterwards.
     * Already so: nothing is saved or sent, the answer is the unchanged message (a resent offline
     * request can't undo itself).
     */
    fun reactToMessage(messageId: ObjectId, reactingUserId: ObjectId, content: String, add: Boolean): MessageResponse {
        return withOptimisticRetry {
            require(ValidationUtils.validateReactionContent(content)) { "Invalid reaction content" }
            // Stored trimmed, so compared trimmed: " 👍" must find the stored "👍"
            val reaction = content.trim()

            val message = requireWritable(messageId, reactingUserId)
            requireAllowed(!message.deleted) { "Cannot react to deleted message" }
            require(message.msgType != MessageType.SYSTEM) { "Cannot react to a system message" }

            val existing = message.reactions.firstOrNull {
                it.userId == reactingUserId && it.content == reaction
            }

            if (add == (existing != null)) return@withOptimisticRetry message.toMessageResponse(reactingUserId)

            val now = Clock.System.now()

            val newReactions = if (existing != null) {
                message.reactions - existing
            } else {
                message.reactions + Reaction(userId = reactingUserId, content = reaction, reactedAt = now)
            }

            val query = Query(
                Criteria.where("_id").`is`(message.id)
                    .and("version").`is`(message.version)
            )

            val savedMessage = versionCounterService.withVersion(SyncCollection.MESSAGES) { version ->
                val update = Update()
                    .set("lastChanged", now)
                    .set("reactions", newReactions)
                    .set("version", version)

                mongoTemplate.findAndModify(
                    query,
                    update,
                    FindAndModifyOptions.options().returnNew(true),
                    Message::class.java
                )
            } ?: throw OptimisticLockingFailureException("Message was modified by another request")

            notificationService.notifyMessageUpdate(
                message = savedMessage,
                newMessage = false,
                deleted = false,
                changingUserId = reactingUserId,
                addedReaction = if (add) reaction else null,
            )

            savedMessage.toMessageResponse(reactingUserId)
        }
    }

    fun getImageMessage(messageId: ObjectId, requestingUserId: ObjectId) : StoredMessageImage {
        val message = requireReadable(messageId, requestingUserId)

        require(message.msgType == MessageType.IMAGE) { "You can not access not image messages on this endpoint" }
        if (message.mediaExpired) throw ResponseStatusException(HttpStatus.GONE, "Media expired")

        return imageManager.loadMessageImage(messageId = messageId)
    }

    fun getAudioMessage(messageId: ObjectId, requestingUserId: ObjectId) : ByteArray {
        val message = requireReadable(messageId, requestingUserId)

        require(message.msgType == MessageType.AUDIO) { "You can not access not audio messages on this endpoint" }
        if (message.mediaExpired) throw ResponseStatusException(HttpStatus.GONE, "Media expired")

        return audioManager.loadMessageAudioFromFile(audioManager.getAudioMessageFileName(messageId))
    }

    /** A stored file with the name it gets on the receiving device. */
    class FileDownload(val file: File, val name: String)

    /**
     * The file of a FILE message for somebody who may see it. Answers 410 when it has expired.
     * Keywords: load, download, file, document, attachment, message, expired
     */
    fun getFileMessage(messageId: ObjectId, requestingUserId: ObjectId): FileDownload {
        val message = requireReadable(messageId, requestingUserId)

        require(message.msgType == MessageType.FILE) { "You can not access not file messages on this endpoint" }
        if (message.mediaExpired) throw ResponseStatusException(HttpStatus.GONE, "Media expired")

        return FileDownload(
            file = fileManager.loadMessageFile(messageId),
            name = message.file?.name ?: fileManager.cleanFileName(null),
        )
    }


    /**
     * Turns the message into a tombstone (user 2026-12-04): `deleted`, content, poll, file name and
     * reactions cleared, a new version; the media file goes after the row. A repeated delete (lost answer)
     * answers the same tombstone.
     */
    fun deleteMessage(messageId: ObjectId, deletingUserId: ObjectId): MessageResponse {
        val (message, changed) = withOptimisticRetry {
            val message = requireWritable(messageId, deletingUserId)
            if (message.deleted) return@withOptimisticRetry message to false

            require(message.msgType != MessageType.SYSTEM) { "Cannot delete a system message" }
            requireOrLog(
                "delete_message_not_sender",
                message.senderId == deletingUserId,
                { "Message deletion denied - user: ${userLookupService.getUsername(deletingUserId)}, messageId: ${messageId.toHexString()}, sender: ${message.senderId?.let(userLookupService::getUsername) ?: "system"}" }
            ) { "Only the sender can delete a message" }

            saveIfUnchanged(message, tombstoneUpdate()) to true
        }

        if (changed) {
            messageLookupService.deleteMedia(message)
            loggingService.log(
                userId = deletingUserId,
                logType = LogType.MESSAGE_DELETED
            )
            notificationService.notifyMessageUpdate(
                message = message,
                newMessage = false,
                deleted = true,
                changingUserId = deletingUserId
            )
        }
        return message.toMessageResponse(deletingUserId)
    }

    private fun tombstoneUpdate(): Update = Update()
        .set("deleted", true)
        .set("content", "")
        .set("poll", null)
        .set("file", null)
        .set("reactions", emptyList<Reaction>())


    /**
     * Marks every unread, visible, not deleted message of the chat as read by [readingUser]. The
     * changed rows go out as `messageschange` frames to every member's devices, the reader's own
     * included (F12, F16). Membership is enough, also in a read-only DIRECT chat after unfriend or
     * block, so unread messages from before can always be cleared (user 2026-12-04).
     * Keywords: messages, read, unread, mark, receipt, chat
     */
    fun setMessagesRead(readingUser: ObjectId, chatId: ObjectId, timeStamp: Long) {
        val access = chatLookupService.requireMember(readingUser, chatId)

        val serverInstant = Instant.fromEpochMilliseconds(System.currentTimeMillis())
        val clientInstant = Instant.fromEpochMilliseconds(timeStamp)

        // allowed difference: ±1 minute
        val maxDiff = Duration.parse("1m")
        val usedInstant =
            if ((serverInstant - clientInstant).absoluteValue <= maxDiff)
                clientInstant
            else
                serverInstant

        val criteria = Criteria.where("chatId").`is`(chatId)
            .and("deleted").`is`(false)
            .and("readers.userId").ne(readingUser)
        access.visibleAfter?.let { criteria.and("createdVersion").gt(it) }

        val unread = mongoTemplate.find<Message>(Query(criteria))
        if (unread.isEmpty()) return

        val readerDoc = mapOf(
            "userId" to readingUser,
            "readAt" to usedInstant
        )

        val updated = changeEach(unread) { message ->
            if (message.deleted || message.readers.any { it.userId == readingUser }) null
            else Update().addToSet("readers", readerDoc).set("lastChanged", usedInstant)
        }

        notificationService.notifyMessagesChanged(chatId = chatId, messages = updated, changingUserId = readingUser)
    }


    /**
     * Account deletion (F8): every message of [userId] becomes a tombstone (new version, content
     * cleared, media deleted). Online members get them as `messageschange` frames, everyone else
     * through `/messages/sync`.
     */
    fun tombstoneAllOf(userId: ObjectId) {
        val messages = messageLookupService.findUndeletedBySender(userId)
        if (messages.isEmpty()) return

        val now = Clock.System.now()
        val tombstones = changeEach(messages) { message ->
            if (message.deleted) null else tombstoneUpdate().set("lastChanged", now)
        }

        messages.forEach(messageLookupService::deleteMedia)
        tombstones.groupBy { it.chatId }.forEach { (chatId, rows) ->
            notificationService.notifyMessagesChanged(chatId = chatId, messages = rows, changingUserId = userId)
        }
    }


    /**
     * Applies [change] to many messages, each with its own new version, in bulk. Every write is
     * guarded by the version the row was read with: a plain bulk write would let a concurrent
     * change with a higher version be overwritten by a lower one, and clients holding the higher
     * copy would never take the new state (version wins). Rows changed meanwhile are read again and
     * retried. [change] returns null for a row that needs nothing (any more).
     * @return the changed rows as stored
     */
    private fun changeEach(messages: List<Message>, change: (Message) -> Update?): List<Message> {
        val changed = mutableListOf<Message>()
        var pending = messages
        repeat(BULK_CHANGE_ATTEMPTS) {
            val work = pending.mapNotNull { message -> change(message)?.let { message to it } }
            if (work.isEmpty()) return changed

            val (assigned, stored) = versionCounterService.withVersions(SyncCollection.MESSAGES, work.size) { versions ->
                val bulkOps = mongoTemplate.bulkOps(BulkOperations.BulkMode.UNORDERED, Message::class.java)
                val assigned = HashMap<ObjectId, Long>()
                work.forEachIndexed { index, (message, update) ->
                    val version = versions.first + index
                    assigned[message.id] = version
                    bulkOps.updateOne(
                        Query(Criteria.where("_id").`is`(message.id).and("version").`is`(message.version)),
                        update.set("version", version),
                    )
                }
                bulkOps.execute()
                assigned to messageLookupService.findByIds(assigned.keys)
            }

            val (done, lost) = stored.partition { it.version == assigned[it.id] }
            changed += done
            pending = lost // their current state: change() decides again
        }
        if (pending.any { change(it) != null }) {
            throw OptimisticLockingFailureException("Messages kept changing during a bulk change")
        }
        return changed
    }



    data class MessageSyncResponse(
        /** Changed messages, tombstones included (`deleted = true`, no content). */
        val updatedMessages: List<MessageResponse>,
        val newVersion: Long,
        val moreMessages: Boolean,
    )

    /**
     * Version-based incremental sync over the chats [requestingUser] is a member of now. The
     * client sends its cursor (`since`) and loops with `newVersion` until `moreMessages` is false.
     *
     * Bounded by [VersionCounterService.safeWatermark] rather than the live counter so an in-flight
     * write (version already allocated, document not yet persisted) can never be skipped. The
     * watermark is read before the member list: a chat joined after that read is the backfill's.
     * A complete answer covers everything visible up to the watermark, so the cursor moves there.
     */
    fun messageSync(since: Long, requestingUser: ObjectId, pageSize: Int): MessageSyncResponse {
        val watermark = versionCounterService.safeWatermark(SyncCollection.MESSAGES)
        val accesses = chatLookupService.getAccesses(requestingUser)

        val fetched = messageLookupService.getMessagesSince(
            accesses = accesses,
            since = since,
            watermark = watermark,
            limit = pageSize,
        )

        val page = fetched.take(pageSize)
        val moreMessages = fetched.size > pageSize

        return MessageSyncResponse(
            updatedMessages = page.map { it.toMessageResponse(requestingUser) },
            newVersion = if (moreMessages) page.last().version else maxOf(since, watermark),
            moreMessages = moreMessages,
        )
    }


    data class InitialLoadResponse(
        /** Where `/messages/sync` starts: the safe watermark, read before the messages. */
        val cursor: Long,
        val messages: List<MessageResponse>,
    )

    /**
     * `GET /messages/initial`, for a client with an empty database: the cursor, then the newest
     * [INITIAL_MESSAGES_PER_CHAT] visible messages of every chat the user is a member of, one flat
     * list. Fewer for a chat = the start of its history.
     */
    fun initialLoad(requestingUser: ObjectId): InitialLoadResponse {
        val cursor = versionCounterService.safeWatermark(SyncCollection.MESSAGES)
        val messages = chatLookupService.getAccesses(requestingUser).flatMap { access ->
            messageLookupService.getNewestVisible(access, beforeVersion = null, limit = INITIAL_MESSAGES_PER_CHAT)
        }
        return InitialLoadResponse(cursor = cursor, messages = messages.map { it.toMessageResponse(requestingUser) })
    }

    /**
     * Backfill `GET /chats/{id}/messages`: older messages of one chat, newest first by
     * `createdVersion`, below [beforeVersion] (exclusive) when set. Fewer than the limit = the start
     * of the history. A former member gets `CHAT_NOT_MEMBER`.
     */
    fun chatMessages(requestingUser: ObjectId, chatId: ObjectId, beforeVersion: Long?, limit: Int?): List<MessageResponse> {
        val pageSize = limit ?: BACKFILL_DEFAULT_LIMIT
        require(pageSize in 1..BACKFILL_MAX_LIMIT) { "limit must be between 1 and $BACKFILL_MAX_LIMIT" }
        require(beforeVersion == null || beforeVersion > 0) { "Invalid beforeVersion" }

        val access = chatLookupService.requireMember(requestingUser, chatId)
        return messageLookupService.getNewestVisible(access, beforeVersion, pageSize)
            .map { it.toMessageResponse(requestingUser) }
    }



    /**
     * Read access to one message (media): member of its chat (`CHAT_*`) and visible to the member.
     * A message the member may not see answers like an unknown one, so pre-join ids can't be probed.
     */
    private fun requireReadable(messageId: ObjectId, userId: ObjectId): Message {
        val message = messageLookupService.findById(messageId) ?: messageNotFound(messageId)
        val access = chatLookupService.requireMember(userId, message.chatId)
        if (!access.canSee(message)) messageNotFound(messageId)
        return message
    }

    /** Write access to one message (react, vote, edit, delete): [requireReadable] plus `canSend`. */
    private fun requireWritable(messageId: ObjectId, userId: ObjectId): Message {
        val message = messageLookupService.findById(messageId) ?: messageNotFound(messageId)
        val access = chatLookupService.requireSender(userId, message.chatId)
        if (!access.canSee(message)) messageNotFound(messageId)
        return message
    }

    private fun messageNotFound(messageId: ObjectId): Nothing {
        AppLogger.warn("No visible message for id $messageId")
        throw ResponseStatusException(HttpStatus.NOT_FOUND, "Message not found")
    }
}
