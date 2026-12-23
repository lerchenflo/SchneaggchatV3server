package com.lerchenflo.schneaggchatv3server.games.live

import com.lerchenflo.schneaggchatv3server.util.AppLogger
import com.lerchenflo.schneaggchatv3server.util.Json
import com.lerchenflo.schneaggchatv3server.games.live.protocol.LobbyListItem
import com.lerchenflo.schneaggchatv3server.games.live.protocol.ServerFrame
import org.bson.types.ObjectId
import org.springframework.web.socket.CloseStatus
import org.springframework.web.socket.PingMessage
import org.springframework.web.socket.TextMessage
import org.springframework.web.socket.WebSocketMessage
import org.springframework.web.socket.WebSocketSession
import java.util.concurrent.Executor

/**
 * One game socket. Frames wait in a queue and one writer at a time sends them, so [send] never waits
 * for the network, keeps the order and may be called under a lobby or match lock. A client that reads
 * too slowly is cut off.
 */
class LiveConnection(
    val userId: ObjectId,
    /** The device session of the token, null for a token without one. */
    val sessionId: ObjectId?,
    private val session: WebSocketSession,
    private val executor: Executor,
    private val now: () -> Long,
) {
    val connectedAt: Long = now()
    val rateLimit = FrameRateLimit(connectedAt)

    /** Read again before every join and invite; the lobby list follows with that. */
    @Volatile var contacts: LiveContacts = LiveContacts()
    @Volatile var greeted = false
    @Volatile var lastPongAt: Long = connectedAt

    /** What the client was told last, so unchanged lists are not sent again. Guarded by the lobby lock. */
    var sentLobbies: List<LobbyListItem>? = null
    var sentOnline: ServerFrame.Online? = null

    private val waiting = ArrayDeque<Outgoing>()
    private var waitingChars = 0
    private var writing = false
    private var closed = false

    @Volatile private var writingSince: Long? = null

    private sealed interface Outgoing
    private class Message(val message: WebSocketMessage<*>, val size: Int) : Outgoing
    private class Close(val status: CloseStatus) : Outgoing

    fun send(frame: ServerFrame) = sendText(Json.mapper.writeValueAsString(frame))

    fun sendText(text: String) = enqueue(Message(TextMessage(text), text.length))

    fun ping() = enqueue(Message(PingMessage(), 0))

    /** Closes after everything that is already waiting is sent. */
    fun close(status: CloseStatus) = enqueue(Close(status))

    fun isStuck(): Boolean = writingSince?.let { now() - it > LiveLimits.SEND_TIMEOUT_MS } ?: false

    /** Closes at once, also when a write hangs. */
    fun cutOff() {
        synchronized(waiting) {
            closed = true
            waiting.clear()
        }
        executor.execute { closeSession(CloseStatus.SESSION_NOT_RELIABLE) }
    }

    private fun enqueue(item: Outgoing) {
        val tooSlow = synchronized(waiting) {
            if (closed) return
            if (item is Close) closed = true
            if (item is Message) waitingChars += item.size
            waiting.addLast(item)
            if (waitingChars <= LiveLimits.MAX_WAITING_CHARS && !writing) {
                writing = true
                executor.execute(::write)
            }
            waitingChars > LiveLimits.MAX_WAITING_CHARS
        }
        if (tooSlow) cutOff()
    }

    private fun write() {
        while (true) {
            val next = synchronized(waiting) {
                val item = waiting.removeFirstOrNull()
                if (item == null) writing = false
                if (item is Message) waitingChars -= item.size
                item
            } ?: return
            when (next) {
                is Message -> try {
                    writingSince = now()
                    session.sendMessage(next.message)
                } catch (_: Exception) {
                    // The peer is gone, a normal case on phones
                    cutOff()
                } finally {
                    writingSince = null
                }
                is Close -> closeSession(next.status)
            }
        }
    }

    private fun closeSession(status: CloseStatus) {
        try {
            session.close(status)
        } catch (e: Exception) {
            AppLogger.debug("Game socket was already gone: ${e.message}", user = userId)
        }
    }
}
