package com.lerchenflo.schneaggchatv3server.games.schneaggguess.model

/**
 * What a photo shows, as far as Mapillary recognised it (docs/schneaggguess-plan.md, S33). The best to guess with comes first,
 * the pool and the games go by this order.
 */
enum class PhotoContent {
    /** A building is clearly visible. */
    BUILDINGS,

    /** Mapillary did not divide the picture into sky, road, plants and so on. Most of these are taken in towns too. */
    UNKNOWN,

    /** Landscape or open road, at most with a building far away. */
    NATURE,
}
