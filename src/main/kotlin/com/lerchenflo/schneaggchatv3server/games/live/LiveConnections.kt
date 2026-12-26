package com.lerchenflo.schneaggchatv3server.games.live

import com.lerchenflo.schneaggchatv3server.games.live.protocol.ServerFrame
import org.bson.types.ObjectId
import org.springframework.stereotype.Component
import org.springframework.web.socket.CloseStatus
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/** Who is connected to `/gamews`: at most one greeted connection per user, plus one that has not said hello yet. */
@Component
class LiveConnections {

    private val greeted = ConcurrentHashMap<ObjectId, LiveConnection>()
    private val waitingForHello = ConcurrentHashMap<ObjectId, LiveConnection>()

    /** False when the server is full; whoever is connected already may still replace the own connection. */
    fun add(connection: LiveConnection): Boolean {
        val isFull = greeted.size + waitingForHello.size >= LiveLimits.MAX_CONNECTIONS
        if (isFull && !isOnline(connection.userId)) return false
        waitingForHello.put(connection.userId, connection)?.close(REPLACED_BEFORE_HELLO)
        return true
    }

    /** After hello. False when the connection was replaced or closed in the meantime. */
    fun greet(connection: LiveConnection): Boolean {
        if (!waitingForHello.remove(connection.userId, connection)) return false
        greeted.put(connection.userId, connection)?.close(REPLACED)
        connection.greeted = true
        return true
    }

    /** True when the user has no greeted connection any more because of this. */
    fun remove(connection: LiveConnection): Boolean {
        waitingForHello.remove(connection.userId, connection)
        return greeted.remove(connection.userId, connection)
    }

    fun of(userId: ObjectId): LiveConnection? = greeted[userId]

    fun isOnline(userId: ObjectId): Boolean = greeted.containsKey(userId)

    fun online(): Collection<LiveConnection> = greeted.values

    fun waiting(): Collection<LiveConnection> = waitingForHello.values

    /** From now on nobody gets in. */
    @Volatile final var isStopping = false
        private set

    /** Tells everybody that the server restarts, and waits up to [millis] until they all have been told. */
    fun stop(millis: Long) {
        isStopping = true
        val all = online() + waiting()
        all.forEach { it.close(RESTART) }
        val until = TimeSource.Monotonic.markNow() + millis.milliseconds
        all.forEach { it.awaitClosed((-until.elapsedNow()).inWholeMilliseconds.coerceAtLeast(0)) }
    }

    fun send(userId: ObjectId, frame: ServerFrame) {
        of(userId)?.send(frame)
    }

    companion object {
        val REPLACED = CloseStatus(4000, "Connected on another device")
        val WRONG_PROTOCOL = CloseStatus(4001, "Protocol mismatch, update the app")
        val NO_HELLO = CloseStatus(4002, "No hello")
        val TOO_MANY_FRAMES = CloseStatus(4003, "Too many frames")
        val RESTART: CloseStatus = CloseStatus.SERVICE_RESTARTED.withReason("The server restarts")
        val LOG_IN_AGAIN = CloseStatus(4004, "Connect again with a fresh token")

        /** Most likely an own attempt that the phone gave up already, and no other device: the app just tries again. */
        val REPLACED_BEFORE_HELLO = CloseStatus(4005, "Another connection came before the hello")
    }
}
