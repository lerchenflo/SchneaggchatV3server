package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.engine.BotIds
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGame
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameContext
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameDefinition
import com.lerchenflo.schneaggchatv3server.games.live.engine.LobbyPlayer
import com.lerchenflo.schneaggchatv3server.games.live.engine.SettingSpec
import com.lerchenflo.schneaggchatv3server.games.live.party.PartyLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.protocol.LiveFeatures
import org.bson.types.ObjectId
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** Five random games in a row in one lobby (docs/LIVE_GAMES_SERVER_PLAN.md, "Party"). */
class LivePartyTest {

    /** Ends when somebody names the winners. "bot" is a computer player. */
    private class QuickGame(
        override val gameId: String,
        override val minPlayers: Int = 2,
        override val maxPlayers: Int = 8,
        override val featureForAllSeats: String? = null,
        override val seatsWithoutFeature: Int = maxPlayers,
        private val isForParties: Boolean = true,
    ) : LiveGameDefinition {
        override fun settings() = listOf(SettingSpec.choice("people", (0..8).map { it.toString() }, "0", resetsReady = true))
        override fun partySettings(players: Int): Map<String, Any>? = if (isForParties) mapOf("people" to "$players") else null

        override fun create(context: LiveGameContext, players: List<LobbyPlayer>, settings: Map<String, Any>, seed: Long) = object : LiveGame {
            override fun onInput(userId: ObjectId, payload: JsonNode) {
                if (payload.get("t").stringValue() == "crash") error("bug")
                context.finish(mapOf("t" to "end"), payload.get("winners").toList().map { it.stringValue() })
            }
            override val tickMillis = 100L
            override fun tick(nowMillis: Long) = Unit
            override fun onDisconnect(userId: ObjectId) = Unit
            override fun onArrive(userId: ObjectId) = Unit
        }
    }

    private val world = LiveWorld(PartyLiveDefinition(), *Array(6) { QuickGame("GAME_$it") }, QuickGame("NEVER", isForParties = false))

    private fun LiveWorld.guest(name: String) = player(name, features = setOf(LiveFeatures.PARTY))

    private fun LiveWorld.party(vararg players: LivePlayer): String = lobby(PARTY, *players).also { start(*players) }

    private val LivePlayer.party: JsonNode get() = lobby.get("party")
    private val LivePlayer.games: List<String> get() = party.get("games").toList().map { it.stringValue() }
    private fun LivePlayer.wins(of: LivePlayer): Int? = party.get("wins").get(of.hex)?.intValue()
    private val LivePlayer.partyWinners: Set<String>? get() = party.get("winnerIds").takeUnless { it.isNull }?.toList()?.map { it.stringValue() }?.toSet()

    private fun LivePlayer.endGame(vararg winners: String) =
        send("""{"type":"game","payload":{"t":"end","winners":[${winners.joinToString { "\"$it\"" }}]}}""")

    private fun LivePlayer.endGame(winner: LivePlayer) = endGame(winner.hex)

    private fun LiveWorld.next(vararg players: LivePlayer) {
        players.forEach { it.send("""{"type":"rematch"}""") }
        pass(100)
        assertEquals("STARTING", players.first().phase)
        pass(6_000)
        assertEquals("RUNNING", players.first().phase)
    }

    @Test
    fun `five different games, the most wins win, and the same button starts a new party`() {
        val (anna, ben) = listOf(world.guest("anna"), world.guest("ben"))
        world.lobby(PARTY, anna, ben)
        assertEquals(PARTY, anna.lobby.get("gameId").stringValue())
        assertTrue(anna.party.isNull)

        world.start(anna, ben)
        val winners = listOf(anna, ben, anna, ben, anna)
        winners.forEachIndexed { index, winner ->
            assertEquals("RUNNING", anna.phase)
            assertEquals(index + 1, anna.party.get("number").intValue())
            assertEquals(5, anna.party.get("total").intValue())
            assertEquals(index + 1, anna.games.size)
            assertEquals(anna.games.last(), anna.lobby.get("gameId").stringValue())
            assertEquals("2", anna.lobby.get("settings").get("people").stringValue())
            assertTrue(anna.party.get("nextAt").isNull)
            assertEquals(null, anna.partyWinners)

            anna.endGame(winner)
            assertEquals("ENDED", anna.phase)
            assertEquals(index + 1, anna.party.get("winners").size())
            if (index < 4) {
                assertEquals(world.time + 20_000, anna.party.get("nextAt").longValue())
                world.next(anna, ben)
            }
        }
        assertEquals(5, anna.games.toSet().size)
        assertFalse("NEVER" in anna.games || PARTY in anna.games)
        assertEquals(3 to 2, anna.wins(anna) to anna.wins(ben))
        assertEquals(setOf(anna.hex), ben.partyWinners)
        assertTrue(anna.party.get("nextAt").isNull)

        world.pass(25_000)
        assertEquals("ENDED", anna.phase)
        listOf(anna, ben).forEach { it.send("""{"type":"rematch"}""") }
        world.pass(100)
        assertEquals("STARTING", anna.phase)
        assertEquals(1, anna.party.get("number").intValue())
        assertEquals(0, anna.party.get("wins").size())
        assertEquals(world.time + 3_000, anna.lobby.get("startsAt").longValue())
    }

