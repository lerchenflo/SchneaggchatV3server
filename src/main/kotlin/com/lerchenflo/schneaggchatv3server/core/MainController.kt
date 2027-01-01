package com.lerchenflo.schneaggchatv3server.core

import com.lerchenflo.schneaggchatv3server.authentication.model.RefreshToken
import com.lerchenflo.schneaggchatv3server.feedback.FeedbackSeedService
import com.lerchenflo.schneaggchatv3server.schneaggmap.MapSeedService
import com.lerchenflo.schneaggchatv3server.tags.TagSeedService
import com.lerchenflo.schneaggchatv3server.user.UserService
import com.lerchenflo.schneaggchatv3server.util.*
import com.lerchenflo.schneaggchatv3server.website.faq.FaqSeedService
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.info.BuildProperties
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.data.domain.Sort
import org.springframework.data.mongodb.core.MongoTemplate
import org.springframework.data.mongodb.core.index.Index
import org.springframework.data.mongodb.core.index.PartialIndexFilter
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

    // Missing when the server runs without build-info.properties (e.g. straight from the IDE)
    private val buildProperties: ObjectProvider<BuildProperties>,

    ){

    @GetMapping("/public/test")
    fun test(): String {
        return "Up and running!"
    }

    data class ServerVersionResponse(val version: String?)

    /** Server version from build.gradle.kts for the website footer; null without build info. */
    @GetMapping("/public/version")
    fun version(): ServerVersionResponse =
        ServerVersionResponse(buildProperties.ifAvailable?.version)

    @EventListener(ApplicationReadyEvent::class)
    fun onStartup() {
        ensureRefreshTokenIndexes()

        faqSeedService.seedMissingEntries()
        feedbackSeedService.seedMissingEntries()
        mapSeedService.seedMissingEntries()
        tagSeedService.seedMissingEntries()

        if (debug) {
            //Create test account for google play & Apple
            val testaccount = userService.ensureTestaccount()
        }

        AppLogger.success("Server started successfully")

    }


    /**
     * The lookup indexes of [RefreshToken]. Created here rather than via
     * annotations; `createIndex` is a no-op when the index already exists.
     * Keywords: index, refresh token, create, startup, database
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
