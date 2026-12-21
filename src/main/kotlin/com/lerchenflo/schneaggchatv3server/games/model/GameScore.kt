@file:OptIn(ExperimentalTime::class)

package com.lerchenflo.schneaggchatv3server.games.model

import org.bson.types.ObjectId
import org.springframework.data.annotation.Id
import org.springframework.data.annotation.TypeAlias
import org.springframework.data.mongodb.core.index.CompoundIndex
import org.springframework.data.mongodb.core.index.CompoundIndexes
import org.springframework.data.mongodb.core.mapping.Document
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

@TypeAlias("gamescore")
@Document("gamescores")
@CompoundIndexes(
    CompoundIndex(name = "game_difficulty_score_time_idx", def = "{'game': 1, 'difficulty': 1, 'score': -1, 'timeMillis': 1}"),
    CompoundIndex(name = "game_region_score_time_idx", def = "{'game': 1, 'regionId': 1, 'score': -1, 'timeMillis': 1}"),
    // One daily score per player and day, also when two uploads race
    CompoundIndex(
        name = "user_daily_day_idx",
        def = "{'userId': 1, 'dailyDay': 1}",
        unique = true,
        partialFilter = "{'dailyDay': {'\$exists': true}}",
    ),
)
data class GameScore(
    @Id val id: ObjectId = ObjectId.get(),
    val userId: ObjectId,
    val game: Game,
    val difficulty: Difficulty = Difficulty.MEDIUM,
    val score: Long,
    val timeMillis: Long,
    val createdAt: Instant = Clock.System.now(),
    /** Only SCHNEAGGGUESS: the region the game was played in (a daily counts for Vorarlberg). */
    val regionId: String? = null,
    /** Only a SCHNEAGGGUESS daily: epoch millis of 00:00 Europe/Vienna of its day. */
    val dailyDay: Long? = null,
)
