package com.lerchenflo.schneaggchatv3server.website.contributors.model

import com.fasterxml.jackson.annotation.JsonProperty

/**
 * Answer of `/public/contributors` for the statistics page.
 *
 * @param updatedAt when the server last got the numbers from GitHub (epoch millis), null when it never did
 * @param contributors empty when GitHub never answered since the server started
 */
data class ContributorListResponse(
    val updatedAt: Long?,
    val contributors: List<ContributorResponse>,
)

/**
 * One GitHub account, both repositories added up.
 *
 * @param avatar the profile picture as a `data:image/...;base64,` address, so the page loads nothing
 * from GitHub; null when the picture could not be loaded
 * @param recent the weeks of the last 14 days
 */
data class ContributorResponse(
    val login: String,
    val profileUrl: String,
    val avatar: String?,
    val lifetime: ContributionTotals,
    val recent: ContributionTotals,
)

data class ContributionTotals(
    val added: Long,
    val removed: Long,
    val commits: Long,
)

/** One entry of GitHub's `GET /repos/{owner}/{repo}/stats/contributors`. */
data class GithubContributorStats(
    val author: GithubAuthor? = null,
    val weeks: List<GithubWeek> = emptyList(),
)

/** Null for commits whose email is linked to no GitHub account. */
data class GithubAuthor(
    val login: String? = null,
    @JsonProperty("avatar_url") val avatarUrl: String? = null,
)

/** [w]: start of the week (epoch seconds), [a]: lines added, [d]: lines deleted, [c]: commits. */
data class GithubWeek(
    val w: Long = 0,
    val a: Long = 0,
    val d: Long = 0,
    val c: Long = 0,
)
