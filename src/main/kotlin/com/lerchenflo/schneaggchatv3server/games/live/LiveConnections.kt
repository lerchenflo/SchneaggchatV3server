package com.lerchenflo.schneaggchatv3server.games.live

import com.lerchenflo.schneaggchatv3server.games.live.protocol.ServerFrame
import org.bson.types.ObjectId
import org.springframework.stereotype.Component
import org.springframework.web.socket.CloseStatus
import java.util.concurrent.ConcurrentHashMap

/** Who is connected to `/gamews`: at most one greeted connection per user, plus one that has not said hello yet. */
@Component
class LiveConnections {

    private val greeted = ConcurrentHashMap<ObjectId, LiveConnection>()
    private val waitingForHello = ConcurrentHashMap<ObjectId, LiveConnection>()

    /** False when the server is full; whoever is connected already may still replace the own connection. */
    fun add(connection: LiveConnection): Boolean {
        val isFull = greeted.size + waitingForHello.size >= LiveLimits.MAX_CONNECTIONS
        if (isFull && !isOnline(connection.userId)) return false
        waitingForHello.put(connection.userId, connection)?.close(REPLACED)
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

    /** All of one user, for "log out everywhere" and a deleted account. */
    fun closeUser(userId: ObjectId) = closeWhere { it.userId == userId }

    fun closeDevice(deviceId: ObjectId) = closeWhere { it.deviceId == deviceId }

    /** Only closes: the socket's close callback unregisters it. */
    private fun closeWhere(matches: (LiveConnection) -> Boolean) =
        (greeted.values + waitingForHello.values).filter(matches).forEach { it.close(LOG_IN_AGAIN) }

    fun of(userId: ObjectId): LiveConnection? = greeted[userId]

    fun isOnline(userId: ObjectId): Boolean = greeted.containsKey(userId)

    fun online(): Collection<LiveConnection> = greeted.values

    fun waiting(): Collection<LiveConnection> = waitingForHello.values

    fun send(userId: ObjectId, frame: ServerFrame) {
        of(userId)?.send(frame)
    }

    companion object {
        val REPLACED = CloseStatus(4000, "Connected on another device")
        val WRONG_PROTOCOL = CloseStatus(4001, "Protocol mismatch, update the app")
        val NO_HELLO = CloseStatus(4002, "No hello")
        val TOO_MANY_FRAMES = CloseStatus(4003, "Too many frames")
        val LOG_IN_AGAIN = CloseStatus(4004, "Connect again with a fresh token")
    }
}
