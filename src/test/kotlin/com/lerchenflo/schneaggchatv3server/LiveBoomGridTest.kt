package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.boomgrid.BoomGridLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.boomgrid.distanceOf
import com.lerchenflo.schneaggchatv3server.games.live.boomgrid.ringOf
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Boom Grid over the game socket (docs/live-boom-grid-frames.md). The rules themselves are in BoomGridRulesTest. */
class LiveBoomGridTest {

    private val definition = BoomGridLiveDefinition()
    private val world = LiveWorld(definition).also { world -> definition.now = { world.time } }
    private val players = List(8) { world.player("player$it") }
    private val watcher = world.player("watcher")
    private var playing = emptyList<LivePlayer>()

    private val start: JsonNode get() = watcher.games("turnStart").last()
    private val reveal: JsonNode get() = watcher.games("reveal").last()
    private val matchEnd: JsonNode? get() = watcher.games("matchEnd").singleOrNull()
    private val round: Int get() = start.get("round").intValue()
    private val turn: Int get() = start.get("turn").intValue()
    private fun JsonNode.texts(name: String): List<String> = get(name).toList().map { it.stringValue() }
    private fun JsonNode.of(player: LivePlayer): JsonNode = get("players").toList().first { it.get("userId").stringValue() == player.hex }
    private val LivePlayer.tile: Int get() = start.of(this).get("tile").intValue()
    private val LivePlayer.isAlive: Boolean get() = start.of(this).get("isAlive").booleanValue()

    private fun LivePlayer.choose(move: Int? = null, bomb: Int? = null, number: Int = turn, inRound: Int = round) = game("""{"t":"choose","round":$inRound,"turn":$number,"move":$move,"bomb":$bomb}""")
    private fun tilesNextTo(tile: Int) = (0 until 36).filter { distanceOf(it, tile) == 1 && ringOf(it) >= start.get("rings").intValue() }

    /** A tile nobody is on or next to, so a bomb there changes nothing. */
    private fun emptyTile(): Int = (0 until 36).first { tile -> ringOf(tile) >= start.get("rings").intValue() && playing.none { distanceOf(it.tile, tile) <= 1 } }

    private fun startMatch(count: Int, settings: String = """"rounds":"1"""") {
        playing = players.take(count)
        val lobbyId = world.lobby("BOOM_GRID_LIVE", *playing.toTypedArray())
        assertNull(playing.first().send("""{"type":"setSettings","settings":{$settings}}"""))
        watcher.send("""{"type":"joinLobby","lobbyId":"$lobbyId","asSpectator":true}""")
        world.start(*playing.toTypedArray())
        world.pass(3_000)
    }

    /** To the reveal of the running round. */
    private fun toReveal() {
        val before = watcher.games("reveal").size
        passUntil { watcher.games("reveal").size > before }
    }

    private fun toNextTurn() {
        val before = watcher.games("turnStart").size
        passUntil { watcher.games("turnStart").size > before }
    }

    private fun passUntil(isDone: () -> Boolean) {
        repeat(200) { if (!isDone()) world.pass(100) }
        assertTrue(isDone(), "nothing happened for 20 s")
    }