    @Test
    fun `everybody who shares the first place gets a win, a computer player gives it to nobody`() {
        val people = listOf("anna", "ben", "cleo").map { world.guest(it) }
        val (anna, ben, cleo) = people
        world.party(anna, ben, cleo)

        anna.endGame(anna.hex, ben.hex)
        assertEquals(listOf(1, 1, 0), people.map { anna.wins(it) })
        world.next(anna, ben, cleo)
        anna.endGame(BotIds.of(1).toHexString())
        assertEquals(0, anna.party.get("winners").toList().last().size())
        repeat(3) {
            world.next(anna, ben, cleo)
            anna.endGame()
        }
        assertEquals(listOf(1, 1, 0), people.map { anna.wins(it) })
        assertEquals(setOf(anna.hex, ben.hex), cleo.partyWinners)
    }

    @Test
    fun `without a tap the next game starts after 20 seconds, and one that breaks off counts without a winner`() {
        val (anna, ben) = listOf(world.guest("anna"), world.guest("ben"))
        world.party(anna, ben)
        anna.endGame(anna)
        anna.send("""{"type":"rematch"}""")
        world.pass(19_900)
        assertEquals("ENDED", anna.phase)
        world.pass(100)
        assertEquals("STARTING", anna.phase)
        assertEquals(world.time + 6_000, anna.lobby.get("startsAt").longValue())
        world.pass(6_000)

        anna.send("""{"type":"game","payload":{"t":"crash"}}""")
        assertEquals("ENDED", anna.phase)
        assertEquals(listOf(1, 0), anna.party.get("winners").toList().map { it.size() })
        world.pass(100)
        assertEquals("STARTING", anna.phase)
        assertEquals(3, anna.party.get("number").intValue())
    }

    @Test
    fun `a game nobody plays on is broken off after ten minutes, outside of a party it goes on`() {
        val (anna, ben) = listOf(world.guest("anna"), world.guest("ben"))
        world.party(anna, ben)
        world.pass(599_000)
        assertEquals("RUNNING", anna.phase)
        world.pass(1_500)
        assertEquals("STARTING", anna.phase)
        assertEquals(2, anna.party.get("number").intValue())
        assertEquals(0, anna.party.get("winners").first().size())

        val (cleo, dora) = listOf(world.guest("cleo"), world.guest("dora"))
        world.lobby("GAME_1", cleo, dora)
        world.start(cleo, dora)
        world.pass(660_000)
        assertEquals("RUNNING", cleo.phase)
    }

    @Test
    fun `nobody can stop the countdown between two games, and the one before the first is like any other`() {
        val people = listOf("anna", "ben", "cleo").map { world.guest(it) }
        val (anna, ben, cleo) = people
        world.lobby(PARTY, anna, ben, cleo)
        people.forEach { it.send("""{"type":"setReady","ready":true}""") }
        anna.send("""{"type":"start"}""")
        assertEquals("STARTING", anna.phase)
        ben.send("""{"type":"setReady","ready":false}""")
        assertEquals("LOBBY", anna.phase)
        assertEquals(PARTY, anna.lobby.get("gameId").stringValue())
        assertTrue(anna.party.isNull)

        world.start(anna, ben, cleo)
        anna.endGame(anna)
        people.forEach { it.send("""{"type":"rematch"}""") }
        world.pass(100)
        assertEquals("WRONG_PHASE", anna.send("""{"type":"cancelStart"}"""))
        assertEquals("WRONG_PHASE", ben.send("""{"type":"setReady","ready":false}"""))
        cleo.send("""{"type":"leaveLobby"}""")
        assertEquals("STARTING", anna.phase)
        world.pass(100)
        assertEquals("2", anna.lobby.get("settings").get("people").stringValue())
        world.pass(5_900)
        assertEquals("RUNNING", anna.phase)
    }

