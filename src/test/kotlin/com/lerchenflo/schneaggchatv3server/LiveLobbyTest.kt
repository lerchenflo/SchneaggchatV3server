package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.FrameRateLimit
import com.lerchenflo.schneaggchatv3server.games.live.LiveConnection
import com.lerchenflo.schneaggchatv3server.games.live.LiveConnections
import com.lerchenflo.schneaggchatv3server.games.live.LiveContacts
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGame
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameContext
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameDefinition
import com.lerchenflo.schneaggchatv3server.games.model.ServerScore
import com.lerchenflo.schneaggchatv3server.games.live.engine.LobbyPlayer
import com.lerchenflo.schneaggchatv3server.games.live.engine.RunningMatch
import com.lerchenflo.schneaggchatv3server.games.live.engine.SettingSpec
import com.lerchenflo.schneaggchatv3server.games.live.lobby.LiveOverview
import com.lerchenflo.schneaggchatv3server.games.live.protocol.ClientFrame
import com.lerchenflo.schneaggchatv3server.games.live.protocol.ClientFrameParser
import com.lerchenflo.schneaggchatv3server.games.live.protocol.LiveRefusal
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.SchneaggIoLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.model.Game
import com.lerchenflo.schneaggchatv3server.util.AppLogger
import com.lerchenflo.schneaggchatv3server.util.Json
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import org.bson.types.ObjectId
import org.junit.jupiter.api.Test
import org.springframework.web.socket.WebSocketSession
import tools.jackson.databind.JsonNode
import kotlin.concurrent.thread
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Lobbies, invites and the match frame around a game (docs/LIVE_GAMES_SERVER_PLAN.md, sections 3 to 6). */
class LiveLobbyTest {

    /** Two seats, two teams; the input decides what happens. */
    private class TestGame(
        override val gameId: String = "TEST",
        override val maxPlayers: Int = 2,
        override val minPlayers: Int = 1,
    ) : LiveGameDefinition {
        override val supportsTeams = true
        val events = mutableListOf<String>()
        var tickTakes = 0L

        override fun settings() = listOf(
            SettingSpec.choice("mode", listOf("A", "B"), "A", resetsReady = true),
            SettingSpec.bool("rush", false, resetsReady = false),
        )
        override fun teamCount(settings: Map<String, Any>) = 2
        override fun playersPickTeams(settings: Map<String, Any>) = settings["mode"] == "A"

        override fun create(context: LiveGameContext, players: List<LobbyPlayer>, settings: Map<String, Any>, seed: Long) = object : LiveGame {
            override val tickMillis = 100L
            override fun onInput(userId: ObjectId, payload: JsonNode) {
                when (payload.get("t").stringValue()) {
                    "finish" -> context.finish(mapOf("won" to userId.toHexString()), listOf(userId.toHexString()), listOf(ServerScore(userId, Game.SCHNEAGG_IO, 1, 0)))
                    "crash" -> error("bug")
                    "shout" -> context.broadcast(mapOf("t" to "shout"))
                    else -> context.sendError(userId, "NO_SUCH_MOVE", "?")
                }
            }
            override fun tick(nowMillis: Long) = Thread.sleep(tickTakes)
            override fun onDisconnect(userId: ObjectId) { events += "gone $userId" }
            override fun onArrive(userId: ObjectId) {
                events += "here $userId"
                context.send(userId, mapOf("t" to "snapshot"))
            }
        }
    }

    private val game = TestGame()
    private val world = LiveWorld(game, TestGame("BIG", maxPlayers = 8))
    private val anna = world.player("anna")
    private val ben = world.player("ben")
    private val cleo = world.player("cleo")

    private fun LivePlayer.join(lobbyId: String, asSpectator: Boolean = false) = send("""{"type":"joinLobby","lobbyId":"$lobbyId","asSpectator":$asSpectator}""")
    private fun LivePlayer.ready(ready: Boolean = true) = send("""{"type":"setReady","ready":$ready}""")
    private fun LivePlayer.member(of: LivePlayer): JsonNode? = lobby.get("members").find { it.get("userId").stringValue() == of.hex }
    private fun LivePlayer.role(of: LivePlayer) = member(of)?.get("role")?.stringValue()
    private fun LivePlayer.isReady(of: LivePlayer) = member(of)?.get("ready")?.booleanValue()
    private val LivePlayer.host get() = lobby.get("hostId").stringValue()

    // ── Connection ──

    @Test
    fun `hello answers with catalog, online list and lobbies`() {
        val welcome = anna.last("welcome")
        assertEquals(anna.hex, welcome.get("userId").stringValue())
        assertTrue(welcome.get("lobbyId").isNull)
        assertEquals(listOf("TEST", "BIG"), welcome.get("games").toList().map { it.get("gameId").stringValue() })
        assertEquals(1, anna.all("online").size)
        assertEquals(1, anna.all("lobbies").size)
    }

    @Test
    fun `a connection that never said hello is not told that there is another device`() {
        val id = ObjectId()
        val sessions = List(2) { mockk<WebSocketSession>(relaxed = true) { every { isOpen } returns true } }
        sessions.forEach { world.connections.add(LiveConnection(id, null, it, DirectExecutor()) { world.time }) }
        verify(exactly = 1) { sessions[0].close(LiveConnections.REPLACED_BEFORE_HELLO) }
        verify(exactly = 0) { sessions[1].close(any()) }
    }

    @Test
    fun `a second connection replaces the first and keeps the lobby`() {
        val lobbyId = world.lobby("TEST", anna, ben)
        val old = anna.connection
        val second = LivePlayer("anna2", world, anna.id).connect()
        assertEquals(LiveConnections.REPLACED, anna.closedWith)
        assertEquals(lobbyId, second.last("welcome").get("lobbyId").stringValue())
        world.manager.disconnected(old)
        assertEquals(true, second.member(second)?.get("connected")?.booleanValue())
    }

    @Test
    fun `online shows friends only, and the number of everybody`() {
        val dora = world.player("dora", friends = setOf(anna.id, ObjectId.get()))
        assertEquals(listOf(anna.hex), dora.last("online").get("friendIds").toList().map { it.stringValue() })
        world.pass(2_000)
        assertEquals(4, anna.last("online").get("total").intValue())
        assertEquals(0, anna.last("online").get("friendIds").size())
    }

