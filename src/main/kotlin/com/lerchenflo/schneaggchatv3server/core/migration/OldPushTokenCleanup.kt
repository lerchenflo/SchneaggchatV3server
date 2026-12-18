package com.lerchenflo.schneaggchatv3server.core.migration

import com.lerchenflo.schneaggchatv3server.util.AppLogger
import org.springframework.beans.factory.InitializingBean
import org.springframework.data.mongodb.core.MongoTemplate
import org.springframework.stereotype.Component

/**
 * Drops the old push token collections: a push token lives on its device session now
 * ([com.lerchenflo.schneaggchatv3server.notifications.push.DeviceDirectory]), and nothing would
 * delete the tokens of an ended session or a deleted account in there any more.
 *
 * Needs no marker in `migrations`: without the collections there is nothing to do.
 *
 * Remove this class once it ran on production.
 */
@Component
class OldPushTokenCleanup(
    private val mongoTemplate: MongoTemplate,
) : InitializingBean {

    override fun afterPropertiesSet() {
        OLD_COLLECTIONS.filter { mongoTemplate.collectionExists(it) }.forEach { name ->
            val tokens = mongoTemplate.db.getCollection(name).countDocuments()
            mongoTemplate.dropCollection(name)
            AppLogger.success("Old push tokens: collection '$name' dropped ($tokens tokens)", tag = "oldpushtokencleanup")
        }
    }

    private companion object {
        val OLD_COLLECTIONS = listOf("firebasetokens", "apnstokens")
    }
}
