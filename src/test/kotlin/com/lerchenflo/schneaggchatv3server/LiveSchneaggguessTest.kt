package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.model.ServerScore
import com.lerchenflo.schneaggchatv3server.games.live.schneaggguess.GuessBot
import com.lerchenflo.schneaggchatv3server.games.live.schneaggguess.GuessPhotos
import com.lerchenflo.schneaggchatv3server.games.live.schneaggguess.GuessScoring
import com.lerchenflo.schneaggchatv3server.games.live.schneaggguess.SchneaggguessLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.model.Game
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.MapillaryClient.PhotoUrl
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.SchneaggguessPhotoPicker.PickedPhoto
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.SchneaggguessService
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessPhoto
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessRegion
import com.lerchenflo.schneaggchatv3server.schneaggmap.model.LatLong
import com.lerchenflo.schneaggchatv3server.util.GeoUtils
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.bson.types.ObjectId
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/** Schneaggguess as a live match (contract "SCHNEAGGGUESS_LIVE"). Every photo is at [LAT], [LONG]. */
class LiveSchneaggguessTest {

    private class FakePhotos : GuessPhotos {
        var available = true
        val seen = mutableListOf<Pair<String, List<ObjectId>>>()
        private val now = Instant.fromEpochSeconds(1_800_000_000)

        override fun pick(region: SchneaggguessRegion, playerIds: List<ObjectId>, count: Int) = if (!available) null else (1..count).map {
            val photo = SchneaggguessPhoto(
                regionId = region.id, imageId = "secret$it", lat = LAT, long = LONG, photographer = "maria", panorama = true,
                compassAngle = 90.0, addedAt = now, lastCheckedAt = now,
            )
            PickedPhoto(photo, PhotoUrl("https://cdn.example/$it", now + 20.days))
        }

        override fun markSeen(photo: PickedPhoto, playerIds: List<ObjectId>) { seen += photo.photo.imageId to playerIds }
    }

    private val photos = FakePhotos()
    private val listed = mutableListOf("AT-8-803", "AT-8")
    private val service = mockk<SchneaggguessService> { every { listedRegions() } answers { listed.map { schneaggguessTestRegions.find(it)!! } } }
    private val definition = SchneaggguessLiveDefinition(service, schneaggguessTestRegions, photos, testRoundSeconds = 0)
    private val world = LiveWorld(definition).also { world -> definition.now = { world.time }; definition.refreshSettings() }
    private val anna = world.player("anna")
    private val ben = world.player("ben")
    private val cleo = world.player("cleo")

    private fun LivePlayer.guess(round: Int, metersNorth: Double = 0.0) = game("""{"t":"guess","round":$round,"lat":${LAT + metersNorth / 111_194.9},"long":$LONG}""")
    private fun LivePlayer.next(round: Int) = game("""{"t":"continue","round":$round}""")
    private fun LivePlayer.set(settings: String) = assertNull(send("""{"type":"setSettings","settings":$settings}"""))
    private fun JsonNode.of(player: LivePlayer): JsonNode = first { it.get("userId").stringValue() == player.hex }
    private fun JsonNode.first(test: (JsonNode) -> Boolean) = toList().first(test)
    private fun LivePlayer.ended(round: Int) = games("roundEnd").single { it.get("round").intValue() == round }
    private fun JsonNode.winners() = get("winnerIds").toList().map { it.stringValue() }

    @Test
    fun `points are the app's formula`() {
        assertEquals(5000, GuessScoring.points(25.0, 100_000))
        assertEquals(4987, GuessScoring.points(25.1, 100_000))
        assertEquals(1839, GuessScoring.points(10_000.0, 100_000))
        assertEquals(0, GuessScoring.points(200_000.0, 100_000))
        assertEquals(listOf(1.0, 1.0, 1.0, 1.5, 2.0, 4.5), listOf(1, 2, 3, 4, 5, 10).map { GuessScoring.multiplier(it) })
    }