    // ── Who may see and join ──

    @Test
    fun `visibility decides who sees and joins a lobby`() {
        val friend = world.player("friend", friends = setOf(anna.id))
        val lobbyId = world.lobby("BIG", anna)
        fun LivePlayer.sees(): Boolean { world.pass(600); return last("lobbies").get("items").size() == 1 }

        assertTrue(ben.sees())
        anna.send("""{"type":"setVisibility","visibility":"FRIENDS"}""")
        assertTrue(!ben.sees() && friend.sees())
        assertEquals("NOT_ALLOWED", ben.join(lobbyId))
        anna.send("""{"type":"setVisibility","visibility":"PRIVATE"}""")
        assertTrue(!friend.sees() && anna.sees())
        assertEquals("NOT_ALLOWED", friend.join(lobbyId))
        assertEquals("LOBBY_NOT_FOUND", friend.join(ObjectId.get().toHexString()))
    }

    @Test
    fun `a blocked person neither sees nor joins the lobby, whoever blocked whom`() {
        val dora = LivePlayer("dora", world).connect(blocked = setOf(anna.id))
        val lobbyId = world.lobby("BIG", anna)
        world.pass(600)

        assertTrue(dora.all("lobbies").all { it.get("items").isEmpty })
        assertEquals("LOBBY_NOT_FOUND", dora.join(lobbyId))
        assertEquals("LOBBY_NOT_FOUND", dora.join(lobbyId, asSpectator = true))
    }

    @Test
    fun `a block changes nothing for who is inside, and nothing in the lobby of somebody else`() {
        val lobbyId = world.lobby("BIG", anna, ben)
        ben.connection.contacts = LiveContacts(blocked = setOf(anna.id, cleo.id))
        assertNull(cleo.join(lobbyId))
        assertNull(ben.send("""{"type":"setReady","ready":true}"""))
        assertEquals(3, anna.last("lobby").get("members").size())

        ben.send("""{"type":"leaveLobby"}""")
        assertEquals("LOBBY_NOT_FOUND", ben.join(lobbyId))
    }

    @Test
    fun `without a free seat you watch, and move up only if you did not choose to watch`() {
        val dora = world.player("dora")
        val lobbyId = world.lobby("TEST", anna, ben, cleo)
        dora.join(lobbyId, asSpectator = true)
        assertEquals("SPECTATOR", anna.role(cleo))
        assertEquals("NO_FREE_SEAT", cleo.send("""{"type":"setRole","role":"PLAYER"}"""))

        world.start(anna, ben)
        anna.game("""{"t":"finish"}""")
        ben.send("""{"type":"leaveLobby"}""")
        anna.send("""{"type":"toLobby"}""")
        assertEquals("PLAYER", anna.role(cleo))
        assertEquals("SPECTATOR", anna.role(dora))
    }

    @Test
    fun `joining another lobby leaves the old one`() {
        val first = world.lobby("BIG", anna, ben)
        world.lobby("BIG", cleo)
        ben.join(cleo.lobby.get("lobbyId").stringValue())
        assertEquals("REPLACED", ben.last("lobbyLeft").get("reason").stringValue())
        assertNull(anna.member(ben))
        assertEquals("ALREADY_MEMBER", anna.join(first))
    }

    @Test
    fun `a refused join keeps the old lobby`() {
        val hidden = world.lobby("BIG", anna)
        anna.send("""{"type":"setVisibility","visibility":"PRIVATE"}""")
        world.lobby("BIG", ben)
        assertEquals("NOT_ALLOWED", ben.join(hidden))
        assertEquals(0, ben.all("lobbyLeft").size)
    }

    @Test
    fun `during a match the host kicks nobody alone`() {
        val lobbyId = world.lobby("TEST", anna, ben, cleo)
        fun kick(who: LivePlayer) = anna.send("""{"type":"kick","userId":"${who.hex}"}""")
        world.start(anna, ben)
        assertEquals("RUNNING", anna.phase)
        assertEquals("WRONG_PHASE", kick(ben))
        assertEquals("PLAYER", anna.role(ben))
        assertEquals("WRONG_PHASE", kick(cleo))
        anna.game("""{"t":"finish"}""")
        assertNull(kick(ben), "after the match")
        assertNull(kick(cleo))
        assertEquals("KICKED", cleo.join(lobbyId))
    }

    @Test
    fun `a kicked user never comes back`() {
        val lobbyId = world.lobby("BIG", anna, ben)
        assertEquals("NOT_HOST", ben.send("""{"type":"kick","userId":"${anna.hex}"}"""))
        assertEquals("NOT_MEMBER", anna.send("""{"type":"kick","userId":"${cleo.hex}"}"""))
        assertEquals("NOT_ALLOWED", anna.send("""{"type":"kick","userId":"${anna.hex}"}"""))
        assertNull(anna.send("""{"type":"kick","userId":"${ben.hex}"}"""))
        assertEquals("KICKED", ben.last("lobbyLeft").get("reason").stringValue())
        assertEquals("KICKED", ben.join(lobbyId))
        world.pass(600)
        assertEquals(0, ben.last("lobbies").get("items").size())
    }

    // ── Vote to kick ──

    private fun LivePlayer.voteKick(target: LivePlayer, vote: Boolean = true) = send("""{"type":"voteKick","userId":"${target.hex}","vote":$vote}""")
    private val LivePlayer.kickVotes: List<JsonNode> get() = lobby.get("kickVotes").toList()
    private val LivePlayer.voters: List<String> get() = kickVotes.single().get("voters").toList().map { it.stringValue() }
    private val LivePlayer.needed: Int get() = kickVotes.single().get("needed").intValue()
    private val LivePlayer.endedVotes: List<String> get() = all("kickVoteEnded").map { it.get("result").stringValue() }