    @Test
    fun `whoever leaves keeps the wins for coming back, whoever comes later plays from the next game on`() {
        val (anna, ben, cleo) = listOf("anna", "ben", "cleo").map { world.guest(it) }
        val lobbyId = world.party(anna, ben)
        cleo.send("""{"type":"joinLobby","lobbyId":"$lobbyId"}""")
        assertEquals(null, anna.wins(cleo))
        ben.endGame(ben)
        ben.send("""{"type":"leaveLobby"}""")
        world.next(anna, cleo)
        assertEquals(1 to 0, anna.wins(ben) to anna.wins(cleo))

        anna.endGame(anna)
        ben.send("""{"type":"joinLobby","lobbyId":"$lobbyId"}""")
        world.next(anna, ben, cleo)
        assertEquals("3", anna.lobby.get("settings").get("people").stringValue())
        ben.endGame(ben)
        world.next(anna, ben, cleo)
        ben.endGame()
        world.next(anna, ben, cleo)
        ben.send("""{"type":"leaveLobby"}""")
        anna.endGame()
        assertEquals(2, anna.wins(ben))
        assertEquals(setOf(anna.hex), anna.partyWinners)
    }

    @Test
    fun `with fewer than two people the party is over with the standings so far`() {
        val (anna, ben) = listOf(world.guest("anna"), world.guest("ben"))
        world.party(anna, ben)
        anna.endGame(anna)
        listOf(anna, ben).forEach { it.send("""{"type":"rematch"}""") }
        world.pass(100)
        assertEquals("STARTING", anna.phase)
        ben.send("""{"type":"leaveLobby"}""")
        world.pass(100)
        assertEquals("ENDED", anna.phase)
        assertEquals(setOf(anna.hex), anna.partyWinners)
        assertEquals(1, anna.games.size)
        world.pass(60_000)
        assertEquals("LOBBY", anna.phase)
        assertEquals(PARTY, anna.lobby.get("gameId").stringValue())
    }

    @Test
    fun `the host can end the party between two games`() {
        val (anna, ben) = listOf(world.guest("anna"), world.guest("ben"))
        world.party(anna, ben)
        anna.endGame(anna)
        ben.send("""{"type":"toLobby"}""")
        assertEquals("ENDED", anna.phase)
        anna.send("""{"type":"toLobby"}""")
        assertEquals("LOBBY", ben.phase)
        assertEquals(PARTY, ben.lobby.get("gameId").stringValue())
        assertTrue(ben.party.isNull)
    }

    @Test
    fun `only games for the people who are there are drawn, repeated when there are too few but never at once`() {
        val small = LiveWorld(
            PartyLiveDefinition(), QuickGame("FOR_TWO", maxPlayers = 2), QuickGame("A"), QuickGame("B"), QuickGame("FOR_FIVE", minPlayers = 5),
            QuickGame("NEW", featureForAllSeats = "newSeats", seatsWithoutFeature = 1),
        )
        val fitting = mapOf(2 to setOf("FOR_TWO", "A", "B"), 3 to setOf("A", "B"), 5 to setOf("A", "B", "FOR_FIVE"), 8 to setOf("A", "B", "FOR_FIVE"))
        fitting.forEach { (count, games) ->
            val people = List(count) { small.guest("p$count-$it") }.toTypedArray()
            small.party(*people)
            repeat(4) {
                people.first().endGame()
                small.next(*people)
            }
            val drawn = people.first().games
            assertEquals(games, drawn.toSet())
            assertEquals(games.size, drawn.take(games.size).toSet().size)
            drawn.zipWithNext { one, other -> assertNotEquals(one, other) }
            people.forEach { it.send("""{"type":"leaveLobby"}""") }
        }
    }

    @Test
    fun `an app without parties neither sees nor joins them`() {
        val anna = world.guest("anna")
        val old = world.player("old")
        val lobbyId = world.lobby(PARTY, anna)
        world.pass(2_000)
        assertFalse(old.last("welcome").get("games").toList().any { it.get("gameId").stringValue() == PARTY })
        assertTrue(old.all("lobbies").none { frame -> frame.get("items").toList().any { it.get("lobbyId").stringValue() == lobbyId } })
        assertEquals("LOBBY_FULL", old.send("""{"type":"joinLobby","lobbyId":"$lobbyId"}"""))
        assertEquals("UNKNOWN_GAME", old.send("""{"type":"createLobby","gameId":"$PARTY","visibility":"PUBLIC"}"""))

        anna.send("""{"type":"leaveLobby"}""")
        val mixed = world.lobby("GAME_1", anna, old)
        assertEquals("NOT_ALLOWED", anna.send("""{"type":"setGame","gameId":"$PARTY"}"""))
        assertEquals(mixed, old.lobby.get("lobbyId").stringValue())
    }

    private companion object {
        const val PARTY = "PARTY_LIVE"
    }
}
