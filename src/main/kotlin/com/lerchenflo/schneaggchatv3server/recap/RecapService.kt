@file:OptIn(ExperimentalTime::class)

package com.lerchenflo.schneaggchatv3server.recap

import com.lerchenflo.schneaggchatv3server.games.GamesService
import com.lerchenflo.schneaggchatv3server.games.model.LeaderboardPeriod
import com.lerchenflo.schneaggchatv3server.chat.ChatLookupService
import com.lerchenflo.schneaggchatv3server.events.EventsLookupService
import com.lerchenflo.schneaggchatv3server.chat.directPartnerOf
import com.lerchenflo.schneaggchatv3server.chat.model.Chat
import com.lerchenflo.schneaggchatv3server.chat.model.ChatType
import com.lerchenflo.schneaggchatv3server.message.MessageLookupService
import com.lerchenflo.schneaggchatv3server.message.messagemodel.Message
import com.lerchenflo.schneaggchatv3server.message.messagemodel.MessageType
import com.lerchenflo.schneaggchatv3server.message.messagemodel.PollMessage
import com.lerchenflo.schneaggchatv3server.notifications.websocket.connectiontimelogger.ConnectionTimeLogger
import com.lerchenflo.schneaggchatv3server.recap.model.AccountRecap
import com.lerchenflo.schneaggchatv3server.recap.model.BetaTesterRecap
import com.lerchenflo.schneaggchatv3server.recap.model.BetaTesterRow
import com.lerchenflo.schneaggchatv3server.recap.model.DayCount
import com.lerchenflo.schneaggchatv3server.recap.model.DurationDayCount
import com.lerchenflo.schneaggchatv3server.recap.model.DurationMonthCount
import com.lerchenflo.schneaggchatv3server.recap.model.EmojiCount
import com.lerchenflo.schneaggchatv3server.recap.model.EventsRecap
import com.lerchenflo.schneaggchatv3server.recap.model.GamesLeaderboardRecap
import com.lerchenflo.schneaggchatv3server.recap.model.GamesLeaderboardRow
import com.lerchenflo.schneaggchatv3server.recap.model.GlobalRecap
import com.lerchenflo.schneaggchatv3server.recap.model.GroupActivity
import com.lerchenflo.schneaggchatv3server.recap.model.GroupsRecap
import com.lerchenflo.schneaggchatv3server.recap.model.LeaderboardRecap
import com.lerchenflo.schneaggchatv3server.recap.model.LeaderboardRow
import com.lerchenflo.schneaggchatv3server.recap.model.LongestMessageRecap
import com.lerchenflo.schneaggchatv3server.recap.model.MapLeaderboardRecap
import com.lerchenflo.schneaggchatv3server.recap.model.MapLeaderboardRow
import com.lerchenflo.schneaggchatv3server.recap.model.MapRecap
import com.lerchenflo.schneaggchatv3server.recap.model.MessagingRecap
import com.lerchenflo.schneaggchatv3server.recap.model.MonthCount
import com.lerchenflo.schneaggchatv3server.recap.model.MostReactedMessage
import com.lerchenflo.schneaggchatv3server.recap.model.PartnerRecap
import com.lerchenflo.schneaggchatv3server.recap.model.PasswordResetRecap
import com.lerchenflo.schneaggchatv3server.recap.model.PollsRecap
import com.lerchenflo.schneaggchatv3server.recap.model.ReactionsRecap
import com.lerchenflo.schneaggchatv3server.recap.model.RecapResponse
import com.lerchenflo.schneaggchatv3server.recap.model.SocialRecap
import com.lerchenflo.schneaggchatv3server.recap.model.UsageTimeRecap
import com.lerchenflo.schneaggchatv3server.repository.LogRepository
import com.lerchenflo.schneaggchatv3server.repository.MapEntryVersionRepository
import com.lerchenflo.schneaggchatv3server.schneaggmap.model.MapChangeType
import com.lerchenflo.schneaggchatv3server.user.UserLookupService
import com.lerchenflo.schneaggchatv3server.user.friends.FriendsLookupService
import com.lerchenflo.schneaggchatv3server.user.friends.friendshipmodel.FriendshipStatus
import com.lerchenflo.schneaggchatv3server.user.usermodel.User
import com.lerchenflo.schneaggchatv3server.schneaggmap.model.MapEntryVersion
import com.lerchenflo.schneaggchatv3server.util.Log
import com.lerchenflo.schneaggchatv3server.util.LogType
import org.bson.types.ObjectId
import org.springframework.data.domain.Sort
import org.springframework.data.mongodb.core.MongoTemplate
import org.springframework.data.mongodb.core.aggregation.Aggregation
import org.springframework.data.mongodb.core.getCollectionName
import org.springframework.data.mongodb.core.query.Criteria
import org.springframework.data.mongodb.core.query.Query
import org.springframework.stereotype.Service
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.number
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import kotlinx.datetime.todayIn
import org.springframework.data.mongodb.core.aggregate
import kotlin.math.roundToInt
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.time.ExperimentalTime

