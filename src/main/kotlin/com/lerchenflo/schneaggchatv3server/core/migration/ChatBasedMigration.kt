@file:OptIn(ExperimentalTime::class)

package com.lerchenflo.schneaggchatv3server.core.migration

import com.lerchenflo.schneaggchatv3server.chat.model.Chat
import com.lerchenflo.schneaggchatv3server.chat.model.ChatMember
import com.lerchenflo.schneaggchatv3server.util.AppLogger
import com.mongodb.MongoNamespace
import com.mongodb.client.MongoCollection
import com.mongodb.client.model.Filters
import com.mongodb.client.model.BulkWriteOptions
import com.mongodb.client.model.FindOneAndUpdateOptions
import com.mongodb.client.model.Projections
import com.mongodb.client.model.ReturnDocument
import com.mongodb.client.model.Sorts
import com.mongodb.client.model.UpdateOneModel
import com.mongodb.client.model.UpdateOptions
import com.mongodb.client.model.Updates
import org.bson.Document
import org.bson.types.ObjectId
import org.springframework.beans.factory.InitializingBean
import org.springframework.data.mongodb.core.MongoTemplate
import org.springframework.data.mongodb.core.index.IndexResolver
import org.springframework.stereotype.Component
import java.io.File
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * One-shot migration to chat-based addressing (docs/E2E_ROADMAP_SERVER_PLAN.md, section 1.4).
 *
 * - Runs while the Spring context starts ([InitializingBean]), so it is finished before the web
 *   server accepts its first request and before scheduled jobs start.
 * - Raw documents only: the Kotlin models are already in the new shape.
 * - Idempotent and resumable: the marker `migrations{_id: "chat_based_v1"}` holds the last finished
 *   step, and every step is guarded on its own as well.
 * - Additive for messages: `receiverId` / `groupMessage` stay, the old SYSTEM sender moves to
 *   `legacySenderId`. The cleanup release removes them (and this class).
 * - Checks before the marker says done. A failed check throws: the server does not start, the
 *   log names the check.
 *
 * Remove this class once it ran on production.
 */
