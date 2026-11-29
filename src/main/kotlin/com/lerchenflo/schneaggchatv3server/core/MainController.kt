package com.lerchenflo.schneaggchatv3server.core

import kotlin.time.Clock
import com.lerchenflo.schneaggchatv3server.hobbies.model.HobbyLevel
import com.lerchenflo.schneaggchatv3server.events.eventmodel.Event
import com.lerchenflo.schneaggchatv3server.authentication.model.RefreshToken
import com.lerchenflo.schneaggchatv3server.feedback.FeedbackSeedService
import com.lerchenflo.schneaggchatv3server.group.GroupLookupService
import com.lerchenflo.schneaggchatv3server.repository.GroupRepository
import com.lerchenflo.schneaggchatv3server.schneaggmap.MapSeedService
import com.lerchenflo.schneaggchatv3server.hobbies.HobbySeedService
import com.lerchenflo.schneaggchatv3server.user.UserLookupService
import com.lerchenflo.schneaggchatv3server.user.UserService
import com.lerchenflo.schneaggchatv3server.util.*
import com.lerchenflo.schneaggchatv3server.website.faq.FaqSeedService
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.data.domain.Sort
import org.springframework.data.mongodb.core.MongoTemplate
import org.springframework.data.mongodb.core.index.Index
import org.springframework.data.mongodb.core.index.IndexInfo
import org.springframework.data.mongodb.core.index.PartialIndexFilter
import org.springframework.data.mongodb.core.query.Criteria
import org.springframework.data.mongodb.core.query.Query
import org.springframework.data.mongodb.core.query.Update
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController

/**
 * MainController for Ping etc.
 */

