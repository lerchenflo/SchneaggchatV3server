package com.lerchenflo.schneaggchatv3server.user

import com.lerchenflo.schneaggchatv3server.hobbies.model.HobbyLevel
import com.lerchenflo.schneaggchatv3server.hobbies.model.UserHobby
import org.bson.Document
import org.springframework.data.mongodb.core.aggregation.Aggregation
import org.springframework.data.mongodb.core.query.Update
import kotlin.time.Instant
import com.lerchenflo.schneaggchatv3server.repository.UserRepository
import com.lerchenflo.schneaggchatv3server.user.usermodel.User
import com.lerchenflo.schneaggchatv3server.user.usermodel.UserRole
import com.lerchenflo.schneaggchatv3server.util.AppLogger
import com.lerchenflo.schneaggchatv3server.util.ValidationUtils
import org.bson.types.ObjectId
import java.util.regex.Pattern
import org.springframework.data.mongodb.core.MongoTemplate
import org.springframework.data.mongodb.core.query.Criteria
import org.springframework.data.mongodb.core.query.Query
import org.springframework.data.mongodb.core.query.isEqualTo
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.server.ResponseStatusException
import kotlin.jvm.optionals.getOrNull

/**
 * Simple service for looking up users. Only dependencies are the repository and MongoTemplate, which
 * are always available -> This service can be used in any other service
 */
@Service
class UserLookupService(
    private val userRepository: UserRepository,
    private val mongoTemplate: MongoTemplate,
) {
    init {
        // Lets every log line show the username next to the id
        AppLogger.usernameLookup = { userId -> userRepository.findById(userId).getOrNull()?.username }
    }

    fun checkExistingUser(username: String, email: String) {
        val usernameexists = userRepository.findByUsername(username)
        if (usernameexists != null) {
            throw ResponseStatusException(HttpStatus.CONFLICT, "A user with this username ($username) already exists")
        }

        if (isEmailTaken(email)) {
            throw ResponseStatusException(HttpStatus.CONFLICT, "A user with this email ($email) already exists")
        }
    }

    /** Whether an account other than [exceptUserId] already uses [email]. */
    fun isEmailTaken(email: String, exceptUserId: ObjectId? = null): Boolean {
        val owner = findByEmail(email) ?: return false
        return owner.id != exceptUserId
    }

    fun save(user: User): User {
        return userRepository.save(user)
    }

    fun findById(id: String): User? {
        val objid = ObjectId(id)

        return findById(objid)
    }

    fun findById(id: ObjectId): User? {

        val optuser = userRepository.findById(id)

        return if (optuser.isPresent) {
            optuser.get()
        }else null
    }

    fun findAllById(ids: List<ObjectId>): List<User> {
        return userRepository.findAllById(ids).toList()
    }

    fun findAll() : List<User> {
        return userRepository.findAll()
    }

    fun findByUsername(username: String): User? {
        val optuser = userRepository.findByUsername(username)

        return optuser
    }

    fun findByEmail(email: String): User? {
        val optuser = userRepository.findByEmail(ValidationUtils.normalizeEmail(email))

        return optuser
    }

    /**
     * Everyone who turned on police and mobile radar pushes. Off unless a user enabled it.
     * Reads only the ids: a repository projection built a full [User] from the id-only document and
     * failed on the missing fields.
     */
    fun findMapSightingPushUserIds(): List<ObjectId> = mongoTemplate.findDistinct(
        Query(Criteria.where("settings.mapSightingPush").isEqualTo(true)),
        "_id",
        User::class.java,
        ObjectId::class.java,
    )

    /** The admin who registered first, or null when no user has the admin role. */
    /**
     * Users with at least one of [hobbyIds] (index on `hobbies.hobbyId`), optionally only those whose
     * username contains [usernameContains] (already lowercased, usernames are stored lowercase).
     */
    fun findWithAnyHobby(hobbyIds: Collection<String>, usernameContains: String?): List<User> {
        val criteria = Criteria.where("hobbies.hobbyId").`in`(hobbyIds)
        if (usernameContains != null) criteria.and("username").regex(Pattern.quote(usernameContains))
        return mongoTemplate.find(Query(criteria), User::class.java)
    }

    /**
     * Receivers of a hobby push: users with one hobby that is in [hobbyIds] AND at one of [levels]
     * (both on the same hobby), who did not turn hobbyEventPush off (documents written before that
     * setting count as on). The caller drops the creator and the event's normal audience.
     */
    fun findHobbyPushReceivers(hobbyIds: Collection<String>, levels: Collection<HobbyLevel>): List<User> {
        val criteria = Criteria.where("hobbies").elemMatch(
            Criteria.where("hobbyId").`in`(hobbyIds).and("level").`in`(levels.map { it.name })
        ).and("settings.hobbyEventPush").ne(false)
        return mongoTemplate.find(Query(criteria), User::class.java)
    }

    /** Every user with [hobbyId] on their profile (admin merge / delete). */
    fun findWithHobby(hobbyId: String): List<User> =
        mongoTemplate.find(Query(Criteria.where("hobbies.hobbyId").`is`(hobbyId)), User::class.java)

    /**
     * Writes only the hobbies and [updatedAt] (admin merge / delete), never the whole document, so a
     * change of the user that runs at the same moment is not overwritten. The bumped `updatedAt`
     * hands the user out again with the next `/users/sync`.
     */
    fun setHobbies(userId: ObjectId, hobbies: List<UserHobby>, updatedAt: Instant) {
        mongoTemplate.updateFirst(
            Query(Criteria.where("_id").`is`(userId)),
            Update().set("hobbies", hobbies).set("updatedAt", updatedAt),
            User::class.java,
        )
    }

    /** Hobby id -> number of users with it (admin page). */
    fun countUsersPerHobby(): Map<String, Int> {
        val aggregation = Aggregation.newAggregation(
            Aggregation.unwind("hobbies"),
            Aggregation.group("hobbies.hobbyId").count().`as`("count"),
        )
        return mongoTemplate.aggregate(aggregation, User::class.java, Document::class.java).mappedResults
            .associate { it.getString("_id") to (it.get("count") as Number).toInt() }
    }

    fun findFirstAdmin(): User? = userRepository.findFirstByRoleOrderByCreatedAtAsc(UserRole.ADMIN)

    fun deleteUser(userId: ObjectId) {
        userRepository.deleteById(userId)
    }

    fun getUsername(userId: ObjectId): String {
        return userRepository.findById(userId).getOrNull()?.username ?: "Unresolved username"
    }
}