@Component
class ChatBasedMigration(
    private val mongoTemplate: MongoTemplate,
) : InitializingBean {

    private val db get() = mongoTemplate.db
    private fun collection(name: String): MongoCollection<Document> = db.getCollection(name)
    private fun collectionExists(name: String) = mongoTemplate.collectionExists(name)

    private val markers get() = collection("migrations")
    private val chats get() = collection("chats")
    private val members get() = collection("chatmembers")
    private val messages get() = collection("messages")

    override fun afterPropertiesSet() {
        var marker = markers.find(Filters.eq("_id", MARKER_ID)).first()
        if (marker?.getBoolean("done") == true) return

        val started = System.currentTimeMillis()
        if (marker == null) {
            marker = Document("_id", MARKER_ID)
                .append("step", 0)
                .append("done", false)
                .append("before", countsBefore())
                .append("orphans", 0L)
            markers.insertOne(marker)
        }
        val lastStep = marker.getInteger("step", 0)
        log("start, after step $lastStep, counts before: ${marker.get("before", Document::class.java).toJson()}")

        val steps: List<Pair<String, () -> Unit>> = listOf(
            "drop old message indexes" to ::dropOldMessageIndexes,
            "groups -> chats" to ::groupsToChats,
            "groupmembers -> chatmembers" to ::groupMembersToChatMembers,
            "direct chats" to ::createDirectChats,
            "group messages" to ::tagGroupMessages,
            "direct messages" to ::tagDirectMessages,
            "system senders" to ::clearSystemSenders,
            "media file names" to ::renameMediaFiles,
            "orphans" to ::deleteOrphans,
            "created versions by age" to ::createdVersionsByAge,
            "pinned chats" to ::migratePinnedChats,
            "events" to ::renameEventFields,
        )
        steps.forEachIndexed { index, (name, run) ->
            val number = index + 1
            if (number <= lastStep) return@forEachIndexed
            val stepStarted = System.currentTimeMillis()
            run()
            markers.updateOne(Filters.eq("_id", MARKER_ID), Updates.set("step", number))
            log("step $number ($name) done in ${System.currentTimeMillis() - stepStarted} ms")
        }

        verify()
        markers.updateOne(
            Filters.eq("_id", MARKER_ID),
            Updates.combine(Updates.set("done", true), Updates.set("finishedAt", instantDocument(Clock.System.now()))),
        )
        AppLogger.success("Chat migration: done in ${System.currentTimeMillis() - started} ms", tag = TAG)
    }

    /**
     * Counts the checks compare against, taken once before the first step. Without `groups`
     * (fresh database, or already renamed) the new collections must be empty: documents there
     * without a marker mean someone touched the marker, so stop instead of guessing.
     */
    private fun countsBefore(): Document {
        fun countOld(old: String, new: String): Long {
            if (collectionExists(old)) return collection(old).countDocuments()
            check(!collectionExists(new) || collection(new).countDocuments() == 0L) {
                "Chat migration: '$new' holds documents but no marker exists, check by hand"
            }
            return 0L
        }
        return Document("groups", countOld("groups", "chats"))
            .append("groupMembers", countOld("groupmembers", "chatmembers"))
            .append("messages", if (collectionExists("messages")) messages.countDocuments() else 0L)
    }

    // Step 1. Their fields are gone from the model, so nothing would use them any more.
    // `sender_client_message_idx` stays exactly as it is.
    private fun dropOldMessageIndexes() {
        if (!collectionExists("messages")) return
        val existing = messages.listIndexes().map { it.getString("name") }.toSet()
        listOf("senderId_version_idx", "receiverId_version_idx", "receiverId")
            .filter { it in existing }
            .forEach { messages.dropIndex(it) }
    }

    // Step 2. Fields first, then the rename, so the new unique indexes never see an old document.
    private fun groupsToChats() {
        if (collectionExists("groups")) {
            markGroupChats(collection("groups"))
            renameInPlace("groups", "chats")
            recreateIndexes(Chat::class.java)
        }
        // No-op unless a run stopped right after the rename (the next start's
        // auto-index-creation then builds the indexes on the renamed collection).
        markGroupChats(chats)
    }

    private fun markGroupChats(target: MongoCollection<Document>) {
        target.updateMany(
            Filters.exists("type", false),
            Updates.combine(
                Updates.set("type", "GROUP"),
                Updates.set("membershipVersion", 0L),
                // Like every new group (user 2026-12-05): whoever is added later sees only what is
                // sent from the join on. Today's members keep everything (joinedAtVersion 0, step 3).
                Updates.set("historyVisibility", "SINCE_JOIN"),
                Updates.set("_class", "chat"),
            ),
        )
    }

    // Step 3. Old indexes (on userid / groupId) are dropped before the fields are renamed: the old
    // unique index would see every renamed row as a duplicate (null, null).
    private fun groupMembersToChatMembers() {
        if (collectionExists("groupmembers")) {
            val old = collection("groupmembers")
            old.dropIndexes() // all but _id
            renameMemberFields(old)
            renameInPlace("groupmembers", "chatmembers")
            recreateIndexes(ChatMember::class.java)
        }
        renameMemberFields(members) // see groupsToChats
    }

    private fun renameMemberFields(target: MongoCollection<Document>) {
        target.updateMany(
            Filters.exists("chatId", false),
            listOf(
                Document(
                    "\$set",
                    Document("userId", "\$userid")
                        .append("chatId", "\$groupId")
                        .append("role", Document("\$cond", listOf("\$admin", "ADMIN", "MEMBER")))
                        .append("muted", false)
                        // Sees the whole history (SINCE_JOIN compares with createdVersion, which
                        // step 10 ranks anew; the old value counted something else)
                        .append("joinedAtVersion", 0L)
                        .append("_class", "chatmember"),
                ),
                Document("\$unset", listOf("userid", "groupId", "admin")),
            ),
        )
    }

    // Step 4. One DIRECT chat per pair: ACCEPTED and BLOCKED friendships, plus every pair that
    // ever exchanged a direct message. PENDING / DECLINED pairs without messages get none.
    private fun createDirectChats() {
        val users = collection("users").find().projection(Projections.include("_id"))
            .map { it.getObjectId("_id") }.toSet()
        val friendships = collection("friendships")
        val settings = collection("friendship_settings")

        val pairs = LinkedHashSet<Pair<ObjectId, ObjectId>>()
        var selfPairs = 0
        var missingUserPairs = 0
        fun add(a: ObjectId?, b: ObjectId?) {
            if (a == null || b == null) return
            if (a == b) { selfPairs++; return }
            if (a !in users || b !in users) { missingUserPairs++; return }
            pairs += if (a < b) a to b else b to a
        }

        friendships.find(Filters.`in`("status", "ACCEPTED", "BLOCKED"))
            .forEach { add(it.getObjectId("userId1"), it.getObjectId("userId2")) }
        messages.aggregate(
            listOf(
                Document("\$match", Document("groupMessage", false)),
                Document(
                    "\$group",
                    Document(
                        "_id",
                        Document("a", Document("\$min", listOf("\$senderId", "\$receiverId")))
                            .append("b", Document("\$max", listOf("\$senderId", "\$receiverId"))),
                    ),
                ),
            ),
        ).allowDiskUse(true).forEach {
            val id = it.get("_id", Document::class.java)
            add(id.getObjectId("a"), id.getObjectId("b"))
        }

        val now = instantDocument(Clock.System.now())
        for ((low, high) in pairs) {
            // Rows are stored ordered (userId1 < userId2); an unordered one is still the same pair
            val friendship = friendships.find(
                Filters.or(
                    Filters.and(Filters.eq("userId1", low), Filters.eq("userId2", high)),
                    Filters.and(Filters.eq("userId1", high), Filters.eq("userId2", low)),
                ),
            ).first()
            val since = friendship?.get("createdAt") ?: now
            val chat = chats.findOneAndUpdate(
                Filters.eq("pairKey", "${low.toHexString()}:${high.toHexString()}"),
                Updates.combine(
                    Updates.setOnInsert("type", "DIRECT"),
                    Updates.setOnInsert("createdAt", since),
                    Updates.setOnInsert("updatedAt", now),
                    Updates.setOnInsert("deleted", false),
                    Updates.setOnInsert("membershipVersion", 0L),
                    Updates.setOnInsert("historyVisibility", "FULL"),
                    Updates.setOnInsert("_class", "chat"),
                ),
                FindOneAndUpdateOptions().upsert(true).returnDocument(ReturnDocument.AFTER),
            )!!
            val chatId = chat.getObjectId("_id")
            for (user in listOf(low, high)) {
                // The mute moves from the friendship setting to the chat member.
                val muted = friendship?.let {
                    settings.find(Filters.and(Filters.eq("friendshipId", it.getObjectId("_id")), Filters.eq("userId", user)))
                        .first()?.getBoolean("muted")
                } ?: false
                members.updateOne(
                    Filters.and(Filters.eq("chatId", chatId), Filters.eq("userId", user)),
                    Updates.combine(
                        Updates.setOnInsert("joinedAt", since),
                        Updates.setOnInsert("joinedAtVersion", 0L),
                        Updates.setOnInsert("role", "MEMBER"),
                        Updates.setOnInsert("muted", muted),
                        Updates.setOnInsert("_class", "chatmember"),
                    ),
                    UpdateOptions().upsert(true),
                )
            }
        }
        log("direct chats: ${pairs.size} pairs, skipped $selfPairs self pairs and $missingUserPairs pairs with a deleted user")
    }

    // Step 5. A group message's receiverId is the group id = the chat id.
    private fun tagGroupMessages() {
        val result = messages.updateMany(
            Filters.and(Filters.eq("groupMessage", true), Filters.exists("chatId", false)),
            listOf(Document("\$set", Document("chatId", "\$receiverId"))),
        )
        log("group messages tagged: ${result.modifiedCount}")
    }

    // Step 6. Messages to oneself never match (they are orphans, step 9).
    private fun tagDirectMessages() {
        var tagged = 0L
        chats.find(Filters.eq("type", "DIRECT")).forEach { chat ->
            val (a, b) = chat.getString("pairKey").split(":").map(::ObjectId)
            tagged += messages.updateMany(
                Filters.and(
                    Filters.eq("groupMessage", false),
                    Filters.exists("chatId", false),
                    Filters.`in`("senderId", a, b),
                    Filters.`in`("receiverId", a, b),
                    Filters.expr(Document("\$ne", listOf("\$senderId", "\$receiverId"))),
                ),
                Updates.set("chatId", chat.getObjectId("_id")),
            ).modifiedCount
        }
        log("direct messages tagged: $tagged")
    }

    // Step 7. Every SYSTEM message speaks for its chat; the actor stays in systemEvent.actorId.
    private fun clearSystemSenders() {
        val result = messages.updateMany(
            Filters.and(
                Filters.eq("msgType", "SYSTEM"),
                Filters.exists("chatId", true),
                Filters.exists("legacySenderId", false),
                Filters.ne("senderId", null),
            ),
            listOf(Document("\$set", Document("legacySenderId", "\$senderId").append("senderId", null))),
        )
        log("system senders cleared: ${result.modifiedCount}")
    }

    // Step 9. Messages without a chat (self messages, pairs with a deleted user, missing groups)
    // and messages of deleted chats: count, log, delete with their media.
    private fun deleteOrphans() {
        val liveChats = chats.find(Filters.eq("deleted", false)).projection(Projections.include("_id"))
            .map { it.getObjectId("_id") }.toList()
        val orphanFilter = Filters.or(Filters.exists("chatId", false), Filters.nin("chatId", liveChats))

        val total = messages.countDocuments()
        val withoutChat = messages.countDocuments(Filters.exists("chatId", false))
        val orphans = messages.countDocuments(orphanFilter)
        // Safety net against a wrong step wiping the history: orphans are expected to be rare.
        check(orphans <= ORPHAN_LIMIT || orphans * 5 <= total) {
            "Chat migration: $orphans of $total messages would be deleted as orphans, refusing (check the dry run)"
        }

        // Media files carry the new name `<messageId>.<ext>` since step 8: one pass per directory.
        val orphanMedia = messages.find(Filters.and(orphanFilter, Filters.`in`("msgType", "IMAGE", "AUDIO")))
            .projection(Projections.include("_id"))
            .map { it.getObjectId("_id").toHexString() }.toSet()
        var mediaDeleted = 0
        if (orphanMedia.isNotEmpty()) {
            for (dir in MEDIA_DIRS) {
                File(dir).listFiles()?.forEach { file ->
                    if (file.name.substringBefore('.') in orphanMedia && file.delete()) mediaDeleted++
                }
            }
        }
        // Counted once, before anything is deleted: a run killed in the middle of the delete finds
        // fewer orphans next time, but the first count (the one the check needs) stays.
        markers.updateOne(
            Filters.and(Filters.eq("_id", MARKER_ID), Filters.ne("orphansCounted", true)),
            Updates.combine(Updates.set("orphans", orphans), Updates.set("orphansCounted", true)),
        )
        val deleted = messages.deleteMany(orphanFilter).deletedCount
        log("orphans deleted: $deleted ($withoutChat without a chat, ${orphans - withoutChat} of deleted or unknown chats), $mediaDeleted media files")
    }

    // Step 10. createdVersion orders a chat by age (backfill, initial load). `version` is the last
    // change, so an old message reacted to last week would rank among the newest. Instead: rank
    // 1..N over all messages by sendDate (server time at insert), tie by _id. The counter is raised
    // to at least N, so every message sent after the migration gets a higher createdVersion.
    // Resumable: the ranks are recomputed in full, the same order gives the same values.
    private fun createdVersionsByAge() {
        var rank = 0L
        val batch = ArrayList<UpdateOneModel<Document>>(BATCH_SIZE)
        fun flush() {
            if (batch.isNotEmpty()) messages.bulkWrite(batch, BulkWriteOptions().ordered(false))
            batch.clear()
        }
        messages.find()
            .projection(Projections.include("_id"))
            .sort(Sorts.ascending("sendDate.epochSeconds", "sendDate.nanosecondsOfSecond", "_id"))
            .allowDiskUse(true)
            .forEach { message ->
                rank++
                batch += UpdateOneModel(Filters.eq("_id", message.getObjectId("_id")), Updates.set("createdVersion", rank))
                if (batch.size == BATCH_SIZE) flush()
            }
        flush()
        // Also above every existing `version`: the sync cursor only moves forward, so a new change
        // below an old one would never reach a client that already passed it
        val maxVersion = maxValue("version")
        collection(COUNTERS).updateOne(
            Filters.eq("_id", MESSAGE_COUNTER_ID),
            Updates.max("seq", maxOf(rank, maxVersion)),
            UpdateOptions().upsert(true),
        )
        log("created versions by age: $rank messages ranked, message counter at least ${maxOf(rank, maxVersion)}")
    }

    // Step 8. `group_image_<id>_message.<ext>` / `user_audio_<id>_message.m4a` -> `<id>.<ext>`:
    // one name per message from now on, whatever the chat type. Resumable: renamed files no longer
    // match. If both names exist (e.g. after a manual restore), the old one is the duplicate.
    private fun renameMediaFiles() {
        var renamed = 0
        var duplicates = 0
        for (dir in MEDIA_DIRS) {
            val files = File(dir).listFiles() ?: continue // no media directory outside Docker
            for (file in files) {
                val match = OLD_MEDIA_NAME.matchEntire(file.name) ?: continue
                val target = File(dir, "${match.groupValues[1]}.${match.groupValues[2]}")
                if (target.exists()) {
                    if (file.delete()) duplicates++
                } else {
                    check(file.renameTo(target)) { "Chat migration: could not rename ${file.path}" }
                    renamed++
                }
            }
        }
        log("media files renamed: $renamed, old duplicates deleted: $duplicates")
    }

    // Step 11. Old pins: `chatId` = partner id (group false) or group id (group true).
    private fun migratePinnedChats() {
        val users = collection("users")
        val now = instantDocument(Clock.System.now())
        var changed = 0
        users.find(Filters.elemMatch("settings.pinnedChats", Filters.exists("group", true)))
            .projection(Projections.include("_id", "settings.pinnedChats"))
            .forEach { user ->
                val self = user.getObjectId("_id")
                val pins = user.get("settings", Document::class.java).getList("pinnedChats", Document::class.java)
                val migrated = pins.mapNotNull { pin ->
                    if (!pin.containsKey("group")) return@mapNotNull pin
                    val id = (pin["chatId"] as? String)?.takeIf { ObjectId.isValid(it) }?.let(::ObjectId)
                        ?: return@mapNotNull null
                    val chatId = if (pin.getBoolean("group") == true) {
                        id.takeIf {
                            chats.countDocuments(Filters.and(Filters.eq("_id", id), Filters.eq("deleted", false))) > 0 &&
                                members.countDocuments(Filters.and(Filters.eq("chatId", id), Filters.eq("userId", self))) > 0
                        }
                    } else if (id != self) {
                        val (low, high) = if (self < id) self to id else id to self
                        chats.find(Filters.eq("pairKey", "${low.toHexString()}:${high.toHexString()}")).first()?.getObjectId("_id")
                    } else null
                    chatId?.let { Document("chatId", it.toHexString()).append("pinTimePoint", pin["pinTimePoint"]) }
                }.distinctBy { it["chatId"] }
                users.updateOne(
                    Filters.eq("_id", self),
                    Updates.combine(Updates.set("settings.pinnedChats", migrated), Updates.set("updatedAt", now)),
                )
                changed++
            }
        log("pinned chats migrated for $changed users")
    }

    // Step 12. Same values, new names (null stays null).
    private fun renameEventFields() {
        val events = collection("events")
        events.updateMany(Filters.exists("groupId", true), Updates.rename("groupId", "chatId"))
        events.updateMany(Filters.exists("previousGroupId", true), Updates.rename("previousGroupId", "previousChatId"))
    }

    private fun verify() {
        val marker = markers.find(Filters.eq("_id", MARKER_ID)).first()!!
        val before = marker.get("before", Document::class.java)
        val orphans = marker.getLong("orphans")
        val problems = mutableListOf<String>()

        val chatIds = chats.find().projection(Projections.include("_id")).map { it.getObjectId("_id") }.toSet()
        val withoutChat = messages.countDocuments(Filters.exists("chatId", false))
        if (withoutChat > 0) problems += "$withoutChat messages without chatId"
        val unknownChats = messages.distinct("chatId", ObjectId::class.java).count { it !in chatIds }
        if (unknownChats > 0) problems += "messages point to $unknownChats unknown chats"
        val withoutCreatedVersion = messages.countDocuments(Filters.not(Filters.gt("createdVersion", 0L)))
        if (withoutCreatedVersion > 0) problems += "$withoutCreatedVersion messages without createdVersion"
        val counter = collection(COUNTERS).find(Filters.eq("_id", MESSAGE_COUNTER_ID)).first()?.getLong("seq") ?: 0L
        val maxCreated = maxValue("createdVersion")
        if (maxCreated > counter) problems += "createdVersion $maxCreated above the message counter $counter"
        val maxVersion = maxValue("version")
        if (maxVersion > counter) problems += "version $maxVersion above the message counter $counter"

        val messagesAfter = messages.countDocuments()
        if (before.getLong("messages") != messagesAfter + orphans) {
            problems += "messages before ${before.getLong("messages")} != after $messagesAfter + orphans $orphans"
        }

        val groupChats = chats.countDocuments(Filters.eq("type", "GROUP"))
        if (groupChats != before.getLong("groups")) problems += "groups before ${before.getLong("groups")} != GROUP chats $groupChats"
        // Nobody joined since the start: a migrated member with a join version above 0 would lose history,
        // a group with FULL would show its whole history to whoever is added later
        val lateJoin = members.countDocuments(Filters.ne("joinedAtVersion", 0L))
        if (lateJoin > 0) problems += "$lateJoin member rows with a joinedAtVersion above 0"
        val fullGroups = chats.countDocuments(Filters.and(Filters.eq("type", "GROUP"), Filters.ne("historyVisibility", "SINCE_JOIN")))
        if (fullGroups > 0) problems += "$fullGroups GROUP chats not SINCE_JOIN"

        val directIds = chats.find(Filters.eq("type", "DIRECT")).projection(Projections.include("_id"))
            .map { it.getObjectId("_id") }.toList()
        val directMemberCounts = HashMap<ObjectId, Int>()
        members.aggregate(
            listOf(
                Document("\$match", Document("chatId", Document("\$in", directIds))),
                Document("\$group", Document("_id", "\$chatId").append("n", Document("\$sum", 1))),
            ),
        ).allowDiskUse(true).forEach { directMemberCounts[it.getObjectId("_id")] = it.getInteger("n") }
        val badDirect = directIds.count { directMemberCounts[it] != 2 }
        if (badDirect > 0) problems += "$badDirect DIRECT chats without exactly two members"

        val groupMembersAfter = members.countDocuments() - directMemberCounts.values.sum()
        if (groupMembersAfter != before.getLong("groupMembers")) {
            problems += "group members before ${before.getLong("groupMembers")} != after $groupMembersAfter"
        }

        val directByKey = chats.find(Filters.eq("type", "DIRECT")).projection(Projections.include("pairKey"))
            .map { it.getString("pairKey") }.toSet()
        // Same pairs as step 4: a row with a deleted user or with oneself gets no chat (logged there)
        val users = collection("users").find().projection(Projections.include("_id"))
            .map { it.getObjectId("_id") }.toSet()
        var acceptedWithoutChat = 0
        collection("friendships").find(Filters.eq("status", "ACCEPTED")).forEach {
            val a = it.getObjectId("userId1")
            val b = it.getObjectId("userId2")
            if (a == null || b == null || a == b || a !in users || b !in users) return@forEach
            val key = if (a < b) "${a.toHexString()}:${b.toHexString()}" else "${b.toHexString()}:${a.toHexString()}"
            if (key !in directByKey) acceptedWithoutChat++
        }
        if (acceptedWithoutChat > 0) problems += "$acceptedWithoutChat ACCEPTED friendships without a DIRECT chat"

        check(problems.isEmpty()) { "Chat migration: check failed, marker not written: ${problems.joinToString("; ")}" }
        log("checks passed: $messagesAfter messages, $groupChats GROUP and ${directIds.size} DIRECT chats")
    }

    /** Drops an empty auto-created target first (`renameCollection` fails when it exists). */
    private fun renameInPlace(from: String, to: String) {
        if (collectionExists(to)) {
            check(collection(to).countDocuments() == 0L) { "Chat migration: '$from' and '$to' both hold documents, refusing to rename" }
            collection(to).drop()
        }
        collection(from).renameCollection(MongoNamespace(db.name, to))
    }

    /** The indexes of the model, built by hand: auto-index-creation ran on the empty target. */
    private fun recreateIndexes(type: Class<*>) {
        val ops = mongoTemplate.indexOps(type)
        ops.dropAllIndexes() // all but _id
        IndexResolver.create(mongoTemplate.converter.mappingContext).resolveIndexFor(type).forEach { ops.createIndex(it) }
    }

    /** The highest value of a numeric message field (0 without messages). */
    private fun maxValue(field: String): Long =
        (messages.find().projection(Projections.include(field)).sort(Sorts.descending(field)).limit(1).first()?.get(field) as? Number)?.toLong() ?: 0L

    /** `kotlin.time.Instant` as Spring Data stores it. */
    private fun instantDocument(instant: Instant) =
        Document("epochSeconds", instant.epochSeconds).append("nanosecondsOfSecond", instant.nanosecondsOfSecond)

    private fun log(message: String) = AppLogger.info("Chat migration: $message", tag = TAG)

    private companion object {
        const val MARKER_ID = "chat_based_v1"
        const val TAG = "chatmigration"
        const val ORPHAN_LIMIT = 1000L
        const val BATCH_SIZE = 1000

        // VersionCounterService: one document per SyncCollection in `counters`, value in `seq`.
        const val COUNTERS = "counters"
        const val MESSAGE_COUNTER_ID = "messages"

        // Same directories as ImageManager / AudioManager (they exist inside the Docker image only).
        val MEDIA_DIRS = listOf("/app/images_messages", "/app/audio_messages")
        val OLD_MEDIA_NAME = Regex("""(?:group|user)_(?:image|audio)_([0-9a-f]{24})_message\.(\w+)""")
    }
}