private const val LEADERBOARD_SIZE = 20
private const val GAMES_LEADERBOARD_SIZE = 10
internal val RECAP_ZONE: TimeZone = TimeZone.of("Europe/Vienna")

/**
 * The recap season of [year] in epoch seconds, end exclusive: 15 Dec of the year before, 00:00, up to
 * 15 Dec of [year], 00:00, Vienna time (so the last day counted is 14 Dec). 15 Dec is the recap day:
 * from then on nothing in the recap changes, so nobody can watch other users' counts go up live.
 */
internal fun recapWindow(year: Int): Pair<Long, Long> = recapDay(year - 1) to recapDay(year)

/** Change from [before] to [now] in whole percent, null when there is nothing to compare with. */
internal fun growthPercent(now: Long, before: Long): Int? =
    if (before == 0L) null else ((now - before) * 100.0 / before).roundToInt()

private fun recapDay(year: Int): Long = LocalDate(year, 12, 15).atStartOfDayIn(RECAP_ZONE).epochSeconds

/**
 * A message as the recap reads it: "from a user, to a GROUP chat or to a DIRECT partner", worked out
 * once per message by [forRecap].
 */
internal class RecapMessage(
    private val message: Message,
    /** The sender, for a SYSTEM message the actor. */
    val senderId: ObjectId,
    /** The GROUP chat, or the sender's partner in a DIRECT chat. */
    val recapTarget: ObjectId,
    val recapGroup: Boolean,
) {
    val id get() = message.id
    val msgType get() = message.msgType
    val content get() = message.content
    val poll get() = message.poll
    val systemEvent get() = message.systemEvent
    val sendDate get() = message.sendDate
    val readers get() = message.readers
    val reactions get() = message.reactions
}

/** Null for a message of a chat that is not in [chats]. */
internal fun Message.forRecap(chats: Map<ObjectId, Chat>): RecapMessage? {
    val chat = chats[chatId] ?: return null
    val sender = senderId ?: systemEvent?.actorId ?: return null
    val target = if (chat.type == ChatType.GROUP) chat.id else runCatching { chat.directPartnerOf(sender) }.getOrNull() ?: return null
    return RecapMessage(this, senderId = sender, recapTarget = target, recapGroup = chat.type == ChatType.GROUP)
}

