package com.lerchenflo.schneaggchatv3server.games.live.engine

import com.lerchenflo.schneaggchatv3server.games.live.protocol.ErrorCode
import org.bson.types.ObjectId

data class LobbyPlayer(val userId: ObjectId, val team: Int?)

/** One game of the catalog. Every Spring bean of this type is offered in the lobbies. */
interface LiveGameDefinition {
    val gameId: String

    /** Without any bots; [peopleNeeded] is what counts for a lobby. */
    val minPlayers: Int
    val maxPlayers: Int
    val supportsTeams: Boolean get() = false

    /** Older apps can't show a match with more than [seatsWithoutFeature] seats, neither as players nor as watchers. Null: all apps can. */
    val featureForAllSeats: String? get() = null
    val seatsWithoutFeature: Int get() = maxPlayers

    /** Called often and under the lobby lock, so it must not wait for anything. */
    fun settings(): List<SettingSpec>

    /** May read the database; called without a lock before the settings are used for a new connection or lobby. */
    fun refreshSettings() {}

    fun defaults(): Map<String, Any> = settings().associate { it.key to it.default }

    fun patch(current: Map<String, Any>, patch: Map<String, Any>): Map<String, Any> = settings().applyPatch(current, patch)

    /** At most [maxPlayers]; whoever finds no seat watches. */
    fun seatLimit(settings: Map<String, Any>): Int = maxPlayers

    /** How many teams a player can choose from; 0 when these settings have no teams. */
    fun teamCount(settings: Map<String, Any>): Int = 0

    fun playersPickTeams(settings: Map<String, Any>): Boolean = false

    /** How many people have to play with these settings, bots fill the other seats. */
    fun peopleNeeded(settings: Map<String, Any>): Int = (minPlayers - wantedBots(settings)).coerceAtLeast(1)

    /** Bots that would play along with these players, shown in the lobby. */
    fun botCount(players: List<LobbyPlayer>, settings: Map<String, Any>): Int =
        minOf(wantedBots(settings), seatLimit(settings) - players.size).coerceAtLeast(0)

    /** True: bots are normal players of the match with an id from [BotIds]. False: the game seats them by itself. */
    val haveBotsSeats: Boolean get() = settings().any { it.key == BOT_COUNT_SETTING }

    /** Null when the match can start. The number of players is already checked. */
    fun startCheck(players: List<LobbyPlayer>, settings: Map<String, Any>): ErrorCode? = null

    /** Must not wait: slow preparation runs through [LiveGameContext.runInBackground]. */
    fun create(context: LiveGameContext, players: List<LobbyPlayer>, settings: Map<String, Any>, seed: Long): LiveGame
}
