package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.chat.model.ChatType
import com.lerchenflo.schneaggchatv3server.events.eventmodel.EventChangeKind
import com.lerchenflo.schneaggchatv3server.message.messagemodel.Message
import com.lerchenflo.schneaggchatv3server.message.messagemodel.MessageFile
import com.lerchenflo.schneaggchatv3server.message.messagemodel.MessageType
import com.lerchenflo.schneaggchatv3server.message.messagemodel.PollMessage
import com.lerchenflo.schneaggchatv3server.message.messagemodel.PollVisibility
import com.lerchenflo.schneaggchatv3server.message.messagemodel.previewText
import com.lerchenflo.schneaggchatv3server.notifications.firebase.model.NotificationResponse
import com.lerchenflo.schneaggchatv3server.notifications.firebase.model.toPushData
import com.lerchenflo.schneaggchatv3server.schneaggmap.MapSightingType
import org.bson.types.ObjectId
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.time.Clock

class NotificationResponseMapperTest {

    @Test
    fun `every subtype gets its type name`() {
        val expected = mapOf(
            "map_sighting" to NotificationResponse.MapSightingNotificationResponse("e", "Bödele", MapSightingType.RADAR),
            "message" to NotificationResponse.MessageNotificationResponse(
                msgId = "m", senderName = "s", messageType = MessageType.TEXT,
                chatId = "c", chatType = ChatType.DIRECT, chatName = "", content = "hi", senderId = "a",
            ),
            "friend_request" to NotificationResponse.FriendRequestNotificationResponse("a", "name", accepted = true),
            "system" to NotificationResponse.SystemNotificationResponse("title", "text"),
            "birthday" to NotificationResponse.BirthdayNotificationResponse("a", "name", ownBirthday = false),
            "wake" to NotificationResponse.WakeNotificationResponse("a", "name", "reason"),
            "event" to NotificationResponse.EventNotificationResponse("e", "title", "a", "name"),
            "event_reminder" to NotificationResponse.EventReminderNotificationResponse("e", "title", startDate = 42L, leadMinutes = 60),
            "game_invite" to NotificationResponse.GameInviteNotificationResponse("l", "TIC_TAC_TOE_LIVE", "a", "name", message = "", expiresAt = 42L),
            "event_update" to NotificationResponse.EventUpdateNotificationResponse(
                "e", "title", changes = listOf(EventChangeKind.START), startDate = 42L, actorName = "name",
            ),
        )

        expected.forEach { (type, notification) ->
            assertEquals(type, notification.toPushData()["type"])
        }
    }

    @Test
    fun `numbers, booleans and enums travel as strings`() {
        val data = NotificationResponse.MessageNotificationResponse(
            msgId = "m", senderName = "s", messageType = MessageType.IMAGE,
            chatId = "c", chatType = ChatType.GROUP, chatName = "g", content = "", senderId = "a", sendDate = 42L,
        ).toPushData()

        assertEquals("GROUP", data["chatType"])
        assertEquals("42", data["sendDate"])
        assertEquals("IMAGE", data["messageType"])
        assertEquals("false", data["reaction"])
    }

    @Test
    fun `the push text is the caption, else the poll title or the file name`() {
        fun message(type: MessageType, content: String = "", poll: PollMessage? = null, file: MessageFile? = null) = Message(
            chatId = ObjectId(), senderId = ObjectId(), msgType = type, answerId = null, content = content, poll = poll, file = file,
            sendDate = Clock.System.now(), lastChanged = Clock.System.now(), deleted = false, readers = emptyList(),
        )
        val poll = PollMessage(
            creatorId = ObjectId(), title = "Pizza?", description = null, maxAnswers = null, customAnswersEnabled = false,
            maxAllowedCustomAnswers = null, visibility = PollVisibility.PUBLIC, closeDate = null, voteOptions = emptyList(),
        )
        val file = MessageFile(name = "a.pdf", size = 1, mimeType = "application/pdf")

        assertEquals("hi", message(MessageType.TEXT, "hi").previewText())
        assertEquals("Pizza?", message(MessageType.POLL, poll = poll).previewText())
        assertEquals("a.pdf", message(MessageType.FILE, file = file).previewText())
        assertEquals("caption", message(MessageType.FILE, "caption", file = file).previewText())
        assertEquals("", message(MessageType.IMAGE).previewText())
    }

    @Test
    fun `event change kinds travel as a JSON array string`() {
        val data = NotificationResponse.EventUpdateNotificationResponse(
            eventId = "e", eventTitle = "t", changes = listOf(EventChangeKind.START, EventChangeKind.LOCATION),
            startDate = 42L, actorName = "a",
        ).toPushData()

        assertEquals("[\"START\",\"LOCATION\"]", data["changes"])
        assertEquals("42", data["startDate"])
    }
}
