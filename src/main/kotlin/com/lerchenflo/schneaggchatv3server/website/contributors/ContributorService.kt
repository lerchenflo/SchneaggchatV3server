package com.lerchenflo.schneaggchatv3server.website.contributors

import com.lerchenflo.schneaggchatv3server.util.AppLogger
import com.lerchenflo.schneaggchatv3server.util.Json
import com.lerchenflo.schneaggchatv3server.website.contributors.model.ContributionTotals
import com.lerchenflo.schneaggchatv3server.website.contributors.model.ContributorListResponse
import com.lerchenflo.schneaggchatv3server.website.contributors.model.ContributorResponse
import com.lerchenflo.schneaggchatv3server.website.contributors.model.GithubContributorStats
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.toJavaDuration

/**
 * Contributor numbers of the client and the server repository for the statistics page. The server asks
 * GitHub, not the visitor's browser, so GitHub never sees the visitors and the page needs no GitHub
 * address in its Content-Security-Policy.
 *
 * The copy is kept for [MAX_AGE]. The first visitor after that waits until GitHub answered; visitors
 * at the same moment wait for that one fetch instead of starting their own. When GitHub fails, the last
 * list stays and the next try is [RETRY_AFTER_FAILURE] later, so a GitHub outage doesn't make every
 * visitor wait. Kept in memory only: after a restart the first visitor waits.
 *
 * @param apiUrl GitHub's API, the tests point it to a fake or a closed port
 * @param avatarUrl pictures are only loaded from below this address
 */
