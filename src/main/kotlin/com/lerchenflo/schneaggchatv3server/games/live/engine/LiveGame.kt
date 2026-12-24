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
}

interface LiveGameContext {
    /** To every member who already got the current state ([LiveGame.onArrive]) or was there from the start. */
    fun broadcast(payload: Any)

    /** Like [broadcast], but only to the members [isFor] picks. */
    fun broadcastTo(payload: Any, isFor: (ObjectId) -> Boolean)

    fun send(userId: ObjectId, payload: Any)

    fun sendError(userId: ObjectId, code: String, message: String)

    /** The host of the lobby right now, who may also be a spectator. */
    fun isHost(userId: ObjectId): Boolean

    /** [work] runs without the match lock, [then] under it, unless the match is over by then. */
    fun <T> runInBackground(work: () -> T, then: (T) -> Unit)

    /** Sends [matchEnd] to everybody and ends the match. The lobby keeps it as `results`, [scores] go to the highscore boards. */
    fun finish(matchEnd: Any, scores: List<ServerScore> = emptyList())

    /** Ends the match without results; every member gets [code]. */
    fun abort(code: String, message: String)
}

fun LiveGameContext.refuseSpectator(userId: ObjectId) = sendError(userId, "NOT_PLAYER", "Only players can do that")

/** What the app sends in the last moment of a turn or round still has to arrive. */
const val LATE_INPUT_MS = 1_000L

class GameResults(val summary: Any, val scores: List<ServerScore>)
