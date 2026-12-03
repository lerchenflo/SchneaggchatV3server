package com.lerchenflo.schneaggchatv3server.tags.model

/**
 * One tag on a user's profile, stored in [com.lerchenflo.schneaggchatv3server.user.usermodel.User.tags].
 * The list order is the order the user added them; the client shows favourites first.
 */
data class UserTag(
    /** A catalog entry with a parent (never a category). */
    val tagId: String,
    val level: TagLevel,
    /** Max 200 chars, except a note joined by an admin merge, which is kept in full until the user edits it. */
    val note: String? = null,
    /** At most 10 per user. */
    val favourite: Boolean = false,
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
