package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.LiveConnection
import com.lerchenflo.schneaggchatv3server.games.live.LiveConnections
import com.lerchenflo.schneaggchatv3server.games.live.LiveContacts
import com.lerchenflo.schneaggchatv3server.games.live.LiveFriends
import com.lerchenflo.schneaggchatv3server.games.live.LiveGameShutdown
import com.lerchenflo.schneaggchatv3server.games.live.LiveGameSocketHandler
import com.lerchenflo.schneaggchatv3server.games.live.LiveLimits
import com.lerchenflo.schneaggchatv3server.games.live.LiveSessions
import com.lerchenflo.schneaggchatv3server.games.live.schneaggguess.GuessPhotos
import com.lerchenflo.schneaggchatv3server.games.live.schneaggguess.SchneaggguessLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.SchneaggguessService
import com.lerchenflo.schneaggchatv3server.repository.RefreshTokenRepository
import com.lerchenflo.schneaggchatv3server.repository.UserRepository
import com.lerchenflo.schneaggchatv3server.user.friends.FriendsLookupService
import com.lerchenflo.schneaggchatv3server.user.friends.friendshipmodel.Friendship
import com.lerchenflo.schneaggchatv3server.user.friends.friendshipmodel.FriendshipStatus
import com.lerchenflo.schneaggchatv3server.util.Json
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.bson.types.ObjectId
import org.junit.jupiter.api.Test
import org.springframework.dao.DataAccessResourceFailureException
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.web.socket.BinaryMessage
import org.springframework.web.socket.CloseStatus
import org.springframework.web.socket.PongMessage
import org.springframework.web.socket.TextMessage
import org.springframework.web.socket.WebSocketSession
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Connection rules that depend on time or on a full server (docs/LIVE_GAMES_SERVER_PLAN.md, section 3), with the real limits. */
class LiveSocketHandlerTest {

    private val service = mockk<SchneaggguessService> { every { listedRegions() } returns listOf(schneaggguessTestRegions.find("AT-8")!!) }
    private val photos = mockk<GuessPhotos> { every { pick(any(), any(), any()) } returns null }
    private val world = LiveWorld(SchneaggguessLiveDefinition(service, schneaggguessTestRegions, photos, testRoundSeconds = 0))
    private val refreshTokens = mockk<RefreshTokenRepository>()
    private val users = mockk<UserRepository>()
    private var contactsNow = LiveContacts()
    private val handler = LiveGameSocketHandler(world.connections, mockk<LiveFriends> { every { of(any()) } answers { contactsNow } }, LiveSessions(refreshTokens, users), world.manager, world.scheduler)
        .also { it.now = { world.time } }

    /** A socket as the container hands it over; closing it reports back like the container does. */
    private inner class Socket(val userId: ObjectId? = ObjectId.get(), hello: Boolean = true, sessionId: ObjectId? = ObjectId.get()) {
        val sent = mutableListOf<String>()
        var closedWith: CloseStatus? = null
        val session = mockk<WebSocketSession>(relaxed = true) {
            every { principal } returns userId?.let { id ->
                UsernamePasswordAuthenticationToken(id.toHexString(), null, emptyList()).apply { details = sessionId?.toHexString() }
            }
            every { attributes } returns HashMap()
            every { sendMessage(any()) } answers { (firstArg<Any>() as? TextMessage)?.let { sent += it.payload } }
            every { close(any()) } answers {
                if (closedWith == null) {
                    closedWith = firstArg()
                    handler.afterConnectionClosed(self as WebSocketSession, firstArg())
                }
            }
        }

        init {
            handler.afterConnectionEstablished(session)
            if (hello) send("""{"type":"hello","protocol":1}""")
        }

        fun send(text: String) = handler.handleMessage(session, TextMessage(text))
        fun pong() = handler.handleMessage(session, PongMessage())
    }

    private fun pass(millis: Long, vararg answering: Socket) {
        repeat((millis / 1_000).toInt()) {
            world.time += 1_000
            answering.forEach { it.pong() }
            handler.closeOverdue()
        }
    }

    @Test
    fun `a socket without a user is closed`() {
        assertEquals(CloseStatus.POLICY_VIOLATION.code, Socket(userId = null).closedWith?.code)
    }

    @Test
    fun `a binary frame closes with 1003`() {
        val socket = Socket()
        handler.handleMessage(socket.session, BinaryMessage(byteArrayOf(0, 1)))
        assertEquals(CloseStatus.NOT_ACCEPTABLE, socket.closedWith)
        assertTrue(world.connections.online().isEmpty())
    }

