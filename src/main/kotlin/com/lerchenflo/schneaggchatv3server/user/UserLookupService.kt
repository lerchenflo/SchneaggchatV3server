package com.lerchenflo.schneaggchatv3server.user

import com.lerchenflo.schneaggchatv3server.tags.model.TagLevel
import com.lerchenflo.schneaggchatv3server.tags.model.UserTag
import org.bson.Document
import org.springframework.data.mongodb.core.aggregation.Aggregation
import org.springframework.data.mongodb.core.query.Update
import kotlin.time.Instant
import com.lerchenflo.schneaggchatv3server.repository.UserRepository
import com.lerchenflo.schneaggchatv3server.user.usermodel.AreaFeature
import com.lerchenflo.schneaggchatv3server.user.usermodel.PublicEventPush
import com.lerchenflo.schneaggchatv3server.user.usermodel.User
import com.lerchenflo.schneaggchatv3server.user.usermodel.UserAreas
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

    /** Existing accounts created from [startSeconds] up to [endSeconds] (epoch seconds, end exclusive). */
    fun countCreatedBetween(startSeconds: Long, endSeconds: Long): Long =
        mongoTemplate.count(Query(Criteria.where("createdAt.epochSeconds").gte(startSeconds).lt(endSeconds)), User::class.java)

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
     * Id + notification areas of everyone with police and mobile radar pushes on (off unless a user
     * enabled it). A projection: a repository projection built a full [User] from the partial
     * document and failed on the missing fields.
     */
    fun findMapSightingPushAreas(): List<UserAreas> =
        findAreas(Criteria.where("settings.mapSightingPush").isEqualTo(true))

    /**
     * Id + notification areas of users with `publicEventPush` ALL (missing = ALL) and at least one
     * enabled EVENTS area. The caller checks whether an area contains the place.
     */
    fun findPublicEventAreaUsers(): List<UserAreas> = findAreas(
        Criteria.where("settings.publicEventPush").`in`(PublicEventPush.ALL.name, null)
            .and("settings.notificationAreas").elemMatch(
                Criteria.where("enabled").isEqualTo(true).and("features").isEqualTo(AreaFeature.EVENTS.name)
            )
    )

    private fun findAreas(criteria: Criteria): List<UserAreas> {
        val query = Query(criteria).apply { fields().include("_id", "settings.notificationAreas") }
        return mongoTemplate.find(query, UserAreas::class.java, mongoTemplate.getCollectionName(User::class.java))
    }

    /** The admin who registered first, or null when no user has the admin role. */
    /**
     * Users with at least one of [tagIds] as a tag or as a linked tag of a looking-for entry (indexes on
     * `tags.tagId` and `tags.linkedTagIds`), optionally only those whose username contains
     * [usernameContains] (already lowercased, usernames are stored lowercase). Search candidates: the
     * caller checks visibility, expiry and the exact match.
     */
    fun findWithAnyTag(tagIds: Collection<String>, usernameContains: String?): List<User> {
        val criteria = Criteria().orOperator(
            Criteria.where("tags.tagId").`in`(tagIds),
            Criteria.where("tags.linkedTagIds").`in`(tagIds),
        )
        if (usernameContains != null) criteria.and("username").regex(Pattern.quote(usernameContains))
        return mongoTemplate.find(Query(criteria), User::class.java)
    }

    /**
     * Hobby receivers of the public event push: users with one tag that is in [tagIds] AND at one of [levels] or
     * without a level (a group without levels), both on the same tag, whose `publicEventPush` is not
     * OFF (missing = ALL). Looking-for links never count. The caller applies the EVENTS areas.
     * The caller drops the creator and the event's normal audience.
     */
    fun findTagPushReceivers(tagIds: Collection<String>, levels: Collection<TagLevel>): List<User> {
        // A null in $in also matches a missing field: null levels are not written
        val criteria = Criteria.where("tags").elemMatch(
            Criteria.where("tagId").`in`(tagIds).and("level").`in`(levels.map { it.name } + null)
        ).and("settings.publicEventPush").ne(PublicEventPush.OFF.name)
        return mongoTemplate.find(Query(criteria), User::class.java)
    }

    /** Every user with [tagId] on their profile or linked in a looking-for entry (admin merge / delete). */
    fun findWithTag(tagId: String): List<User> = mongoTemplate.find(
        Query(Criteria().orOperator(Criteria.where("tags.tagId").`is`(tagId), Criteria.where("tags.linkedTagIds").`is`(tagId))),
        User::class.java,
    )

    /**
     * A group's levels were switched by the admin: [levels] false removes the level of every user tag
     * in [tagIds], true gives the ones without a level INTERESTED. Targeted (array filter), affected
     * users get [updatedAt], so the next `/users/sync` hands them out again.
     */
    fun setLevelOfTags(tagIds: Set<String>, levels: Boolean, updatedAt: Instant) {
        if (tagIds.isEmpty()) return
        val element = Criteria.where("t.tagId").`in`(tagIds)
        val update = if (levels) {
            Update().set("tags.$[t].level", TagLevel.INTERESTED.name).filterArray(element.and("t.level").exists(false))
        } else {
            Update().unset("tags.$[t].level").filterArray(element)
        }
        mongoTemplate.updateMulti(
            Query(Criteria.where("tags.tagId").`in`(tagIds)),
            update.set("updatedAt", updatedAt),
            User::class.java,
        )
    }

    /**
     * Writes only the tags and [updatedAt] (admin merge / delete), never the whole document, so a
     * change of the user that runs at the same moment is not overwritten. The bumped `updatedAt`
     * hands the user out again with the next `/users/sync`.
     */
    fun setTags(userId: ObjectId, tags: List<UserTag>, updatedAt: Instant) {
        mongoTemplate.updateFirst(
            Query(Criteria.where("_id").`is`(userId)),
            Update().set("tags", tags).set("updatedAt", updatedAt),
            User::class.java,
        )
    }

    /**
     * Removes the partner link to [partnerId] from [userId]'s tags, targeted (positional), so a change
     * of the user at the same moment is not overwritten. True when there was one.
     */
    fun clearPartner(userId: ObjectId, partnerId: ObjectId, updatedAt: Instant): Boolean =
        mongoTemplate.updateFirst(
            Query(Criteria.where("_id").`is`(userId).and("tags.partnerId").`is`(partnerId)),
            Update().unset("tags.$.partnerId").set("updatedAt", updatedAt),
            User::class.java,
        ).modifiedCount > 0

    /** Users whose relationship tag names [partnerId] (account deletion, rare: no index). */
    fun findWithPartner(partnerId: ObjectId): List<User> =
        mongoTemplate.find(Query(Criteria.where("tags.partnerId").`is`(partnerId)), User::class.java)

    /** Bumps only `updatedAt`, so the next `/users/sync` hands the user out again. */
    fun touchUpdatedAt(userId: ObjectId, updatedAt: Instant) {
        mongoTemplate.updateFirst(
            Query(Criteria.where("_id").`is`(userId)),
            Update().set("updatedAt", updatedAt),
            User::class.java,
        )
    }

    /** Tag id -> number of users with it (admin page). */
    fun countUsersPerTag(): Map<String, Int> {
        val aggregation = Aggregation.newAggregation(
            Aggregation.unwind("tags"),
            Aggregation.group("tags.tagId").count().`as`("count"),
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