@RestController
class MainController(
    private val userLookupService: UserLookupService,
    private val groupLookupService: GroupLookupService,

    private val userService: UserService,

    private val mongoTemplate: MongoTemplate,
    private val groupRepository: GroupRepository,

    private val faqSeedService: FaqSeedService,

    private val feedbackSeedService: FeedbackSeedService,

    private val mapSeedService: MapSeedService,

    private val hobbySeedService: HobbySeedService,

    @Value("\${apns.debug}") private val debug: Boolean,

    ){

    @GetMapping("/public/test")
    fun test(): String {
        return "Up and running!"
    }

    /**
     * One-shot repair: push failures used to be logged as EXCEPTION_THROWN against the push
     * recipient, so they counted toward the recap's beta-tester (bugs hit) ranking. Moves those rows
     * to PUSH_FAILED. A row is a push failure when its message is PushDispatcher's
     * "<provider> push error: ..." or when it has no message at all and is newer than 2026-05-10
     * 21:55 (+02:00): since then GlobalExceptionHandler always writes a message, and only the
     * FCM/APNs services logged without one. Older message-less rows can't be told apart and stay.
     * Idempotent. Can be removed once it ran on production.
     */
    fun reclassifyPushFailureLogs() {
        val handlerAlwaysWritesMessageSince = 1778442941L // 2026-05-10T21:55:41+02:00, commit 529e4df
        val query = Query(
            Criteria.where("logType").`is`(LogType.EXCEPTION_THROWN.name).orOperator(
                Criteria.where("message").regex("^(FCM|APNS) push error: "),
                Criteria.where("message").`is`(null).and("timestamp.epochSeconds").gte(handlerAlwaysWritesMessageSince),
            )
        )
        val result = mongoTemplate.updateMulti(query, Update().set("logType", LogType.PUSH_FAILED.name), Log::class.java)
        if (result.modifiedCount > 0) {
            AppLogger.info("Reclassified ${result.modifiedCount} push failure logs from EXCEPTION_THROWN to PUSH_FAILED")
        }
    }

    /**
     * One-time migration of the removed EventType enum to hobby catalog categories (hobbies feature,
     * 2026-11-29): every event that still has `type` gets its `categoryId`, BEER / HORSE_RIDING / MOVIE
     * also a hobby tag, all target levels, and a new `updatedAt` so clients pick it up with their
     * next sync. `type` is removed. Idempotent. Can be removed once it ran on production.
     */
    fun migrateEventTypes() {
        val mapping = mapOf(
            "SPORT" to ("sport" to null),
            "FOOD" to ("food" to null),
            "BEER" to ("food" to "beer"),
            "DRIVING" to ("motor" to null),
            "HORSE_RIDING" to ("animals" to "horse-riding"),
            "PARTY" to ("party" to null),
            "GAMING" to ("games-tech" to null),
            "MOVIE" to ("culture" to "movies"),
            "TRIP" to ("trip" to null),
            "MEETUP" to ("meetup" to null),
            "OUTDOOR" to ("outdoor" to null),
            "WORK" to ("work" to null),
            "OTHER" to ("other" to null),
        )
        val now = Clock.System.now()
        var migrated = 0L

        mapping.forEach { (oldType, target) ->
            val (categoryId, hobbyTag) = target
            val result = mongoTemplate.updateMulti(
                Query(Criteria.where("type").`is`(oldType)),
                Update()
                    .set("categoryId", categoryId)
                    .set("hobbyIds", listOfNotNull(hobbyTag))
                    .set("targetLevels", HobbyLevel.entries.map { it.name })
                    .set("updatedAt", now)
                    .unset("type"),
                Event::class.java,
            )
            migrated += result.modifiedCount
        }

        // An unknown leftover would fall back to "other" when read; make it explicit and drop the field
        val leftovers = mongoTemplate.updateMulti(
            Query(Criteria.where("type").exists(true)),
            Update()
                .set("categoryId", "other")
                .set("hobbyIds", emptyList<String>())
                .set("targetLevels", HobbyLevel.entries.map { it.name })
                .set("updatedAt", now)
                .unset("type"),
            Event::class.java,
        ).modifiedCount

        if (migrated + leftovers > 0) {
            AppLogger.info("Migrated $migrated events from EventType to hobby categories ($leftovers unknown types set to other)")
        }
    }

    @EventListener(ApplicationReadyEvent::class)
    fun onStartup() {
        ensureRefreshTokenIndexes()

        faqSeedService.seedMissingEntries()
        feedbackSeedService.seedMissingEntries()
        mapSeedService.seedMissingEntries()
        // Before anything that reads the catalog (event categories, the EventType migration)
        hobbySeedService.seedMissingEntries()
        migrateEventTypes()

        reclassifyPushFailureLogs()

        if (debug) {
            //Create test account for google play & Apple
            val testaccount = userService.ensureTestaccount()
        }

        //listMongoIndexes()
        //printAllGroups()


        AppLogger.success("Server started successfully")

    }


    fun listMongoIndexes() {
        val collections = mongoTemplate.db.listCollectionNames().toList()

        AppLogger.info("========= MongoDB Index Report =========")
        for (collection in collections) {
            AppLogger.info("Collection: $collection")

            val indexOps = mongoTemplate.indexOps(collection)
            val indexInfos: List<IndexInfo> = indexOps.indexInfo

            if (indexInfos.isEmpty()) {
                AppLogger.info("  -> No indexes found")
            } else {
                indexInfos.forEach { index ->
                    AppLogger.debug("  -> Index: ${index.name}")
                    AppLogger.debug("     Keys: ${index.indexFields}")
                    AppLogger.debug("     Unique: ${index.isUnique}")
                    AppLogger.debug("     Sparse: ${index.isSparse}")
                }
            }
            AppLogger.info("----------------------------------------")
        }
        AppLogger.info("========================================")
    }


    /**
     * The `refreshTokens` lookup indexes (see [RefreshToken]). Created here rather than via
     * annotations; `createIndex` is a no-op when the index already exists.
     */
    fun ensureRefreshTokenIndexes() {
        val indexOps = mongoTemplate.indexOps(RefreshToken::class.java)
        indexOps.createIndex(
            Index().named("user_current_token")
                .on("userId", Sort.Direction.ASC)
                .on("hashedToken", Sort.Direction.ASC)
        )
        indexOps.createIndex(
            Index().named("user_previous_token")
                .on("userId", Sort.Direction.ASC)
                .on("previousHashedToken", Sort.Direction.ASC)
        )
        // One push token on one device, see DeviceDirectory
        indexOps.createIndex(
            Index().named("push_token_unique")
                .on("pushToken", Sort.Direction.ASC)
                .unique()
                .partial(PartialIndexFilter.of(org.bson.Document("pushToken", org.bson.Document("\$type", "string"))))
        )
    }


    /**
     * Prints all groups with their members, creator, and admin status in a table format.
     * ★ = Creator, ☆ = Admin (non-creator)
     */
    fun printAllGroups() {
        val groups = groupRepository.findAll()

        if (groups.isEmpty()) {
            AppLogger.info("No groups found.")
            return
        }

        AppLogger.info("╔════════════════════════════════════════════════════════════════════════════════╗")
        AppLogger.info("║                              ALL GROUPS REPORT                                 ║")
        AppLogger.info("╠════════════════════════════════════════════════════════════════════════════════╣")

        groups.forEach { group ->
            val members = groupLookupService.getGroupMembers(group.id)
            val creatorId = group.creatorId

            AppLogger.info("║                                                                                ║")
            AppLogger.info("║  Group: ${group.name.padEnd(68)}║")
            AppLogger.info("║  Description: ${group.description.take(60).padEnd(62)}║")
            AppLogger.info("║  ID: ${group.id.toHexString().padEnd(71)}║")
            AppLogger.info("╟────────────────────────────────────────────────────────────────────────────────╢")
            AppLogger.info("║  Members:                                                                      ║")
            AppLogger.info("║  ┌──────────────────────────────────┬──────────────┬──────────────────────────┐║")
            AppLogger.info("║  │ Username                         │ Role         │ User ID                  │║")
            AppLogger.info("║  ├──────────────────────────────────┼──────────────┼──────────────────────────┤║")

            members.forEach { member ->
                val username = userLookupService.getUsername(member.userid)
                val isCreator = member.userid == creatorId
                val isAdmin = member.admin

                val roleMarker = when {
                    isCreator -> "★ Creator"
                    isAdmin -> "☆ Admin"
                    else -> "  Member"
                }

                val displayName = username.take(30).padEnd(32)
                val roleDisplay = roleMarker.padEnd(12)
                val userIdShort = member.userid.toHexString().take(24).padEnd(24)

                AppLogger.info("║  │ $displayName │ $roleDisplay │ $userIdShort │║")
            }

            AppLogger.info("║  └──────────────────────────────────┴──────────────┴──────────────────────────┘║")
            AppLogger.info("║  Total members: ${members.size.toString().padEnd(60)}║")
            AppLogger.info("╠════════════════════════════════════════════════════════════════════════════════╣")
        }

        AppLogger.info("║  Total groups: ${groups.size.toString().padEnd(61)}║")
        AppLogger.info("╚════════════════════════════════════════════════════════════════════════════════╝\n")
    }


}