    @Test
    fun `no hello within 10 seconds closes with 4002`() {
        val silent = Socket(hello = false)
        pass(10_000)
        assertNull(silent.closedWith)
        pass(1_000)
        assertEquals(LiveConnections.NO_HELLO, silent.closedWith)
        assertEquals(0, world.connections.waiting().size)
    }

    @Test
    fun `without a pong for 40 seconds the connection counts as dead`() {
        val dead = Socket()
        val alive = Socket()
        pass(40_000, alive)
        assertNull(dead.closedWith)
        pass(1_000, alive)
        assertEquals(CloseStatus.SESSION_NOT_RELIABLE, dead.closedWith)
        assertNull(alive.closedWith)
        assertEquals(1, world.connections.online().size)
    }

    @Test
    fun `after an hour the token is checked again, but never during a match`() {
        val idle = Socket()
        val player = Socket()
        player.send("""{"type":"createLobby","gameId":"SCHNEAGGGUESS_LIVE","visibility":"PUBLIC"}""")
        pass(LiveLimits.MAX_CONNECTION_AGE_MS - 1_000, idle, player)
        player.send("""{"type":"setReady","ready":true}""")
        player.send("""{"type":"start"}""")
        assertTrue("STARTING" in player.sent.last { "\"lobby\"" in it })
        pass(2_000, idle, player)
        assertEquals(LiveConnections.LOG_IN_AGAIN, idle.closedWith)
        assertNull(player.closedWith)

        player.send("""{"type":"cancelStart"}""")
        pass(1_000, player)
        assertEquals(LiveConnections.LOG_IN_AGAIN, player.closedWith)
    }

    @Test
    fun `a friendship that ended while connected gives no rights any more`() {
        val hostId = ObjectId.get()
        val guestId = ObjectId.get()
        contactsNow = LiveContacts(friends = setOf(hostId, guestId))
        val host = Socket(hostId)
        val guest = Socket(guestId)
        host.send("""{"type":"createLobby","gameId":"SCHNEAGGGUESS_LIVE","visibility":"FRIENDS"}""")
        val lobbyId = Regex("\"lobbyId\":\"(\\w+)\"").find(host.sent.last { "\"type\":\"lobby\"" in it })!!.groupValues[1]

        contactsNow = LiveContacts()
        guest.send("""{"type":"joinLobby","lobbyId":"$lobbyId"}""")
        assertTrue("NOT_ALLOWED" in guest.sent.last())
        host.send("""{"type":"invite","userId":"${guestId.toHexString()}"}""")
        assertTrue("NOT_FRIENDS" in host.sent.last())
    }

    @Test
    fun `friends and blocks are found in both directions`() {
        val (low, middle, high) = List(3) { ObjectId.get() }.sorted()
        val lookup = mockk<FriendsLookupService> {
            every { getFriendships(middle) } returns listOf(
                Friendship(userId1 = low, userId2 = middle, requesterId = low, status = FriendshipStatus.BLOCKED),
                Friendship(userId1 = middle, userId2 = high, requesterId = middle, status = FriendshipStatus.BLOCKED),
                Friendship(userId1 = middle, userId2 = ObjectId.get(), requesterId = middle, status = FriendshipStatus.PENDING),
            )
        }
        assertEquals(LiveContacts(blocked = setOf(low, high)), LiveFriends(lookup).of(middle))
    }

    @Test
    fun `a block hides the lobby from the list within a minute`() {
        val host = Socket()
        host.send("""{"type":"createLobby","gameId":"SCHNEAGGGUESS_LIVE","visibility":"PUBLIC"}""")
        val guest = Socket()
        assertTrue("\"lobbyId\"" in guest.sent.last { "\"type\":\"lobbies\"" in it })

        contactsNow = LiveContacts(blocked = setOf(host.userId!!))
        handler.refreshContacts()
        assertTrue("\"items\":[]" in guest.sent.last())
    }

    @Test
    fun `an ended session closes the socket, also during a match, and a database error closes nobody`() {
        val session = ObjectId.get()
        val ended = Socket(sessionId = session)
        val endedBeforeHello = Socket(hello = false)
        val deletedUser = Socket(sessionId = null)
        val keptId = ObjectId.get()
        val keptSession = ObjectId.get()
        val kept = Socket(sessionId = keptSession)
        val keptWithoutSession = Socket(keptId, sessionId = null)
        ended.send("""{"type":"createLobby","gameId":"SCHNEAGGGUESS_LIVE","visibility":"PUBLIC"}""")
        ended.send("""{"type":"setReady","ready":true}""")
        ended.send("""{"type":"start"}""")

        every { refreshTokens.findAllById(any()) } throws DataAccessResourceFailureException("down")
        handler.closeEndedSessions()
        assertEquals(4, world.connections.online().size)

        every { refreshTokens.findAllById(any()) } answers { listOf(mockk { every { id } returns keptSession }) }
        every { users.findAllById(any()) } answers { listOf(mockk { every { id } returns keptId }) }
        handler.closeEndedSessions()
        listOf(ended, endedBeforeHello, deletedUser).forEach { assertEquals(LiveConnections.LOG_IN_AGAIN, it.closedWith) }
        listOf(kept, keptWithoutSession).forEach { assertNull(it.closedWith) }
        assertEquals(2, world.connections.online().size)
        verify(exactly = 2) { refreshTokens.findAllById(any()) }
        verify(exactly = 1) { users.findAllById(any()) }
    }

