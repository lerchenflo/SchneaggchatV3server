package com.lerchenflo.schneaggchatv3server.notifications.firebase.model

import com.lerchenflo.schneaggchatv3server.chat.model.ChatType
import com.lerchenflo.schneaggchatv3server.schneaggmap.MapSightingType
import com.fasterxml.jackson.annotation.JsonSubTypes
import com.fasterxml.jackson.annotation.JsonTypeInfo
import com.lerchenflo.schneaggchatv3server.events.eventmodel.EventChangeKind
import com.lerchenflo.schneaggchatv3server.message.messagemodel.MessageType

@JsonTypeInfo(
    use = JsonTypeInfo.Id.NAME,
    include = JsonTypeInfo.As.PROPERTY,
    property = "_class"
)
@JsonSubTypes(
    JsonSubTypes.Type(value = NotificationResponse.MessageNotificationResponse::class, name = "message"),
    JsonSubTypes.Type(value = NotificationResponse.FriendRequestNotificationResponse::class, name = "friend_request"),
    JsonSubTypes.Type(value = NotificationResponse.SystemNotificationResponse::class, name = "system"),
    JsonSubTypes.Type(value = NotificationResponse.BirthdayNotificationResponse::class, name = "birthday"),
    JsonSubTypes.Type(value = NotificationResponse.WakeNotificationResponse::class, name = "wake"),
    JsonSubTypes.Type(value = NotificationResponse.EventNotificationResponse::class, name = "event"),
    JsonSubTypes.Type(value = NotificationResponse.EventReminderNotificationResponse::class, name = "event_reminder"),
    JsonSubTypes.Type(value = NotificationResponse.EventUpdateNotificationResponse::class, name = "event_update"),
    JsonSubTypes.Type(value = NotificationResponse.MapSightingNotificationResponse::class, name = "map_sighting"),
    JsonSubTypes.Type(value = NotificationResponse.PublicEventNotificationResponse::class, name = "public_event"),
    JsonSubTypes.Type(value = NotificationResponse.GameInviteNotificationResponse::class, name = "game_invite"),
)

sealed interface NotificationResponse {

    data class MessageNotificationResponse(
        val msgId: String,
        val senderName: String,
        val messageType: MessageType,
        //The chat the message belongs to, both types
        val chatId: String,
        val chatType: ChatType,
        //The group's name, "" for a DIRECT chat (the client shows the sender there)
        val chatName: String,
        //Message text for TEXT messages, the emoji for reactions. Sent as plaintext: the old
        //shared-key obfuscation was removed, real confidentiality comes with end-to-end encryption.
        val content: String,
        //The message's sender, for a reaction the reacting user
        val senderId: String,
        val reaction: Boolean = false,
        //Lets the client order a provisionally-upserted message correctly without waiting for sync.
        val sendDate: Long = 0L,
        val answerId: String = "",
        //FILE messages only: the file's name, the caption is in content
        val fileName: String? = null,
    ) : NotificationResponse

    //Response for a friend request notification
    data class FriendRequestNotificationResponse(
        val requesterId: String,
        val requesterName: String,
        val accepted: Boolean
    ) : NotificationResponse

    //Response for a system notification
    data class SystemNotificationResponse(
        val title: String,
        val message: String
    ) : NotificationResponse

    data class BirthdayNotificationResponse(
        val birthdayUserId: String,
        val birthdayUserName: String,
        val ownBirthday: Boolean
    ) : NotificationResponse

    //Someone asked to wake this user. Android only - the receiving device plays an alarm.
    data class WakeNotificationResponse(
        val senderId: String,
        val senderName: String,
        val reason: String,
        //The chat the wake was sent in, both types. chatName is "" for a DIRECT chat
        val chatId: String = "",
        val chatName: String = "",
        //How many other people got woken by the same request, so the receiver can see they are
        //not alone. Resolved before dispatch, so it counts devices we sent to - not devices
        //that actually rang.
        val wokenUserCount: Int = 1,
        val wokenDeviceCount: Int = 1
    ) : NotificationResponse

    //Someone created a new event that this user is invited to.
    data class EventNotificationResponse(
        val eventId: String,
        val eventTitle: String,
        val creatorId: String,
        val creatorName: String,
        // Set when a group member (not the creator) invited the receiver, null for a new event
        // (travels as "" in the push data, like every null)
        val inviterId: String? = null,
        val inviterName: String? = null,
    ) : NotificationResponse

    //An event this user goes to starts in leadMinutes. startDate is epoch millis.
    //With signupDeadline (epoch millis) it is the sign-up reminder instead: sign-up for this event,
    //which the user answered with MAYBE or not at all, closes then (leadMinutes = 1440, one day ahead).
    //Null on start reminders (travels as "" in the push data, like every null).
    data class EventReminderNotificationResponse(
        val eventId: String,
        val eventTitle: String,
        val startDate: Long,
        val leadMinutes: Int,
        val signupDeadline: Long? = null,
    ) : NotificationResponse

    //An event this user goes to or is invited to moved, got a new location or was cancelled.
    //startDate is the (new) start in epoch millis. In the push data map, changes travels as a
    //JSON array string, e.g. ["START","LOCATION"].
    data class EventUpdateNotificationResponse(
        val eventId: String,
        val eventTitle: String,
        val changes: List<EventChangeKind>,
        val startDate: Long,
        val actorName: String,
    ) : NotificationResponse

    //A public event was created that matches one of the receiver's hobbies and/or lies inside one of
    //their EVENTS areas. [tagId]: the receiver's matching tag (a favourite first), null = only near;
    //its names are for the iOS extension, which has no catalog. [areaName]: the receiver's first
    //enabled named EVENTS area containing the event. startDate is epoch millis.
    data class PublicEventNotificationResponse(
        val eventId: String,
        val eventTitle: String,
        val creatorId: String,
        // The push keeps a name: it is shown before the app can look anything up
        val creatorName: String,
        val startDate: Long,
        val tagId: String? = null,
        val tagNameEn: String? = null,
        val tagNameDe: String? = null,
        val tagNameIt: String? = null,
        val tagNameDeAt: String? = null,
        val areaName: String? = null,
    ) : NotificationResponse

    //Police or a mobile radar was seen. Never carries who reported it.
    data class MapSightingNotificationResponse(
        val entryId: String,
        val entryName: String,
        val sightingType: MapSightingType,
        val areaName: String? = null, // the receiver's matching RADAR area, when it has a name
    ) : NotificationResponse

    //A friend invites the receiver to a live game lobby. gameId is the wire id (e.g. TIC_TAC_TOE_LIVE),
    //message the inviter's own text ("" = none), expiresAt epoch millis.
    data class GameInviteNotificationResponse(
        val lobbyId: String,
        val gameId: String,
        val inviterId: String,
        val inviterName: String,
        val message: String,
        val expiresAt: Long,
    ) : NotificationResponse
}
