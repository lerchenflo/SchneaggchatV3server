package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.boomgrid.BoomGridLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.boomgrid.distanceOf
import com.lerchenflo.schneaggchatv3server.games.live.boomgrid.ringOf
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Boom Grid over the game socket (docs/live-boom-grid-frames.md). The rules themselves are in BoomGridRulesTest. */
class LiveBoomGridTest {

    private val definition = BoomGridLiveDefinition()
    private val world = LiveWorld(definition).also { world -> definition.now = { world.time } }
    private val players = List(8) { world.player("player$it") }
    private val watcher = world.player("watcher")
    private var playing = emptyList<LivePlayer>()

    private val start: JsonNode get() = watcher.games("roundStart").last()
    private val reveal: JsonNode get() = watcher.games("reveal").last()
    private val matchEnd: JsonNode? get() = watcher.games("matchEnd").singleOrNull()
    private val round: Int get() = start.get("round").intValue()
    private fun JsonNode.texts(name: String): List<String> = get(name).toList().map { it.stringValue() }
    private fun JsonNode.of(player: LivePlayer): JsonNode = get("players").toList().first { it.get("userId").stringValue() == player.hex }
    private val LivePlayer.tile: Int get() = start.of(this).get("tile").intValue()
    private val LivePlayer.isAlive: Boolean get() = start.of(this).get("isAlive").booleanValue()

    private fun LivePlayer.choose(move: Int? = null, bomb: Int? = null, number: Int = round) = game("""{"t":"choose","round":$number,"move":$move,"bomb":$bomb}""")
    private fun tilesNextTo(tile: Int) = (0 until 36).filter { distanceOf(it, tile) == 1 && ringOf(it) >= start.get("rings").intValue() }

    /** A tile nobody is on or next to, so a bomb there changes nothing. */
    private fun emptyTile(): Int = (0 until 36).first { tile -> ringOf(tile) >= start.get("rings").intValue() && playing.none { distanceOf(it.tile, tile) <= 1 } }

    private fun startMatch(count: Int) {
        playing = players.take(count)
        val lobbyId = world.lobby("BOOM_GRID_LIVE", *playing.toTypedArray())
        watcher.send("""{"type":"joinLobby","lobbyId":"$lobbyId","asSpectator":true}""")
        world.start(*playing.toTypedArray())
        world.pass(3_000)
    }

    /** To the reveal of the running round. */
    private fun toReveal() {
        val before = watcher.games("reveal").size
        passUntil { watcher.games("reveal").size > before }
    }

    private fun toNextRound() {
        val before = round
        passUntil { round > before }
    }

    private fun passUntil(isDone: () -> Boolean) {
        repeat(200) { if (!isDone()) world.pass(100) }
        assertTrue(isDone(), "nothing happened for 20 s")
    }

    @Test
    fun `times and frames of a round`() {
        startMatch(3)
        assertEquals(world.time, start.get("startsAt").longValue())
        assertEquals(world.time + 5_000, start.get("endsAt").longValue())
        assertEquals(listOf(1, 0), listOf("round", "rings").map { start.get(it).intValue() })
        assertTrue(playing.all { it.games("roundStart") == watcher.games("roundStart") })
        world.pass(5_200)
        assertTrue(watcher.games("reveal").isEmpty(), "a choice may still be on its way")
        world.pass(100)
        assertEquals(world.time + 3_500, reveal.get("nextAt").longValue())
        world.pass(3_500)
        assertEquals(listOf(2L, world.time), listOf(round.toLong(), start.get("startsAt").longValue()))
        toNextRound()
        assertTrue(start.get("fallsAfter").booleanValue())
        toReveal()
        if (matchEnd == null) assertEquals(world.time + 4_500, reveal.get("nextAt").longValue(), "more to see when the ring falls")
    }

