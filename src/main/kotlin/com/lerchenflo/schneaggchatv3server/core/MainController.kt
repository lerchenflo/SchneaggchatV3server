package com.lerchenflo.schneaggchatv3server.core

import kotlin.time.Clock
import com.lerchenflo.schneaggchatv3server.tags.model.TagLevel
import com.lerchenflo.schneaggchatv3server.events.eventmodel.Event
import com.lerchenflo.schneaggchatv3server.authentication.model.RefreshToken
import com.lerchenflo.schneaggchatv3server.feedback.FeedbackSeedService
import com.lerchenflo.schneaggchatv3server.schneaggmap.MapSeedService
import com.lerchenflo.schneaggchatv3server.tags.TagSeedService
import com.lerchenflo.schneaggchatv3server.user.UserService
import com.lerchenflo.schneaggchatv3server.util.*
import com.lerchenflo.schneaggchatv3server.website.faq.FaqSeedService
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.data.domain.Sort
import org.springframework.data.mongodb.core.MongoTemplate
import org.springframework.data.mongodb.core.index.Index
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
    private val userService: UserService,

    private val mongoTemplate: MongoTemplate,

    private val faqSeedService: FaqSeedService,

    private val feedbackSeedService: FeedbackSeedService,

    private val mapSeedService: MapSeedService,

    private val tagSeedService: TagSeedService,

    @Value("\${apns.debug}") private val debug: Boolean,

    ){

    @GetMapping("/public/test")
    fun test(): String {
        return "Up and running!"
    }

    /**
     * One-time migration of the removed EventType enum to tag catalog categories (tags feature,
     * 2026-11-29): every event that still has `type` gets its `categoryId`, BEER / HORSE_RIDING / MOVIE
     * also a event tag, all target levels, and a new `updatedAt` so clients pick it up with their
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
            "GAMING" to ("games" to null),
            "MOVIE" to ("media" to "movies"),
            "TRIP" to ("trip" to null),
            "MEETUP" to ("other" to null),
            "OUTDOOR" to ("outdoor" to null),
            "WORK" to ("work" to null),
            "OTHER" to ("other" to null),
        )
        val now = Clock.System.now()
        var migrated = 0L

        mapping.forEach { (oldType, target) ->
            val (categoryId, extraTag) = target
            val result = mongoTemplate.updateMulti(
                Query(Criteria.where("type").`is`(oldType)),
                Update()
                    .set("categoryId", categoryId)
                    .set("tagIds", listOfNotNull(extraTag))
                    .set("targetLevels", TagLevel.entries.map { it.name })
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
                .set("tagIds", emptyList<String>())
                .set("targetLevels", TagLevel.entries.map { it.name })
                .set("updatedAt", now)
                .unset("type"),
            Event::class.java,
        ).modifiedCount

        if (migrated + leftovers > 0) {
            AppLogger.info("Migrated $migrated events from EventType to tag categories ($leftovers unknown types set to other)")
        }
    }

    @EventListener(ApplicationReadyEvent::class)
    fun onStartup() {
        ensureRefreshTokenIndexes()

        faqSeedService.seedMissingEntries()
        feedbackSeedService.seedMissingEntries()
        mapSeedService.seedMissingEntries()
        // Before anything that reads the catalog (event categories, the EventType migration)
        tagSeedService.seedMissingEntries()
        migrateEventTypes()

        if (debug) {
            //Create test account for google play & Apple
            val testaccount = userService.ensureTestaccount()
        }

        AppLogger.success("Server started successfully")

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


}
