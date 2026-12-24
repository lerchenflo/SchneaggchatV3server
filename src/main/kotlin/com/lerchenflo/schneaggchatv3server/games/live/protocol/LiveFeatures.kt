package com.lerchenflo.schneaggchatv3server.games.live.protocol

/** Sent with `welcome`: a server refuses frames it doesn't know, so an app only uses what is listed. */
object LiveFeatures {
    /** The client frame `time`. */
    const val TIME = "time"

    /** `x` and `y` in the `steer` frame of Schneagg.io. */
    const val STEER_POSITION = "steerPosition"

    /** Also in the `hello` of an app: it draws Boom Grid in any size. */
    const val BOOM_GRID_SIZE = "boomGridSize"

    val ALL = listOf(TIME, STEER_POSITION, BOOM_GRID_SIZE)
}
