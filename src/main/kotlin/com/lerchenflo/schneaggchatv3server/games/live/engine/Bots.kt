package com.lerchenflo.schneaggchatv3server.games.live.engine

import com.lerchenflo.schneaggchatv3server.games.live.protocol.LiveRefusal
import com.lerchenflo.schneaggchatv3server.util.AppLogger
import com.lerchenflo.schneaggchatv3server.util.Json
import org.bson.types.ObjectId
import tools.jackson.databind.JsonNode
import kotlin.math.exp
import kotlin.math.ln
import kotlin.random.Random
import kotlin.random.asJavaRandom

/**
 * Computer players sit in a normal seat with a user id of their own: 22 zeros and their number. No real user can
 * have one, the first part of an ObjectId is the time it was made. The app makes the name from the number.
 */
object BotIds {
    private const val PREFIX_LENGTH = 22
    private val PREFIX = "0".repeat(PREFIX_LENGTH)

    /** [number] counts from 1. */
    fun of(number: Int): ObjectId = ObjectId(PREFIX + number.toString(16).padStart(24 - PREFIX_LENGTH, '0'))

    fun isBot(userId: ObjectId): Boolean = userId.toHexString().startsWith(PREFIX)
}

/** Lobby setting of every game whose bots take normal seats: how many the host wants, people who join take their seats. */
const val BOT_COUNT_SETTING = "botCount"

fun botCountSetting(maxPlayers: Int, default: Int = 0) =
    SettingSpec.choice(BOT_COUNT_SETTING, (0 until maxPlayers).map { it.toString() }, default.toString(), resetsReady = true)

fun wantedBots(settings: Map<String, Any>): Int = (settings[BOT_COUNT_SETTING] as? String)?.toInt() ?: 0

/**
 * Plays the computer players of one match. It may only use what a player in that seat can know, and its moves go
 * through [LiveGame.onInput] like those of a person.
 */
interface BotPlayer {
    /** What this bot has to do right now, null for nothing. Every different value is planned and played once. */
    fun task(botId: ObjectId): Any?

    /** Called once for every new [task]. Null: the bot lets it pass. */
    fun plan(botId: ObjectId, random: Random): BotMove?
}

/** [payload] is only made when the time has come, so it knows what happened until then. */
class BotMove(val at: Long, val payload: () -> Map<String, Any?>)

/** Asks the [player] what the bots do and plays it when the time has come. */
class BotDriver(private val botIds: List<ObjectId>, private val player: BotPlayer, private val random: Random, private val play: (ObjectId, JsonNode) -> Unit) {

    private class Plan(val task: Any, val move: BotMove?) {
        var isPlayed = false
    }

    private val plans = HashMap<ObjectId, Plan>()

    fun tick(now: Long, isOver: () -> Boolean) {
        for (botId in botIds) {
            if (isOver()) return
            val task = player.task(botId)
            if (task == null) {
                plans.remove(botId)
                continue
            }
            val plan = plans[botId]?.takeIf { it.task == task } ?: Plan(task, player.plan(botId, random)).also { plans[botId] = it }
            val move = plan.move ?: continue
            if (plan.isPlayed || now < move.at) continue
            plan.isPlayed = true
            try {
                play(botId, Json.mapper.valueToTree(move.payload()))
            } catch (e: LiveRefusal) {
                AppLogger.warn("A bot sent a broken move: ${e.message}", tag = "live_bot_refused")
            }
        }
    }
}

/** Around [typical], sometimes much longer and never much shorter, like people take their time. */
fun Random.humanMillis(typical: Long, spread: Double = 0.35): Long = exp(ln(typical.toDouble()) + gaussian() * spread).toLong()

fun Random.gaussian(): Double = asJavaRandom().nextGaussian()

fun Random.chance(probability: Double): Boolean = nextDouble() < probability