    @Test
    fun `a points match from start to board`() {
        world.lobby("SCHNEAGGGUESS_LIVE", anna, ben)
        assertEquals("AT-8", anna.lobby.get("settings").get("region").stringValue())
        world.start(anna, ben)
        val start = anna.games("roundStart").single()
        assertEquals(world.time + 3_000, start.get("startsAt").longValue())
        assertEquals(world.time + 33_000, start.get("endsAt").longValue())
        assertEquals(5, start.get("rounds").intValue())

        for (round in 1..5) {
            world.pass(5_000)
            assertNull(anna.guess(round))
            assertNull(ben.guess(round, metersNorth = 5_000.0))
            anna.next(round)
            ben.next(round)
        }
        val points = GuessScoring.points(5_000.0, schneaggguessTestRegions.find("AT-8")!!.diagonalMeters)
        assertTrue(points in 1..4_999)
        val end = ben.games("matchEnd").single()
        assertEquals(listOf(anna.hex), end.winners())
        assertEquals(true, end.get("countsForHighscore").booleanValue())
        assertEquals(end.toString(), ben.lobby.get("results").toString())
        val ended = ben.ended(1)
        assertEquals("secret1", ended.get("imageId").stringValue())
        assertEquals(2_000, ended.get("guesses").of(anna).get("timeMillis").longValue())
        assertTrue(ben.ended(5).get("nextAt").isNull)
        verify(exactly = 1) {
            world.results.write(match { scores ->
                scores[0] == ServerScore(anna.id, Game.SCHNEAGGGUESS, 25_000, 10_000, "AT-8") &&
                    scores[1].userId == ben.id && scores[1].score in (points - 1) * 5L..(points + 1) * 5L
            })
        }
        assertEquals((1..5).map { "secret$it" to listOf(anna.id, ben.id) }, photos.seen)
    }

    @Test
    fun `bots guess near the place in human time, and nothing counts against them`() {
        world.lobby("SCHNEAGGGUESS_LIVE", anna)
        anna.set("""{"botCount":"49","roundSeconds":"60"}""")
        world.start(anna)
        repeat(100) { if (anna.games("matchEnd").isEmpty()) world.pass(5_000) }
        val end = anna.games("matchEnd").single()
        assertEquals(false, end.get("countsForHighscore").booleanValue())
        val guesses = (1..5).flatMap { anna.ended(it).get("guesses").toList() }.filter { it.get("userId").stringValue() != anna.hex }
        val points = guesses.map { it.get("points").intValue() }
        assertTrue(points.average() in 1_500.0..3_200.0 && points.toSet().size > 100, "${points.average()}")
        assertTrue(guesses.all { it.get("timeMillis").longValue() in 3_000..55_000 })
        assertTrue(photos.seen.all { it.second == listOf(anna.id) }, "bots have no history")
        verify(exactly = 0) { world.results.write(match { it.isNotEmpty() }) }
    }

    @Test
    fun `bots stay inside the region and miss by about as much as ever`() {
        val everywhere = schneaggguessTestRegions.find("world")!!
        val random = Random(1)
        for (region in schneaggguessTestRegions.regions.filter { it.outline != null }) {
            val outline = region.outline!!
            val bounds = GeoUtils.boundsOf(outline)
            val places = generateSequence { LatLong(random.nextDouble(bounds.south, bounds.north), random.nextDouble(bounds.west, bounds.east)) }
                .filter { GeoUtils.contains(outline, it) }.take(20).toList()
            val misses = places.flatMap { place ->
                List(20) {
                    val guess = GuessBot.guess(region, place, random)
                    assertTrue(GeoUtils.contains(outline, guess), "${region.id}: $guess for $place")
                    GeoUtils.haversineMeters(place, guess) / region.diagonalMeters
                }
            }.sorted()
            assertTrue(misses[misses.size / 2] in 0.06..0.1, "${region.id}: ${misses[misses.size / 2]}")
        }
        assertTrue(List(50) { GuessBot.guess(everywhere, LatLong(47.0, 9.0), random) }.toSet().size == 50)
    }

    @Test
    fun `a photo right at the border or just outside still gets a guess`() {
        val region = schneaggguessTestRegions.find("AT-8")!!
        val outline = region.outline!!
        val random = Random(1)
        outline.first().first().forEach { (long, lat) ->
            for (place in listOf(LatLong(lat, long), LatLong(lat + 0.001, long + 0.001))) {
                val guess = GuessBot.guess(region, place, random)
                assertTrue(guess == place || GeoUtils.contains(outline, guess))
            }
        }
        assertEquals(LatLong(0.0, 0.0), GuessBot.guess(region, LatLong(0.0, 0.0), random), "far outside: the place itself")
    }