    @Test
    fun `nobody hears of a choice before the reveal`() {
        startMatch(3)
        val (anna, ben, cleo) = playing
        val move = tilesNextTo(anna.tile).first()
        val seen = (playing + watcher).associateWith { it.all("game").size }
        assertNull(anna.choose(move, emptyTile()))
        assertNull(anna.choose(null, emptyTile()))
        assertNull(anna.choose(move, emptyTile()))
        assertNull(ben.choose())
        listOf(ben, watcher).forEach { it.disconnect(); it.connect() }
        world.pass(2_000)
        for (other in listOf(ben, cleo, watcher)) {
            val frames = other.all("game").map { it.get("payload") }.drop(if (other === cleo) seen.getValue(cleo) else 0).filter { it.get("t").stringValue() in setOf("chosen", "snapshot", "reveal") }
            val chosen = frames.filter { it.get("t").stringValue() == "chosen" }
            assertTrue(chosen.all { it.size() == 3 && it.has("round") && it.has("userId") }, "$chosen")
            assertTrue(frames.none { it.get("t").stringValue() == "reveal" })
        }
        assertEquals(listOf(anna.hex, ben.hex), cleo.games("chosen").map { it.get("userId").stringValue() }, "once per round")
        for (other in listOf(ben, watcher)) {
            val snapshot = other.games("snapshot").last()
            assertEquals(listOf(anna.hex, ben.hex), snapshot.texts("chosenIds"))
            assertTrue(snapshot.get("myMove").isNull && snapshot.get("myBomb").isNull && snapshot.get("lastReveal").isNull)
            assertEquals(start.get("players"), snapshot.get("players"))
        }
        anna.disconnect(); anna.connect()
        val own = anna.games("snapshot").last()
        assertEquals(listOf(move, emptyTile()), listOf("myMove", "myBomb").map { own.get(it).intValue() })

        toReveal()
        val moved = reveal.get("moves").toList().first { it.get("userId").stringValue() == anna.hex }
        assertEquals(listOf(anna.tile, move), listOf("from", "target").map { moved.get(it).intValue() }, "the last choice counts")
        assertEquals(1, reveal.get("bombs").size())
    }

    @Test
    fun `refused choices leave the earlier one standing`() {
        startMatch(2)
        val anna = playing.first()
        val (move, bomb) = tilesNextTo(anna.tile).first() to emptyTile()
        assertNull(anna.choose(move, bomb))
        assertEquals("NOT_PLAYER", watcher.choose(null, 3))
        assertEquals("BAD_MOVE", anna.choose(anna.tile))
        assertEquals("BAD_MOVE", anna.choose((0 until 36).first { distanceOf(it, anna.tile) == 2 }))
        assertEquals("BAD_MOVE", anna.choose(null, 36))
        assertEquals("BAD_MOVE", anna.choose(-1, null))
        listOf(0, 2).forEach { assertEquals("WRONG_ROUND", anna.choose(null, bomb, number = it)) }
        listOf("""{"t":"choose"}""", """{"t":"choose","round":1,"move":"3"}""", """{"t":"choose","round":1,"bomb":[1]}""", """{"t":"boom"}""")
            .forEach { assertEquals("BAD_MESSAGE", anna.game(it), it) }
        toReveal()
        assertEquals(move, reveal.get("moves").toList().first { it.get("userId").stringValue() == anna.hex }.get("target").intValue())
        assertEquals(bomb, reveal.get("bombs").single().get("tile").intValue())
        assertEquals("WRONG_ROUND", anna.choose(null, bomb), "the round is over")
    }

    @Test
    fun `a choice until 300 ms after the end still counts`() {
        startMatch(2)
        val anna = playing.first()
        world.time = start.get("endsAt").longValue() + 300
        assertNull(anna.choose(null, emptyTile()))
        toReveal()
        assertEquals(1, reveal.get("bombs").size())
        toNextRound()
        world.time = start.get("endsAt").longValue() + 301
        assertEquals("WRONG_ROUND", anna.choose(null, emptyTile()))
    }

    @Test
    fun `not before the first round starts`() {
        playing = players.take(2)
        world.lobby("BOOM_GRID_LIVE", *playing.toTypedArray())
        watcher.send("""{"type":"joinLobby","lobbyId":"${playing.first().lobby.get("lobbyId").stringValue()}","asSpectator":true}""")
        world.start(*playing.toTypedArray())
        assertEquals("WRONG_ROUND", playing.first().choose(null, 3))
    }