    @Test
    fun `two thirds of the others kick, also the host`() {
        val (dora, emil) = listOf("dora", "emil").map { world.player(it) }
        val lobbyId = world.lobby("BIG", anna, ben, cleo, dora, emil)
        assertNull(ben.voteKick(anna))
        val vote = emil.kickVotes.single()
        assertEquals(anna.hex, vote.get("userId").stringValue())
        assertEquals(ben.hex, vote.get("startedBy").stringValue())
        assertEquals(world.time + 60_000, vote.get("expiresAt").longValue())
        assertEquals(3, emil.needed)
        assertNull(ben.voteKick(anna))
        assertNull(cleo.voteKick(anna))
        assertEquals(listOf(ben.hex, cleo.hex), emil.voters, "one vote per person")

        assertNull(dora.voteKick(anna))
        assertEquals("KICKED", anna.last("lobbyLeft").get("reason").stringValue())
        assertEquals("KICKED", anna.join(lobbyId))
        assertEquals(ben.hex, emil.host)
        assertEquals(listOf("KICKED"), emil.endedVotes)
        assertEquals(0, emil.kickVotes.size)
    }

    @Test
    fun `who can't vote, and against whom`() {
        val dora = world.player("dora")
        val lobbyId = world.lobby("BIG", anna, ben)
        assertEquals("TOO_FEW_PLAYERS", anna.voteKick(ben))
        cleo.join(lobbyId, asSpectator = true)
        assertEquals("TOO_FEW_PLAYERS", anna.voteKick(ben), "watchers don't count")
        assertEquals("NOT_ALLOWED", cleo.voteKick(ben))
        assertEquals("NOT_ALLOWED", anna.voteKick(anna))
        assertEquals("NOT_MEMBER", anna.voteKick(dora))
        assertEquals("NOT_MEMBER", dora.voteKick(anna))

        assertNull(anna.voteKick(cleo))
        assertNull(ben.voteKick(cleo))
        assertEquals("KICKED", cleo.last("lobbyLeft").get("reason").stringValue(), "a watcher")
    }

    @Test
    fun `a vote can be taken back and runs out after a minute`() {
        val dora = world.player("dora")
        world.lobby("BIG", anna, ben, cleo, dora)
        ben.voteKick(anna)
        cleo.voteKick(anna, vote = false)
        cleo.voteKick(dora)
        assertNull(ben.voteKick(anna, vote = false))
        assertEquals(listOf("WITHDRAWN"), dora.endedVotes)
        assertEquals(dora.hex, dora.kickVotes.single().get("userId").stringValue())

        world.pass(59_000)
        assertEquals(1, dora.kickVotes.size)
        world.pass(1_000)
        assertEquals(0, dora.kickVotes.size)
        assertEquals(listOf("WITHDRAWN", "EXPIRED"), dora.endedVotes)
        assertNull(cleo.voteKick(dora), "a new one can start at once")
    }

    @Test
    fun `whoever is away doesn't count, and leaving ends the vote`() {
        val (dora, emil) = listOf("dora", "emil").map { world.player(it) }
        world.lobby("BIG", anna, ben, cleo, dora, emil)
        ben.voteKick(anna)
        ben.disconnect()
        assertEquals(emptyList(), emil.voters)
        assertEquals(2, emil.needed)
        ben.connect()
        assertEquals(listOf(ben.hex), ben.voters, "still there after a reconnect")
        anna.send("""{"type":"leaveLobby"}""")
        assertEquals(listOf("LEFT"), emil.endedVotes)
    }

    @Test
    fun `fewer votes are enough after somebody lost the connection`() {
        val (dora, emil) = listOf("dora", "emil").map { world.player(it) }
        world.lobby("BIG", anna, ben, cleo, dora, emil)
        listOf(ben, cleo).forEach { it.voteKick(anna) }
        assertEquals(2, emil.voters.size)
        emil.disconnect()
        world.pass(100)
        assertEquals("KICKED", anna.last("lobbyLeft").get("reason").stringValue())
    }

    @Test
    fun `voted out during a match is like leaving, and votes don't outlive a match`() {
        val dora = world.player("dora")
        val lobbyId = world.lobby("BIG", anna, ben, cleo, dora)
        ben.voteKick(dora)
        world.start(anna, ben, cleo, dora)
        assertEquals("RUNNING", ben.phase)
        assertEquals(listOf("CLEARED"), ben.endedVotes)

        listOf(ben, cleo).forEach { assertNull(it.voteKick(anna)) }
        assertEquals("KICKED", anna.last("lobbyLeft").get("reason").stringValue())
        assertEquals("KICKED", anna.join(lobbyId))
        assertEquals("RUNNING", ben.phase)

        ben.voteKick(dora)
        cleo.game("""{"t":"finish"}""")
        assertEquals(listOf("CLEARED", "KICKED", "CLEARED"), ben.endedVotes)
        assertEquals(0, ben.kickVotes.size)
    }

    // ── Host ──

    @Test
    fun `only the host changes the lobby`() {
        world.lobby("BIG", anna, ben)
        listOf(
            """{"type":"setVisibility","visibility":"PRIVATE"}""", """{"type":"setGame","gameId":"TEST"}""",
            """{"type":"setSettings","settings":{"mode":"B"}}""", """{"type":"shuffleTeams"}""",
            """{"type":"assignTeam","userId":"${anna.hex}","team":1}""", """{"type":"start"}""",
        ).forEach { assertEquals("NOT_HOST", ben.send(it), it) }
        listOf("start", "cancelStart", "toLobby", "rematch", "leaveLobby", "shuffleTeams").forEach { assertEquals("NOT_MEMBER", cleo.send("""{"type":"$it"}"""), it) }
    }

    @Test
    fun `the longest connected member becomes host, and the last one closes the lobby`() {
        world.lobby("BIG", anna, ben, cleo)
        ben.disconnect()
        anna.send("""{"type":"leaveLobby"}""")
        assertEquals(cleo.hex, cleo.host)
        cleo.send("""{"type":"leaveLobby"}""")
        world.pass(31_000)
        assertEquals(0, cleo.last("lobbies").get("items").size())
    }

    // ── Settings, ready, teams ──

    @Test
    fun `settings are checked, and only marked ones reset ready`() {
        world.lobby("BIG", anna, ben)
        ben.ready()
        assertNull(anna.send("""{"type":"setSettings","settings":{"rush":true}}"""))
        assertEquals(true, anna.isReady(ben))
        assertNull(anna.send("""{"type":"setSettings","settings":{"mode":"B"}}"""))
        assertEquals(false, anna.isReady(ben))
        listOf("""{"mode":"C"}""", """{"mode":true}""", """{"rush":"true"}""", """{"nope":true}""").forEach {
            assertEquals("BAD_SETTINGS", anna.send("""{"type":"setSettings","settings":$it}"""), it)
        }
        assertEquals("""{"mode":"B","rush":true}""", anna.lobby.get("settings").toString())
        assertNull(anna.send("""{"type":"setSettings","settings":{"mode":"C","rush":false}}"""), "an option that is gone, among others")
        assertEquals("""{"mode":"B","rush":false}""", anna.lobby.get("settings").toString())
        listOf("""{"mode":true,"rush":true}""", """{"nope":"A","rush":true}""").forEach {
            assertEquals("BAD_SETTINGS", anna.send("""{"type":"setSettings","settings":$it}"""), it)
        }
    }

