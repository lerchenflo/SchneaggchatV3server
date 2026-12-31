package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.schneaggguess.MapillaryClient
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.MapillaryClient.Recognition
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.PhotoContent
import com.lerchenflo.schneaggchatv3server.schneaggmap.model.LatLong
import com.lerchenflo.schneaggchatv3server.util.GeoBounds
import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

/** [MapillaryClient] against a fake Mapillary on localhost (answers shaped like the API v4 documentation). */
class MapillaryClientTest {

    private data class Received(val pathAndQuery: String, val authorization: String?)

    private val received = ConcurrentLinkedQueue<Received>()

    /** Path (without query) to status and body. Unknown paths answer 500. */
    private val answers = mutableMapOf<String, Pair<Int, String>>()

    /** Images Mapillary still publishes, by id, as returned for `image_ids`; null answers 500. */
    @Volatile
    private var published: Map<String, String>? = emptyMap()

    /** That many calls get no answer in time. */
    private val unanswered = AtomicInteger(0)

    /** That many calls answer 503. */
    private val unavailable = AtomicInteger(0)

    private val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        // A call left unanswered must not hold up the next one
        executor = Executors.newVirtualThreadPerTaskExecutor()
        createContext("/") { exchange ->
            received += Received(exchange.requestURI.toString(), exchange.requestHeaders.getFirst("Authorization"))
            if (unanswered.getAndDecrement() > 0) Thread.sleep(UNANSWERED_MILLIS)
            val (status, body) = answer(exchange.requestURI.path, exchange.requestURI.query.orEmpty())
            val bytes = body.toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
            exchange.close()
        }
        start()
    }

    private fun answer(path: String, query: String): Pair<Int, String> {
        if (unavailable.getAndDecrement() > 0) return 503 to "Service Unavailable"
        val failure = 500 to """{"error":{"message":"boom","code":1}}"""
        val requestedIds = Regex("image_ids=([^&]*)").find(query)?.groupValues?.get(1)?.split(",")
        if (path != "/images" || requestedIds == null) return answers[path] ?: failure
        val images = published ?: return failure
        return 200 to requestedIds.mapNotNull { images[it] }.joinToString(",", """{"data":[""", "]}")
    }

    private val apiUrl = "http://127.0.0.1:${server.address.port}"
    private val client = MapillaryClient(accessToken = TOKEN, apiUrl = apiUrl).apply { retryPause = Duration.ZERO }

    private val dornbirn = GeoBounds(south = 47.40, west = 9.70, north = 47.45, east = 9.75)

    @AfterEach
    fun stop() = server.stop(0)

    @Test
    fun `a search sends the box as west, south, east, north and the token only in the header`() {
        answers["/images"] = 200 to """{"data":[]}"""

        assertEquals(emptyList(), client.searchImages(dornbirn, limit = 50))

        val request = received.single()
        assertTrue(request.pathAndQuery.startsWith("/images?bbox=9.7,47.4,9.75,47.45&"), request.pathAndQuery)
        assertTrue(request.pathAndQuery.contains("limit=50"))
        assertEquals("OAuth $TOKEN", request.authorization)
        assertTrue(TOKEN !in request.pathAndQuery)
    }

    @Test
    fun `a search prefers the corrected position and angle, tells panoramas and skips images without a position`() {
        answers["/images"] = 200 to """{"data":[
            {"id":"111","computed_geometry":{"type":"Point","coordinates":[9.71,47.41]},"geometry":{"type":"Point","coordinates":[9.0,47.0]},"creator":{"username":"anna","id":"7"},"is_pano":true,"camera_type":"spherical","computed_compass_angle":157.06,"compass_angle":69.9},
            {"id":"222","geometry":{"type":"Point","coordinates":[9.72,47.42]},"compass_angle":-10.0},
            {"id":"333"},
            {"id":"../444","geometry":{"type":"Point","coordinates":[9.73,47.43]}},
            {"id":"555","geometry":{"type":"Point","coordinates":[47.44,9.74,3.0]},"computed_compass_angle":360.0},
            {"id":"666","geometry":{"type":"Point","coordinates":[9.75,47.45]}}
        ]}"""

        val images = client.searchImages(dornbirn, limit = 50)

        assertEquals(
            listOf(
                MapillaryClient.MapillaryImage("111", LatLong(lat = 47.41, long = 9.71), "anna", panorama = true, compassAngle = 157.06),
                MapillaryClient.MapillaryImage("222", LatLong(lat = 47.42, long = 9.72), "", panorama = false, compassAngle = 350.0),
                MapillaryClient.MapillaryImage("555", LatLong(lat = 9.74, long = 47.44), "", panorama = false, compassAngle = 0.0),
                MapillaryClient.MapillaryImage("666", LatLong(lat = 47.45, long = 9.75), "", panorama = false, compassAngle = null),
            ),
            images,
        )
    }

    @Test
    fun `a search that gave up is empty, a failed one is unknown`() {
        answers["/images"] = 500 to """{"error":{"message":"Please reduce the amount of data you're asking for","code":100}}"""
        assertEquals(emptyList(), client.searchImages(dornbirn, limit = 50))
        assertEquals(1, received.size)

        answers["/images"] = 400 to """{"error":{"message":"Application request limit reached","type":"OAuthException","is_transient":true,"code":4}}"""
        assertNull(client.searchImages(dornbirn, limit = 50))

        answers["/images"] = 200 to "not json"
        assertNull(client.searchImages(dornbirn, limit = 50))
    }

    @Test
    fun `boxes larger than Mapillary allows are refused before asking`() {
        assertFailsWith<IllegalArgumentException> {
            client.searchImages(GeoBounds(south = 47.0, west = 9.5, north = 47.2, east = 9.7), limit = 50)
        }
        assertFailsWith<IllegalArgumentException> { client.searchImages(dornbirn, limit = 5001) }
        assertTrue(received.isEmpty())
    }

    @Test
    fun `photo URLs expire when the CDN says, images no longer published are left out`() {
        val url = "https://scontent.example/t.jpg?stp=x&oh=00_A&oe=67A1B2C3"
        published = mapOf("111" to """{"id":"111","thumb_2048_url":"$url"}""")

        val urls = client.photoUrls(listOf("111", "222", "111"))

        assertEquals(mapOf("111" to MapillaryClient.PhotoUrl(url, Instant.fromEpochSeconds(0x67A1B2C3))), urls)
        val request = received.single()
        assertTrue(request.pathAndQuery.startsWith("/images?image_ids=111,222&fields="), request.pathAndQuery)
        assertEquals("OAuth $TOKEN", request.authorization)
        assertTrue(TOKEN !in request.pathAndQuery)
    }

    @Test
    fun `a photo URL without expiry lives one day`() {
        val now = Instant.fromEpochSeconds(1_800_000_000)
        client.clock = object : Clock {
            override fun now() = now
        }
        published = mapOf("111" to """{"id":"111","thumb_2048_url":"https://scontent.example/t.jpg"}""")

        assertEquals(now + 1.days, client.photoUrls(listOf("111"))?.get("111")?.expiresAt)
    }

    @Test
    fun `many images are asked 100 at a time`() {
        val ids = (1..250).map { it.toString() }
        published = ids.associateWith { """{"id":"$it","thumb_2048_url":"https://scontent.example/$it.jpg"}""" }

        assertEquals(ids.toSet(), client.photoUrls(ids)?.keys)
        assertEquals(listOf(100, 100, 50), received.map { Regex("image_ids=([^&]*)").find(it.pathAndQuery)!!.groupValues[1].split(",").size })
    }

    @Test
    fun `a failed call makes the whole answer unknown`() {
        published = null

        assertNull(client.photoUrls(listOf("111")))
    }

    @Test
    fun `a search without an answer in time is tried once more`() {
        client.requestTimeout = 200.milliseconds
        answers["/images"] = 200 to """{"data":[]}"""

        unanswered.set(1)
        assertEquals(emptyList(), client.searchImages(dornbirn, limit = 50))
        assertEquals(2, received.size)

        received.clear()
        unanswered.set(2)
        assertNull(client.searchImages(dornbirn, limit = 50))
        assertEquals(2, received.size)
    }

    @Test
    fun `photo URLs are only asked again when no player waits`() {
        published = mapOf("111" to """{"id":"111","thumb_2048_url":"https://scontent.example/t.jpg"}""")

        unavailable.set(1)
        assertNull(client.photoUrls(listOf("111")))
        assertEquals(1, received.size)

        received.clear()
        unavailable.set(1)
        assertEquals(setOf("111"), client.photoUrls(listOf("111"), retry = true)?.keys)
        assertEquals(2, received.size)
    }

    @Test
    fun `a recognition call Mapillary refused for a moment is tried once more`() {
        published = mapOf("1" to """{"id":"1","detections":{"data":[{"value":"nature--snow","id":"9"}]}}""")
        unavailable.set(1)

        assertEquals(setOf("1"), client.recognise(listOf("1"))?.keys)
        assertEquals(2, received.size)
    }

    @Test
    fun `the token works when Mapillary answers, a wrong one is asked only once`() {
        answers["/images"] = 200 to """{"data":[]}"""
        assertTrue(client.tokenWorks())

        received.clear()
        answers["/images"] = 500 to """{"error":{"message":"Invalid OAuth 2.0 Access Token","type":"MLYApiException","code":190}}"""
        assertFalse(client.tokenWorks())
        assertEquals(1, received.size)
    }

    private fun imageWith(id: String, vararg detections: Pair<String, String?>): String {
        val data = detections.joinToString(",") { (value, geometry) -> """{"value":"$value","geometry":${geometry?.let { "\"$it\"" }},"id":"9"}""" }
        return """{"id":"$id","detections":{"data":[$data]}}"""
    }

    @Test
    fun `snow without a road is a ski slope`() {
        published = mapOf(
            "1" to imageWith("1", "nature--snow" to null, "nature--sky" to null),
            "2" to imageWith("2", "nature--snow" to null, "construction--flat--road" to null),
            "3" to imageWith("3", "nature--sky" to null),
            "4" to """{"id":"4"}""",
        )

        val recognised = client.recognise(listOf("1", "2", "3", "4", "5"))!!

        assertEquals(setOf("1"), recognised.filterValues { it.isSkiSlope }.keys)
        assertEquals(setOf("1", "2", "3", "4"), recognised.keys)
        assertEquals(listOf("/images?image_ids=1,2,3,4,5&fields=id,detections.value,detections.geometry"), received.map { it.pathAndQuery })
    }

    @Test
    fun `buildings count from 1 percent of the picture, without them the landscape decides`() {
        val building = "construction--structure--building"
        val half = rectangleGeometry(0.1, 0.06)
        published = mapOf(
            "1" to imageWith("1", building to rectangleGeometry(0.3, 0.2), "nature--sky" to null),
            // Two of 0.6 % each
            "2" to imageWith("2", building to half, building to half, "nature--vegetation" to null),
            "3" to imageWith("3", building to half, "nature--vegetation" to rectangleGeometry(0.5, 0.5)),
            "4" to imageWith("4", "construction--flat--road" to null),
            "5" to imageWith("5", "object--traffic-sign--front" to rectangleGeometry(0.2, 0.2)),
            "6" to """{"id":"6"}""",
        )

        assertEquals(
            mapOf(
                "1" to PhotoContent.BUILDINGS, "2" to PhotoContent.BUILDINGS, "3" to PhotoContent.NATURE,
                "4" to PhotoContent.NATURE, "5" to PhotoContent.UNKNOWN, "6" to PhotoContent.UNKNOWN,
            ).mapValues { Recognition(it.value, isSkiSlope = false) },
            client.recognise((1..6).map { "$it" }),
        )
    }

    @Test
    fun `a failed recognition call is null and takes at most 50 photos`() {
        published = null

        assertNull(client.recognise(listOf("1")))
        assertFailsWith<IllegalArgumentException> { client.recognise((1..51).map { "$it" }) }
    }

    @Test
    fun `ids that are no Mapillary ids never reach the query`() {
        published = mapOf("111" to """{"id":"111","thumb_2048_url":"https://scontent.example/t.jpg"}""")

        assertEquals(setOf("111"), client.photoUrls(listOf("111", "../images", "1&x=2"))?.keys)
        assertEquals(listOf("/images?image_ids=111&fields=id,thumb_2048_url"), received.map { it.pathAndQuery })
    }

    @Test
    fun `without a token nothing is asked`() {
        val unconfigured = MapillaryClient(accessToken = "", apiUrl = apiUrl)

        assertNull(unconfigured.searchImages(dornbirn, limit = 50))
        assertNull(unconfigured.photoUrls(listOf("111")))
        assertTrue(received.isEmpty())
    }

    @Test
    fun `an unreachable Mapillary is unknown`() {
        val unreachable = MapillaryClient(accessToken = TOKEN, apiUrl = "http://127.0.0.1:1")

        assertNull(unreachable.searchImages(dornbirn, limit = 50))
        assertNull(unreachable.photoUrls(listOf("111")))
    }

    private companion object {
        const val TOKEN = "MLY|test-token"
        const val UNANSWERED_MILLIS = 1_000L
    }
}