@Service
class RecapService(
    private val messageLookupService: MessageLookupService,
    private val chatLookupService: ChatLookupService,
    private val userLookupService: UserLookupService,
    private val friendsLookupService: FriendsLookupService,
    private val gamesService: GamesService,
    private val logRepository: LogRepository,
    private val mapEntryVersionRepository: MapEntryVersionRepository,
    private val connectionTimeLogger: ConnectionTimeLogger,
    private val recapFeedbackBuilder: RecapFeedbackBuilder,
    private val recapCommonHobbiesBuilder: RecapCommonHobbiesBuilder,
    private val eventsLookupService: EventsLookupService,
    private val mongoTemplate: MongoTemplate,
) {

    fun buildRecap(requesterId: ObjectId, year: Int): RecapResponse {
        val [yearStart, yearEnd] = recapWindow(year)

        val self = requireNotNull(userLookupService.findById(requesterId)) { "Requesting user not found" }
        // System messages (group changes, friend accepted, wakes) are server-authored, not
        // something the user actually sent or received - exclude them from every statistic below.
        // Wakes are the one statistic that reads system messages, see buildWakeRecap.
        val chatsById = chatLookupService.getAccesses(requesterId).associate { it.chat.id to it.chat }
        val rawMessages = messageLookupService.getAllUserMessages(requesterId).mapNotNull { it.forRecap(chatsById) }
        val allMessages = rawMessages.filter { it.msgType != MessageType.SYSTEM }
        val yearMessages = allMessages.filter { it.sendDate.epochSeconds in yearStart until yearEnd }

        // Collect every user/group id referenced anywhere so we can resolve names in one batch call each -
        // the client may not have these users/groups synced, so every id below ships with a resolved name.
        val userIds = mutableSetOf(requesterId)
        val groupIds = mutableSetOf<ObjectId>()
        allMessages.forEach { message ->
            if (message.recapGroup) {
                groupIds += message.recapTarget
            } else {
                userIds += message.senderId
                userIds += message.recapTarget
            }
            message.reactions.forEach { userIds += it.userId }
            message.poll?.voteOptions?.forEach { option -> option.voters.forEach { userIds += it.userId } }
        }

        val usernames = userLookupService.findAllById(userIds.toList()).associate { it.id to it.username }
        val groupNames = groupIds.associateWith { chatsById[it]?.name.orEmpty() }
        val nameFor: (ObjectId) -> String = { usernames[it] ?: "Unknown" }
        val groupNameFor: (ObjectId) -> String = { groupNames[it] ?: "Unknown group" }

        return RecapResponse(
            year = year,
            generatedAt = Clock.System.now().toEpochMilliseconds(),
            account = buildAccountRecap(self, requesterId, yearStart, yearEnd),
            messaging = buildMessagingRecap(allMessages, yearMessages, requesterId, nameFor, groupNameFor),
            reactions = buildReactionsRecap(allMessages, yearMessages, requesterId),
            polls = buildPollsRecap(allMessages, yearMessages, requesterId, yearStart, yearEnd),
            social = buildSocialRecap(requesterId, yearStart, yearEnd),
            topPartners = buildTopPartners(yearMessages, requesterId, nameFor, groupNameFor),
            globalLeaderboard = buildLeaderboard(requesterId, yearStart, yearEnd),
            groups = buildGroupsRecap(requesterId, yearMessages, groupNameFor),
            map = buildMapRecap(requesterId, yearStart, yearEnd),
            gamesLeaderboard = buildGamesLeaderboard(requesterId, year),
            betaTester = buildBetaTesterRecap(requesterId, yearStart, yearEnd),
            passwordResets = buildPasswordResetRecap(requesterId, yearStart, yearEnd),
            usageTime = buildUsageTimeRecap(requesterId, yearStart, yearEnd),
            feedback = recapFeedbackBuilder.build(requesterId, yearStart, yearEnd),
            chatHabits = buildChatHabitsRecap(allMessages, requesterId, yearStart, yearEnd, nameFor),
            wakes = buildWakeRecap(
                wakeLogs = logRepository.findByLogTypeAndUserId(LogType.WAKE_SENT, requesterId),
                rawMessages = rawMessages,
                requesterId = requesterId,
                yearStart = yearStart,
                yearEnd = yearEnd,
                nameFor = { id, group -> wakeNameFor(id, group, chatsById) },
            ),
            events = loadEventsRecap(requesterId, yearStart, yearEnd),
            commonHobbies = recapCommonHobbiesBuilder.build(self),
            global = buildGlobalRecap(year),
        )
    }

    private fun buildGlobalRecap(year: Int): GlobalRecap {
        fun newUsers(season: Int): Long {
            val [start, end] = recapWindow(season)
            return userLookupService.countCreatedBetween(start, end)
        }

        val thisYear = newUsers(year)
        val lastYear = newUsers(year - 1)
        return GlobalRecap(
            newUsersThisYear = thisYear,
            newUsersLastYear = lastYear,
            newUsersGrowthPercent = growthPercent(now = thisYear, before = lastYear),
        )
    }

    private fun loadEventsRecap(requesterId: ObjectId, yearStart: Long, yearEnd: Long): EventsRecap {
        val friends = friendsLookupService.getFriends(requesterId)
        return buildEventsRecap(
            events = eventsLookupService.findStartedGoing(requesterId, Clock.System.now()),
            requesterId = requesterId,
            yearStart = yearStart,
            yearEnd = yearEnd,
            canAccess = { eventsLookupService.canAccess(requesterId, it, friends) },
            nameFor = { userLookupService.findById(it)?.username ?: "Unknown" },
        )
    }

    // Wake targets and wakers are mostly in the names resolved above, but those come from non-system
    // messages only, so a friend who was woken and never written to would be missing - look up the
    // (at most two) ids directly. A group only from the user's current chats: a group they left (or
    // one deleted since) stays "Unknown group", so a later rename never reaches a former member.
    private fun wakeNameFor(id: ObjectId, group: Boolean, chatsById: Map<ObjectId, Chat>): String =
        if (group) chatsById[id]?.name.orEmpty().ifEmpty { "Unknown group" }
        else userLookupService.findById(id)?.username ?: "Unknown"

    private fun countLogs(logType: LogType, userId: ObjectId, yearStart: Long? = null, yearEnd: Long? = null): Long {
        val criteria = Criteria.where("logType").`is`(logType.name).and("userId").`is`(userId)
        if (yearStart != null && yearEnd != null) criteria.and("timestamp.epochSeconds").gte(yearStart).lt(yearEnd)
        return mongoTemplate.count(Query(criteria), Log::class.java)
    }

    private fun Instant.local(): LocalDateTime = toLocalDateTime(RECAP_ZONE)

    // One session per WebSocket connection. Parallel sessions (phone + desktop) are deliberately
    // NOT merged - each device's online time counts on its own. A session is attributed to the
    // day/month/hour it started in.
    private fun buildUsageTimeRecap(requesterId: ObjectId, yearStart: Long, yearEnd: Long): UsageTimeRecap {
        val sessions = connectionTimeLogger.getUserSessions(requesterId)
            .map { (val startTime, val endTime) -> startTime to (endTime - startTime).inWholeMilliseconds }
            .filter { [_, millis] -> millis > 0 }
        val yearSessions = sessions.filter { [start, _] -> start.epochSeconds in yearStart until yearEnd }

        val totalThisYear = yearSessions.sumOf { it.second }
        val longest = yearSessions.maxByOrNull { it.second }

        val busiestDay = yearSessions
            .groupBy({ it.first.local().date }, { it.second })
            .mapValues { it.value.sum() }
            .maxByOrNull { it.value }
            ?.let { DurationDayCount(date = it.key.toString(), millis = it.value) }

        val busiestHour = yearSessions
            .groupBy({ it.first.local().hour }, { it.second })
            .mapValues { it.value.sum() }
            .maxByOrNull { it.value }
            ?.key

        val perMonth = (1..12).map { month ->
            DurationMonthCount(
                month = month,
                millis = yearSessions.filter { it.first.local().month.number == month }.sumOf { it.second },
            )
        }

        return UsageTimeRecap(
            totalMillisThisYear = totalThisYear,
            totalMillisAllTime = sessions.sumOf { it.second },
            sessionCountThisYear = yearSessions.size.toLong(),
            averageSessionMillis = if (yearSessions.isNotEmpty()) totalThisYear / yearSessions.size else 0L,
            longestSessionMillis = longest?.second ?: 0L,
            longestSessionAt = longest?.first?.toEpochMilliseconds(),
            busiestDay = busiestDay,
            busiestHourOfDay = busiestHour,
            perMonth = perMonth,
            // Coarsened to the first of the month: the exact value is one real user's connect time
            trackingSince = connectionTimeLogger.getTrackingStart()?.let {
                val day = it.local().date
                LocalDate(day.year, day.month, 1).atStartOfDayIn(RECAP_ZONE).toEpochMilliseconds()
            },
        )
    }

    private fun buildAccountRecap(self: User, requesterId: ObjectId, yearStart: Long, yearEnd: Long): AccountRecap {
        val logins = logRepository.findByLogTypeAndUserId(LogType.USER_LOGIN, requesterId)
        val friendRequests = logRepository.findByLogTypeAndUserId(LogType.FRIEND_REQUEST_SENT, requesterId)
        val loginsThisYear = logins.count { it.timestamp.epochSeconds in yearStart until yearEnd }
        val friendRequestsThisYear = friendRequests.count { it.timestamp.epochSeconds in yearStart until yearEnd }

        return AccountRecap(
            userId = requesterId.toHexString(),
            username = self.username,
            memberSince = self.createdAt.toEpochMilliseconds(),
            accountAgeDays = (Clock.System.now() - self.createdAt).inWholeDays.toInt(),
            emailVerified = self.emailVerifiedAt != null,
            loginCountThisYear = loginsThisYear.toLong(),
            loginCountAllTime = logins.size.toLong(),
            friendRequestsSentThisYear = friendRequestsThisYear.toLong(),
            friendRequestsSentAllTime = friendRequests.size.toLong(),
        )
    }

    // Vienna wall-clock time of the send date, for calendar/hour bucketing.
    private fun RecapMessage.sentLocal(): LocalDateTime = sendDate.local()

    private fun buildMessagingRecap(
        allMessages: List<RecapMessage>,
        yearMessages: List<RecapMessage>,
        requesterId: ObjectId,
        nameFor: (ObjectId) -> String,
        groupNameFor: (ObjectId) -> String,
    ): MessagingRecap {
        val sentAllTimeMessages = allMessages.filter { it.senderId == requesterId }
        val sentYearMessages = yearMessages.filter { it.senderId == requesterId }

        val sentByType = sentYearMessages.groupingBy { it.msgType.name }.eachCount()
            .mapValues { it.value.toLong() }

        val textLike = sentYearMessages.filter {
            (it.msgType == MessageType.TEXT || it.msgType == MessageType.IMAGE) && it.content.isNotBlank()
        }
        val totalChars = textLike.sumOf { it.content.length.toLong() }
        val totalWords = textLike.sumOf { it.content.trim().split(Regex("\\s+")).size.toLong() }
        val avgLength = if (textLike.isNotEmpty()) textLike.map { it.content.length }.average() else 0.0
        val longest = textLike.maxByOrNull { it.content.length }?.let {
            LongestMessageRecap(
                content = it.content,
                length = it.content.length,
                sentAt = it.sendDate.toEpochMilliseconds(),
                toId = it.recapTarget.toHexString(),
                toName = if (it.recapGroup) groupNameFor(it.recapTarget) else nameFor(it.recapTarget),
                group = it.recapGroup,
            )
        }

        val dayCounts = sentYearMessages.groupingBy { it.sentLocal().date }.eachCount()
        val busiestDay = dayCounts.entries.maxByOrNull { it.value }
            ?.let { DayCount(date = it.key.toString(), count = it.value.toLong()) }

        val hourCounts = sentYearMessages.groupingBy { it.sentLocal().hour }.eachCount()
        val busiestHour = hourCounts.entries.maxByOrNull { it.value }?.key

        val perMonth = (1..12).map { month ->
            MonthCount(month = month, count = sentYearMessages.count { it.sentLocal().month.number == month }.toLong())
        }
        val mostActiveMonth = perMonth.filter { it.count > 0 }.maxByOrNull { it.count }

        val sentDates = sentAllTimeMessages.map { it.sentLocal().date }.toSortedSet()
        var longestStreak = 0
        var currentStreak = 0
        var previous: LocalDate? = null
        for (date in sentDates) {
            currentStreak = if (previous != null && date == previous.plus(1, DateTimeUnit.DAY)) currentStreak + 1 else 1
            longestStreak = maxOf(longestStreak, currentStreak)
            previous = date
        }

        val firstMessageEverAt = sentAllTimeMessages.minByOrNull { it.sendDate.epochSeconds }?.sendDate?.toEpochMilliseconds()

        return MessagingRecap(
            messagesSentThisYear = sentYearMessages.size.toLong(),
            messagesReceivedThisYear = (yearMessages.size - sentYearMessages.size).toLong(),
            messagesSentAllTime = sentAllTimeMessages.size.toLong(),
            messagesReceivedAllTime = (allMessages.size - sentAllTimeMessages.size).toLong(),
            sentByType = sentByType,
            totalCharactersTypedThisYear = totalChars,
            totalWordsTypedThisYear = totalWords,
            averageMessageLength = avgLength,
            longestMessage = longest,
            busiestDay = busiestDay,
            busiestHourOfDay = busiestHour,
            mostActiveMonth = mostActiveMonth,
            perMonth = perMonth,
            longestStreakDays = longestStreak,
            firstMessageEverAt = firstMessageEverAt,
        )
    }

    private fun buildReactionsRecap(
        allMessages: List<RecapMessage>,
        yearMessages: List<RecapMessage>,
        requesterId: ObjectId,
    ): ReactionsRecap {
        val givenAllTime = allMessages.sumOf { m -> m.reactions.count { it.userId == requesterId }.toLong() }
        val givenYear = yearMessages.sumOf { m -> m.reactions.count { it.userId == requesterId }.toLong() }
        val receivedAllTime = allMessages.filter { it.senderId == requesterId }.sumOf { it.reactions.size.toLong() }
        val receivedYear = yearMessages.filter { it.senderId == requesterId }.sumOf { it.reactions.size.toLong() }

        val topGiven = yearMessages.flatMap { m -> m.reactions.filter { it.userId == requesterId } }
            .groupingBy { it.content }.eachCount()
            .entries.sortedByDescending { it.value }.take(5)
            .map { EmojiCount(it.key, it.value.toLong()) }

        val receivedYearReactions = yearMessages.filter { it.senderId == requesterId }.flatMap { it.reactions }
        val topReceived = receivedYearReactions.groupingBy { it.content }.eachCount()
            .entries.sortedByDescending { it.value }.take(5)
            .map { EmojiCount(it.key, it.value.toLong()) }

        val mostReacted = yearMessages.filter { it.senderId == requesterId && it.reactions.isNotEmpty() }
            .maxByOrNull { it.reactions.size }
            ?.let { MostReactedMessage(content = it.content, reactionCount = it.reactions.size, sentAt = it.sendDate.toEpochMilliseconds()) }

        return ReactionsRecap(
            reactionsGivenThisYear = givenYear,
            reactionsReceivedThisYear = receivedYear,
            reactionsGivenAllTime = givenAllTime,
            reactionsReceivedAllTime = receivedAllTime,
            topEmojiGiven = topGiven,
            topEmojiReceived = topReceived,
            mostReactedMessage = mostReacted,
        )
    }

    private fun buildPollsRecap(
        allMessages: List<RecapMessage>,
        yearMessages: List<RecapMessage>,
        requesterId: ObjectId,
        yearStart: Long,
        yearEnd: Long,
    ): PollsRecap {
        val pollsCreated = yearMessages.count { it.msgType == MessageType.POLL && it.senderId == requesterId }
        // A vote counts in the year it was cast, even on an older poll; sub polls count too.
        fun PollMessage.votesInYear(): Long = voteOptions.sumOf { option ->
            option.voters.count { it.userId == requesterId && it.votedAt.epochSeconds in yearStart until yearEnd }.toLong() +
                (option.subPoll?.votesInYear() ?: 0L)
        }
        val votesCast = allMessages.sumOf { it.poll?.votesInYear() ?: 0L }
        return PollsRecap(pollsCreated = pollsCreated.toLong(), pollVotesCast = votesCast)
    }

    private fun buildSocialRecap(requesterId: ObjectId, yearStart: Long, yearEnd: Long): SocialRecap {
        val friends = friendsLookupService.getFriends(requesterId)
        val pendingReceived = friendsLookupService.getPendingRequests(requesterId)
        val pendingSent = friendsLookupService.getSentRequests(requesterId)
        val newFriendsThisYear = friendsLookupService.getAllInteractions(requesterId).count {
            it.status == FriendshipStatus.ACCEPTED && (it.lastChanged?.epochSeconds ?: Long.MIN_VALUE) in yearStart until yearEnd
        }

        return SocialRecap(
            friendsCount = friends.size,
            pendingRequestsReceived = pendingReceived.size,
            pendingRequestsSent = pendingSent.size,
            newFriendsThisYear = newFriendsThisYear,
        )
    }

    private fun buildTopPartners(
        yearMessages: List<RecapMessage>,
        requesterId: ObjectId,
        nameFor: (ObjectId) -> String,
        groupNameFor: (ObjectId) -> String,
    ): List<PartnerRecap> {
        data class Key(val id: ObjectId, val isGroup: Boolean)
        data class Counts(var total: Long = 0, var fromMe: Long = 0, var fromThem: Long = 0)

        val counts = mutableMapOf<Key, Counts>()
        for (message in yearMessages) {
            val key = if (message.recapGroup) {
                Key(message.recapTarget, true)
            } else {
                Key(if (message.senderId == requesterId) message.recapTarget else message.senderId, false)
            }
            val bucket = counts.getOrPut(key) { Counts() }
            bucket.total++
            if (message.senderId == requesterId) bucket.fromMe++ else bucket.fromThem++
        }

        return counts.entries.sortedByDescending { it.value.total }.take(10).map { (key, bucket) ->
            PartnerRecap(
                id = key.id.toHexString(),
                name = if (key.isGroup) groupNameFor(key.id) else nameFor(key.id),
                group = key.isGroup,
                messagesExchanged = bucket.total,
                messagesFromMe = bucket.fromMe,
                messagesFromThem = bucket.fromThem,
            )
        }
    }

    private data class SenderCount(val senderId: ObjectId, val count: Long)

    /**
     * Global, app-wide "top chatters" leaderboard for the recap's year, mirroring the top-N + own-true-rank
     * pattern used by GamesService.getHighscores. The times are epoch seconds, [yearEnd] exclusive.
     * Keywords: recap, leaderboard, ranking, messages, chatters, count, year
     */
    private fun buildLeaderboard(requesterId: ObjectId, yearStart: Long, yearEnd: Long): LeaderboardRecap {
        val aggregation = Aggregation.newAggregation(
            Aggregation.match(
                Criteria.where("deleted").`is`(false)
                    .and("msgType").ne(MessageType.SYSTEM)
                    .and("sendDate.epochSeconds").gte(yearStart).lt(yearEnd)
            ),
            Aggregation.group("senderId")
                .count().`as`("count")
                .first("senderId").`as`("senderId"),
            Aggregation.sort(Sort.Direction.DESC, "count"),
        )
        val ranked = mongoTemplate.aggregate<SenderCount>(aggregation, mongoTemplate.getCollectionName<Message>()).mappedResults

        val top = ranked.take(LEADERBOARD_SIZE)
        val usernames = userLookupService.findAllById(top.map { it.senderId }).associate { it.id to it.username }
        val topRows = top.mapIndexed { index, (val senderId, val count) ->
            LeaderboardRow(
                rank = index + 1,
                userId = senderId.toHexString(),
                username = usernames[senderId] ?: "Unknown",
                messageCount = count,
            )
        }

        val myIndex = ranked.indexOfFirst { it.senderId == requesterId }
        return LeaderboardRecap(
            top = topRows,
            myRank = if (myIndex >= 0) myIndex + 1 else null,
            myMessageCount = ranked.getOrNull(myIndex)?.count ?: 0,
        )
    }

    private fun buildGroupsRecap(
        requesterId: ObjectId,
        yearMessages: List<RecapMessage>,
        groupNameFor: (ObjectId) -> String,
    ): GroupsRecap {
        val memberGroups = chatLookupService.getAccesses(requesterId).map { it.chat }.filter { it.type == ChatType.GROUP }
        val memberGroupIds = memberGroups.map { it.id }
        val createdCount = memberGroups.count { it.creatorId == requesterId }

        val mostActiveGroup = yearMessages.filter { it.recapGroup }
            .groupingBy { it.recapTarget }.eachCount()
            .entries.maxByOrNull { it.value }
            ?.let { GroupActivity(groupId = it.key.toHexString(), groupName = groupNameFor(it.key), messageCount = it.value.toLong()) }

        return GroupsRecap(
            memberOfCount = memberGroupIds.size,
            createdCount = createdCount,
            mostActiveGroup = mostActiveGroup,
        )
    }

    private fun buildMapRecap(requesterId: ObjectId, yearStart: Long, yearEnd: Long): MapRecap {
        val versions = mapEntryVersionRepository.findByEditedBy(requesterId)
        val created = versions.filter { it.changeType == MapChangeType.CREATE }
        val edited = versions.filter { it.changeType == MapChangeType.UPDATE }

        return MapRecap(
            entriesCreatedThisYear = created.count { it.editedAt.epochSeconds in yearStart until yearEnd }.toLong(),
            entriesCreatedAllTime = created.size.toLong(),
            entriesEditedThisYear = edited.count { it.editedAt.epochSeconds in yearStart until yearEnd }.toLong(),
            entriesEditedAllTime = edited.size.toLong(),
            leaderboard = buildMapLeaderboard(requesterId, yearStart, yearEnd),
        )
    }

    private data class ContributorCount(val editedBy: ObjectId, val count: Long)

    /**
     * Global "top map contributors" for the recap's year: one point per CREATE or UPDATE version.
     * Deletions are left out so removing entries never climbs the ranking. Same top-N + own-true-rank
     * pattern as [buildLeaderboard].
     * Keywords: recap, leaderboard, ranking, map, contributors, edits, year
     */
    private fun buildMapLeaderboard(requesterId: ObjectId, yearStart: Long, yearEnd: Long): MapLeaderboardRecap {
        val aggregation = Aggregation.newAggregation(
            Aggregation.match(
                Criteria.where("changeType").`in`(MapChangeType.CREATE.name, MapChangeType.UPDATE.name)
                    .and("editedAt.epochSeconds").gte(yearStart).lt(yearEnd)
            ),
            Aggregation.group("editedBy")
                .count().`as`("count")
                .first("editedBy").`as`("editedBy"),
            Aggregation.sort(Sort.Direction.DESC, "count"),
        )
        val ranked = mongoTemplate.aggregate<ContributorCount>(aggregation, mongoTemplate.getCollectionName<MapEntryVersion>()).mappedResults

        val top = ranked.take(LEADERBOARD_SIZE)
        val usernames = userLookupService.findAllById(top.map { it.editedBy }).associate { it.id to it.username }
        val topRows = top.mapIndexed { index, (val editedBy, val count) ->
            MapLeaderboardRow(
                rank = index + 1,
                userId = editedBy.toHexString(),
                username = usernames[editedBy] ?: "Unknown",
                contributionCount = count,
            )
        }

        val myIndex = ranked.indexOfFirst { it.editedBy == requesterId }
        return MapLeaderboardRecap(
            top = topRows,
            myRank = if (myIndex >= 0) myIndex + 1 else null,
            myContributionCount = ranked.getOrNull(myIndex)?.count ?: 0,
        )
    }

    // Reuses the public global ranking from the games screen. It can only rank from a start date up to
    // now, so the current year uses YEARLY and an older recap year falls back to ALL_TIME. It does not
    // follow recapWindow: the same ranking is visible live on the games screen anyway.
    private fun buildGamesLeaderboard(requesterId: ObjectId, year: Int): GamesLeaderboardRecap {
        val period = if (year == Clock.System.todayIn(RECAP_ZONE).year) LeaderboardPeriod.YEARLY else LeaderboardPeriod.ALL_TIME
        val entries = gamesService.getGlobalRanking(period, requesterId).entries
        val requesterHex = requesterId.toHexString()
        val mine = entries.find { it.userId == requesterHex }
        return GamesLeaderboardRecap(
            top = entries.filter { it.rank <= GAMES_LEADERBOARD_SIZE }.map {
                GamesLeaderboardRow(
                    rank = it.rank,
                    userId = it.userId,
                    username = it.username,
                    points = it.points,
                    boardsPlayed = it.boardsPlayed,
                    gamesPlayed = it.gamesPlayed,
                )
            },
            myRank = mine?.rank,
            myPoints = mine?.points ?: 0,
            myBoardsPlayed = mine?.boardsPlayed ?: 0,
            myGamesPlayed = mine?.gamesPlayed ?: 0,
        )
    }

    private data class UserExceptionCount(val userId: ObjectId, val count: Long)

    /**
     * Ranking of exceptions thrown per user over all years up to the recap window's end (not year-scoped,
     * but frozen on the recap day like the other rankings) - the "betatester" stat.
     * The population that ever hit an exception is small, so the full list ships, not just a top-N.
     * Keywords: recap, ranking, exceptions, errors, bugs, betatester, user
     */
    private fun buildBetaTesterRecap(requesterId: ObjectId, yearStart: Long, yearEnd: Long): BetaTesterRecap {
        val aggregation = Aggregation.newAggregation(
            Aggregation.match(
                Criteria.where("logType").`is`(LogType.EXCEPTION_THROWN.name).and("userId").ne(null)
                    .and("timestamp.epochSeconds").lt(yearEnd)
            ),
            Aggregation.group("userId")
                .count().`as`("count")
                .first("userId").`as`("userId"),
            Aggregation.sort(Sort.Direction.DESC, "count"),
        )
        val ranked = mongoTemplate.aggregate<UserExceptionCount>(aggregation, mongoTemplate.getCollectionName<Log>()).mappedResults

        val usernames = userLookupService.findAllById(ranked.map { it.userId }).associate { it.id to it.username }
        val rows = ranked.mapIndexed { index, (val userId, val count) ->
            BetaTesterRow(
                rank = index + 1,
                userId = userId.toHexString(),
                username = usernames[userId] ?: "Unknown",
                exceptionCount = count,
            )
        }

        val myIndex = ranked.indexOfFirst { it.userId == requesterId }
        val details = crashDetails(logRepository.findByLogTypeAndUserId(LogType.EXCEPTION_THROWN, requesterId))
        return BetaTesterRecap(
            all = rows,
            myRank = if (myIndex >= 0) myIndex + 1 else null,
            myExceptionCount = ranked.getOrNull(myIndex)?.count ?: 0,
            myTopException = details.topException,
            myTopEndpoint = details.topEndpoint,
            myFirstExceptionAt = details.firstAt,
            myPushFailuresThisYear = countLogs(LogType.PUSH_FAILED, requesterId, yearStart, yearEnd),
            myPushFailuresAllTime = countLogs(LogType.PUSH_FAILED, requesterId),
        )
    }

    private fun buildPasswordResetRecap(requesterId: ObjectId, yearStart: Long, yearEnd: Long): PasswordResetRecap {
        val resets = logRepository.findByLogTypeAndUserId(LogType.PASSWORD_RESET_EMAIL_SENT, requesterId)
        val thisYear = resets.count { it.timestamp.epochSeconds in yearStart until yearEnd }
        return PasswordResetRecap(
            passwordResetEmailsSentThisYear = thisYear.toLong(),
            passwordResetEmailsSentAllTime = resets.size.toLong(),
            failedLoginsThisYear = countLogs(LogType.LOGIN_FAILED, requesterId, yearStart, yearEnd),
            failedLoginsAllTime = countLogs(LogType.LOGIN_FAILED, requesterId),
        )
    }
}