    @Test
    fun `times and frames of a turn`() {
        startMatch(3)
        assertEquals(world.time, start.get("startsAt").longValue())
        assertEquals(world.time + 5_000, start.get("endsAt").longValue())
        assertEquals(listOf(1, 1, 1, 0), listOf("round", "rounds", "turn", "rings").map { start.get(it).intValue() })
        assertTrue(playing.all { it.games("turnStart") == watcher.games("turnStart") })
        world.pass(5_200)
        assertTrue(watcher.games("reveal").isEmpty(), "a choice may still be on its way")
        world.pass(100)
        assertEquals(world.time + 3_500, reveal.get("nextAt").longValue())
        world.pass(3_500)
        assertEquals(listOf(2L, world.time), listOf(turn.toLong(), start.get("startsAt").longValue()))
        toNextTurn()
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
            assertTrue(chosen.all { it.size() == 4 && it.has("round") && it.has("turn") && it.has("userId") }, "$chosen")
            assertTrue(frames.none { it.get("t").stringValue() == "reveal" })
        }
        assertEquals(listOf(anna.hex, ben.hex), cleo.games("chosen").map { it.get("userId").stringValue() }, "once per turn")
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
        listOf(0, 2).forEach { assertEquals("WRONG_ROUND", anna.choose(null, bomb, inRound = it)) }
        listOf("""{"t":"choose"}""", """{"t":"choose","round":1,"move":3}""", """{"t":"choose","round":1,"turn":1,"move":"3"}""", """{"t":"choose","round":1,"turn":1,"bomb":[1]}""", """{"t":"boom"}""")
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
        toNextTurn()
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
        toNextTurn()
        assertEquals("BAD_MOVE", anna.choose(tilesNextTo(anna.tile).first(), ben.tile))
        assertNull(anna.choose(null, ben.tile))
        toReveal()
        val end = matchEnd!!
        assertEquals(listOf(cleo.hex), end.texts("winnerIds"))
        assertTrue(reveal.get("nextAt").isNull)
        val standings = end.get("standings").toList()
        assertEquals(listOf(cleo.hex, ben.hex, anna.hex), standings.map { it.get("userId").stringValue() })
        assertEquals(listOf(1 to 2, 2 to 1, 3 to 0), standings.map { it.get("place").intValue() to it.get("points").intValue() })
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
        assertEquals(emptyList(), matchEnd!!.texts("winnerIds"))
        assertEquals(listOf(1, 1), matchEnd!!.get("standings").toList().map { it.get("place").intValue() })
    }

    @Test
    fun `twenty turns without a winner are a draw`() {
        startMatch(2)
        val middle = listOf(14, 21)
        while (matchEnd == null) {
            playing.forEachIndexed { index, player ->
                val goal = if (distanceOf(playing[0].tile, 14) + distanceOf(playing[1].tile, 21) <= distanceOf(playing[0].tile, 21) + distanceOf(playing[1].tile, 14)) middle[index] else middle[1 - index]
                if (player.tile != goal) player.choose(tilesNextTo(player.tile).sortedByDescending(::ringOf).minBy { distanceOf(it, goal) }) // inwards first: the outer ring falls
            }
            toReveal()
            if (matchEnd == null) toNextTurn()
        }
        assertEquals(20, turn, "both reach the middle in time")
        assertEquals(emptyList(), matchEnd!!.texts("winnerIds"))
        assertEquals(listOf(1 to 0, 1 to 0), matchEnd!!.get("standings").toList().map { it.get("place").intValue() to it.get("points").intValue() })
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
        toNextTurn()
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
        toNextTurn()
        toReveal()
        assertEquals(listOf(playing[2].hex), matchEnd!!.texts("winnerIds"))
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
            assertEquals(left <= 1 || turn == 20, matchEnd != null)
            if (matchEnd != null) break
            toNextTurn()
            assertEquals(reveal.get("players"), start.get("players"))
            assertEquals(rings + if (reveal.get("ringFalls").booleanValue()) 1 else 0, start.get("rings").intValue())
        }
        val winners = reveal.get("players").toList().filter { it.get("isAlive").booleanValue() }.map { it.get("userId").stringValue() }
        if (winners.size == 1) assertEquals(winners, matchEnd!!.texts("winnerIds"))
        assertEquals(count, matchEnd!!.get("standings").size())
    }

    /** Everybody but [winner] is out at the next reveal. */
    private fun win(winner: LivePlayer) {
        val others = playing - winner
        others.zip(others.drop(1) + winner).forEach { (target, thrower) -> assertNull(thrower.choose(null, target.tile)) }
        toReveal()
    }

    @Test
    fun `three rounds - a new grid each, points are added up`() {
        startMatch(3, """"rounds":"3"""")
        val (anna, ben, cleo) = playing
        assertEquals(3, start.get("rounds").intValue())
        ben.choose(null, anna.tile)
        toReveal()
        assertFalse(reveal.get("isRoundOver").booleanValue())
        toNextTurn()
        cleo.choose(null, ben.tile)
        toReveal()
        assertTrue(reveal.get("isRoundOver").booleanValue())
        assertEquals(world.time + 3_500, reveal.get("nextAt").longValue(), "no longer pause than between two turns")
        assertTrue(reveal.toString().contains("points").not() && matchEnd == null)
        val late = world.player("late")
        late.send("""{"type":"joinLobby","lobbyId":"${watcher.lobby.get("lobbyId").stringValue()}","asSpectator":true}""")

        toNextTurn()
        assertEquals(listOf(2, 1, 0), listOf("round", "turn", "rings").map { start.get(it).intValue() })
        assertTrue(playing.all { it.isAlive })
        assertEquals("WRONG_ROUND", anna.choose(null, 14, number = 2, inRound = 1), "too late for the last grid")
        assertEquals("WRONG_ROUND", anna.choose(null, 14, number = 1, inRound = 1))
        late.disconnect(); late.connect()
        val snapshot = late.games("snapshot").last()
        assertEquals(listOf(2, 3, 1), listOf("round", "rounds", "turn").map { snapshot.get(it).intValue() })
        assertEquals(reveal, snapshot.get("lastReveal"), "the last one of the grid before")

        win(anna)
        assertTrue(reveal.get("isRoundOver").booleanValue() && !reveal.get("nextAt").isNull)
        toNextTurn()
        assertEquals(3, round)
        win(anna)
        assertTrue(reveal.get("nextAt").isNull)
        // 0 + 2 + 2, 1 + 0 + 0, 2 + 0 + 0
        assertEquals(listOf(anna.hex to 4, cleo.hex to 2, ben.hex to 1), matchEnd!!.get("standings").toList().map { it.get("userId").stringValue() to it.get("points").intValue() })
        assertEquals(listOf(anna.hex), matchEnd!!.texts("winnerIds"))
        assertEquals(0, world.runningTimers)
    }

    @Test
    fun `equal totals share the win`() {
        startMatch(3, """"rounds":"3"""")
        val (anna, ben) = playing
        win(anna)
        toNextTurn()
        win(ben)
        toNextTurn()
        playing.forEachIndexed { index, player -> player.choose(null, playing[(index + 1) % 3].tile) }
        toReveal()
        assertEquals(setOf(anna.hex, ben.hex), matchEnd!!.texts("winnerIds").toSet())
        assertEquals(listOf(1, 1, 3), matchEnd!!.get("standings").toList().map { it.get("place").intValue() })
    }

    @Test
    fun `whoever left gets nothing for the rounds they miss and plays again from the next grid`() {
        startMatch(3, """"rounds":"3"""")
        val (anna, ben, cleo) = playing
        val lobbyId = watcher.lobby.get("lobbyId").stringValue()
        anna.send("""{"type":"leaveLobby"}""")
        win(cleo)
        toNextTurn()
        assertEquals(listOf(false, true, true), playing.map { it.isAlive })
        assertNull(anna.send("""{"type":"joinLobby","lobbyId":"$lobbyId"}"""))
        assertEquals("BAD_MOVE", anna.choose(tilesNextTo(anna.tile).first()), "a ghost until the next grid")
        ben.choose(null, cleo.tile)
        toReveal()
        toNextTurn()
        assertTrue(playing.all { it.isAlive })
        win(anna)
        assertEquals(mapOf(anna.hex to 2, ben.hex to 2, cleo.hex to 3), matchEnd!!.get("standings").toList().associate { it.get("userId").stringValue() to it.get("points").intValue() })
    }

    @Test
    fun `with one player left there is no next round`() {
        startMatch(2, """"rounds":"5"""")
        playing[0].send("""{"type":"leaveLobby"}""")
        toReveal()
        assertEquals(listOf(playing[1].hex), matchEnd!!.texts("winnerIds"))
    }

    @Test
    fun `only in the last round somebody is out for good`() {
        startMatch(3, """"rounds":"3"""")
        val (anna, ben, cleo) = playing
        fun joinAsOfAnna(): String {
            anna.send("""{"type":"leaveLobby"}""")
            world.pass(1_000)
            return anna.joinAs.also { anna.send("""{"type":"joinLobby","lobbyId":"${watcher.lobby.get("lobbyId").stringValue()}"}""") }
        }
        ben.choose(null, anna.tile)
        toReveal()
        assertEquals("PLAYER", joinAsOfAnna())
        repeat(2) {
            toNextTurn()
            win(cleo)
        }
        toNextTurn()
        ben.choose(null, anna.tile)
        toReveal()
        assertEquals(3 to "SPECTATOR", round to joinAsOfAnna())
    }

    @Test
    fun `when everybody must move, the push looks like a move and people can't be aimed at`() {
        startMatch(3, """"rounds":"1","mustMove":true""")
        val (anna, ben) = playing
        assertEquals("BAD_MOVE", anna.choose(null, ben.tile))
        assertEquals("BAD_MOVE", anna.choose(null, anna.tile))
        assertNull(anna.choose(null, emptyTile()))
        toReveal()
        reveal.get("moves").toList().forEach { move ->
            assertTrue(move.get("target").intValue() in tilesNextTo(move.get("from").intValue()), "$move")
            assertEquals(4, move.size(), "nothing tells that it was a push")
        }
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
        assertEquals(7, able[0].games("turnStart").last().get("gridSize").intValue())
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
        assertEquals(9, able.games("turnStart").last().get("gridSize").intValue())
    }

    @Test
    fun `no frame of a client ends the match of the others`() {
        world.surviveHostileInput(
            "BOOM_GRID_LIVE", players, watcher, "turnStart", settings = """{"mustMove":true}""",
            HostileFrame("choose", "round" to { listOf(it.get("round")) }, "turn" to { listOf(it.get("turn")) }, "move" to { listOf(null) + (0 until 36) }, "bomb" to { listOf(null) + (0 until 36) }),
        )
    }
}
