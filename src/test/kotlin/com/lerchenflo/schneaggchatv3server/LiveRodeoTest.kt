package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.engine.BotIds
import com.lerchenflo.schneaggchatv3server.games.live.engine.outOrder
import com.lerchenflo.schneaggchatv3server.games.live.rodeo.RodeoLiveDefinition
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Schneagg Rodeo online over the game socket (docs/live-rodeo-frames.md). */
class LiveRodeoTest {

    private val world: LiveWorld = LiveWorld(RodeoLiveDefinition().apply { now = { world.time } })
    private val anna = world.player("anna")
    private val ben = world.player("ben")
    private val cleo = world.player("cleo")
    private val watcher = world.player("watcher")
    private lateinit var lobbyId: String

    private fun startMatch(vararg players: LivePlayer = arrayOf(anna, ben, cleo), settings: String = "{}") {
        lobbyId = world.lobby("SCHNEAGG_RODEO_LIVE", *players)
        anna.send("""{"type":"setSettings","settings":$settings}""")
        watcher.send("""{"type":"joinLobby","lobbyId":"$lobbyId","asSpectator":true}""")
        world.start(*players)
        world.pass(3_000)
    }

    private fun LivePlayer.ride(score: Int, distance: Int = score * 10, wounds: Int = 0, ride: String = "HORSE") =
        game("""{"t":"ride","score":$score,"distance":$distance,"height":0,"ride":"$ride","wounds":$wounds,"gap":45}""")

    private fun LivePlayer.fall(score: Int) = game("""{"t":"out","score":$score,"seconds":1}""")
    private fun LivePlayer.charge(number: Int) = game("""{"t":"charge","number":$number}""")
    private fun LivePlayer.attack(target: LivePlayer? = null) = game(if (target == null) """{"t":"attack"}""" else """{"t":"attack","targetId":"${target.hex}"}""")

    /** Time passes and everybody is heard. */
    private fun ridingOn(millis: Long, vararg riders: LivePlayer) = repeat((millis / 1_000).toInt()) {
        world.pass(1_000)
        riders.forEach { it.game("""{"t":"ride","score":0,"distance":0,"height":0,"ride":"HORSE","wounds":0,"gap":45}""") }
    }

    private val end: JsonNode get() = watcher.games("matchEnd").single()
    private fun places() = end.get("standings").toList().associate { it.get("userId").stringValue() to it.get("place").intValue() }
    private fun winners() = end.get("winnerIds").toList().map { it.stringValue() }

    @Test
    fun `everybody starts together and sees how the others ride`() {
        startMatch()
        val start = anna.games("start").single()
        assertEquals(start, watcher.games("start").single())
        assertEquals(listOf("LAST_RIDER", "MEDIUM"), listOf(start.get("mode").stringValue(), start.get("level").stringValue()))
        assertEquals(360_000, start.get("endsAt").longValue() - start.get("startsAt").longValue())
        assertEquals(3, start.get("riders").size())

        assertNull(anna.ride(50, wounds = 2, ride = "MINE_CART"))
        world.pass(100)
        val change = ben.games("riders").last().get("riders").toList().single()
        assertEquals(listOf(anna.hex, "MINE_CART"), listOf(change.get("userId").stringValue(), change.get("ride").stringValue()))
        assertEquals(listOf(50, 500, 2), listOf("score", "distance", "wounds").map { change.get(it).intValue() })
        val sent = ben.games("riders").size
        world.pass(1_000)
        assertEquals(sent, ben.games("riders").size, "nothing new, nothing sent")
    }

    @Test
    fun `nothing before the start, nothing from somebody who is out`() {
        world.lobby("SCHNEAGG_RODEO_LIVE", anna, ben)
        world.start(anna, ben)
        assertEquals("NOT_RUNNING", anna.ride(1))
        world.pass(3_000)
        assertNull(anna.fall(0))
        assertEquals("OUT", anna.ride(10))
    }