    @Test
    fun `teams only where the game allows it, a move resets ready`() {
        world.lobby("BIG", anna, ben)
        ben.ready()
        assertNull(ben.send("""{"type":"setTeam","team":1}"""))
        assertEquals(false, anna.isReady(ben))
        assertEquals("BAD_MESSAGE", ben.send("""{"type":"setTeam","team":2}"""))
        anna.send("""{"type":"setSettings","settings":{"mode":"B"}}""")
        assertEquals("NOT_ALLOWED", ben.send("""{"type":"setTeam","team":0}"""))
        assertNull(anna.send("""{"type":"shuffleTeams"}"""))
        assertEquals(setOf(0, 1), anna.lobby.get("members").toList().map { it.get("team").intValue() }.toSet())
    }

    @Test
    fun `a chat message reaches everybody in the lobby and nobody else`() {
        world.lobby("TEST", anna, ben)
        assertNull(ben.send("""{"type":"chat","text":" Jass?\n"}"""))
        listOf(anna, ben).forEach { person ->
            val said = person.received.last { it.get("type").stringValue() == "chat" }
            assertEquals("Jass?", said.get("text").stringValue())
            assertEquals(ben.hex, said.get("userId").stringValue())
        }
        assertTrue(cleo.received.none { it.get("type").stringValue() == "chat" })
        assertEquals("BAD_MESSAGE", ben.send("""{"type":"chat","text":"  "}"""))
        assertEquals("BAD_MESSAGE", ben.send("""{"type":"chat","text":"${"x".repeat(201)}"}"""))
        assertEquals("NOT_MEMBER", cleo.send("""{"type":"chat","text":"hi"}"""))
    }

    @Test
    fun `a new game resets ready and suggestions, and leaves too many players without a seat`() {
        world.lobby("BIG", anna, ben, cleo)
        ben.ready()
        assertEquals("UNKNOWN_GAME", ben.send("""{"type":"suggestGame","gameId":"NOPE"}"""))
        assertNull(ben.send("""{"type":"suggestGame","gameId":"TEST"}"""))
        assertEquals("TEST", anna.lobby.get("suggestions").single().get("gameId").stringValue())
        assertNull(anna.send("""{"type":"setGame","gameId":"TEST"}"""))
        assertEquals(0, anna.lobby.get("suggestions").size())
        assertEquals(false, anna.isReady(ben))
        assertEquals("SPECTATOR", anna.role(cleo))
        anna.send("""{"type":"setGame","gameId":"BIG"}""")
        assertEquals("PLAYER", anna.role(cleo))
    }

    // ── Start ──

    @Test
    fun `the match starts after the countdown, once everybody is ready`() {
        world.lobby("TEST", anna, ben)
        anna.ready()
        assertEquals("NOT_ALL_READY", anna.send("""{"type":"start"}"""))
        ben.ready()
        assertNull(anna.send("""{"type":"start"}"""))
        assertEquals("STARTING", ben.phase)
        assertEquals("WRONG_PHASE", anna.send("""{"type":"setSettings","settings":{"rush":true}}"""))
        world.pass(2_900)
        assertEquals("STARTING", ben.phase)
        world.pass(100)
        assertEquals("RUNNING", ben.phase)
    }

    @Test
    fun `the countdown stops when a player is not ready, leaves or loses the connection, not for a spectator`() {
        val lobbyId = world.lobby("TEST", anna, ben, cleo)
        fun startAgain() { anna.ready(); ben.ready(); anna.send("""{"type":"start"}"""); assertEquals("STARTING", anna.phase) }
        startAgain()
        cleo.send("""{"type":"leaveLobby"}""")
        assertEquals("STARTING", anna.phase)
        ben.ready(false)
        assertEquals("LOBBY", anna.phase)
        startAgain()
        anna.send("""{"type":"cancelStart"}""")
        assertEquals("LOBBY", anna.phase)
        startAgain()
        ben.disconnect()
        assertEquals("LOBBY", anna.phase)
        assertEquals("NOT_ALL_READY", anna.send("""{"type":"start"}"""))
        ben.connect()
        startAgain()
        ben.send("""{"type":"leaveLobby"}""")
        assertEquals("LOBBY", anna.phase)
        assertNull(ben.join(lobbyId))
    }

    // ── Match ──

    @Test
    fun `results are shown, written, and the lobby opens again by itself`() {
        world.lobby("TEST", anna, ben)
        assertEquals("NOT_RUNNING", ben.game("""{"t":"shout"}"""))
        world.start(anna, ben)
        assertEquals("NO_SUCH_MOVE", ben.game("""{"t":"dance"}"""))
        assertEquals("r1", ben.last("error").get("ref").stringValue())
        assertNull(ben.game("""{"t":"finish"}"""))
        assertEquals("ENDED", anna.phase)
        assertEquals(ben.hex, anna.lobby.get("results").get("won").stringValue())
        verify(exactly = 1) { world.results.write(listOf(ServerScore(ben.id, Game.SCHNEAGG_IO, 1, 0))) }
        assertEquals(0, world.runningTimers)
        assertEquals("NOT_RUNNING", ben.game("""{"t":"finish"}"""))
        world.pass(60_000)
        assertEquals("LOBBY", anna.phase)
        assertEquals(false, anna.isReady(ben))
    }

    @Test
    fun `a bug in a game ends the match and keeps the lobby`() {
        world.lobby("TEST", anna, ben)
        world.start(anna, ben)
        ben.game("""{"t":"crash"}""")
        assertEquals("LOBBY", anna.phase)
        assertEquals("MATCH_ABORTED", anna.last("error").get("code").stringValue())
        assertEquals(0, world.runningTimers)
        verify(exactly = 0) { world.results.write(any()) }
    }

