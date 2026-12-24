package com.lerchenflo.schneaggchatv3server.games.live.schneaggio

/** All numbers of Schneagg.io in one place: starting values for playtests. Lengths in tiles, times in milliseconds. */
object IoTuning {
    const val MIN_SLOTS = 2
    const val MAX_SLOTS = 8

    // Movement (the client predicts its own snail with these)
    const val TICK_MILLIS = 66L
    /** A late tick moves the snails by this much at most, so no snail ever jumps over a tile. */
    const val MAX_STEP_MILLIS = 100L
    const val SPEED = 5.0
    const val TURN_RATE = 2 * Math.PI
    /** The newest trail tiles never count as a self crash: driving along a tile edge touches them again. */
    const val SELF_CRASH_GRACE_TILES = 3

    // Positions reported by the app
    /** How far the app's snail may be behind the clock before the server drives on without it. */
    const val MAX_BEHIND_MILLIS = 500L
    /** After a gap the server's snail drives at most this much faster to where the app is. */
    const val CATCH_UP_FACTOR = 2
    /** Between two reports, in tiles: more than a boosted snail drives in [MAX_BEHIND_MILLIS], else it would never be caught up with after a gap. */
    const val MAX_REPORT_GAP = 5.0
    const val FRESH_REPORT_MILLIS = 300L
    /** The server's snail waits for a slow app at most this often. */
    const val WAIT_PAUSE_MILLIS = 5_000L

    // Land
    /** Closing a loop also fills free gaps up to this wide between the new land and the team's land. */
    const val SMALL_GAP_TILES = 2

    // Life and death
    const val START_PROTECTION_MILLIS = 5_000L
    const val RESPAWN_MILLIS = 3_000L
    const val RESPAWN_PROTECTION_MILLIS = 2_000L

    // Extras
    const val BOOST_FACTOR = 1.6
    const val BOOST_MILLIS = 5_000L
    const val LANTERN_MILLIS = 10_000L
    /** How long a snail can keep an extra without using it. */
    const val HELD_MILLIS = 35_000L
    /** How long an extra lies on the ground, and the time until the next one comes. */
    const val PICKUP_MILLIS = 60_000L
    const val PICKUP_PAUSE_MILLIS = 15_000L

    // Homes
    const val SPAWN_RING = 0.88
    const val HOME_RADIUS = 2.5
    /** A replacement home is a square with this many tiles on each side of its middle tile. */
    const val NEW_HOME_REACH = 2
    const val NEW_HOME_ZONE_GAP = 4.0
    /** A team without any usable land gets a new home after this time. */
    const val LANDLESS_MILLIS = 5_000L

    // Map
    const val TILES_PER_SLOT = 1_500.0
    const val CENTER_RING = 0.3
    const val OUTER_RING = 0.75

    // Zone
    const val ZONE_WARNING_MILLIS = 10_000L

    // Scores
    const val INCOME_MILLIS = 10_000L
    const val KILL_POINTS = 1
    const val OUTER_POINTS = 1
    const val MIDDLE_POINTS = 2
    const val VILLAGE_BONUS = 1
    const val CENTER_POINTS = 5
}
