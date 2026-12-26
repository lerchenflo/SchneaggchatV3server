package com.lerchenflo.schneaggchatv3server.games.live

import com.lerchenflo.schneaggchatv3server.games.live.FrameRateLimit.Verdict
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameScheduler
import com.lerchenflo.schneaggchatv3server.games.live.lobby.LobbyManager
import com.lerchenflo.schneaggchatv3server.games.live.protocol.ClientFrame
import com.lerchenflo.schneaggchatv3server.games.live.protocol.ClientFrameParser
import com.lerchenflo.schneaggchatv3server.games.live.protocol.ErrorCode
import com.lerchenflo.schneaggchatv3server.games.live.protocol.LiveRefusal
import com.lerchenflo.schneaggchatv3server.games.live.protocol.ServerFrame
import com.lerchenflo.schneaggchatv3server.util.AppLogger
import jakarta.annotation.PostConstruct
import org.bson.types.ObjectId
import org.springframework.dao.DataAccessException
import org.springframework.security.core.Authentication
import org.springframework.stereotype.Component
import org.springframework.web.socket.BinaryMessage
import org.springframework.web.socket.CloseStatus
import org.springframework.web.socket.PongMessage
import org.springframework.web.socket.TextMessage
import org.springframework.web.socket.WebSocketSession
import org.springframework.web.socket.handler.TextWebSocketHandler
import kotlin.time.Clock

/**
 * The socket `/gamews` (plan section 3). Spring Security checks the token at the handshake like for any
 * route; the user id comes only from there, never from a frame.
 */
