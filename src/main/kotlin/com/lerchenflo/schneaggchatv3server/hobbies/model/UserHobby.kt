package com.lerchenflo.schneaggchatv3server.hobbies.model

/**
 * One hobby on a user's profile, stored in [com.lerchenflo.schneaggchatv3server.user.usermodel.User.hobbies].
 * The list order is the order the user added them; the client shows favourites first.
 */
data class UserHobby(
    /** A catalog entry with a parent (never a category). */
    val hobbyId: String,
    val level: HobbyLevel,
    /** Max 200 chars, except a note joined by an admin merge, which is kept in full until the user edits it. */
    val note: String? = null,
    /** At most 10 per user. */
    val favourite: Boolean = false,
)

/** Skill level of a [UserHobby], highest first (an admin merge keeps the higher one). Sent and stored by its name. */
enum class HobbyLevel {
    PRO,
    ADVANCED,
    BEGINNER,
    WANTS_TO_LEARN,
    /** Interested in the topic, but does not do it and does not want to learn it. */
    INTERESTED,
}