    /** Counts the calls and does not read the queue: Spring contexts that other tests left running empty it every second. */
    private fun assertSlowTickLogs(count: Int) = verify(exactly = count) { AppLogger.warn(any(), any(), "live_tick_slow", any()) }

    @Test
    fun `a slow tick is in the log, once a minute`() {
        world.lobby("TEST", anna, ben)
        world.start(anna, ben)
        mockkObject(AppLogger)
        try {
            world.pass(500)
            assertSlowTickLogs(0)
            game.tickTakes = RunningMatch.SLOW_TICK_MS + 5
            world.pass(500)
            assertSlowTickLogs(1)
            game.tickTakes = 0
            world.pass(RunningMatch.SLOW_TICK_LOG_PAUSE_MS)
            game.tickTakes = RunningMatch.SLOW_TICK_MS + 5
            world.pass(200)
            assertSlowTickLogs(2)
        } finally {
            unmockkObject(AppLogger)
        }
    }

    @Test
    fun `players get their seat back, and broadcasts only after the snapshot`() {
        val lobbyId = world.lobby("TEST", anna, ben)
        world.start(anna, ben)
        ben.disconnect()
        ben.received.clear()
        anna.game("""{"t":"shout"}""")
        ben.connect()
        anna.game("""{"t":"shout"}""")
        assertEquals(listOf("snapshot", "shout"), ben.all("game").map { it.get("payload").get("t").stringValue() })
        assertEquals(listOf("gone ${ben.id}", "here ${ben.id}"), game.events)

        ben.send("""{"type":"leaveLobby"}""")
        world.pass(600)
        assertEquals("PLAYER", ben.joinAs, "still in the running match")
        assertEquals("SPECTATOR", cleo.joinAs)
        cleo.join(lobbyId)
        ben.join(lobbyId)
        assertEquals("PLAYER", anna.role(ben))
        assertEquals("SPECTATOR", anna.role(cleo))
        assertEquals(1, cleo.games("snapshot").size)
    }

    @Test
    fun `a match without connected players ends after a minute, spectators stay`() {
        world.lobby("TEST", anna, ben, cleo)
        world.start(anna, ben)
        anna.disconnect()
        ben.disconnect()
        world.pass(59_000)
        assertEquals("RUNNING", cleo.phase)
        world.pass(1_500)
        assertEquals("LOBBY", cleo.phase)
        assertEquals(cleo.hex, cleo.host)
        assertEquals(1, cleo.lobby.get("members").size())
        assertEquals(0, world.runningTimers)
    }

    @Test
    fun `threads that join, leave and play at once never block each other`() {
        val lobbyId = world.lobby("BIG", anna)
        val players = (1..8).map { world.player("p$it") }
        val failures = java.util.concurrent.ConcurrentLinkedQueue<Throwable>()
        val threads = players.mapIndexed { index, player ->
            thread {
                runCatching {
                    repeat(400) { turn ->
                        when ((turn + index) % 6) {
                            0 -> player.join(lobbyId)
                            1, 2 -> player.ready()
                            3 -> player.game("""{"t":"shout"}""")
                            4 -> if (turn % 5 == 0) { player.disconnect(); player.connect() } else player.game("""{"t":"finish"}""")
                            else -> if (turn % 4 == 0) player.send("""{"type":"leaveLobby"}""")
                        }
                    }
                }.onFailure(failures::add)
            }
        }
        val timer = thread {
            repeat(1_500) {
                anna.ready()
                anna.send("""{"type":"start"}""")
                world.pass(100)
            }
        }
        (threads + timer).forEach { it.join(30_000); assertTrue(!it.isAlive, "blocked: ${it.stackTrace.take(8)}") }
        assertEquals(emptyList(), failures.toList())
    }

    @Test
    fun `the match stops when everybody left`() {
        world.lobby("TEST", anna, ben)
        world.start(anna, ben)
        listOf(anna, ben).forEach { it.send("""{"type":"leaveLobby"}""") }
        assertEquals(0, world.runningTimers)
    }

    // ── Invites ──

    @Test
    fun `invites open a private lobby for a friend`() {
        val dora = world.player("dora", friends = setOf(anna.id, ben.id))
        val eva = world.player("eva", friends = setOf(dora.id))
        world.lobby("BIG", dora)
        dora.send("""{"type":"setVisibility","visibility":"PRIVATE"}""")
        fun invite(who: String) = dora.send("""{"type":"invite","userId":"$who"}""")
        fun LivePlayer.answer(accept: Boolean) = send("""{"type":"answerInvite","lobbyId":"${dora.lobby.get("lobbyId").stringValue()}","accept":$accept}""")

        assertEquals("NOT_FRIENDS", invite(eva.hex))
        assertEquals("INVITE_EXPIRED", anna.answer(true))
        assertNull(invite(anna.hex))
        assertEquals("ALREADY_INVITED", invite(anna.hex))
        assertEquals(dora.hex, anna.last("invite").get("fromUserId").stringValue())
        anna.disconnect(); anna.connect()
        assertEquals(2, anna.all("invite").size, "an open invite comes again after a reconnect")
        assertNull(anna.answer(true))
        assertEquals(1, anna.all("inviteGone").size)
        assertEquals("ALREADY_MEMBER", invite(anna.hex))

        assertNull(invite(ben.hex))
        assertNull(ben.answer(false))
        assertEquals(true, dora.lobby.get("invites").single().get("declined").booleanValue())
        assertEquals("INVITE_EXPIRED", ben.answer(true))
        assertEquals("ALREADY_INVITED", invite(ben.hex))
        world.pass(60_000)
        assertEquals(0, dora.lobby.get("invites").size())
    }

    private val LivePlayer.seenInvites get() = lobby.get("invites").toList().map { it.get("userId").stringValue() }
    private fun LivePlayer.invite(who: LivePlayer) = send("""{"type":"invite","userId":"${who.hex}"}""")