    @Test
    fun `a ghost still throws bombs, but does not move`() {
        startMatch(3)
        val (anna, ben, cleo) = playing
        ben.choose(null, anna.tile)
        toReveal()
        assertEquals(listOf(anna.hex), reveal.texts("hitIds"))
        assertEquals(false, reveal.of(anna).get("isAlive").booleanValue())
        toNextRound()
        assertEquals("BAD_MOVE", anna.choose(tilesNextTo(anna.tile).first(), ben.tile))
        assertNull(anna.choose(null, ben.tile))
        toReveal()
        val end = matchEnd!!
        assertEquals(cleo.hex, end.get("winnerId").stringValue())
        assertTrue(reveal.get("nextAt").isNull)
        val standings = end.get("standings").toList()
        assertEquals(listOf(cleo.hex, ben.hex, anna.hex), standings.map { it.get("userId").stringValue() })
        assertEquals(listOf(1 to 2, 2 to 1, 3 to 0), standings.map { it.get("place").intValue() to it.get("rounds").intValue() })
        assertEquals(end, watcher.lobby.get("results"))
        assertEquals(0, world.runningTimers)
    }

    @Test
    fun `both hit each other - a draw`() {
        startMatch(2)
        val (anna, ben) = playing
        anna.choose(null, ben.tile)
        ben.choose(null, anna.tile)
        toReveal()
        assertTrue(matchEnd!!.get("winnerId").isNull)
        assertEquals(listOf(1, 1), matchEnd!!.get("standings").toList().map { it.get("place").intValue() })
    }

    @Test
    fun `twenty rounds without a winner are a draw`() {
        startMatch(2)
        val middle = listOf(14, 21)
        while (matchEnd == null) {
            playing.forEachIndexed { index, player ->
                val goal = if (distanceOf(playing[0].tile, 14) + distanceOf(playing[1].tile, 21) <= distanceOf(playing[0].tile, 21) + distanceOf(playing[1].tile, 14)) middle[index] else middle[1 - index]
                if (player.tile != goal) player.choose(tilesNextTo(player.tile).sortedByDescending(::ringOf).minBy { distanceOf(it, goal) }) // inwards first: the outer ring falls
            }
            toReveal()
            if (matchEnd == null) toNextRound()
        }
        assertEquals(20, round, "both reach the middle in time")
        assertTrue(matchEnd!!.get("winnerId").isNull)
        assertEquals(listOf(1 to 20, 1 to 20), matchEnd!!.get("standings").toList().map { it.get("place").intValue() to it.get("rounds").intValue() })
        assertEquals(2, start.get("rings").intValue())
    }

    @Test
    fun `lost connection - what was chosen counts, then they stand still`() {
        startMatch(3)
        val anna = playing.first()
        val move = tilesNextTo(anna.tile).first()
        anna.choose(move)
        anna.disconnect()
        toReveal()
        assertEquals(move, reveal.get("moves").get(0).get("target").intValue())
        assertTrue(reveal.of(anna).get("isAlive").booleanValue())
        toNextRound()
        toReveal()
        val still = reveal.get("moves").get(0)
        assertEquals(still.get("from"), still.get("target"))
        assertTrue(reveal.texts("leftIds").isEmpty())
    }

    @Test
    fun `who leaves is out at the next reveal and throws nothing`() {
        startMatch(3)
        val (anna, ben) = playing
        anna.choose(null, ben.tile)
        anna.send("""{"type":"leaveLobby"}""")
        world.pass(500)
        assertTrue(watcher.games("reveal").isEmpty())
        toReveal()
        assertEquals(listOf(anna.hex), reveal.texts("leftIds"))
        assertEquals(0, reveal.get("bombs").size())
        assertNull(matchEnd)
        ben.send("""{"type":"leaveLobby"}""")
        toNextRound()
        toReveal()
        assertEquals(playing[2].hex, matchEnd!!.get("winnerId").stringValue())
    }

    @Test
    fun `a snapshot in the pause has the grid after the reveal`() {
        startMatch(3)
        playing[1].choose(null, playing[0].tile)
        toReveal()
        val late = world.player("late")
        late.send("""{"type":"joinLobby","lobbyId":"${watcher.lobby.get("lobbyId").stringValue()}","asSpectator":true}""")
        val snapshot = late.games("snapshot").single()
        assertEquals(reveal, snapshot.get("lastReveal"))
        assertEquals(reveal.get("players"), snapshot.get("players"))
        assertEquals(1, snapshot.get("round").intValue())
    }

    @Test
    fun `random matches of 2 to 8 always end and every frame fits to the one before`() {
        for (seed in 1..60) LiveBoomGridTest().playRandomMatch(Random(seed), count = 2 + seed % 7)
    }

