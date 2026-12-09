@file:OptIn(ExperimentalTime::class)

package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.website.contributors.ContributorService
import com.lerchenflo.schneaggchatv3server.website.contributors.model.ContributionTotals
import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * Unit tests for [ContributorService] against a fake GitHub on localhost: adding up both repositories,
 * GitHub's 202 while it computes, the pictures, the one-hour copy and the pause after a failure.
 */
class ContributorServiceTest {

    private class TestClock(var now: Instant) : Clock {
        override fun now(): Instant = now
        fun advance(by: Duration) {
            now += by
        }
    }

    private val start = Instant.fromEpochSeconds(1_800_000_000)
    private val clock = TestClock(start)
    private val requests = ConcurrentHashMap<String, AtomicInteger>()

    /** Status of both stats routes; 202 is answered once, then the list. */
    @Volatile
    private var statsStatus = 200

    @Volatile
    private var firstAnswerComputing = false

    private val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 1, 2, 3)

    private val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { exchange ->
            val path = exchange.requestURI.path
            val count = requests.computeIfAbsent(path) { AtomicInteger() }.incrementAndGet()
            val (status, type, body) = answer(path, exchange.requestURI.query, count)
            exchange.responseHeaders.add("Content-Type", type)
            exchange.sendResponseHeaders(status, if (body.isEmpty()) -1 else body.size.toLong())
            if (body.isNotEmpty()) exchange.responseBody.use { it.write(body) }
            exchange.close()
        }
        start()
    }

    private val base = "http://127.0.0.1:${server.address.port}"

    private val service = ContributorService(apiUrl = base, avatarUrl = base).also { it.clock = clock }

    @AfterEach
    fun stop() = server.stop(0)

    private fun week(daysAgo: Int, added: Int, removed: Int, commits: Int) =
        """{"w": ${(start - daysAgo.days).epochSeconds}, "a": $added, "d": $removed, "c": $commits}"""

    private fun answer(path: String, query: String?, count: Int): Triple<Int, String, ByteArray> = when (path) {
        "/repos/lerchenflo/SchneaggchatV3server/stats/contributors" -> when {
            statsStatus != 200 -> Triple(statsStatus, "application/json", "{}".toByteArray())
            firstAnswerComputing && count == 1 -> Triple(202, "application/json", "{}".toByteArray())
            else -> Triple(200, "application/json", """[
                {"author": {"login": "alice", "avatar_url": "$base/u/1?v=4"},
                 "weeks": [${week(100, 100, 10, 5)}, ${week(3, 7, 1, 2)}]},
                {"author": {"login": "dependabot[bot]", "avatar_url": "https://evil.example/bot.png"},
                 "weeks": [${week(50, 4, 4, 1)}]},
                {"author": null, "weeks": [${week(2, 999, 999, 9)}]},
                {"author": {"login": "<img src=x>", "avatar_url": "$base/u/9"}, "weeks": [${week(2, 5, 5, 5)}]}
            ]""".toByteArray())
        }
        "/repos/lerchenflo/SchneaggchatV3/stats/contributors" -> when {
            statsStatus != 200 -> Triple(statsStatus, "application/json", "{}".toByteArray())
            else -> Triple(200, "application/json", """[
                {"author": {"login": "alice", "avatar_url": "$base/u/1?v=4"}, "weeks": [${week(30, 1, 1, 1)}]},
                {"author": {"login": "bob", "avatar_url": "$base/u/2"}, "weeks": [${week(1, 3, 0, 1)}]}
            ]""".toByteArray())
        }
        "/u/1" -> if (query == "v=4&s=96") Triple(200, "image/png", png) else Triple(404, "text/plain", ByteArray(0))
        "/u/2" -> Triple(200, "text/html", "<html></html>".toByteArray())
        else -> Triple(404, "text/plain", ByteArray(0))
    }

    private fun requestsTo(path: String) = requests[path]?.get() ?: 0

    @Test
    @DisplayName("both repositories are added up per account, 202 is asked again, odd entries are left out")
    fun mergesBothRepositories() {
        firstAnswerComputing = true

        val page = service.page()

        assertEquals(start.toEpochMilliseconds(), page.updatedAt)
        assertEquals(2, requestsTo("/repos/lerchenflo/SchneaggchatV3server/stats/contributors"))
        val byLogin = page.contributors.associateBy { it.login }
        assertEquals(setOf("alice", "dependabot[bot]", "bob"), byLogin.keys)

        val alice = byLogin.getValue("alice")
        assertEquals(ContributionTotals(108, 12, 8), alice.lifetime)
        assertEquals(ContributionTotals(7, 1, 2), alice.recent)
        assertEquals("https://github.com/alice", alice.profileUrl)
        assertEquals("data:image/png;base64," + Base64.getEncoder().encodeToString(png), alice.avatar)

        val bot = byLogin.getValue("dependabot[bot]")
        assertEquals(ContributionTotals(0, 0, 0), bot.recent)
        assertEquals("https://github.com/apps/dependabot", bot.profileUrl)
        assertNull(bot.avatar, "a picture from another host is not loaded")

        assertNull(byLogin.getValue("bob").avatar, "a picture that is no image is not used")
        assertEquals(ContributionTotals(3, 0, 1), byLogin.getValue("bob").recent)
        assertEquals(0, requestsTo("/u/9"), "an odd login is left out before its picture is loaded")
    }

    @Test
    @DisplayName("the copy is kept for an hour, then GitHub is asked again")
    fun keepsTheCopyForAnHour() {
        service.page()
        clock.advance(59.minutes)
        service.page()
        assertEquals(1, requestsTo("/repos/lerchenflo/SchneaggchatV3/stats/contributors"))

        clock.advance(2.minutes)
        val page = service.page()
        assertEquals(2, requestsTo("/repos/lerchenflo/SchneaggchatV3/stats/contributors"))
        assertEquals(clock.now.toEpochMilliseconds(), page.updatedAt)
    }

    @Test
    @DisplayName("when GitHub fails the last list stays, and the next try is 5 minutes later")
    fun keepsTheLastListWhenGithubFails() {
        val first = service.page()
        statsStatus = 500
        clock.advance(61.minutes)

        val stale = service.page()
        assertEquals(first, stale)
        assertEquals(2, requestsTo("/repos/lerchenflo/SchneaggchatV3server/stats/contributors"))

        clock.advance(4.minutes)
        service.page()
        assertEquals(2, requestsTo("/repos/lerchenflo/SchneaggchatV3server/stats/contributors"), "no new try within 5 minutes")

        statsStatus = 200
        clock.advance(2.minutes)
        val fresh = service.page()
        assertEquals(clock.now.toEpochMilliseconds(), fresh.updatedAt)
    }

    @Test
    @DisplayName("without any answer from GitHub the list is empty")
    fun emptyWithoutGithub() {
        statsStatus = 403
        val page = service.page()
        assertNull(page.updatedAt)
        assertTrue(page.contributors.isEmpty())
    }
}