    @Test
    fun `only friends, the sender and other invited people see who is invited`() {
        val host = world.player("host", friends = setOf(anna.id, ben.id))
        val friendOfAnna = world.player("friend", friends = setOf(anna.id))
        val stranger = cleo
        val lobbyId = world.lobby("BIG", host, friendOfAnna, stranger)

        assertNull(host.invite(anna))
        assertNull(host.invite(ben))
        assertEquals(listOf(anna.hex, ben.hex), host.seenInvites)
        assertEquals(listOf(anna.hex), friendOfAnna.seenInvites)
        assertEquals(emptyList(), stranger.seenInvites)
        assertTrue(anna.all("lobby").isEmpty() && ben.all("lobby").isEmpty(), "the lobby state is only for members")

        assertNull(anna.send("""{"type":"answerInvite","lobbyId":"$lobbyId","accept":true}"""))
        assertEquals(listOf(ben.hex), anna.seenInvites, "invited too, also after joining")
        assertEquals(emptyList(), friendOfAnna.seenInvites)

        assertNull(ben.send("""{"type":"answerInvite","lobbyId":"$lobbyId","accept":false}"""))
        assertEquals(listOf(ben.hex), anna.seenInvites)
        assertEquals(emptyList(), stranger.seenInvites, "no sign of a declined invite either")
    }

    @Test
    fun `invites during a match stay hidden from strangers`() {
        val host = world.player("host", friends = setOf(anna.id))
        world.lobby("TEST", host, ben)
        cleo.join(host.lobby.get("lobbyId").stringValue(), asSpectator = true)
        world.start(host, ben)
        assertEquals("RUNNING", host.phase)

        assertNull(host.invite(anna))
        assertEquals(listOf(anna.hex), host.seenInvites)
        listOf(ben, cleo).forEach { assertEquals(emptyList(), it.seenInvites, it.name) }
    }

    @Test
    fun `the sender still sees the own invite after the friendship ended, a new friend sees it too`() {
        val host = world.player("host", friends = setOf(anna.id))
        world.lobby("BIG", host, cleo)
        assertNull(host.invite(anna))

        host.connection.contacts = LiveContacts()
        world.manager.contactsChanged(host.connection)
        assertEquals(listOf(anna.hex), host.seenInvites)
        cleo.connection.contacts = LiveContacts(friends = setOf(anna.id))
        world.manager.contactsChanged(cleo.connection)
        assertEquals(listOf(anna.hex), cleo.seenInvites)
    }