    @Test
    fun `rounds of ten seconds - bots guess in time`() {
        world.lobby("SCHNEAGGGUESS_LIVE", anna)
        anna.set("""{"roundSeconds":"10","botCount":"20"}""")
        world.start(anna)
        repeat(200) { if (anna.games("matchEnd").isEmpty()) world.pass(1_000) }
        val start = anna.games("roundStart").first()
        assertEquals(10_000, start.get("endsAt").longValue() - start.get("startsAt").longValue())
        val guesses = (1..5).flatMap { anna.ended(it).get("guesses").toList() }.filter { it.get("userId").stringValue() != anna.hex }
        assertTrue(guesses.all { !it.get("timeMillis").isNull && it.get("timeMillis").longValue() <= 9_100 })
    }

    @Test
    fun `nothing about the place leaves before the round ends`() {
        world.lobby("SCHNEAGGGUESS_LIVE", anna, ben, cleo)
        cleo.send("""{"type":"setRole","role":"SPECTATOR"}""")
        world.start(anna, ben)
        world.pass(3_000)
        anna.guess(1, 123.0)
        cleo.disconnect(); cleo.connect()
        ben.disconnect(); ben.connect()
        val sent = (anna.received + ben.received + cleo.received).joinToString()
        listOf("secret", "mapillary", "47.41", "imageId").forEach { assertTrue(it !in sent, it) }
        assertEquals(listOf(anna.hex), ben.games("snapshot").single().get("guessedUserIds").toList().map { it.stringValue() })
        assertTrue(ben.games("snapshot").single().get("myGuess").isNull)
        anna.disconnect(); anna.connect()
        assertEquals(LONG, anna.games("snapshot").single().get("myGuess").get("long").doubleValue())
        ben.guess(1)
        assertTrue("secret1" in ben.received.last().toString())
    }

    @Test
    fun `no guess of a client ends the match of the others`() {
        world.surviveHostileInput(
            "SCHNEAGGGUESS_LIVE", listOf(anna, ben), cleo, "roundStart", settings = null,
            HostileFrame("guess", "round" to { listOf(it.get("round")) }, "lat" to { listOf(47.2, -90, 90) }, "long" to { listOf(9.7, 180) }),
            HostileFrame("pin", "round" to { listOf(it.get("round")) }, "lat" to { listOf(47.2, -90) }, "long" to { listOf(9.7, 180) }),
            HostileFrame("continue", "round" to { listOf(it.get("round")) }),
        )
    }

    private fun LivePlayer.pin(round: Int, long: Double) = game("""{"t":"pin","round":$round,"lat":47.0,"long":$long}""")
    private fun LivePlayer.snapshotPins() = games("snapshot").last().get("pins").toList().map { it.get("userId").stringValue() to it.get("long").doubleValue() }
    private fun LivePlayer.pins() = games("pin").map { it.get("userId").stringValue() to it.get("long").doubleValue() }

    @Test
    fun `a watcher sees the pins, a player never does`() {
        world.lobby("SCHNEAGGGUESS_LIVE", anna, ben, cleo)
        cleo.send("""{"type":"setRole","role":"SPECTATOR"}""")
        world.start(anna, ben)
        world.pass(3_000)
        assertNull(anna.pin(1, 9.0))
        assertNull(ben.pin(1, 8.0))
        world.pass(100)
        assertEquals(listOf(anna.hex to 9.0, ben.hex to 8.0), cleo.pins())
        assertEquals(1, cleo.games("pin").first().get("round").intValue())

        val late = world.player("late")
        late.send("""{"type":"joinLobby","lobbyId":"${anna.lobby.get("lobbyId").stringValue()}","asSpectator":true}""")
        assertEquals(cleo.pins(), late.snapshotPins(), "who comes later gets the current pins")
        ben.disconnect(); ben.connect()
        assertTrue(ben.snapshotPins().isEmpty(), "a player who comes back gets none")

        anna.guess(1)
        anna.pin(1, 7.0)
        anna.pin(2, 7.0)
        assertEquals("NOT_PLAYER", cleo.pin(1, 7.0))
        assertEquals("BAD_GUESS", ben.game("""{"t":"pin","round":1,"lat":91,"long":0}"""))
        assertEquals("BAD_MESSAGE", ben.game("""{"t":"pin","round":1,"lat":47}"""))
        world.pass(1_000)
        ben.guess(1)
        ben.pin(1, 7.0)
        world.pass(1_000)
        assertEquals(2, cleo.pins().size, "nothing after the guess or the round")
        assertTrue(anna.pins().isEmpty() && ben.pins().isEmpty())
    }

