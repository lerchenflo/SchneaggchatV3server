@file:OptIn(ExperimentalTime::class)

package com.lerchenflo.schneaggchatv3server.chat.model

import org.bson.types.ObjectId
import kotlin.time.ExperimentalTime

/** [members] = the chat's current member rows; [viewerId] decides `ownMuted` (false for a non-member). */
fun Chat.toChatResponse(members: List<ChatMember>, viewerId: ObjectId): ChatResponse {
    return ChatResponse(
        id = id.toHexString(),
        type = type,
        name = name,
        description = description,
        updatedAt = updatedAt.toEpochMilliseconds(),
        profilePicUpdatedAt = profilePicUpdatedAt?.toEpochMilliseconds(),
        createdAt = createdAt.toEpochMilliseconds(),
        creatorId = creatorId?.toHexString(),
        expiresAt = expiresAt?.toEpochMilliseconds(),
        membersCanAdd = membersCanAdd,
        membershipVersion = membershipVersion,
        historyVisibility = historyVisibility,
        ownMuted = members.firstOrNull { it.userId == viewerId }?.muted ?: false,
        members = members.map { it.toChatMemberResponse() },
        forkInfo = forkInfo?.toForkInfoResponse(),
    )
}

fun ForkInfo.toForkInfoResponse(): ForkInfoResponse {
    return ForkInfoResponse(
        parentChatId = parentChatId.toHexString(),
        parentName = parentName,
        forkedAt = forkedAt.toEpochMilliseconds(),
        forkedBy = forkedBy.toHexString(),
    )
}

/** `muted` stays out: it is private to the member (only as `ownMuted`). */
fun ChatMember.toChatMemberResponse(): ChatMemberResponse {
    return ChatMemberResponse(
        userId = userId.toHexString(),
        joinedAt = joinedAt.toEpochMilliseconds(),
        role = role,
        color = color,
    )
}