    @Test
    fun `when the server stops everybody is told, and nobody gets in any more`() {
        val (player, silent) = Socket() to Socket(hello = false)
        LiveGameShutdown(world.connections).apply { start() }.stop()
        assertEquals(listOf(1012, 1012), listOf(player, silent).map { it.closedWith?.code })
        assertEquals(1012, Socket().closedWith?.code)
        assertTrue(world.connections.online().isEmpty() && world.connections.waiting().isEmpty())
    }

    @Test
    fun `after a flood somebody comes back to the own lobby with a fresh limit`() {
        val userId = ObjectId.get()
        val first = Socket(userId)
        first.send("""{"type":"createLobby","gameId":"SCHNEAGGGUESS_LIVE","visibility":"PUBLIC"}""")
        while (first.closedWith == null) {
            first.send("""{"type":"setReady","ready":true}""")
            world.time += 5
        }
        assertEquals(LiveConnections.TOO_MANY_FRAMES, first.closedWith)
        val again = Socket(userId)
        assertTrue(again.sent.any { "\"lobby\"" in it })
        repeat(10) { again.send("""{"type":"setReady","ready":${it % 2 == 0}}""") }
        assertTrue(again.sent.none { "RATE_LIMITED" in it })
        assertNull(again.closedWith)
    }

    @Test
    fun `connection 501 is refused, a connected user may still reconnect`() {
        val first = ObjectId.get()
        Socket(first)
        repeat(LiveLimits.MAX_CONNECTIONS - 1) { Socket() }
        val refused = Socket()
        assertTrue("SERVER_FULL" in refused.sent.single())
        assertEquals(CloseStatus.SERVICE_OVERLOAD, refused.closedWith)
        assertEquals(LiveLimits.MAX_CONNECTIONS, world.connections.online().size)

        val again = Socket(first)
        assertNull(again.closedWith)
        assertTrue("welcome" in again.sent.first())
        assertEquals(LiveLimits.MAX_CONNECTIONS, world.connections.online().size)
    }

    @Test
    fun `a client that does not read is cut off`() {
        val session = mockk<WebSocketSession>(relaxed = true)
        val held = ArrayDeque<Runnable>()
        val connection = LiveConnection(ObjectId.get(), null, session, { held += it }) { world.time }
        repeat(LiveLimits.MAX_WAITING_CHARS / 1_000) { connection.sendText("x".repeat(1_000)) }
        assertEquals(1, held.size, "one writer")
        connection.sendText("x".repeat(1_000))
        held.toList().forEach { it.run() }
        verify(exactly = 0) { session.sendMessage(any()) }
        verify(exactly = 1) { session.close(CloseStatus.SESSION_NOT_RELIABLE) }
    }

    @Test
    fun `only the newest of several waiting lobby states is sent, the order stays`() {
        val sent = mutableListOf<String>()
        val session = mockk<WebSocketSession>(relaxed = true) {
            every { sendMessage(any()) } answers { sent += (firstArg<Any>() as TextMessage).payload }
        }
        val held = ArrayDeque<Runnable>()
        val connection = LiveConnection(ObjectId.get(), null, session, { held += it }) { world.time }
        val state = "x".repeat(10_000)
        repeat(50) { connection.sendLobbyState("$it$state") }
        connection.sendText("game")
        repeat(50) { connection.sendLobbyState("again$it$state") }
        held.toList().forEach { it.run() }
        assertEquals(listOf("49$state", "game", "again49$state"), sent)
    }

    @Test
    fun `an app may ask for the clock of the server`() {
        val socket = Socket()
        val welcome = socket.sent.map(Json.mapper::readTree).first { it.get("type").stringValue() == "welcome" }
        assertTrue("time" in welcome.get("features").toList().map { it.stringValue() })

        world.time += 1_234
        socket.send("""{"type":"time","id":5}""")
        val answer = Json.mapper.readTree(socket.sent.last())
        assertEquals(listOf("time", "5", "${world.time}"), listOf("type", "id", "serverTime").map { answer.get(it).asString() })
    }
}
