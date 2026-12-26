package com.lerchenflo.schneaggchatv3server.games.live.swipe

import com.lerchenflo.schneaggchatv3server.games.live.engine.BotMove
import com.lerchenflo.schneaggchatv3server.games.live.engine.BotPlayer
import com.lerchenflo.schneaggchatv3server.games.live.engine.BotSeat
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGame
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameContext
import com.lerchenflo.schneaggchatv3server.games.live.engine.Presence
import com.lerchenflo.schneaggchatv3server.games.live.engine.chance
import com.lerchenflo.schneaggchatv3server.games.live.engine.humanMillis
import com.lerchenflo.schneaggchatv3server.games.live.engine.ranked
import com.lerchenflo.schneaggchatv3server.games.live.engine.refuseSpectator
import com.lerchenflo.schneaggchatv3server.games.live.protocol.ErrorCode
import com.lerchenflo.schneaggchatv3server.games.live.protocol.FrameFields
import com.lerchenflo.schneaggchatv3server.games.live.protocol.refuse
import com.lerchenflo.schneaggchatv3server.games.live.swipe.SwipeFrame.Standing
import org.bson.types.ObjectId
import tools.jackson.databind.JsonNode
import kotlin.random.Random

/**
 * Everybody sees the same arrow at the same moment. Whoever swipes wrong, too late or at an arrow that
 * must not be swiped is out; the last one left wins. As in Odd One Out the reaction time the app measured
 * counts, and a swipe may have been on its way for at most [LINE_CREDIT_MS].
 */