    @Test
    fun `of a fast moving pin only the newest place is sent, five times a second`() {
        world.lobby("SCHNEAGGGUESS_LIVE", anna, ben, cleo)
        cleo.send("""{"type":"setRole","role":"SPECTATOR"}""")
        world.start(anna, ben)
        world.pass(3_000)
        for (step in 1..100) {
            anna.pin(1, step / 10.0)
            if (step % 10 == 0) world.pass(100)
        }
        world.pass(200)
        assertEquals(listOf(1.0, 3.0, 5.0, 7.0, 9.0, 10.0), cleo.pins().map { it.second })
    }

    @Test
    fun `who is out of a duel sees the pins of the others`() {
        world.lobby("SCHNEAGGGUESS_LIVE", anna, ben, cleo)
        anna.set("""{"mode":"DUEL"}""")
        world.start(anna, ben, cleo)
        var round = 1
        while (true) {
            world.pass(3_000)
            listOf(anna, ben).forEach { it.pin(round, 9.0) }
            world.pass(200)
            if (cleo.games("roundEnd").lastOrNull()?.get("standings")?.of(cleo)?.get("eliminated")?.booleanValue() == true) break
            assertTrue(cleo.pins().isEmpty(), "still playing")
            listOf(anna, ben).forEach { it.guess(round) }
            cleo.guess(round, metersNorth = 2_000_000.0)
            listOf(anna, ben, cleo).forEach { it.next(round) }
            round++
        }
        assertEquals(listOf(anna.hex to 9.0, ben.hex to 9.0), cleo.pins())
        assertTrue(anna.pins().isEmpty() && ben.pins().isEmpty())
    }

    @Test
    fun `without live pins nobody gets one`() {
        world.lobby("SCHNEAGGGUESS_LIVE", anna, ben, cleo)
        cleo.send("""{"type":"setRole","role":"SPECTATOR"}""")
        anna.set("""{"livePins":false}""")
        world.start(anna, ben)
        world.pass(3_000)
        assertNull(anna.pin(1, 9.0))
        world.pass(500)
        cleo.disconnect(); cleo.connect()
        assertTrue(listOf(anna, ben, cleo).all { it.pins().isEmpty() } && cleo.snapshotPins().isEmpty())
    }

    @Test
    fun `wrong guesses are refused`() {
        world.lobby("SCHNEAGGGUESS_LIVE", anna, ben, cleo)
        cleo.send("""{"type":"setRole","role":"SPECTATOR"}""")
        world.start(anna, ben)
        assertEquals("WRONG_ROUND", anna.guess(1), "before the round starts")
        world.pass(3_000)
        assertEquals("NOT_PLAYER", cleo.guess(1))
        assertEquals("WRONG_ROUND", anna.guess(2))
        assertEquals("WRONG_ROUND", anna.next(1))
        assertEquals("BAD_GUESS", anna.game("""{"t":"guess","round":1,"lat":91,"long":0}"""))
        assertEquals("BAD_GUESS", anna.game("""{"t":"guess","round":1,"lat":0,"long":-180.1}"""))
        listOf("""{}""", """{"t":"guess"}""", """{"t":"guess","round":"1","lat":1,"long":1}""", """{"t":"guess","round":1,"lat":null,"long":1}""",
            """{"t":"guess","round":1,"lat":1e999,"long":1}""", """{"t":"fly"}""", """{"t":7}""").forEach { assertEquals("BAD_MESSAGE", anna.game(it), it) }
        assertNull(anna.guess(1))
        assertEquals("ALREADY_GUESSED", anna.guess(1))
        ben.guess(1)
        assertEquals("WRONG_ROUND", ben.guess(2))
        assertEquals("RUNNING", anna.phase)
    }