@Component
class LiveGameSocketHandler(
    private val connections: LiveConnections,
    private val friends: LiveFriends,
    private val sessions: LiveSessions,
    private val lobbyManager: LobbyManager,
    private val scheduler: LiveGameScheduler,
) : TextWebSocketHandler() {

    /** Replaced in tests. */
    internal var now: () -> Long = { Clock.System.now().toEpochMilliseconds() }

    @PostConstruct
    fun startTimers() {
        scheduler.every(CHECK_INTERVAL_MS) { closeOverdue() }
        scheduler.every(LiveLimits.PING_INTERVAL_MS) { pingAll() }
        scheduler.every(LiveLimits.SESSION_CHECK_INTERVAL_MS) { scheduler.background.execute { closeEndedSessions() } }
        scheduler.every(LiveLimits.CONTACTS_INTERVAL_MS) { scheduler.background.execute { refreshContacts() } }
    }

    override fun afterConnectionEstablished(session: WebSocketSession) {
        val userId = session.principal?.name?.takeIf { ObjectId.isValid(it) }?.let { ObjectId(it) }
        if (userId == null) {
            session.close(CloseStatus.POLICY_VIOLATION.withReason("Not logged in"))
            return
        }
        if (connections.isStopping) return session.close(LiveConnections.RESTART)
        session.textMessageSizeLimit = LiveLimits.MAX_FRAME_CHARS
        // JwtAuthFilter keeps the session id of the token there
        val sessionId = ((session.principal as? Authentication)?.details as? String)?.takeIf { ObjectId.isValid(it) }?.let { ObjectId(it) }
        val connection = LiveConnection(userId, sessionId, session, scheduler.background, now)
        session.attributes[CONNECTION] = connection
        if (!connections.add(connection)) {
            AppLogger.warn("Game socket refused: ${LiveLimits.MAX_CONNECTIONS} connections", user = userId, tag = "live_server_full")
            connection.send(ServerFrame.Error(ErrorCode.SERVER_FULL.name, "Too many players right now", ref = null))
            connection.close(CloseStatus.SERVICE_OVERLOAD)
        }
    }

    override fun handleTextMessage(session: WebSocketSession, message: TextMessage) {
        val connection = session.connection() ?: return
        if (!isWithinRateLimit(connection)) return
        var ref: String? = null
        try {
            val envelope = ClientFrameParser.open(message.payload)
            ref = envelope.ref
            val frame = ClientFrameParser.parse(envelope.node)
            if (frame !is ClientFrame.Game && frame !is ClientFrame.Time) connection.rateLimit.chargeLobbyFrame()
            when {
                connection.greeted -> if (connections.of(connection.userId) === connection) handle(connection, frame, ref)
                frame is ClientFrame.Hello -> hello(connection, frame)
            }
        } catch (e: LiveRefusal) {
            // Before hello nothing is answered, also not a broken frame
            if (connection.greeted) connection.send(ServerFrame.Error(e.code.name, e.message.orEmpty(), ref))
        } catch (e: Exception) {
            AppLogger.error("A game frame could not be handled", user = connection.userId, tag = "live_frame_failed", error = e)
        }
    }

    private fun handle(connection: LiveConnection, frame: ClientFrame, ref: String?) {
        if (frame is ClientFrame.Time) return connection.send(ServerFrame.Time(frame.id, serverTime = now()))
        if (frame is ClientFrame.JoinLobby || frame is ClientFrame.Invite) connection.contacts = friends.of(connection.userId)
        lobbyManager.handle(connection, frame, ref)
    }

    /** False when the frame has to be dropped; tells the client about it, and closes after a long flood. */
    private fun isWithinRateLimit(connection: LiveConnection): Boolean {
        val verdict = connection.rateLimit.check(now())
        when (verdict) {
            Verdict.OK, Verdict.DROP -> Unit
            Verdict.DROP_AND_TELL -> connection.send(ServerFrame.Error(ErrorCode.RATE_LIMITED.name, "Too many frames", ref = null))
            Verdict.CLOSE -> {
                AppLogger.warn("Game socket closed: too many frames", user = connection.userId, tag = "live_rate_limited")
                connection.close(LiveConnections.TOO_MANY_FRAMES)
            }
        }
        return verdict == Verdict.OK
    }

    private fun hello(connection: LiveConnection, frame: ClientFrame.Hello) {
        if (frame.protocol != LiveLimits.PROTOCOL) return connection.close(LiveConnections.WRONG_PROTOCOL)
        connection.features = frame.features
        connection.contacts = friends.of(connection.userId)
        lobbyManager.refreshCatalog()
        lobbyManager.connected(connection)
    }

    /** Not the default: it closes past our queue, while another thread may still be sending. */
    override fun handleBinaryMessage(session: WebSocketSession, message: BinaryMessage) {
        session.connection()?.close(CloseStatus.NOT_ACCEPTABLE)
    }

    override fun handlePongMessage(session: WebSocketSession, message: PongMessage) {
        session.connection()?.lastPongAt = now()
    }

    override fun handleTransportError(session: WebSocketSession, exception: Throwable) {
        // A vanished client, or a frame over the size limit: the container closes the socket itself
    }

    override fun afterConnectionClosed(session: WebSocketSession, status: CloseStatus) {
        session.connection()?.let(lobbyManager::disconnected)
    }

    internal fun closeOverdue() {
        val time = now()
        connections.waiting().filter { time - it.connectedAt > LiveLimits.HELLO_TIMEOUT_MS }.forEach { drop(it, LiveConnections.NO_HELLO) }
        connections.online().forEach { connection ->
            when {
                connection.isStuck() || time - connection.lastPongAt > LiveLimits.PONG_TIMEOUT_MS -> {
                    connection.cutOff()
                    lobbyManager.disconnected(connection)
                }
                time - connection.connectedAt > LiveLimits.MAX_CONNECTION_AGE_MS && !lobbyManager.isPlaying(connection.userId) ->
                    drop(connection, LiveConnections.LOG_IN_AGAIN)
            }
        }
    }

    /** Logged out devices and deleted accounts, also in the middle of a match. */
    internal fun closeEndedSessions() {
        val ended = try {
            sessions.ended(connections.online() + connections.waiting())
        } catch (e: DataAccessException) {
            AppLogger.warn("Could not check the sessions of the game sockets", tag = "live_session_check_failed", error = e)
            return
        }
        ended.forEach { drop(it, LiveConnections.LOG_IN_AGAIN) }
    }

    /** Joining and inviting read them fresh, this keeps the lobby list right. */
    internal fun refreshContacts() {
        try {
            connections.online().forEach { connection ->
                val contacts = friends.of(connection.userId)
                if (contacts == connection.contacts) return@forEach
                connection.contacts = contacts
                lobbyManager.contactsChanged(connection)
            }
        } catch (e: DataAccessException) {
            AppLogger.warn("Could not read the friends of the players", tag = "live_contacts_failed", error = e)
        }
    }

    /** The close callback may never come from a dead connection, so it is unregistered here as well. */
    private fun drop(connection: LiveConnection, status: CloseStatus) {
        connection.close(status)
        lobbyManager.disconnected(connection)
    }

    private fun pingAll() = connections.online().forEach { it.ping() }

    private fun WebSocketSession.connection(): LiveConnection? = attributes[CONNECTION] as? LiveConnection

    private companion object {
        const val CONNECTION = "liveConnection"
        const val CHECK_INTERVAL_MS = 1_000L
    }
}
