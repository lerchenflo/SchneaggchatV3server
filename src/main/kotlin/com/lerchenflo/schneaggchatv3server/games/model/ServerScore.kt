package com.lerchenflo.schneaggchatv3server.games.model

import org.bson.types.ObjectId

/** A result the server computed itself, in a live match. */
data class ServerScore(val userId: ObjectId, val game: Game, val score: Long, val timeMillis: Long, val regionId: String? = null)
