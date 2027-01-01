package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.LiveConnection
import com.lerchenflo.schneaggchatv3server.games.live.LiveContacts
import com.lerchenflo.schneaggchatv3server.games.live.LiveConnections
import com.lerchenflo.schneaggchatv3server.games.live.LiveInviteNotifier
import com.lerchenflo.schneaggchatv3server.games.live.LiveResults
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameDefinition
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameScheduler
import com.lerchenflo.schneaggchatv3server.games.live.lobby.LobbyManager
import com.lerchenflo.schneaggchatv3server.games.live.protocol.ClientFrameParser
import com.lerchenflo.schneaggchatv3server.games.live.protocol.LiveRefusal
import com.lerchenflo.schneaggchatv3server.util.Json
import io.mockk.every
import io.mockk.mockk
import org.bson.types.ObjectId
import org.springframework.web.socket.CloseStatus
import org.springframework.web.socket.TextMessage
import org.springframework.web.socket.WebSocketMessage
import org.springframework.web.socket.WebSocketSession
import tools.jackson.databind.JsonNode
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Delayed
import java.util.concurrent.FutureTask
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/** Runs everything at once on the calling thread. */
internal class DirectExecutor : AbstractExecutorService() {
    override fun execute(command: Runnable) = command.run()
    override fun shutdown() = Unit
    override fun shutdownNow(): List<Runnable> = emptyList()
    override fun isShutdown() = false
    override fun isTerminated() = false
    override fun awaitTermination(timeout: Long, unit: TimeUnit) = true
}

private class TestTimer(private val onCancel: () -> Unit) : FutureTask<Unit>({ }), ScheduledFuture<Unit> {
    override fun cancel(mayInterruptIfRunning: Boolean): Boolean = super.cancel(mayInterruptIfRunning).also { onCancel() }
    override fun getDelay(unit: TimeUnit): Long = 0
    override fun compareTo(other: Delayed): Int = 0
}

/** A player with a fake socket: sends frames as JSON and keeps what the server sent. */
internal class LivePlayer(val name: String, private val world: LiveWorld, val id: ObjectId = ObjectId.get()) {
    val hex: String = id.toHexString()
    val received: MutableList<JsonNode> = CopyOnWriteArrayList()
    var closedWith: CloseStatus? = null
    lateinit var connection: LiveConnection

    /** What the app tells in its `hello`. */
    var features: Set<String> = emptySet()

    fun connect(friends: Set<ObjectId> = emptySet(), blocked: Set<ObjectId> = emptySet()): LivePlayer {
        // Only the rest is a mock: it would keep every frame together with a stack trace, too much for whole matches
        val session = object : WebSocketSession by mockk() {
            override fun sendMessage(message: WebSocketMessage<*>) {
                if (message is TextMessage) received.add(Json.mapper.readTree(message.payload))
            }

            override fun close(status: CloseStatus) {
                closedWith = status
            }
        }
        closedWith = null
        connection = LiveConnection(id, null, session, DirectExecutor()) { world.time }
        connection.contacts = LiveContacts(friends, blocked)
        connection.features = features
        world.connections.add(connection)
        world.manager.connected(connection)
        return this
    }

    fun disconnect() = world.manager.disconnected(connection)

    /** The error code, null when the frame was accepted. */
    fun send(json: String): String? {
        val before = received.size
        return try {
            world.manager.handle(connection, ClientFrameParser.parse(Json.mapper.readTree(json)), ref = "r1")
            received.drop(before).find { it.type == "error" }?.get("code")?.stringValue()
        } catch (e: LiveRefusal) {
            e.code.name
        }
    }

    fun game(payload: String): String? = send("""{"type":"game","payload":$payload}""")

    fun all(type: String): List<JsonNode> = received.filter { it.type == type }

    fun last(type: String): JsonNode = all(type).last()

    fun chat(text: String): String? = send("""{"type":"chat","text":"$text"}""")

    /** Text and `outOnly` of every chat message that arrived. */
    val chats: List<Pair<String, Boolean>> get() = all("chat").map { it.get("text").stringValue() to it.get("outOnly").booleanValue() }

    fun games(t: String): List<JsonNode> = all("game").map { it.get("payload") }.filter { it.get("t").stringValue() == t }

    /** Drops the game frames that arrived so far, for matches too long to keep them all. */
    fun forgetGames() {
        received.removeIf { it.type == "game" }
    }

    val lobby: JsonNode get() = last("lobby")
    val phase: String get() = lobby.get("phase").stringValue()

    /** What the newest lobby list says about its first lobby. */
    val joinAs: String get() = last("lobbies").get("items").get(0).get("joinAs").stringValue()

    private val JsonNode.type: String get() = get("type").stringValue()
}

/** The lobby layer with a hand-moved clock and without threads. */
internal class LiveWorld(vararg definitions: LiveGameDefinition) {
    @Volatile var time = 1_800_000_000_000L
    val connections = LiveConnections()
    val results = mockk<LiveResults>(relaxed = true)
    val inviteNotifier = mockk<LiveInviteNotifier>(relaxed = true)
    private val ticks = CopyOnWriteArrayList<() -> Unit>()

    /** No mock: mockk would never let go of it, and it holds the whole world of a test. */
    val scheduler = object : LiveGameScheduler() {
        override val background = DirectExecutor()

        override fun every(millis: Long, action: () -> Unit): ScheduledFuture<*> {
            ticks += action
            return TestTimer { ticks.remove(action) }
        }
    }
    val manager = LobbyManager(definitions.toList(), connections, results, scheduler, inviteNotifier).also { it.now = { time } }

    val runningTimers: Int get() = ticks.size

    fun player(name: String, friends: Set<ObjectId> = emptySet(), features: Set<String> = emptySet()) =
        LivePlayer(name, this).also { it.features = features }.connect(friends)

    /** Moves the clock in steps of 100 ms, with a lobby sweep and a game tick each. */
    fun pass(millis: Long) {
        repeat((millis / 100).toInt()) {
            time += 100
            manager.sweep()
            ticks.toList().forEach { it() }
        }
    }

    /** A public lobby of the first player with everybody in it and ready. */
    fun lobby(gameId: String, vararg players: LivePlayer): String {
        players.first().send("""{"type":"createLobby","gameId":"$gameId","visibility":"PUBLIC"}""")
        val lobbyId = players.first().lobby.get("lobbyId").stringValue()
        players.drop(1).forEach { it.send("""{"type":"joinLobby","lobbyId":"$lobbyId"}""") }
        return lobbyId
    }

    fun start(vararg players: LivePlayer) {
        players.forEach { it.send("""{"type":"setReady","ready":true}""") }
        players.first().send("""{"type":"start"}""")
        pass(3_000)
    }
}
