package com.lerchenflo.schneaggchatv3server.games.live.engine

import com.lerchenflo.schneaggchatv3server.games.live.LiveConnection
import com.lerchenflo.schneaggchatv3server.games.live.protocol.ErrorCode
import com.lerchenflo.schneaggchatv3server.games.live.protocol.LiveRefusal
import com.lerchenflo.schneaggchatv3server.games.live.protocol.ServerFrame
import com.lerchenflo.schneaggchatv3server.games.model.ServerScore
import com.lerchenflo.schneaggchatv3server.util.AppLogger
import com.lerchenflo.schneaggchatv3server.util.Json
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.locks.ReentrantLock
import org.bson.types.ObjectId
import tools.jackson.databind.JsonNode
import kotlin.concurrent.withLock
import kotlin.random.Random

/**
 * One match of a lobby: runs the game under its own lock and sends its frames.
 *
 * Lock order: a match may take the lobby lock (to report its end), the lobby layer never calls a match
 * while it holds the lobby lock. So [present] answers who is in the lobby and connected right now, and
 * calls that arrive late or in the wrong order are checked against it.
 */
class RunningMatch(
    private val lobbyId: String,
    private val definition: LiveGameDefinition,
    /** People and bots. */
    private val players: List<LobbyPlayer>,
    private val settings: Map<String, Any>,
    private val scheduler: LiveGameScheduler,
    private val now: () -> Long,
    private val present: () -> Map<ObjectId, LiveConnection>,
    private val isHost: (ObjectId) -> Boolean,
    private val onEnd: (match: RunningMatch, results: GameResults?, error: ServerFrame.Error?) -> Unit,
) {
    private val lock = ReentrantLock()
    private var game: LiveGame? = null
    private var bots: BotDriver? = null
    private var ended = false
    private var ticks: ScheduledFuture<*>? = null
    private var currentRef: String? = null

    /** Players who can only watch until the end. Read without the lock. */
    @Volatile
    var outPlayers: Set<ObjectId> = emptySet()
        private set

    /** See [LiveGame.chatInsiders]. Read without the lock. */
    @Volatile
    var chatInsiders: Set<ObjectId>? = null
        private set

    /** Connections that have the current state. Others get no broadcasts: they could not make sense of them. */
    private val receivers = HashMap<ObjectId, LiveConnection>()

    fun launch(seed: Long) = guarded {
        receivers += present()
        val created = definition.create(context, players, settings, seed)
        game = created
        val botIds = players.map { it.userId }.filter(BotIds::isBot)
        bots = created.botPlayer?.let { BotDriver(botIds, it, Random(seed), created::onInput) }
        created.start()
        // Whoever left between the end of the countdown and now
        players.filter { it.userId !in receivers && !BotIds.isBot(it.userId) }.forEach { created.onDisconnect(it.userId) }
        if (!ended) ticks = scheduler.every(created.tickMillis) { tick() }
    }

    fun tick() = guarded {
        game?.tick(now())
        if (!ended) bots?.tick(now(), isOver = { ended })
    }

    fun input(userId: ObjectId, connection: LiveConnection, payload: JsonNode, ref: String?) = guarded(connection, ref) {
        val running = game ?: throw LiveRefusal(ErrorCode.NOT_RUNNING, "The match has not started yet")
        running.onInput(userId, payload)
    }

    /** A new connection of a member, or a new spectator. */
    fun arrive(userId: ObjectId) = guarded {
        val connection = present()[userId] ?: return@guarded
        val running = game ?: return@guarded // launch() takes everybody who is present
        running.onArrive(userId)
        if (!ended) receivers[userId] = connection
    }

    /** The member lost the connection, or [hasLeft] the lobby. */
    fun disconnect(userId: ObjectId, hasLeft: Boolean) = guarded {
        if (userId in present()) return@guarded
        receivers.remove(userId)
        if (hasLeft) game?.onLeave(userId) else game?.onDisconnect(userId)
    }

    /** Ends the match without telling anybody: its lobby is gone. */
    fun cancel() = lock.withLock { close() }

    fun abort(code: String, message: String) = lock.withLock { end(results = null, error = ServerFrame.Error(code, message, ref = null)) }

    private fun close() {
        ended = true
        ticks?.cancel(false)
        receivers.clear()
    }

    private fun end(results: GameResults?, error: ServerFrame.Error?) {
        if (ended) return
        close()
        onEnd(this, results, error)
    }

    /** A refusal goes back to the sender. Any other exception is a bug in the game and ends the match. */
    private fun guarded(sender: LiveConnection? = null, ref: String? = null, action: () -> Unit) {
        lock.withLock {
            if (ended) {
                sender?.send(ServerFrame.Error(ErrorCode.NOT_RUNNING.name, "The match is over", ref))
                return
            }
            currentRef = ref
            try {
                action()
                game?.let { running ->
                    outPlayers = players.map { it.userId }.filter(running::isOut).toSet()
                    chatInsiders = running.chatInsiders()
                }
            } catch (e: LiveRefusal) {
                sender?.send(ServerFrame.Error(e.code.name, e.message.orEmpty(), ref))
            } catch (e: Exception) {
                AppLogger.error("A match of ${definition.gameId} failed and was ended", tag = "live_match_failed", error = e)
                abort(ErrorCode.MATCH_ABORTED.name, "The match had a problem and was ended")
            } finally {
                currentRef = null
            }
        }
    }

    private val context = object : LiveGameContext {
        override fun broadcast(payload: Any) = broadcastTo(payload) { true }

        override fun broadcastTo(payload: Any, isFor: (ObjectId) -> Boolean) {
            val chosen = receivers.filterKeys(isFor).values
            if (chosen.isEmpty()) return
            val text = Json.mapper.writeValueAsString(ServerFrame.Game(lobbyId, payload))
            chosen.forEach { it.sendText(text) }
        }

        override fun send(userId: ObjectId, payload: Any) {
            present()[userId]?.send(ServerFrame.Game(lobbyId, payload))
        }

        override fun sendError(userId: ObjectId, code: String, message: String) {
            present()[userId]?.send(ServerFrame.Error(code, message, currentRef))
        }

        override fun isHost(userId: ObjectId): Boolean = this@RunningMatch.isHost(userId)

        override fun <T> runInBackground(work: () -> T, then: (T) -> Unit) {
            scheduler.background.execute {
                val result = runCatching(work)
                guarded { then(result.getOrThrow()) }
            }
        }

        override fun finish(matchEnd: Any, scores: List<ServerScore>) {
            broadcast(matchEnd)
            // Whoever plays against bots chooses how hard it gets, so it counts for no highscore
            val counted = if (players.any { BotIds.isBot(it.userId) }) emptyList() else scores
            end(GameResults(matchEnd, counted), error = null)
        }

        override fun abort(code: String, message: String) = this@RunningMatch.abort(code, message)
    }
}
