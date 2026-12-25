package com.lerchenflo.schneaggchatv3server.games.live

/** Every limit and timing of the live games (docs/LIVE_GAMES_SERVER_PLAN.md, sections 3 and 5). */
object LiveLimits {
    const val PROTOCOL = 1

    const val MAX_CONNECTIONS = 500
    const val MAX_LOBBIES = 100
    const val MAX_RUNNING_GAMES = 30
    const val MAX_MEMBERS = 50
    const val MAX_PENDING_INVITES = 10
    const val MAX_LISTED_LOBBIES = 50

    const val HELLO_TIMEOUT_MS = 10_000L
    const val PING_INTERVAL_MS = 15_000L
    const val PONG_TIMEOUT_MS = 40_000L
    const val MAX_CONNECTION_AGE_MS = 60 * 60_000L
    const val SESSION_CHECK_INTERVAL_MS = 60_000L
    const val CONTACTS_INTERVAL_MS = 60_000L

    const val MAX_FRAME_CHARS = 4 * 1024
    const val FRAMES_PER_SECOND = 30
    const val FRAME_BURST = 60

    /** A lobby frame counts like this many frames, so at most 10 per second. */
    const val LOBBY_FRAME_COST = 3
    const val MAX_FLOOD_MS = 5_000L

    /** Outbound characters that may wait for a slow client before it is cut off. */
    const val MAX_WAITING_CHARS = 256 * 1024
    const val SEND_TIMEOUT_MS = 5_000L

    const val COUNTDOWN_MS = 3_000L

    const val PARTY_GAMES = 5

    /** Longer than [COUNTDOWN_MS]: everybody reads what comes next. */
    const val PARTY_COUNTDOWN_MS = 6_000L

    /** From the end of a game to the next countdown, when not everybody asks for it before. */
    const val PARTY_NEXT_MS = 20_000L

    /** Longest game in a party: when nobody plays on, some games would never end. */
    const val PARTY_GAME_MS = 10 * 60_000L

    const val INVITE_MS = 60_000L

    /** Between two invites from one user to the same friend, also from different lobbies. */
    const val INVITE_COOLDOWN_MS = 10_000L

    /** Invites to friends outside the live games area, who get a notification. */
    const val NOTIFIED_INVITE_MS = 10 * 60_000L
    const val NOTIFICATION_COOLDOWN_MS = 2 * 60_000L
    const val NOTIFICATIONS_PER_HOUR = 20
    const val MAX_INVITE_MESSAGE = 100
    const val MAX_CHAT_TEXT = 200
    const val KICK_VOTE_MS = 60_000L
    const val DISCONNECT_GRACE_MS = 30_000L
    const val ENDED_MS = 60_000L
    const val REMATCH_GRACE_MS = 5_000L
    const val ABANDONED_MATCH_MS = 60_000L

    const val LOBBY_LIST_INTERVAL_MS = 500L
    const val ONLINE_INTERVAL_MS = 2_000L
}
