package com.lerchenflo.schneaggchatv3server.games.live.engine

import com.lerchenflo.schneaggchatv3server.games.model.ServerScore
import org.bson.types.ObjectId
import tools.jackson.databind.JsonNode

/**
 * One running match. The engine calls every function under the match's own lock, one at a time, so a
 * game needs no locking. An exception ends the match without results.
 */
interface LiveGame {
    /** Time between two [tick] calls. */
    val tickMillis: Long

    /** Plays the bots of this match, null for a game without bots in normal seats. */
    val botPlayer: BotPlayer? get() = null

    fun start() {}

    /** [userId] is a member of the lobby, but not always a player. The payload is unchecked. */
    fun onInput(userId: ObjectId, payload: JsonNode)

    fun tick(nowMillis: Long)

    /** A player lost the connection. */
    fun onDisconnect(userId: ObjectId)

    /** A player left the lobby on purpose, but can still come back. */
    fun onLeave(userId: ObjectId) = onDisconnect(userId)

    /** A player or spectator is new or back: send what they need to draw the current state. */
    fun onArrive(userId: ObjectId)

    /** A player who can only watch until the end. */
    fun isOut(userId: ObjectId): Boolean = false

    /**
     * Whose chat messages reach everybody. Whoever else writes, players who are out and watchers, only reaches
     * the others outside: they know secrets. Null when this game has no such secrets.
     */
    fun chatInsiders(): Set<ObjectId>? = null

    // ── Joining a running match ──

    /** Computer players who are still in, best first, or free seats of a game without computer players. */
    val botSeats: List<BotSeat> get() = emptyList()

    /** False while a round runs in which a viewer knows more than the players: they wait for its end. */
    val canTakeSeatNow: Boolean get() = true

    /** [userId] has just taken over a computer player. The state goes out after this. */
    fun onSeatTaken(userId: ObjectId) {}

    /** False: the others see who took over in the next [tick], only the new player needs the whole state. */
    val isStateForAllAfterTakeover: Boolean get() = true
}

interface LiveGameContext {
    /** To every member who already got the current state ([LiveGame.onArrive]) or was there from the start. */
    fun broadcast(payload: Any)

    /** Like [broadcast], but only to the members [isFor] picks. */
    fun broadcastTo(payload: Any, isFor: (ObjectId) -> Boolean)

    fun send(userId: ObjectId, payload: Any)

    fun sendError(userId: ObjectId, code: String, message: String)

    /** For games whose computer players have an id from [BotIds]: the seats of those among [bestFirst]. The game keeps the id for the seat. */
    fun botSeats(bestFirst: List<ObjectId>): List<BotSeat>

    /** The id the game knows [userId] by, for an id from a payload: whoever took over a computer player has another one. */
    fun seatOf(userId: ObjectId): ObjectId

    /** No person sits there right now. */
    fun isBot(userId: ObjectId): Boolean

    /** The host of the lobby right now, who may also be a spectator. */
    fun isHost(userId: ObjectId): Boolean

    /** What this game remembers for its next match in the same lobby, only in memory. Null before the first one. */
    var keptForNextMatch: Any?
        get() = null
        set(_) {}

    /** [work] runs without the match lock, [then] under it, unless the match is over by then. */
    fun <T> runInBackground(work: () -> T, then: (T) -> Unit)

    /**
     * Sends [matchEnd] to everybody and ends the match. [winnerIds]: everybody who shares the first place or is in the team
     * that won. The lobby keeps [summary] as `results`, [scores] go to the highscore boards.
     */
    fun finish(matchEnd: Any, winnerIds: List<String>, scores: List<ServerScore> = emptyList(), summary: Any = matchEnd)

    /** Ends the match without results; every member gets [code]. */
    fun abort(code: String, message: String)
}

fun LiveGameContext.refuseSpectator(userId: ObjectId) = sendError(userId, "NOT_PLAYER", "Only players can do that")

/** What the app sends in the last moment of a turn or round still has to arrive. */
const val LATE_INPUT_MS = 1_000L

/** [winners] are only people. */
class GameResults(val summary: Any, val winners: Set<ObjectId>, val scores: List<ServerScore>)
