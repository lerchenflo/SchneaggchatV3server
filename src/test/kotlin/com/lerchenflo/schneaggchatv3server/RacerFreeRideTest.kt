package com.lerchenflo.schneaggchatv3server

import kotlin.random.Random
import com.lerchenflo.schneaggchatv3server.games.live.racer.carOf
import com.lerchenflo.schneaggchatv3server.games.live.racer.TrafficDensity
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerFlow
import com.lerchenflo.schneaggchatv3server.games.live.racer.CarState
import com.lerchenflo.schneaggchatv3server.games.live.racer.Controls
import com.lerchenflo.schneaggchatv3server.games.live.racer.FIRST_MOTORCYCLE
import com.lerchenflo.schneaggchatv3server.games.live.racer.RaceRules
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerCar
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerDriver
import com.lerchenflo.schneaggchatv3server.games.live.racer.railX
import com.lerchenflo.schneaggchatv3server.games.live.racer.Trick
import com.lerchenflo.schneaggchatv3server.games.live.racer.TRICK_FILL
import com.lerchenflo.schneaggchatv3server.games.live.racer.TRICK_MS
import kotlin.math.abs
import com.lerchenflo.schneaggchatv3server.games.live.racer.laneX
import org.bson.types.ObjectId
import com.lerchenflo.schneaggchatv3server.games.live.engine.BotIds
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerLiveDefinition
import tools.jackson.databind.JsonNode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RacerFreeRideTest {

    private val game = RacerLiveDefinition()
    private val world = LiveWorld(game).also { game.now = { it.time } }
    private val anna = world.player("anna")
    private val ben = world.player("ben")

    private fun LivePlayer.set(settings: String) = assertNull(send("""{"type":"setSettings","settings":{$settings}}"""))
    private fun LivePlayer.setting(key: String): JsonNode = lobby.get("settings").get(key)
    private fun LivePlayer.join() = send("""{"type":"joinMatch","join":true}""")

    /** Anna starts a free ride, ben watches. */
    private fun ride(settings: String = """"botCount":"0""""): JsonNode {
        val lobbyId = world.lobby("RACER_LIVE", anna)
        anna.set(""""mode":"FREE",$settings""")
        ben.send("""{"type":"joinLobby","lobbyId":"$lobbyId","asSpectator":true}""")
        world.start(anna)
        world.pass(4_500)
        return anna.games("start").single()
    }

    private fun ids(players: JsonNode) = players.toList().map { it.get("userId").stringValue() }

    @Test
    fun `a wheelie fills the boost on the server too, as long as the front wheel is up far enough`() {
        for ((wheelie, fill) in listOf(0.8 to 0.12 * 4.9, 0.2 to 0.0)) {
            val driver = RacerDriver(ObjectId(), CarState(laneX(0), 0.0, 5.0, 0.0), RaceRules())
            for (step in 1..50) {
                val next = CarState(laneX(0), step * 0.6, 6.0, 0.0, wheelie = wheelie)
                driver.follow(next, step * 100L, emptyList())
                driver.moveTo(next, step * 100L)
            }
            assertEquals(fill, driver.boostFill, 0.001, "$wheelie")
        }
    }

    @Test
    fun `a trick fills the boost on the server too, only in the air`() {
        fun fillAfter(air: Double, trickMillis: Long, every: Long, hasRails: Boolean = false): Double {
            val driver = RacerDriver(ObjectId(), CarState(laneX(0), 0.0, 5.0, 0.0), RaceRules(hasRails = hasRails)).apply { model = FIRST_MOTORCYCLE }
            for (millis in every..4_000 step every) {
                val isFlying = millis <= trickMillis + every
                val next = CarState(laneX(0), millis * 0.006, 6.0, 0.0, trick = if (millis <= trickMillis) Trick.SPIN_LEFT else Trick.NONE)
                driver.flyAt(if (isFlying) air else 0.0, millis)
                driver.follow(next, millis, emptyList())
                driver.moveTo(next, millis)
            }
            return driver.boostFill
        }
        val whole = TRICK_FILL * TRICK_MS / 1000
        // Never less than the phone counts, and hardly more
        assertTrue(fillAfter(air = 2.0, TRICK_MS, every = 80) in whole..whole + 0.05, "${fillAfter(air = 2.0, TRICK_MS, every = 80)}")
        assertTrue(fillAfter(air = 2.0, 3 * TRICK_MS, every = 80) in 3 * whole..3 * whole + 0.05, "three in a row")
        assertEquals(0.0, fillAfter(air = 0.0, TRICK_MS, every = 80), "on the ground")
        assertEquals(0.0, fillAfter(air = 2.0, TRICK_MS, every = 80, hasRails = true), "with rails")
        // Two reports 2 s apart, both in the middle of a trick
        assertEquals(2 * whole, fillAfter(air = 2.0, 2_000, every = 2_000), 1e-9, "a stall")
    }

    @Test
    fun `the others see the trick of a motorcycle, a car does none and an unknown one counts as none`() {
        ride()
        ben.join()
        world.pass(200)
        var (number, place) = 0 to ben.games("snapshot").last().get("drivers").toList().first { it.get("userId").stringValue() == anna.hex }.get("place").doubleValue()
        fun told(model: Int, trick: String): Int {
            assertNull(anna.game("""{"t":"car","model":$model,"paint":0}"""))
            // Only 5 changes of the car count in a second
            world.pass(250)
            place += 0.5
            val x = anna.games("start").single().get("drivers").first().get("x").doubleValue()
            assertNull(anna.game("""{"t":"drive","number":${++number},"epoch":0,"at":${world.time},"x":$x,"place":$place,"speed":5,"sideways":0,"steer":0,"gas":true,"brake":false,"air":1.5$trick}"""))
            return ben.games("driven").last { it.get("userId").stringValue() == anna.hex }.get("trick").intValue()
        }
        for (trick in Trick.entries) assertEquals(trick.ordinal, told(FIRST_MOTORCYCLE, ""","trick":${trick.ordinal}"""))
        for (trick in listOf(""","trick":99""", ""","trick":-1""", "")) assertEquals(0, told(FIRST_MOTORCYCLE, trick), trick)
        assertEquals(0, told(0, ""","trick":1"""))
    }

    @Test
    fun `the others see the wheelie of a motorcycle, a car has none and an impossible one counts as none`() {
        ride()
        ben.join()
        world.pass(200)
        var (number, place) = 0 to ben.games("snapshot").last().get("drivers").toList().first { it.get("userId").stringValue() == anna.hex }.get("place").doubleValue()
        fun told(model: Int, wheelie: Double): Double {
            assertNull(anna.game("""{"t":"car","model":$model,"paint":0}"""))
            world.pass(100)
            place += 0.5
            val x = anna.games("start").single().get("drivers").first().get("x").doubleValue()
            assertNull(anna.game("""{"t":"drive","number":${++number},"epoch":0,"at":${world.time},"x":$x,"place":$place,"speed":5,"sideways":0,"steer":0,"gas":true,"brake":false,"wheelie":$wheelie}"""))
            return ben.games("driven").last { it.get("userId").stringValue() == anna.hex }.get("wheelie").doubleValue()
        }
        assertEquals(0.7, told(FIRST_MOTORCYCLE, 0.7))
        assertEquals(0.0, told(FIRST_MOTORCYCLE, 9.0))
        assertEquals(0.0, told(FIRST_MOTORCYCLE, -0.1))
        assertEquals(0.0, told(0, 0.7))
    }

    @Test
    fun `after a change of the car the speed of the fastest one before counts, with its boost`() {
        val driver = RacerDriver(ObjectId(), CarState(laneX(0), 0.0, 5.0, 0.0), RaceRules())
        val sports = driver.values
        driver.boostUntil = 20_000
        driver.changeCar(6, 0, 21_000)
        assertEquals(sports.boostSpeed, driver.formerTopSpeed)
        driver.changeCar(5, 0, 22_000)
        assertEquals(sports.boostSpeed, driver.formerTopSpeed)
        driver.changeCar(6, 0, 60_000)
        assertEquals(carOf(5).topSpeed, driver.formerTopSpeed)
    }

    @Test
    fun `people many kilometers apart don't pile up traffic without end`() {
        val flow = RacerFlow(TrafficDensity.RUSH_HOUR, Random(1), isEndless = true).also { it.fill() }
        for (millis in 50L..400_000L step 50) flow.advance(millis, millis * 0.045, 0.0, emptyList())
        assertTrue(flow.vehicles.size in 900..RacerFlow.MOST_VEHICLES + 20, "${flow.vehicles.size}")
        // Together again there is new traffic
        for (millis in 400_050L..460_000L step 50) flow.advance(millis, millis * 0.045, millis * 0.045, emptyList())
        assertTrue(flow.vehicles.any { it.placeAt(460_000) > 460_000 * 0.045 + 500 })
    }

    @Test
    fun `a free ride has no end, no line and no traffic unless the host wants it`() {
        world.lobby("RACER_LIVE", anna)
        anna.set(""""mode":"FREE"""")
        assertEquals("NONE", anna.setting("traffic").stringValue())
        anna.set(""""mode":"FINISH"""")
        assertEquals("NORMAL", anna.setting("traffic").stringValue())
        anna.set(""""mode":"FREE"""")
        anna.set(""""traffic":"LIGHT"""")
        anna.set(""""mode":"LAST_DRIVER"""")
        assertEquals("LIGHT", anna.setting("traffic").stringValue())
        anna.set(""""mode":"FREE","botCount":"0"""")
        world.start(anna)
        val start = anna.games("start").single()
        assertEquals("FREE", start.get("mode").stringValue())
        assertTrue(listOf("finish", "chaser", "endsAt").all { start.get(it).isNull }, start.toString())
        world.pass(15 * 60_000L)
        assertEquals("RUNNING", anna.phase)
    }

    @Test
    fun `a person joins and leaves a free ride, and the others are told`() {
        ride()
        assertNull(ben.join())
        world.pass(200)
        assertEquals(listOf(anna.hex, ben.hex), ids(ben.games("snapshot").last().get("drivers")))
        val joined = anna.games("joined").single().get("driver")
        assertEquals(ben.hex, joined.get("userId").stringValue())
        assertTrue(joined.get("protectedUntil").isNumber)
        assertEquals(emptyList(), ben.games("joined"))

        ben.send("""{"type":"leaveLobby"}""")
        assertEquals(listOf(ben.hex), anna.games("left").map { it.get("userId").stringValue() })
        assertEquals("RUNNING", anna.phase)

        anna.send("""{"type":"leaveLobby"}""")
        world.pass(3_000)
        assertEquals(0, world.runningTimers)
    }

    @Test
    fun `without a word the car goes after a while and comes back with its driver`() {
        ride(""""botCount":"1"""")
        assertNull(ben.join())
        world.pass(200)
        assertNull(ben.game("""{"t":"car","model":2,"paint":3}"""))
        ben.disconnect()
        world.pass(60_000)
        assertEquals(listOf(ben.hex), anna.games("left").map { it.get("userId").stringValue() })
        ben.connect()
        if (ben.all("lobby").isEmpty() || ben.games("snapshot").none { ben.hex in ids(it.get("drivers")) }) ben.send("""{"type":"joinLobby","lobbyId":"${anna.lobby.get("lobbyId").stringValue()}"}""")
        world.pass(200)
        val back = anna.games("joined").last().get("driver")
        assertEquals(ben.hex, back.get("userId").stringValue())
        assertEquals(2 to 3, back.get("model").intValue() to back.get("paint").intValue())
    }

    @Test
    fun `nothing costs health, and the car can be changed while driving`() {
        ride()
        assertNull(anna.game("""{"t":"car","model":3,"paint":4}"""))
        assertEquals(3, anna.games("car").last().get("model").intValue())
        // Without a word the server takes the wheel. A drive with an old epoch is answered with the new one
        world.pass(2_500)
        anna.game("""{"t":"drive","number":1,"epoch":-1,"at":${world.time},"x":0,"place":0,"speed":0,"sideways":0,"steer":0,"gas":false,"brake":false}""")
        val epoch = anna.games("corrected").last().get("epoch").intValue()
        repeat(30) {
            world.pass(1_000)
            assertNull(anna.game("""{"t":"hit","epoch":$epoch,"at":${world.time},"kind":"RAIL"}"""))
        }
        assertEquals(30, anna.games("hit").size)
        assertEquals(1, anna.games("hit").map { it.get("health").intValue() }.toSet().size)
        assertTrue(anna.games("hit").none { it.get("isOut").booleanValue() })
    }

    @Test
    fun `a computer driver waits for the people, and makes room in a full ride`() {
        ride(""""botCount":"7","curves":"NONE"""")
        world.pass(3 * 60_000L)
        assertEquals("RUNNING", anna.phase)
        val bot = BotIds.of(1).toHexString()
        val last = anna.games("driven").last { it.get("userId").stringValue() == bot }
        val own = anna.games("driven").last { it.get("userId").stringValue() == anna.hex }
        // It should stand from 500 m on. The road is another one each time: in 80 rides none was farther than 623 m
        assertTrue(last.get("place").doubleValue() - own.get("place").doubleValue() < 650, "${last.get("place")} ${own.get("place")}")

        assertNull(ben.join())
        world.pass(200)
        assertEquals(1, anna.games("left").size)
        assertEquals(8, ben.games("snapshot").last().get("drivers").size())
    }

    @Test
    fun `everybody starts at the far end of the parking lot, and computer drivers get from there onto the road`() {
        for (rails in listOf(true, false)) for (lanes in listOf(1, 3)) {
            val world = LiveWorld(game).also { game.now = { it.time } }
            val anna = world.player("anna")
            val ben = world.player("ben")
            val lobbyId = world.lobby("RACER_LIVE", anna)
            assertNull(anna.send("""{"type":"setSettings","settings":{"mode":"FREE","botCount":"7","lanes":"$lanes","rails":$rails}}"""))
            ben.send("""{"type":"joinLobby","lobbyId":"$lobbyId","asSpectator":true}""")
            world.start(anna)
            val spots = anna.games("start").single().get("drivers").toList().map { it.get("x").doubleValue() to it.get("place").doubleValue() }
            assertEquals(8, spots.toSet().size)
            assertTrue(anna.games("start").single().get("drivers").toList().all { it.get("speed").doubleValue() == 0.0 }, "standing")
            assertTrue(spots.all { (_, place) -> place in RacerCar.BEHIND_LOT + 3..-150.0 }, "$spots")
            world.pass(4_500)
            // Whoever joins stands beside anna on the lot
            assertNull(ben.join())
            world.pass(200)
            val joined = anna.games("joined").single().get("driver")
            assertTrue(joined.get("place").doubleValue() < -50, "$joined")
            world.pass(40_000)
            for (bot in (1..7).map { BotIds.of(it).toHexString() }) {
                val last = anna.games("driven").last { it.get("userId").stringValue() == bot }
                val isGone = anna.games("left").any { it.get("userId").stringValue() == bot }
                assertTrue(isGone || last.get("place").doubleValue() > 0 && abs(last.get("x").doubleValue()) <= railX(lanes), "rails $rails, $lanes lanes: $last")
            }
        }
    }
}
