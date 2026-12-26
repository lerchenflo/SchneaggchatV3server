package com.lerchenflo.schneaggchatv3server.games.live.protocol

/** Sent with `welcome`: a server refuses frames it doesn't know, so an app only uses what is listed. */
object LiveFeatures {
    /** The client frame `time`. */
    const val TIME = "time"

    /** `x` and `y` in the `steer` frame of Schneagg.io. */
    const val STEER_POSITION = "steerPosition"

    /** Also in the `hello` of an app: it draws Boom Grid in any size. */
    const val BOOM_GRID_SIZE = "boomGridSize"

    /** `outOnly` in the `chat` frame. */
    const val OUT_CHAT = "outChat"

    /** The value `BOT` of the setting `respawn` in Schneagg.io. */
    const val BOT_TAKEOVER = "botTakeover"

    /** The setting `firstRoundTrumpOnly` in Jass. */
    const val FIRST_ROUND_TRUMP = "firstRoundTrump"

    /** The client frame `voteKick`, `kickVotes` in the lobby and the frame `kickVoteEnded`. */
    const val VOTE_KICK = "voteKick"

    /** The client frame `joinMatch`, the setting `joinRunning`, `canJoin` and `waitsToJoin` in the lobby. */
    const val JOIN_MATCH = "joinMatch"

    /** Also in the `hello` of an app: the game `PARTY_LIVE`, and `party` in the lobby. */
    const val PARTY = "party"

    /** The client frame `setLook` and `look` of a member of the lobby. */
    const val LOOK = "look"

    val ALL = listOf(TIME, STEER_POSITION, BOOM_GRID_SIZE, OUT_CHAT, BOT_TAKEOVER, FIRST_ROUND_TRUMP, VOTE_KICK, JOIN_MATCH, PARTY, LOOK)
}
