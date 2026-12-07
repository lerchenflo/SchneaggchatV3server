package com.lerchenflo.schneaggchatv3server.tags.model

import org.bson.types.ObjectId
import kotlin.time.Instant

/**
 * One tag on a user's profile, stored in [com.lerchenflo.schneaggchatv3server.user.usermodel.User.tags].
 * The list order is the order the user added them; the client shows favourites first.
 * Which fields may be set depends on the tag's group ([TagGroupRules]), checked in TagService.setUserTags.
 */
data class UserTag(
    /** A catalog entry with a parent (never a group). */
    val tagId: String,
    /** Set exactly when the group has levels. */
    val level: TagLevel? = null,
    /** Max 200 chars, except a note joined by an admin merge, which is kept in full until the user edits it. Never on GENDER. */
    val note: String? = null,
    /** At most 10 per user, NORMAL groups only. */
    val favourite: Boolean = false,
    /** RELATIONSHIP only: a friend when saved. Shown to others only when the partner names this user back. */
    val partnerId: ObjectId? = null,
    /** LOOKING_FOR only: up to 5 tags of NORMAL or GENDER groups ("Sportpartner · Skifahren, Weiblich"). */
    val linkedTagIds: List<String> = emptyList(),
    /** LOOKING_FOR only, set by the server: 30 days after adding or renewing. Hidden from others afterwards. */
    val expiresAt: Instant? = null,
)

/**
 * Skill level of a [UserTag], one shared scale for every group. Sent and stored by its name, so a level
 * added later never renumbers stored data. [rank] orders them (higher = better, an admin merge keeps the higher one).
 */
enum class TagLevel(val rank: Int) {
    PRO(5),
    ADVANCED(4),
    BEGINNER(3),
    WANTS_TO_LEARN(2),
    /** Interested in the topic, but does not do it and does not want to learn it. */
    INTERESTED(1),
}