    private fun playRandomMatch(random: Random, count: Int) {
        startMatch(count)
        while (true) {
            val rings = start.get("rings").intValue()
            playing.filter { random.nextInt(5) > 0 }.forEach { player ->
                val move = if (player.isAlive) (tilesNextTo(player.tile) + null).random(random) else null
                assertNull(player.choose(move, (0 until 36).filter { ringOf(it) >= rings }.random(random)))
            }
            val before = start
            toReveal()
            val alive = before.get("players").toList().filter { it.get("isAlive").booleanValue() }
            assertEquals(alive.map { it.get("tile") }, reveal.get("moves").toList().map { it.get("from") })
            val out = listOf("hitIds", "fallenIds", "leftIds").flatMap { reveal.texts(it) }
            assertEquals(out.size, out.toSet().size, "nobody is out twice")
            val left = reveal.get("players").toList().count { it.get("isAlive").booleanValue() }
            assertEquals(alive.size - out.size, left)
            assertEquals(left <= 1 || round == 20, matchEnd != null)
            if (matchEnd != null) break
            toNextRound()
            assertEquals(reveal.get("players"), start.get("players"))
            assertEquals(rings + if (reveal.get("ringFalls").booleanValue()) 1 else 0, start.get("rings").intValue())
        }
        val winner = matchEnd!!.get("winnerId").takeUnless { it.isNull }?.stringValue()
        assertEquals(reveal.get("players").toList().singleOrNull { it.get("isAlive").booleanValue() }?.get("userId")?.stringValue(), winner)
        assertEquals(count, matchEnd!!.get("standings").size())
    }

    @Test
    fun `more than eight play on a bigger grid when every app can draw it`() {
        val able = List(9) { world.player("able$it", features = setOf("boomGridSize")) }
        val lobbyId = world.lobby("BOOM_GRID_LIVE", *able.toTypedArray())
        assertEquals(16, able[0].lobby.get("maxPlayers").intValue())
        world.pass(2_000)
        assertEquals("NONE", watcher.joinAs)
        assertEquals("LOBBY_FULL", watcher.send("""{"type":"joinLobby","lobbyId":"$lobbyId","asSpectator":true}"""))
        world.start(*able.toTypedArray())
        world.pass(3_000)
        assertEquals(7, able[0].games("roundStart").last().get("gridSize").intValue())
        assertEquals("LOBBY_FULL", watcher.send("""{"type":"joinLobby","lobbyId":"$lobbyId","asSpectator":true}"""))

        able[8].disconnect()
        able[8].connect()
        assertEquals(7, able[8].games("snapshot").last().get("gridSize").intValue())
        able[8].disconnect()
        able[8].features = emptySet()
        able[8].connect()
        assertEquals("CLOSED", able[8].last("lobbyLeft").get("reason").stringValue())
    }

    @Test
    fun `an older app in the lobby keeps it at eight seats, bots included`() {
        val able = world.player("able", features = setOf("boomGridSize"))
        val lobbyId = world.lobby("BOOM_GRID_LIVE", able)
        fun seats() = listOf("maxPlayers", "botCount").map { able.lobby.get(it).intValue() }
        assertNull(able.send("""{"type":"setSettings","settings":{"botCount":"15"}}"""))
        assertEquals(listOf(16, 15), seats())
        assertNull(watcher.send("""{"type":"joinLobby","lobbyId":"$lobbyId","asSpectator":true}"""))
        assertEquals(listOf(8, 7), seats())
        watcher.send("""{"type":"leaveLobby"}""")
        assertEquals(listOf(16, 15), seats())
        assertEquals(listOf(8, 16), listOf(watcher, able).map { player ->
            player.last("welcome").get("games").toList().first { it.get("gameId").stringValue() == "BOOM_GRID_LIVE" }.get("maxPlayers").intValue()
        })

        world.start(able)
        assertEquals("LOBBY_FULL", watcher.send("""{"type":"joinLobby","lobbyId":"$lobbyId","asSpectator":true}"""))
        repeat(120) { if (able.games("matchEnd").isEmpty()) world.pass(2_000) }
        assertEquals(16, able.games("matchEnd").single().get("standings").size())
        assertEquals(9, able.games("roundStart").last().get("gridSize").intValue())
    }

    @Test
    fun `no frame of a client ends the match of the others`() {
        world.surviveHostileInput(
            "BOOM_GRID_LIVE", players, watcher, "roundStart", settings = null,
            HostileFrame("choose", "round" to { listOf(it.get("round")) }, "move" to { listOf(null) + (0 until 36) }, "bomb" to { listOf(null) + (0 until 36) }),
        )
    }
}