class SwipeMatch(
    private val context: LiveGameContext,
    playerIds: List<ObjectId>,
    private val random: Random,
    private val now: () -> Long,
) : LiveGame {

    private class Player(val id: ObjectId) {
        val hex: String = id.toHexString()
        val presence = Presence()
        var rightRounds = 0
        var bestReaction: Long? = null

        /** Null while still in. */
        var outInRound: Int? = null
        val isAlive: Boolean get() = outInRound == null
    }

    private class Swipe(val isRight: Boolean, val reaction: Long)

    private class Round(val number: Int, val arrows: List<SwipeArrow>, val startsAt: Long) {
        val endsAt = startsAt + SwipeCourse.millis(number, arrows)
        val wanted = arrows.wantedSwipes()

        /** In the order they arrived. */
        val swipes = LinkedHashMap<Player, Swipe>()
        var end: SwipeFrame.RoundEnd? = null
    }

    private val players = playerIds.associateWith(::Player)
    private val alive: List<Player> get() = players.values.filter { it.isAlive }
    private lateinit var round: Round
    private var lastRoundEnd: SwipeFrame.RoundEnd? = null

    override val tickMillis = 50L
    override val botPlayer = Bots()

    override fun start() = startRound(1, FIRST_ROUND_MS)

    // ── Input ──

    override fun onInput(userId: ObjectId, payload: JsonNode) {
        val player = players[userId] ?: return context.refuseSpectator(userId)
        val fields = FrameFields(payload)
        when (fields.string("t")) {
            "swipe" -> swipe(player, fields.int("round"), directionsIn(fields), fields.int("reactionMillis").toLong())
            else -> refuse(ErrorCode.BAD_MESSAGE, "Unknown game frame")
        }
    }

    private fun directionsIn(fields: FrameFields): List<SwipeDirection> = fields.strings("directions", MOST_ARROWS).map { name ->
        SwipeDirection.entries.find { it.name == name } ?: refuse(ErrorCode.BAD_MESSAGE, "Unknown direction")
    }

    private fun swipe(player: Player, number: Int, directions: List<SwipeDirection>, claimedReaction: Long) {
        val current = round
        val sinceStart = now() - current.startsAt
        val reaction = claimedReaction.coerceIn(sinceStart - LINE_CREDIT_MS, sinceStart).coerceAtLeast(FASTEST_REACTION_MS)
        when {
            !player.isAlive -> return context.sendError(player.id, OUT, "You are out")
            number != current.number || current.end != null || sinceStart < 0 || reaction > current.endsAt - current.startsAt ->
                return context.sendError(player.id, WRONG_ROUND, "This round is not running")
            player in current.swipes || directions.size != current.wanted.size.coerceAtLeast(1) -> return context.sendError(player.id, BAD_MOVE, "One answer per round, with a swipe for every arrow")
        }
        current.swipes[player] = Swipe(directions == current.wanted, reaction)
        context.broadcast(SwipeFrame.Answered(current.number, player.hex))
    }

    // ── Connections ──

    override fun onDisconnect(userId: ObjectId) {
        players[userId]?.presence?.lost(now())
    }

    override fun onLeave(userId: ObjectId) {
        players[userId]?.presence?.left(now())
    }

    override fun onArrive(userId: ObjectId) {
        players[userId]?.presence?.back()
        val current = round
        context.send(
            userId,
            SwipeFrame.Snapshot(
                round = current.number,
                arrows = current.arrows,
                startsAt = current.startsAt,
                endsAt = current.endsAt,
                aliveIds = alive.map { it.hex },
                answeredIds = current.swipes.keys.map { it.hex },
                hasAnswered = players[userId] in current.swipes,
                lastRoundEnd = lastRoundEnd,
            ),
        )
    }

    override fun isOut(userId: ObjectId): Boolean = players[userId]?.isAlive == false

    override val botSeats: List<BotSeat> get() = context.botSeats(alive.sortedWith(compareByDescending<Player> { it.rightRounds }.thenBy(nullsLast()) { it.bestReaction }).map { it.id })

    override val canTakeSeatNow: Boolean get() = round.end != null

    // ── Rounds ──

    override fun tick(nowMillis: Long) {
        val current = round
        val end = current.end
        when {
            end == null -> if (nowMillis >= current.endsAt + LINE_CREDIT_MS || alive.all { it in current.swipes }) endRound(current)
            end.nextAt != null && nowMillis >= end.nextAt -> startRound(current.number + 1, LEAD_MS + random.nextLong(SURPRISE_MS))
        }
    }

    private fun startRound(number: Int, leadMillis: Long) {
        val next = Round(number, SwipeCourse.arrows(number, random), now() + leadMillis)
        round = next
        context.broadcast(SwipeFrame.RoundStart(number, next.arrows, next.startsAt, next.endsAt, alive.map { it.hex }))
    }

    private fun endRound(current: Round) {
        val (right, wrong) = alive.partition { player -> current.swipes[player]?.isRight ?: current.wanted.isEmpty() }
        val gone = alive.filterNot { it.presence.isAwaited(now()) }.toSet()
        val wasEverybodyWrong = right.isEmpty()
        val out = (if (wasEverybodyWrong) emptyList() else wrong) + (gone - if (wasEverybodyWrong) emptySet() else wrong.toSet())
        right.forEach { it.rightRounds++ }
        val rightSwipes = current.swipes.filterValues { it.isRight }
        rightSwipes.forEach { (player, swipe) -> player.bestReaction = minOf(player.bestReaction ?: swipe.reaction, swipe.reaction) }
        val fastest = rightSwipes.minByOrNull { it.value.reaction }
        out.forEach { it.outInRound = current.number }

        val isLast = alive.size <= 1 || current.number == MAX_ROUNDS
        val end = SwipeFrame.RoundEnd(
            round = current.number,
            outIds = out.map { it.hex },
            wasEverybodyWrong = wasEverybodyWrong,
            fastestId = fastest?.key?.hex,
            fastestMillis = fastest?.value?.reaction,
            nextAt = if (isLast) null else now() + RESULT_MS,
        )
        current.end = end
        lastRoundEnd = end
        context.broadcast(end)
        if (isLast) finish()
    }

    /** Whoever stayed in longest is first; out in the same round is the same place. */
    private fun finish() {
        val standings = players.values.ranked(compareByDescending { it.outInRound ?: Int.MAX_VALUE }) { player, place ->
            Standing(player.hex, place, player.rightRounds, player.bestReaction)
        }
        val matchEnd = SwipeFrame.MatchEnd(alive.map { it.hex }, standings)
        context.finish(matchEnd, matchEnd.winnerIds)
    }

    // ── Bots ──

    inner class Bots : BotPlayer {
        override fun task(botId: ObjectId): Any? = round.takeIf { it.end == null && players[botId]?.isAlive == true }?.number

        /** Slower with everything that needs thinking. Too slow is out, as for everybody. */
        override fun plan(botId: ObjectId, random: Random): BotMove? {
            val current = round
            val mustNotSwipe = current.wanted.isEmpty()
            if (mustNotSwipe && !random.chance(BOT_CANT_RESIST)) return null
            val thinking = current.arrows.sumOf { if (it.rule == SwipeRule.ALONG) BOT_SEES_MS else BOT_THINKS_MS }
            val turned = if (current.arrows.any { it.turnsFrom != null }) (current.endsAt - current.startsAt) / 4 else 0
            val reaction = random.humanMillis(thinking, BOT_SPREAD) + turned
            val swipes = current.wanted.ifEmpty { current.arrows.map { it.points } }.map { if (random.chance(BOT_WRONG)) it.opposite else it }
            if (reaction > current.endsAt - current.startsAt) return null
            return BotMove(current.startsAt + reaction) { mapOf("t" to "swipe", "round" to current.number, "directions" to swipes, "reactionMillis" to reaction) }
        }
    }

    companion object {
        const val FIRST_ROUND_MS = 3_000L

        /** From roundStart to the arrow, and up to [SURPRISE_MS] more, so nobody can swipe to a beat. */
        const val LEAD_MS = 700L
        const val SURPRISE_MS = 800L
        const val RESULT_MS = 1_000L
        const val LINE_CREDIT_MS = 300L
        const val FASTEST_REACTION_MS = 150L
        const val MOST_ARROWS = 2

        /** Whoever is still in then has won together. */
        const val MAX_ROUNDS = 80

        const val WRONG_ROUND = "WRONG_ROUND"
        const val BAD_MOVE = "BAD_MOVE"
        const val OUT = "OUT"

        private const val BOT_SEES_MS = 420L
        private const val BOT_THINKS_MS = 540L
        private const val BOT_SPREAD = 0.16
        private const val BOT_WRONG = 0.03
        private const val BOT_CANT_RESIST = 0.12
    }
}