    @Test
    fun `broken frames are refused, impossible ones ignored`() {
        startMatch()
        assertEquals("NOT_PLAYER", watcher.ride(1))
        assertEquals("BAD_MESSAGE", anna.game("""{"t":"ride","score":1}"""))
        assertEquals("BAD_MESSAGE", anna.game("""{"t":"x"}"""))
        assertEquals("BAD_MESSAGE", anna.ride(1, ride = "<b>"))
        world.pass(1_000)
        anna.ride(100)
        world.pass(1_000)
        listOf(99, -1, 6_101, Int.MAX_VALUE).forEach { assertNull(anna.ride(it, distance = 1_000)) }
        anna.ride(200, distance = 999)
        anna.ride(200, wounds = 5)
        world.pass(100)
        assertEquals(100, watcher.games("riders").last().get("riders").get(0).get("score").intValue())
        assertNull(anna.game("""{"t":"ride","score":100,"distance":1000,"height":2147483647,"ride":"PLANE","wounds":0,"gap":45}"""))
        world.pass(100)
        assertEquals(400, watcher.games("riders").last().get("riders").get(0).get("height").intValue())
        assertNull(anna.ride(2_600))
        world.pass(100)
        assertEquals(2_600, watcher.games("riders").last().get("riders").get(0).get("score").intValue(), "one big reward")
    }

    @Test
    fun `an attack costs a charge and is on its way until it struck`() {
        startMatch()
        assertEquals("NO_CHARGE", anna.attack(ben))
        anna.charge(1)
        assertTrue(anna.games("charges").isEmpty(), "too early for three snails")
        ridingOn(8_000, anna, ben, cleo)
        (1..3).forEach { anna.charge(it) }
        anna.charge(3)
        assertEquals(listOf(1, 2, 3), anna.games("charges").map { it.get("charges").intValue() })
        listOf(anna, watcher).forEach { assertEquals("BAD_TARGET", anna.attack(it)) }

        assertNull(anna.attack(ben))
        assertNull(anna.attack(ben))
        assertEquals("BUSY", anna.attack(ben))
        assertEquals(1, anna.games("charges").last().get("charges").intValue(), "a refused attack keeps its charge")
        val attacks = watcher.games("attacked")
        assertEquals(listOf(11, 11), attacks.map { it.get("strength").intValue() })
        assertTrue(ben.games("charges").isEmpty())

        ben.game("""{"t":"struck","id":${attacks[0].get("id")}}""")
        assertNull(ben.game("""{"t":"struck","id":99}"""))
        ben.connect()
        ben.send("""{"type":"joinLobby","lobbyId":"$lobbyId"}""")
        assertEquals(listOf(attacks[1]), ben.games("snapshot").last().get("pending").toList())

        listOf(ben, cleo).forEach { it.fall(0) }
        world.pass(1_000)
        val standings = end.get("standings").toList().associateBy { it.get("userId").stringValue() }
        assertEquals(2, standings.getValue(anna.hex).get("sent").intValue())
        assertEquals(1, standings.getValue(ben.hex).get("received").intValue())
    }

    @Test
    fun `a charge that got lost on the way comes with the next one`() {
        startMatch()
        ridingOn(15_000, anna, ben, cleo)
        anna.charge(2)
        assertEquals(2, anna.games("charges").single().get("charges").intValue())
        listOf(1, 2, 0, -1, 7, Int.MAX_VALUE).forEach { anna.charge(it) }
        assertEquals(1, anna.games("charges").size, "old ones and too many for the time are ignored")
        anna.attack(ben)
        anna.charge(6)
        assertEquals(listOf(2, 1, 3), anna.games("charges").map { it.get("charges").intValue() })
    }

    @Test
    fun `without a target it is the best one who had a rest`() {
        startMatch()
        ridingOn(8_000, anna, ben, cleo)
        ben.ride(50)
        cleo.ride(100)
        (1..3).forEach { anna.charge(it) }
        repeat(3) { assertNull(anna.attack()) }
        assertEquals(listOf(cleo.hex, ben.hex, cleo.hex), watcher.games("attacked").map { it.get("toId").stringValue() })
    }

    @Test
    fun `attacks get stronger with the time`() {
        startMatch(anna, ben)
        ridingOn(125_000, anna, ben)
        anna.charge(1)
        anna.attack()
        assertEquals(13, watcher.games("attacked").single().get("strength").intValue())
    }

    @Test
    fun `no attacks when they are off`() {
        startMatch(anna, ben, settings = """{"attacks":false}""")
        ridingOn(5_000, anna, ben)
        anna.charge(1)
        assertEquals("NO_CHARGE", anna.attack())
    }