@Service
class ContributorService(
    @Value("\${github.api-url}") private val apiUrl: String,
    @Value("\${github.avatar-url}") private val avatarUrl: String,
) {

    /** Replaced in tests to move time forward. */
    internal var clock: Clock = Clock.System

    private class Snapshot(val fetchedAt: Instant, val contributors: List<ContributorResponse>)

    /** Totals of one account while the repositories are added up. */
    private class Sums(val login: String, val avatarUrl: String?) {
        var lifetime = ContributionTotals(0, 0, 0)
        var recent = ContributionTotals(0, 0, 0)
    }

    private val http: HttpClient = HttpClient.newBuilder()
        .connectTimeout(CONNECT_TIMEOUT.toJavaDuration())
        .followRedirects(HttpClient.Redirect.NEVER)
        .build()

    private val refreshLock = ReentrantLock()

    @Volatile
    private var snapshot: Snapshot? = null

    @Volatile
    private var lastFailedAt: Instant? = null

    fun page(): ContributorListResponse {
        if (needsRefresh()) {
            // A visitor who waited for another one's fetch finds a fresh copy and doesn't fetch again
            if (refreshLock.tryLock(MAX_WAIT_FOR_OTHER_FETCH.inWholeSeconds, TimeUnit.SECONDS)) {
                try {
                    if (needsRefresh()) refresh()
                } finally {
                    refreshLock.unlock()
                }
            }
        }

        val current = snapshot
        return ContributorListResponse(
            updatedAt = current?.fetchedAt?.toEpochMilliseconds(),
            contributors = current?.contributors ?: emptyList(),
        )
    }

    private fun needsRefresh(): Boolean {
        val now = clock.now()
        val current = snapshot
        if (current != null && now - current.fetchedAt < MAX_AGE) return false
        val failed = lastFailedAt
        return failed == null || now - failed >= RETRY_AFTER_FAILURE
    }

    private fun refresh() {
        val now = clock.now()
        val perRepo = REPOSITORIES.map { repo ->
            fetchStats(repo) ?: run {
                lastFailedAt = now
                return
            }
        }

        // A picture that can't be loaded this time keeps the one of the last copy
        val previousAvatars = snapshot?.contributors?.associate { it.login to it.avatar }.orEmpty()
        val contributors = merge(perRepo, now).map { sums ->
            ContributorResponse(
                login = sums.login,
                profileUrl = profileUrl(sums.login),
                avatar = sums.avatarUrl?.let(::fetchAvatar) ?: previousAvatars[sums.login],
                lifetime = sums.lifetime,
                recent = sums.recent,
            )
        }

        snapshot = Snapshot(now, contributors)
        lastFailedAt = null
    }

    /**
     * GitHub computes these numbers in the background and answers 202 until they are ready, so it is
     * asked again a few times. Null when there is no list in the end.
     */
    private fun fetchStats(repository: String): List<GithubContributorStats>? {
        val request = HttpRequest.newBuilder(URI.create("$apiUrl/repos/$repository/stats/contributors"))
            .timeout(REQUEST_TIMEOUT.toJavaDuration())
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", USER_AGENT)
            .GET()
            .build()

        repeat(STATS_ATTEMPTS) { attempt ->
            if (attempt > 0) Thread.sleep(STATS_RETRY_DELAY.inWholeMilliseconds)

            val response = try {
                http.send(request, HttpResponse.BodyHandlers.ofByteArray())
            } catch (e: Exception) {
                AppLogger.warn("GitHub contributors of $repository not loaded: ${e.message}", tag = "load_github_contributors_failed")
                return null
            }

            when (response.statusCode()) {
                200 -> return try {
                    Json.mapper.readValue(response.body(), Array<GithubContributorStats>::class.java).toList()
                } catch (e: Exception) {
                    AppLogger.warn("GitHub contributors of $repository unreadable: ${e.message}", tag = "read_github_contributors_failed")
                    null
                }
                204 -> return emptyList() // a repository without commits
                202 -> Unit // still computing, ask again
                else -> {
                    AppLogger.warn("GitHub contributors of $repository: status ${response.statusCode()}", tag = "load_github_contributors_failed")
                    return null
                }
            }
        }

        AppLogger.warn("GitHub contributors of $repository: still being computed after $STATS_ATTEMPTS tries", tag = "load_github_contributors_failed")
        return null
    }

    /** Both repositories added up per account. Commits of no GitHub account and odd logins are left out. */
    private fun merge(perRepo: List<List<GithubContributorStats>>, now: Instant): List<Sums> {
        val recentSince = (now - RECENT_WINDOW).epochSeconds
        val byLogin = linkedMapOf<String, Sums>()

        perRepo.flatten().forEach { entry ->
            val author = entry.author ?: return@forEach
            val login = author.login?.takeIf { LOGIN.matches(it) } ?: return@forEach
            val sums = byLogin.getOrPut(login) { Sums(login, author.avatarUrl) }

            entry.weeks.forEach { week ->
                sums.lifetime = sums.lifetime.plus(week.a, week.d, week.c)
                // A week counts as recent while any of its days is in the window
                if (week.w + WEEK_SECONDS >= recentSince) {
                    sums.recent = sums.recent.plus(week.a, week.d, week.c)
                }
            }
        }
        return byLogin.values.toList()
    }

    private fun ContributionTotals.plus(added: Long, removed: Long, commits: Long) =
        ContributionTotals(this.added + added, this.removed + removed, this.commits + commits)

    /** Bots ("dependabot[bot]") have their page under /apps. */
    private fun profileUrl(login: String): String =
        if (login.endsWith(BOT_SUFFIX)) "https://github.com/apps/${login.removeSuffix(BOT_SUFFIX)}"
        else "https://github.com/$login"

    /**
     * The picture as a data address, small ([AVATAR_SIZE] pixels). Only from below [avatarUrl] and
     * only real pictures: the address comes from GitHub's answer. Null when it fails.
     */
    private fun fetchAvatar(address: String): String? {
        val uri = try {
            URI.create(address)
        } catch (e: Exception) {
            return null
        }
        if (!address.startsWith("$avatarUrl/") || uri.rawFragment != null) return null

        val sized = URI.create(address + (if (uri.rawQuery == null) "?" else "&") + "s=$AVATAR_SIZE")
        val request = HttpRequest.newBuilder(sized)
            .timeout(REQUEST_TIMEOUT.toJavaDuration())
            .header("User-Agent", USER_AGENT)
            .GET()
            .build()

        return try {
            val response = http.send(request, HttpResponse.BodyHandlers.ofByteArray())
            val type = response.headers().firstValue("Content-Type").orElse("").substringBefore(';').trim().lowercase()
            val body = response.body()
            if (response.statusCode() != 200 || type !in AVATAR_TYPES || body.isEmpty() || body.size > AVATAR_MAX_BYTES) {
                AppLogger.warn("GitHub picture $address not used: status ${response.statusCode()}, $type, ${body.size} bytes", tag = "load_github_avatar_failed")
                null
            } else {
                "data:$type;base64," + Base64.getEncoder().encodeToString(body)
            }
        } catch (e: Exception) {
            AppLogger.warn("GitHub picture $address not loaded: ${e.message}", tag = "load_github_avatar_failed")
            null
        }
    }

    private companion object {
        val REPOSITORIES = listOf("lerchenflo/SchneaggchatV3server", "lerchenflo/SchneaggchatV3")
        const val USER_AGENT = "Schneaggchat-Server"

        val MAX_AGE = 1.hours
        val RETRY_AFTER_FAILURE = 5.minutes
        val MAX_WAIT_FOR_OTHER_FETCH = 40.seconds
        val RECENT_WINDOW = 14.days
        const val WEEK_SECONDS = 7L * 24 * 60 * 60

        const val STATS_ATTEMPTS = 6
        val STATS_RETRY_DELAY = 2.seconds
        val CONNECT_TIMEOUT = 5.seconds
        val REQUEST_TIMEOUT = 10.seconds

        const val AVATAR_SIZE = 96
        const val AVATAR_MAX_BYTES = 256 * 1024
        val AVATAR_TYPES = setOf("image/png", "image/jpeg", "image/gif", "image/webp")

        /** GitHub logins: letters, digits and hyphens, up to 39 characters; apps end in "[bot]". */
        const val BOT_SUFFIX = "[bot]"
        val LOGIN = Regex("^[A-Za-z0-9-]{1,39}(\\[bot])?$")
    }
}