    @Test
    fun `a round ends by time, a late guess still counts for a second`() {
        world.lobby("SCHNEAGGGUESS_LIVE", anna, ben)
        anna.set("""{"roundSeconds":"30"}""")
        world.start(anna, ben)
        world.pass(3_000 + 30_000 + 900)
        assertEquals(0, anna.games("roundEnd").size)
        assertNull(anna.guess(1))
        world.pass(100)
        val end = anna.ended(1)
        assertEquals(30_000, end.get("guesses").of(anna).get("timeMillis").longValue())
        assertEquals(0, end.get("guesses").of(ben).get("points").intValue())
        assertTrue(end.get("guesses").of(ben).get("lat").isNull)
        world.pass(11_900)
        assertEquals(1, anna.games("roundStart").size)
        world.pass(200)
        assertEquals(2, anna.games("roundStart").size)
    }

    @Test
    fun `the break after a fast round is short`() {
        for ((seconds, pause) in listOf("10" to 6_000L, "20" to 6_000L, "30" to 12_000L)) LiveSchneaggguessTest().run {
            world.lobby("SCHNEAGGGUESS_LIVE", anna, ben)
            anna.set("""{"roundSeconds":"$seconds"}""")
            world.start(anna, ben)
            world.pass(4_000)
            anna.guess(1)
            ben.guess(1)
            assertEquals(world.time + pause, anna.ended(1).get("nextAt").longValue(), seconds)
        }
    }

    @Test
    fun `rush leaves 15 seconds after the first guess, never more than before`() {
        world.lobby("SCHNEAGGGUESS_LIVE", anna, ben, cleo)
        anna.set("""{"rush":true}""")
        world.start(anna, ben, cleo)
        world.pass(5_000)
        val endsAt = world.time + 15_000
        anna.guess(1)
        assertEquals(endsAt, ben.games("guessed").single().get("endsAt").longValue())
        world.pass(5_000)
        ben.guess(1)
        assertEquals(endsAt, ben.games("guessed").last().get("endsAt").longValue())
    }

    @Test
    fun `nobody waits for a player who is gone`() {
        world.lobby("SCHNEAGGGUESS_LIVE", anna, ben, cleo)
        world.start(anna, ben, cleo)
        world.pass(4_000)
        anna.guess(1)
        ben.disconnect()
        assertEquals(0, anna.games("roundEnd").size)
        cleo.send("""{"type":"leaveLobby"}""")
        world.pass(9_900)
        assertEquals(0, anna.games("roundEnd").size, "a short connection loss does not cost the round")
        world.pass(200)
        assertEquals(0, anna.ended(1).get("guesses").of(ben).get("points").intValue())
        anna.next(1)
        assertEquals(2, anna.games("roundStart").size)
        ben.connect()
        val snapshot = ben.games("snapshot").single()
        assertEquals(listOf(2, 1), listOf(snapshot.get("round").intValue(), snapshot.get("lastRoundEnd").get("round").intValue()))
    }

    @Test
    fun `equal points - the faster one wins, everything equal - both win`() {
        fun play(benLater: Long): JsonNode {
            world.start(anna, ben)
            for (round in 1..5) {
                world.pass(4_000)
                anna.guess(round)
                world.pass(benLater)
                ben.guess(round)
                anna.next(round); ben.next(round)
            }
            return anna.games("matchEnd").last()
        }
        world.lobby("SCHNEAGGGUESS_LIVE", anna, ben)
        assertEquals(listOf(anna.hex), play(100).winners())
        anna.send("""{"type":"toLobby"}""")
        assertEquals(setOf(anna.hex, ben.hex), play(0).winners().toSet())
    }

    @Test
    fun `alone it is practice without a board entry, and nobody wins without a guess`() {
        world.lobby("SCHNEAGGGUESS_LIVE", anna)
        anna.set("""{"roundSeconds":"30"}""")
        world.start(anna)
        world.pass(5 * 47_000)
        val end = anna.games("matchEnd").single()
        assertEquals(0, end.winners().size)
        assertEquals(false, end.get("countsForHighscore").booleanValue())
        verify { world.results.write(emptyList()) }
    }