    @Test
    fun `the last rider wins`() {
        startMatch()
        world.pass(2_000)
        assertNull(cleo.fall(900))
        assertEquals(900, watcher.games("out").single().get("score").intValue())
        world.pass(2_000)
        anna.fall(10)
        world.pass(1_000)
        assertEquals(mapOf(ben.hex to 1, anna.hex to 2, cleo.hex to 3), places())
        assertEquals(listOf(ben.hex), winners())
        assertEquals(4, end.get("standings").get(1).get("seconds").intValue())
    }

    @Test
    fun `out in the same moment is decided by the score`() {
        startMatch()
        cleo.fall(0)
        world.pass(1_000)
        anna.fall(10)
        world.pass(200)
        ben.fall(500)
        world.pass(1_000)
        assertEquals(mapOf(ben.hex to 1, anna.hex to 2, cleo.hex to 3), places())
    }

    @Test
    fun `with points the best score wins, however early it ended`() {
        startMatch(settings = """{"mode":"POINTS"}""")
        world.pass(1_000)
        anna.fall(3_000)
        world.pass(1_000)
        ben.fall(100)
        world.pass(5_000)
        assertTrue(watcher.games("matchEnd").isEmpty(), "cleo still rides")
        cleo.fall(3_000)
        world.pass(1_000)
        assertEquals(setOf(anna.hex, cleo.hex), winners().toSet())
        assertEquals(3, places()[ben.hex])
    }

    @Test
    fun `at the end of the time the score decides among those still in`() {
        startMatch()
        cleo.fall(5_000)
        ridingOn(100_000, anna, ben)
        ben.ride(70)
        repeat(26) {
            world.pass(10_000)
            anna.ride(0)
            ben.ride(70)
        }
        world.pass(1_000)
        assertEquals(mapOf(ben.hex to 1, anna.hex to 2, cleo.hex to 3), places())
    }

    @Test
    fun `the run goes on without a connection, half a minute of silence ends it`() {
        startMatch()
        ridingOn(5_000, anna, ben, cleo)
        cleo.disconnect()
        ridingOn(29_000, anna, ben)
        assertTrue(watcher.games("out").isEmpty())
        ridingOn(2_000, anna, ben)
        assertEquals(cleo.hex, watcher.games("out").single().get("userId").stringValue())
        ben.send("""{"type":"leaveLobby"}""")
        world.pass(1_000)
        assertEquals(listOf(anna.hex), winners(), "who leaves is out at once")
    }

    @Test
    fun `leaving before the start, and when everybody is gone nothing runs on`() {
        world.lobby("SCHNEAGG_RODEO_LIVE", anna, ben, cleo)
        world.start(anna, ben, cleo)
        cleo.send("""{"type":"leaveLobby"}""")
        assertEquals(cleo.hex, anna.games("out").single().get("userId").stringValue())
        world.pass(3_000)
        assertNull(anna.ride(10))
        listOf(anna, ben).forEach { it.disconnect() }
        world.pass(200_000)
        assertEquals(0, world.runningTimers)
    }

    @Test
    fun `computer players ride, attack and fall`() {
        startMatch(anna, settings = """{"botCount":"3"}""")
        val bots = (1..3).map { BotIds.of(it).toHexString() }
        repeat(200) {
            if (watcher.games("matchEnd").isEmpty()) {
                world.pass(1_000)
                anna.ride(0)
                watcher.games("attacked").filter { it.get("toId").stringValue() == anna.hex }.forEach { anna.game("""{"t":"struck","id":${it.get("id")}}""") }
            }
        }
        assertEquals(listOf(anna.hex), winners())
        assertEquals(bots.toSet(), watcher.games("out").map { it.get("userId").stringValue() }.toSet())
        assertTrue(watcher.games("attacked").any { it.get("fromId").stringValue() in bots })
        val scores = watcher.games("out").map { it.get("score").intValue() }
        assertTrue(scores.all { it in 300..8_000 }, "$scores")
    }

    @Test
    fun `nobody has to watch computer players`() {
        startMatch(anna, settings = """{"botCount":"3"}""")
        world.pass(3_000)
        anna.fall(20)
        world.pass(1_000)
        assertEquals(4, places()[anna.hex])
    }

    @Test
    fun `who lasted longer has the higher number, a short window counts as equal`() {
        val outAt = mapOf("a" to 1_000L, "b" to 1_300L, "c" to 1_301L, "d" to null)
        assertEquals(mapOf("a" to 1, "b" to 1, "c" to 2, "d" to 3), outAt.keys.outOrder(300) { outAt[it] })
    }
}
