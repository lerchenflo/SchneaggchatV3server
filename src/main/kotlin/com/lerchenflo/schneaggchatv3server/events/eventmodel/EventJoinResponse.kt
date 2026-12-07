package com.lerchenflo.schneaggchatv3server.events.eventmodel

import com.lerchenflo.schneaggchatv3server.chat.model.ChatResponse

data class EventJoinResponse(
    val chat: ChatResponse, //The event's GROUP chat, as the joiner sees it
    val event: EventResponse, //The joiner is not always in the event's push audience, so hand them the fresh event directly
)
