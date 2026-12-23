package com.lerchenflo.schneaggchatv3server.notifications.websocket.model

import com.fasterxml.jackson.annotation.JsonSubTypes
import com.fasterxml.jackson.annotation.JsonTypeInfo
import com.lerchenflo.schneaggchatv3server.chat.model.ChatResponse
import com.lerchenflo.schneaggchatv3server.events.eventmodel.EventChangeKind
import com.lerchenflo.schneaggchatv3server.events.eventmodel.EventResponse
import com.lerchenflo.schneaggchatv3server.chat.extensions.model.ChatExtensionResponse
import com.lerchenflo.schneaggchatv3server.message.messagemodel.MessageResponse
import com.lerchenflo.schneaggchatv3server.schneaggmap.model.MapEntryResponse
import com.lerchenflo.schneaggchatv3server.schneaggmap.userlocations.model.FriendLocationPayload
import com.lerchenflo.schneaggchatv3server.schneaggmap.userlocations.model.FriendLocationSnapshot
import com.lerchenflo.schneaggchatv3server.schneaggmap.userlocations.model.SnailTrailPointPayload
import com.lerchenflo.schneaggchatv3server.user.usermodel.UserResponse

@JsonTypeInfo(
    use = JsonTypeInfo.Id.NAME,
    include = JsonTypeInfo.As.PROPERTY,
    property = "_class"
)
@JsonSubTypes(
    JsonSubTypes.Type(value = SocketConnectionMessage.MessageChange::class, name = "messagechange"),
    JsonSubTypes.Type(value = SocketConnectionMessage.UserChange::class, name = "userchange"),
    JsonSubTypes.Type(value = SocketConnectionMessage.MessagesChange::class, name = "messageschange"),
    JsonSubTypes.Type(value = SocketConnectionMessage.ChatChange::class, name = "chatchange"),
    JsonSubTypes.Type(value = SocketConnectionMessage.ChatExtensionChange::class, name = "chatextensionchange"),
    JsonSubTypes.Type(value = SocketConnectionMessage.EventChange::class, name = "eventchange"),
    JsonSubTypes.Type(value = SocketConnectionMessage.EventReminder::class, name = "eventreminder"),
    JsonSubTypes.Type(value = SocketConnectionMessage.EventUpdateAlert::class, name = "eventupdatealert"),
    JsonSubTypes.Type(value = SocketConnectionMessage.FriendRequest::class, name = "friendrequest"),
    JsonSubTypes.Type(value = SocketConnectionMessage.MapChange::class, name = "mapchange"),
    JsonSubTypes.Type(value = SocketConnectionMessage.LocationUpdate::class, name = "locationupdate"),
    JsonSubTypes.Type(value = SocketConnectionMessage.MessageAck::class, name = "messageack"),
    JsonSubTypes.Type(value = SocketConnectionMessage.FriendLocationChange::class, name = "friendlocationchange"),
    JsonSubTypes.Type(value = SocketConnectionMessage.FriendLocationsSnapshot::class, name = "friendlocationssnapshot"),
    JsonSubTypes.Type(value = SocketConnectionMessage.SnailTrailPointAdded::class, name = "snailtrailpointadded"),
    JsonSubTypes.Type(value = SocketConnectionMessage.FriendOnlineStatusChange::class, name = "friendonlinestatuschange"),
    JsonSubTypes.Type(value = SocketConnectionMessage.FriendOnlineStatusSnapshot::class, name = "friendonlinestatussnapshot"),
    JsonSubTypes.Type(value = SocketConnectionMessage.TagCatalogChange::class, name = "tagcatalogchange"),
    JsonSubTypes.Type(value = SocketConnectionMessage.PublicEvent::class, name = "publicevent"),
    JsonSubTypes.Type(value = SocketConnectionMessage.GameInvite::class, name = "gameinvite"),
)
sealed interface SocketConnectionMessage {

    data class MessageChange(val message: MessageResponse, val newMessage: Boolean, val deleted: Boolean) : SocketConnectionMessage

    data class UserChange(val user: UserResponse, val deleted: Boolean) : SocketConnectionMessage

    /**
     * OUTBOUND: many changed rows at once (read receipts, account deletion tombstones), full rows,
     * at most 200 per frame. No alert, no ack. Merged like every row: higher `version` wins.
     */
    data class MessagesChange(val messages: List<MessageResponse>) : SocketConnectionMessage

    /**
     * OUTBOUND: a chat of the receiver changed ([chat] built for the receiver: `ownMuted`).
     * [deleted]: the chat is gone for everyone. [left]: the receiver left or was removed, the chat
     * itself still exists (same meaning as `leftChats` in `/chats/sync`).
     */
    data class ChatChange(val chat: ChatResponse, val deleted: Boolean, val left: Boolean) : SocketConnectionMessage

