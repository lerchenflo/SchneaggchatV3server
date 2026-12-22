package com.lerchenflo.schneaggchatv3server.games.live.protocol

/** Codes of the lobby layer. Games add their own codes as plain strings. */
enum class ErrorCode {
    BAD_MESSAGE,
    RATE_LIMITED,
    UNKNOWN_GAME,
    LOBBY_NOT_FOUND,
    NOT_ALLOWED,
    KICKED,
    LOBBY_FULL,
    NOT_MEMBER,
    NOT_HOST,
    WRONG_PHASE,
    BAD_SETTINGS,
    NOT_ALL_READY,
    TOO_FEW_PLAYERS,
    TOO_MANY_PLAYERS,
    NO_FREE_SEAT,
    NOT_FRIENDS,
    NOT_ONLINE,
    ALREADY_MEMBER,
    ALREADY_INVITED,
    TOO_MANY_INVITES,
    INVITE_EXPIRED,
    SERVER_FULL,
    NOT_RUNNING,
    NO_REGION,
    MATCH_ABORTED,
}

/** A frame the server does not carry out; the sender gets [code] as an `error` frame. */
class LiveRefusal(val code: ErrorCode, message: String) : RuntimeException(message, null, false, false)

fun refuse(code: ErrorCode, message: String): Nothing = throw LiveRefusal(code, message)