    @Test
    fun `a duel ends when one is left`() {
        world.lobby("SCHNEAGGGUESS_LIVE", anna, ben, cleo)
        anna.set("""{"mode":"DUEL"}""")
        world.start(anna, ben, cleo)
        assertEquals(6_000, anna.games("roundStart").single().get("standings").of(ben).get("health").intValue())
        fun round(number: Int, vararg guessing: LivePlayer) {
            world.pass(4_000)
            guessing.forEach { assertNull(it.guess(number, if (it === cleo) 200.0 else 0.0)) }
        }
        ben.disconnect() // never guesses: 5000 damage per round
        round(1, anna, cleo)
        world.pass(6_100)
        assertEquals(1_000, anna.ended(1).get("standings").of(ben).get("health").intValue())
        assertEquals(5_000, anna.ended(1).get("guesses").of(ben).get("damage").intValue())
        ben.connect()
        listOf(anna, ben, cleo).forEach { it.next(1) }
        world.pass(4_000)
        listOf(anna, cleo).forEach { it.guess(2) }
        ben.guess(2, 500_000.0)
        assertEquals(true, anna.ended(2).get("standings").of(ben).get("eliminated").booleanValue())
        val lobbyId = ben.lobby.get("lobbyId").stringValue()
        ben.send("""{"type":"leaveLobby"}""")
        world.pass(600)
        assertEquals("SPECTATOR", ben.joinAs, "out in the duel: only watching is left")
        ben.send("""{"type":"joinLobby","lobbyId":"$lobbyId"}""")
        // Nobody waits for him
        anna.next(2); cleo.next(2)
        world.pass(4_000)
        assertEquals("ELIMINATED", ben.guess(3))
        anna.guess(3); cleo.guess(3, 500_000.0)
        assertEquals(2, ben.ended(3).get("guesses").size())
        anna.next(3); cleo.next(3)
        world.pass(4_000)
        assertEquals(1.5, anna.games("roundStart").last().get("multiplier").doubleValue())
        anna.guess(4); cleo.guess(4, 500_000.0)
        val end = ben.games("matchEnd").single()
        assertEquals(listOf(anna.hex), end.winners())
        assertEquals(listOf(anna.hex, cleo.hex, ben.hex), end.get("standings").toList().map { it.get("userId").stringValue() })
        assertEquals(listOf(1, 2, 3), end.get("standings").toList().map { it.get("place").intValue() })
        assertEquals(false, end.get("countsForHighscore").booleanValue())
        verify { world.results.write(emptyList()) }
    }

    @Test
    fun `a duel is decided by health after ten rounds, alone it runs through`() {
        world.lobby("SCHNEAGGGUESS_LIVE", anna, ben)
        anna.set("""{"mode":"DUEL"}""")
        world.start(anna, ben)
        for (round in 1..10) {
            world.pass(4_000)
            anna.guess(round, if (round == 1) 100.0 else 0.0); ben.guess(round)
            anna.next(round); ben.next(round)
        }
        assertEquals(listOf(ben.hex), anna.games("matchEnd").single().winners())

        world.lobby("SCHNEAGGGUESS_LIVE", cleo)
        cleo.set("""{"mode":"DUEL"}""")
        world.start(cleo)
        for (round in 1..10) {
            world.pass(4_000)
            cleo.guess(round)
            cleo.next(round)
        }
        assertEquals(10, cleo.games("roundEnd").size)
    }

    @Test
    fun `without photos or regions there is no match`() {
        world.lobby("SCHNEAGGGUESS_LIVE", anna, ben)
        photos.available = false
        world.start(anna, ben)
        assertEquals("LOBBY", ben.phase)
        assertEquals("PHOTOS_UNAVAILABLE", ben.last("error").get("code").stringValue())
        assertEquals(0, world.runningTimers)

        listed.remove("AT-8")
        world.time += 61_000
        definition.refreshSettings()
        listOf(anna, ben).forEach { it.send("""{"type":"setReady","ready":true}""") }
        assertEquals("NO_REGION", anna.send("""{"type":"start"}"""))
        assertEquals("BAD_SETTINGS", anna.send("""{"type":"setSettings","settings":{"region":"AT-9"}}"""))
    }

    private companion object {
        const val LAT = 47.4125
        const val LONG = 9.7421
    }
}