    @Test
    fun `a friend outside the area gets a notification and finds the invite on arrival`() {
        val dora = world.player("dora", friends = setOf(anna.id, ben.id))
        anna.disconnect()
        val lobbyId = world.lobby("BIG", dora)
        dora.send("""{"type":"setVisibility","visibility":"PRIVATE"}""")
        val expiresAt = world.time + 600_000
        assertNull(dora.send("""{"type":"invite","userId":"${anna.hex}","message":"  come\n\nand\u202e play  "}"""))
        verify(exactly = 1) { world.inviteNotifier.notify(anna.id, dora.id, ObjectId(lobbyId), "BIG", "come and play", expiresAt) }

        world.pass(500_000)
        anna.connect()
        val invite = anna.last("invite")
        assertEquals(listOf("come and play", "BIG", lobbyId), listOf("message", "gameId", "lobbyId").map { invite.get(it).stringValue() })
        assertEquals(expiresAt, invite.get("expiresAt").longValue())
        assertNull(anna.send("""{"type":"answerInvite","lobbyId":"$lobbyId","accept":true}"""))

        assertNull(dora.send("""{"type":"invite","userId":"${ben.hex}","message":"${"x".repeat(100)}"}"""))
        assertEquals("x".repeat(100), ben.last("invite").get("message").stringValue())
        verify(exactly = 1) { world.inviteNotifier.notify(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `notifications are limited per friend and per hour, also across lobbies`() {
        val friends = List(21) { ObjectId.get() }
        val dora = world.player("dora", friends = friends.toSet())
        fun invite(who: ObjectId): String? {
            world.lobby("BIG", dora)
            return dora.send("""{"type":"invite","userId":"${who.toHexString()}"}""")
        }
        assertEquals("NOT_FRIENDS", invite(ObjectId.get()))
        assertNull(invite(friends[0]))
        assertEquals("ALREADY_INVITED", invite(friends[0]))
        world.pass(120_000)
        assertNull(invite(friends[0]))
        (1..18).forEach { assertNull(invite(friends[it]), "$it") }
        assertEquals("TOO_MANY_INVITES", invite(friends[19]))
        world.pass(3_600_000)
        assertNull(invite(friends[19]))
        verify(exactly = 21) { world.inviteNotifier.notify(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `new lobbies are no way to flood a friend with invites`() {
        val dora = world.player("dora", friends = setOf(anna.id))
        fun invite() = dora.send("""{"type":"invite","userId":"${anna.hex}"}""")
        world.lobby("BIG", dora)
        assertNull(invite())
        world.lobby("BIG", dora)
        assertEquals("ALREADY_INVITED", invite())
        world.pass(10_000)
        assertNull(invite())
        assertEquals(2, anna.all("invite").size)
    }

    // ── Look ──

    private fun LivePlayer.chooseLook(model: Int, paint: Int) = send("""{"type":"setLook","model":$model,"paint":$paint}""")
    private fun LivePlayer.look(of: LivePlayer): Pair<Int, Int>? = member(of)?.get("look")?.takeUnless { it.isNull }?.let { it.get("model").intValue() to it.get("paint").intValue() }

    @Test
    fun `everybody sees the look somebody chose, also who comes later or comes back`() {
        assertTrue("look" in anna.last("welcome").get("features").toList().map { it.stringValue() })
        val lobbyId = world.lobby("TEST", anna, ben)
        assertNull(anna.look(ben))
        ben.ready()
        assertNull(ben.chooseLook(3, 99))
        assertEquals(3 to 99, anna.look(ben))
        assertNull(anna.look(anna))
        assertEquals(true, anna.isReady(ben))
        assertEquals("BAD_MESSAGE", ben.chooseLook(100, 0))
        assertEquals("BAD_MESSAGE", ben.chooseLook(0, -1))
        assertEquals("NOT_MEMBER", cleo.chooseLook(1, 1))
        cleo.join(lobbyId, asSpectator = true)
        assertEquals(3 to 99, cleo.look(ben))
        assertNull(cleo.chooseLook(5, 6))
        assertEquals(5 to 6, ben.look(cleo))
        ben.disconnect()
        ben.connect()
        assertEquals(3 to 99, ben.look(ben))
        assertNull(ben.send("""{"type":"setLook"}"""))
        assertNull(anna.look(ben))
    }

    @Test
    fun `a look stays for the rematch and goes with the game or the member`() {
        val lobbyId = world.lobby("TEST", anna, ben)
        anna.chooseLook(1, 2)
        ben.chooseLook(3, 4)
        world.start(anna, ben)
        assertEquals("WRONG_PHASE", ben.chooseLook(5, 5))
        anna.game("""{"t":"finish"}""")
        assertNull(ben.chooseLook(6, 7))
        anna.rematch()
        ben.rematch()
        world.pass(3_200)
        assertEquals("RUNNING", anna.phase)
        assertEquals(listOf(1 to 2, 6 to 7), listOf(anna, ben).map { anna.look(it) })
        anna.game("""{"t":"finish"}""")
        anna.send("""{"type":"toLobby"}""")
        ben.send("""{"type":"leaveLobby"}""")
        ben.join(lobbyId)
        assertNull(anna.look(ben))
        assertEquals(1 to 2, anna.look(anna))
        anna.send("""{"type":"setGame","gameId":"BIG"}""")
        assertNull(anna.look(anna))
    }

    // ── Rematch ──

    private fun LivePlayer.rematch() = send("""{"type":"rematch"}""")
    private val LivePlayer.wantRematch get() = lobby.get("rematch").toList().map { it.stringValue() }

    private fun endedMatch(vararg players: LivePlayer, gameId: String = "TEST") {
        world.lobby(gameId, *players)
        world.start(*players)
        assertNull(anna.game("""{"t":"finish"}"""))
        assertEquals("ENDED", anna.phase)
    }

    @Test
    fun `a rematch starts when all players want it, with the same settings`() {
        world.lobby("TEST", anna, ben)
        cleo.join(anna.lobby.get("lobbyId").stringValue())
        anna.send("""{"type":"setSettings","settings":{"rush":true}}""")
        assertEquals("NOT_MEMBER", world.player("dora").rematch())
        assertEquals("WRONG_PHASE", anna.rematch())
        world.start(anna, ben)
        assertEquals("WRONG_PHASE", anna.rematch())
        anna.game("""{"t":"finish"}""")

        assertEquals("NOT_ALLOWED", cleo.rematch())
        assertNull(ben.rematch())
        assertNull(ben.rematch())
        assertEquals(listOf(ben.hex), cleo.wantRematch)
        world.pass(5_000)
        assertEquals("ENDED", anna.phase)

        assertNull(anna.rematch())
        world.pass(100)
        assertEquals("STARTING", anna.phase)
        assertTrue(anna.lobby.get("results").isNull)
        assertEquals(emptyList(), anna.wantRematch)
        world.pass(3_000)
        assertEquals("RUNNING", anna.phase)
        assertTrue(anna.lobby.get("settings").get("rush").booleanValue())
        assertEquals(listOf("PLAYER", "PLAYER", "SPECTATOR"), listOf(anna, ben, cleo).map { anna.role(it) })
    }

    @Test
    fun `a lost player does not block the rematch, a short loss costs nothing`() {
        endedMatch(anna, ben, cleo, gameId = "BIG")
        anna.rematch()
        ben.rematch()
        cleo.disconnect()
        world.pass(3_000)
        assertEquals("ENDED", anna.phase)
        cleo.connect()
        world.pass(5_000)
        assertEquals("ENDED", anna.phase, "cleo is back and has not answered")
        cleo.disconnect()
        world.pass(5_000)
        assertEquals("STARTING", anna.phase)
        assertNull(anna.member(cleo))
    }

    @Test
    fun `whoever leaves is out, and too few players get no rematch`() {
        endedMatch(anna, ben, cleo, gameId = "BIG")
        anna.rematch()
        cleo.rematch()
        ben.send("""{"type":"leaveLobby"}""")
        world.pass(100)
        assertEquals("STARTING", anna.phase)
        cleo.send("""{"type":"setReady","ready":false}""")
        assertEquals("LOBBY", anna.phase)

        val pair = LiveWorld(TestGame("PAIR", minPlayers = 2))
        val dora = pair.player("dora")
        val emil = pair.player("emil")
        pair.lobby("PAIR", dora, emil)
        pair.start(dora, emil)
        dora.game("""{"t":"finish"}""")
        dora.rematch()
        emil.send("""{"type":"leaveLobby"}""")
        pair.pass(1_000)
        assertEquals("ENDED", dora.phase)
    }

    @Test
    fun `no rematch when those who stayed can't play with these settings any more`() {
        val io = LiveWorld(SchneaggIoLiveDefinition())
        val people = listOf("dora", "emil", "fritz", "gerda").map { io.player(it) }
        val (dora, emil, fritz, gerda) = people
        io.lobby("SCHNEAGG_IO", *people.toTypedArray())
        assertNull(dora.send("""{"type":"setSettings","settings":{"mode":"TEAMS","teamCount":"2","teamAssignment":"PICK","botCount":"0"}}"""))
        people.forEachIndexed { index, player -> assertNull(player.send("""{"type":"setTeam","team":${index / 2}}""")) }
        io.start(*people.toTypedArray())
        assertEquals("RUNNING", dora.phase)
        repeat(300) { if (dora.phase == "RUNNING") io.pass(1_000) }
        assertEquals("ENDED", dora.phase)

        listOf(dora, emil).forEach { assertNull(it.rematch()) }
        listOf(fritz, gerda).forEach { it.send("""{"type":"leaveLobby"}""") }
        io.pass(5_000)
        assertEquals("ENDED", dora.phase, "nobody is left in the other team")
        assertTrue(dora.all("error").isEmpty())
    }

    // ── Limits ──

    @Test
    fun `a lobby holds 50 members`() {
        val lobbyId = world.lobby("BIG", anna)
        repeat(49) { assertNull(world.player("p$it").join(lobbyId)) }
        assertEquals("LOBBY_FULL", ben.join(lobbyId))
    }

    @Test
    fun `the server holds 100 lobbies`() {
        repeat(100) { world.lobby("BIG", world.player("p$it")) }
        assertEquals("SERVER_FULL", anna.send("""{"type":"createLobby","gameId":"BIG","visibility":"PUBLIC"}"""))
    }

    @Test
    fun `30 matches run at once, the next start is refused`() {
        val hosts = (1..31).map { world.player("p$it").also { host -> world.lobby("BIG", host) } }
        val answers = hosts.map { it.ready(); it.send("""{"type":"start"}""") }
        assertEquals(List(30) { null } + "SERVER_FULL", answers)
    }

    @Test
    fun `too many frames are dropped, and a long flood closes the socket`() {
        val limit = FrameRateLimit(0)
        repeat(60) { assertEquals(FrameRateLimit.Verdict.OK, limit.check(0)) }
        assertEquals(FrameRateLimit.Verdict.DROP_AND_TELL, limit.check(0))
        assertEquals(FrameRateLimit.Verdict.DROP, limit.check(1))
        assertEquals(FrameRateLimit.Verdict.OK, limit.check(100))
        val verdicts = (100L..7_000L step 5).map { limit.check(it) }
        assertTrue(FrameRateLimit.Verdict.CLOSE in verdicts)
        // A client at the allowed speed is never touched
        val calm = FrameRateLimit(0)
        assertTrue((0L..60_000L step 50).all { calm.check(it) == FrameRateLimit.Verdict.OK })
        // Lobby frames cost three: 20 at once, then 10 per second
        val lobby = FrameRateLimit(0)
        fun sent(at: Long) = (lobby.check(at) == FrameRateLimit.Verdict.OK).also { if (it) lobby.chargeLobbyFrame() }
        assertEquals(20, (1..30).count { sent(0) })
        assertEquals(10, (1..30).count { sent(1_000) })
    }

    // ── Broken frames ──

    @Test
    fun `one frame changes 1 to 40 settings`() {
        fun parse(count: Int) = ClientFrameParser.parse(ClientFrameParser.open("""{"type":"setSettings","settings":{${(1..count).joinToString { "\"key$it\":true" }}}}""").node)
        for (count in listOf(1, 40)) assertEquals(count, (parse(count) as ClientFrame.SetSettings).settings.size)
        for (count in listOf(0, 41)) assertEquals("BAD_MESSAGE", assertFailsWith<LiveRefusal> { parse(count) }.code.name)
    }

    @Test
    fun `every broken frame is refused as BAD_MESSAGE`() {
        val id = ObjectId.get().toHexString()
        val valid = listOf(
            """{"type":"hello","protocol":1}""", """{"type":"time","id":7}""", """{"type":"createLobby","gameId":"TEST","visibility":"PUBLIC"}""",
            """{"type":"joinLobby","lobbyId":"$id"}""", """{"type":"setVisibility","visibility":"FRIENDS"}""",
            """{"type":"setGame","gameId":"TEST"}""", """{"type":"setSettings","settings":{"a":"b"}}""",
            """{"type":"assignTeam","userId":"$id"}""", """{"type":"setReady","ready":true}""", """{"type":"setRole","role":"PLAYER"}""",
            """{"type":"setLook","model":3,"paint":7}""",
            """{"type":"invite","userId":"$id"}""", """{"type":"answerInvite","lobbyId":"$id","accept":true}""",
            """{"type":"kick","userId":"$id"}""", """{"type":"voteKick","userId":"$id","vote":true}""", """{"type":"joinMatch","join":true}""", """{"type":"game","payload":{"t":"x"}}""",
        )
        val wrong = listOf("null", "[]", "[1]", "{}", "1.5", "99999999999999999999", "\"\"", "\"nope nope\"", "\"${"x".repeat(500)}\"", "\"1\"", "\"true\"")
        valid.forEach { text ->
            ClientFrameParser.parse(ClientFrameParser.open(text).node)
            val keys = Json.mapper.readTree(text).propertyNames().toList()
            keys.forEach { key ->
                val broken = wrong.map { value ->
                    val node = Json.mapper.readTree(text)
                    Json.mapper.writeValueAsString((node.properties().associate { it.key to it.value } + (key to Json.mapper.readTree(value))))
                }
                broken.forEach { frame ->
                    val isGameName = key == "gameId" && !frame.contains("\"\"") && !frame.contains("xxx")
                    val isPayload = key == "payload" && frame.contains("{}")
                    try {
                        ClientFrameParser.parse(ClientFrameParser.open(frame).node)
                        assertTrue(isGameName || isPayload, "accepted: $frame")
                    } catch (e: LiveRefusal) {
                        assertEquals("BAD_MESSAGE", e.code.name, frame)
                    }
                }
            }
        }
        // The text of an invite may be anything short
        fun message(value: String) = (ClientFrameParser.parse(ClientFrameParser.open("""{"type":"invite","userId":"$id","message":$value}""").node) as ClientFrame.Invite).message
        assertEquals(listOf("", "", "", "a b", "👨‍👩‍👧"), listOf("null", "\"\"", "\" \\n \"", "\"a\\r\\u0000\\u2028b\"", "\"👨‍👩‍👧\"").map(::message))
        listOf("5", "true", "[]", "{}", "\"${"x".repeat(101)}\"").forEach { value ->
            assertEquals("BAD_MESSAGE", assertFailsWith<LiveRefusal>(value) { message(value) }.code.name)
        }
        listOf("", "x", "[]", "5", "null", "{", """{"type":5}""", """{"a":1}""", "[".repeat(3000)).forEach {
            assertEquals("BAD_MESSAGE", assertFailsWith<LiveRefusal>(it.take(20)) { ClientFrameParser.parse(ClientFrameParser.open(it).node) }.code.name)
        }
    }

    @Test
    fun `the overview counts everybody and all matches, but only lobbies the user may see`() {
        val (anna, ben, cleo) = listOf("anna", "ben", "cleo").map(world::player)
        val nobody = LiveContacts()
        fun overview(contacts: LiveContacts = nobody) = world.manager.overview(ObjectId.get(), contacts)
        assertEquals(LiveOverview(0, 0, 0), overview(), "in no lobby yet")

        world.lobby("TEST", anna, ben)
        cleo.send("""{"type":"createLobby","gameId":"TEST","visibility":"FRIENDS"}""")
        assertEquals(LiveOverview(playersOnline = 3, openLobbies = 1, runningMatches = 0), overview())
        assertEquals(2, overview(LiveContacts(friends = setOf(cleo.id))).openLobbies)
        assertEquals(0, overview(LiveContacts(blocked = setOf(anna.id))).openLobbies)

        world.start(anna, ben)
        ben.disconnect()
        assertEquals(LiveOverview(playersOnline = 2, openLobbies = 0, runningMatches = 1), overview())
    }
}