    /** OUTBOUND: an extension of one of the receiver's groups changed. For [deleted] only `extension.id` matters. */
    data class ChatExtensionChange(val extension: ChatExtensionResponse, val deleted: Boolean) : SocketConnectionMessage

    /**
     * OUTBOUND: an event the receiver can see was created, changed or deleted. [inviterId] is set
     * only on the frame to a user a group member just invited (then [newEntry] is true for them),
     * null everywhere else.
     */
    data class EventChange(val event: EventResponse, val newEntry: Boolean, val deleted: Boolean, val inviterId: String? = null) : SocketConnectionMessage

    /**
     * OUTBOUND: socket twin of the `event_reminder` push. [startDate] is epoch millis. With
     * [signupDeadline] (epoch millis) it is the reminder one day before sign-up closes, null on start reminders.
     */
    data class EventReminder(
        val eventId: String,
        val eventTitle: String,
        val startDate: Long,
        val leadMinutes: Int,
        val signupDeadline: Long? = null,
    ) : SocketConnectionMessage

    /**
     * OUTBOUND: socket twin of the `event_update` push. The event data itself still comes with
     * [EventChange]; this one only says what to tell the user.
     */
    data class EventUpdateAlert(
        val eventId: String,
        val eventTitle: String,
        val changes: List<EventChangeKind>,
        val startDate: Long,
        /** Who made the change. The client resolves the name (its user rows, else `/users/lookup`). */
        val actorId: String,
    ) : SocketConnectionMessage

    /**
     * OUTBOUND: socket twin of the `public_event` push. Carries the whole event, since the receiver
     * is no friend of the creator and gets no [EventChange] for it otherwise. [tagId]: hobby match,
     * null = only near; [areaName]: the matching named EVENTS area.
     */
    data class PublicEvent(val event: EventResponse, val tagId: String?, val areaName: String?) : SocketConnectionMessage

    /** [requestingUser] is a user id; the client resolves the name like every other user id. */
    data class FriendRequest(val requestingUser: String, val accepted: Boolean, ) : SocketConnectionMessage

    data class MapChange(val mapEntry: MapEntryResponse, val newEntry: Boolean, val deleted: Boolean) : SocketConnectionMessage

    /**
     * OUTBOUND, to every connected session: the tag catalog changed. The client pulls
     * `/tags/sync` when [newVersion] is above the version it has.
     */
    data class TagCatalogChange(val newVersion: Long) : SocketConnectionMessage

    /**
     * INBOUND (client -> server): the client received the new message [messageId] from a
     * [MessageChange], so its held push fallback is not needed. Without it the push goes out
     * after a few seconds - see `PendingPushRegistry`.
     */
    data class MessageAck(val messageId: String) : SocketConnectionMessage

    /**
     * INBOUND (client -> server): the sender's own current location. Only lat/long are mandatory;
     * the rest is optional driving telemetry. Routed in `SocketConnectionHandler.handleTextMessage`.
     */
    data class LocationUpdate(
        val lat: Double,
        val long: Double,
        val speed: Double? = null,
        val heading: Double? = null,
        val altitude: Double? = null,
        val batteryLevel: Int? = null,
    ) : SocketConnectionMessage

    /** OUTBOUND: a single friend's live position (~every 5s). Does NOT carry the snail trail. */
    data class FriendLocationChange(val friend: FriendLocationPayload) : SocketConnectionMessage

    /**
     * OUTBOUND: all friends' current positions + their full snail trails, pushed once when a client
     * connects (initial load).
     */
    data class FriendLocationsSnapshot(val friends: List<FriendLocationSnapshot>) : SocketConnectionMessage

    /**
     * OUTBOUND: one new snail-trail point for [userId], pushed at most once per minute when that
     * user's trail actually advances. The client appends it to that user's existing trail.
     */
    data class SnailTrailPointAdded(val userId: String, val point: SnailTrailPointPayload) : SocketConnectionMessage

    /**
     * OUTBOUND: [userId] just went online (first session connected) or offline (last session
     * disconnected). [lastSeen] is populated only when going offline.
     */
    data class FriendOnlineStatusChange(
        val userId: String,
        val online: Boolean,
        val lastSeen: Long? = null,
    ) : SocketConnectionMessage

    /** OUTBOUND: which friends are currently online, pushed once when a client connects. */
    data class FriendOnlineStatusSnapshot(val onlineFriendIds: List<String>) : SocketConnectionMessage

    /** OUTBOUND: socket twin of the `game_invite` push, same fields. */
    data class GameInvite(
        val lobbyId: String,
        val gameId: String,
        val inviterId: String,
        val inviterName: String,
        val message: String,
        val expiresAt: Long,
    ) : SocketConnectionMessage
}
