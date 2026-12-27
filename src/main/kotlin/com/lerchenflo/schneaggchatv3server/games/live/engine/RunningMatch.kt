package com.lerchenflo.schneaggchatv3server.games.live.engine

import com.lerchenflo.schneaggchatv3server.games.live.LiveConnection
import com.lerchenflo.schneaggchatv3server.games.live.protocol.ErrorCode
import com.lerchenflo.schneaggchatv3server.games.live.protocol.LiveRefusal
import com.lerchenflo.schneaggchatv3server.games.live.protocol.ServerFrame
import com.lerchenflo.schneaggchatv3server.games.model.ServerScore
import com.lerchenflo.schneaggchatv3server.util.AppLogger
import com.lerchenflo.schneaggchatv3server.util.Json
import java.util.concurrent.ConcurrentHashMap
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
    /** Makes a viewer a player of the lobby. False when they may not or are gone. */
    private val claimSeat: (match: RunningMatch, userId: ObjectId) -> Boolean,
    /** By game id, belongs to the lobby. See [LiveGameContext.keptForNextMatch]. */
    private val keptByGame: ConcurrentHashMap<String, Any>,
    private val onEnd: (match: RunningMatch, results: GameResults?, error: ServerFrame.Error?) -> Unit,
) {
    private val lock = ReentrantLock()
    private var game: LiveGame? = null
    private var bots: BotDriver? = null
    private var ended = false
    private var ticks: ScheduledFuture<*>? = null
    private var currentRef: String? = null
    private var nextSlowTickLogAt = 0L

    /** Only under the lock. */
    private var watch: MatchWatch? = null

    /** Players who can only watch until the end. Read without the lock. */
    @Volatile
    var outPlayers: Set<ObjectId> = emptySet()
        private set

    /** See [LiveGame.chatInsiders]. Read without the lock. */
    @Volatile
    var chatInsiders: Set<ObjectId>? = null
        private set

    /** Somebody could take over a computer player. Read without the lock. */
    @Volatile
    var hasBotSeats = false
        private set

    /** Who wants to play from the next round on, in the order they asked. Read without the lock. */
    @Volatile
    var waitingUsers: Set<ObjectId> = emptySet()
        private set

    private val seatIds = SeatIds(players.map { it.userId })
    private val isJoinable = joinRunningIn(settings) != JoinRunning.NOBODY

    /** Connections that have the current state. Others get no broadcasts: they could not make sense of them. */
    private val receivers = HashMap<ObjectId, LiveConnection>()

    fun launch(seed: Long) = guarded {
        receivers += present()
        val created = definition.create(context, players, settings, seed)
        game = created
        bots = created.botPlayer?.let { BotDriver(seatIds::bots, it, Random(seed), created::onInput) }
        created.start()
        // Whoever left between the end of the countdown and now
        players.filter { it.userId !in receivers && !BotIds.isBot(it.userId) }.forEach { created.onDisconnect(it.userId) }
        watch = MatchWatch("${definition.gameId}", players.size, created.tickMillis)
        if (!ended) ticks = scheduler.every(created.tickMillis) { tick() }
    }

    fun tick() {
        val beganAt = System.nanoTime()
        guarded {
            game?.tick(now())
            if (!ended) bots?.tick(now(), isOver = { ended })
            watch?.ticked(beganAt, System.nanoTime())
        }
        tellIfSlow((System.nanoTime() - beganAt) / 1_000_000)
    }

    /** The ticks of all matches share a few threads, so a slow one holds up the others too. */
    private fun tellIfSlow(millis: Long) {
        if (millis < SLOW_TICK_MS || now() < nextSlowTickLogAt) return
        nextSlowTickLogAt = now() + SLOW_TICK_LOG_PAUSE_MS
        AppLogger.warn("A tick of ${definition.gameId} with ${players.size} players took $millis ms", tag = "live_tick_slow")
    }

    fun input(userId: ObjectId, connection: LiveConnection, payload: JsonNode, ref: String?) = guarded(connection, ref) {
        val running = game ?: throw LiveRefusal(ErrorCode.NOT_RUNNING, "The match has not started yet")
        running.onInput(seatIds.seatOf(userId), payload)
    }

    /** A new connection of a member, or a new spectator. */
    fun arrive(userId: ObjectId) = guarded {
        val connection = present()[userId] ?: return@guarded
        val running = game ?: return@guarded // launch() takes everybody who is present
        running.onArrive(seatIds.seatOf(userId))
        if (!ended) receivers[userId] = connection
    }

    /** The member lost the connection, or [hasLeft] the lobby. */
    fun disconnect(userId: ObjectId, hasLeft: Boolean) = guarded {
        if (userId in present()) return@guarded
        receivers.remove(userId)
        waitingUsers -= userId
        val seatId = seatIds.seatOf(userId)
        if (hasLeft) game?.onLeave(seatId) else game?.onDisconnect(seatId)
    }

    /** The user, whom the lobby allows it, takes over a computer player: now, or at the end of the round. */
    fun join(userId: ObjectId, connection: LiveConnection, ref: String?) = guarded(connection, ref) {
        val running = game ?: throw LiveRefusal(ErrorCode.NOT_RUNNING, "The match has not started yet")
        if (running.botSeats.isEmpty()) throw LiveRefusal(ErrorCode.NO_FREE_SEAT, "No computer player is left")
        waitingUsers += userId
    }

    fun takeJoinBack(userId: ObjectId) = guarded { waitingUsers -= userId }

    private fun seatWaiting(running: LiveGame) {
        if (waitingUsers.isEmpty() || !running.canTakeSeatNow) return
        val waiting = waitingUsers
        waitingUsers = emptySet()
        waiting.filter { it in receivers }.forEach { userId ->
            val seat = running.botSeats.toTakeOver()
            when {
                seat == null -> context.sendError(userId, ErrorCode.NO_FREE_SEAT.name, "No computer player is left")
                claimSeat(this, userId) -> takeOver(running, seat, userId)
            }
        }
    }

    private fun takeOver(running: LiveGame, seat: BotSeat, userId: ObjectId) {
        seat.give(userId)
        seatIds.add(userId)
        running.onSeatTaken(seatIds.seatOf(userId))
        val informed = if (running.isStateForAllAfterTakeover) receivers.keys.toList() else listOf(userId)
        informed.forEach { running.onArrive(seatIds.seatOf(it)) }
    }

    /** Ends the match without telling anybody: its lobby is gone. */
    fun cancel() = lock.withLock { close() }

    fun abort(code: String, message: String) = lock.withLock { end(results = null, error = ServerFrame.Error(code, message, ref = null)) }

    private fun close() {
        ended = true
        watch?.tell()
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
                    if (!ended) seatWaiting(running)
                    outPlayers = seatIds.all.filter(running::isOut).map(seatIds::userIn).toSet()
                    chatInsiders = running.chatInsiders()
                    hasBotSeats = isJoinable && running.botSeats.isNotEmpty()
                }
            } catch (e: LiveRefusal) {
                if (sender != null) watch?.refused(e.code.name)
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
            val chosen = receivers.filterKeys { isFor(seatIds.seatOf(it)) }.values
            if (chosen.isEmpty()) return
            val text = textOf(payload)
            chosen.forEach { it.sendText(text) }
        }

        override fun send(userId: ObjectId, payload: Any) {
            present()[seatIds.userIn(userId)]?.sendText(textOf(payload))
        }

        private fun textOf(payload: Any): String = seatIds.shown(Json.mapper.writeValueAsString(ServerFrame.Game(lobbyId, payload)))

        override fun sendError(userId: ObjectId, code: String, message: String) {
            present()[seatIds.userIn(userId)]?.send(ServerFrame.Error(code, message, currentRef))
        }

        override fun isHost(userId: ObjectId): Boolean = this@RunningMatch.isHost(seatIds.userIn(userId))

        override fun seatOf(userId: ObjectId): ObjectId = seatIds.seatOf(userId)

        override fun isBot(userId: ObjectId): Boolean = BotIds.isBot(seatIds.userIn(userId))

        override fun botSeats(bestFirst: List<ObjectId>): List<BotSeat> =
            bestFirst.filter(::isBot).map { seatId -> BotSeat { userId -> seatIds.handOver(seatId, userId) } }

        override var keptForNextMatch: Any?
            get() = keptByGame[definition.gameId]
            set(value) {
                if (value == null) keptByGame.remove(definition.gameId) else keptByGame[definition.gameId] = value
            }

        override fun <T> runInBackground(work: () -> T, then: (T) -> Unit) {
            scheduler.background.execute {
                val result = runCatching(work)
                guarded { then(result.getOrThrow()) }
            }
        }

        override fun finish(matchEnd: Any, winnerIds: List<String>, scores: List<ServerScore>, summary: Any) {
            broadcast(matchEnd)
            val shownSummary = Json.mapper.readTree(seatIds.shown(Json.mapper.writeValueAsString(summary)))
            // Whoever plays against bots chooses how hard it gets, so it counts for no highscore
            val counted = if (players.any { BotIds.isBot(it.userId) }) emptyList() else scores
            val winners = winnerIds.map { seatIds.userIn(ObjectId(it)) }.filterNot(BotIds::isBot).toSet()
            end(GameResults(shownSummary, winners, counted), error = null)
        }

        override fun abort(code: String, message: String) = this@RunningMatch.abort(code, message)
    }

    companion object {
        /** Twice the time between two ticks of the fastest games. */
        const val SLOW_TICK_MS = 100L
        const val SLOW_TICK_LOG_PAUSE_MS = 60_000L
    }
}
