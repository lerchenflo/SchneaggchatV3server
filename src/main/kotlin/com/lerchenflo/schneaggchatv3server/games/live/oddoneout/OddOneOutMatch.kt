package com.lerchenflo.schneaggchatv3server.games.live.oddoneout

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
import com.lerchenflo.schneaggchatv3server.games.live.oddoneout.OddOneOutFrame.Standing
import com.lerchenflo.schneaggchatv3server.games.live.protocol.ErrorCode
import com.lerchenflo.schneaggchatv3server.games.live.protocol.FrameFields
import com.lerchenflo.schneaggchatv3server.games.live.protocol.refuse
import org.bson.types.ObjectId
import tools.jackson.databind.JsonNode
import kotlin.random.Random

/**
 * Everybody sees the same grid at the same time, the fastest right tap gets the point, a wrong tap is
 * out for the round.
 *
 * Fair with different connections: the reaction time the app measured counts, not when the tap
 * arrives. A tap may have been on its way for at most [LINE_CREDIT_MS], so nobody can claim more than
 * that. For the same reason the round stays open that long after the first right tap: any later one
 * could not be faster.
 */
class OddOneOutMatch(
    private val context: LiveGameContext,
    playerIds: List<ObjectId>,
    private val level: OddOneOutLevel,
    private val rounds: Int,
    private val random: Random,
    private val now: () -> Long,
) : LiveGame {

    private class Player(val id: ObjectId) {
        val hex: String = id.toHexString()
        val presence = Presence()
        var points = 0

        /** Of all right taps, to break ties. */
        var bestReaction: Long? = null
    }

    private class Tap(val player: Player, val index: Int, val isRight: Boolean, val reaction: Long)

    private class Round(val number: Int, val grid: OddOneOutGrid, val startsAt: Long, val endsAt: Long) {
        /** In the order they arrived. */
        val taps = LinkedHashMap<ObjectId, Tap>()
        var closesAt = endsAt + LINE_CREDIT_MS
        var end: OddOneOutFrame.RoundEnd? = null
    }

    private val players = playerIds.associateWith(::Player)
    private lateinit var round: Round
    private var lastRoundEnd: OddOneOutFrame.RoundEnd? = null

    override val tickMillis = 50L
    override val botPlayer = Bots()

    override fun start() = startRound(1, FIRST_ROUND_MS)

    // ── Input ──

    override fun onInput(userId: ObjectId, payload: JsonNode) {
        val player = players[userId] ?: return context.refuseSpectator(userId)
        val fields = FrameFields(payload)
        when (fields.string("t")) {
            "tap" -> tap(player, fields.int("round"), fields.int("index"), fields.int("reactionMillis").toLong())
            else -> refuse(ErrorCode.BAD_MESSAGE, "Unknown game frame")
        }
    }

    private fun tap(player: Player, number: Int, index: Int, claimedReaction: Long) {
        val current = round
        val time = now()
        val reaction = countedReaction(claimedReaction, arrivedAfter = time - current.startsAt)
        when {
            number == current.number && player.id in current.taps -> return context.sendError(player.id, ALREADY_TAPPED, "One tap per round")
            number != current.number || current.end != null || time < current.startsAt || reaction > current.endsAt - current.startsAt ->
                return context.sendError(player.id, WRONG_ROUND, "This round is not running")
            !current.grid.isTile(index) -> return context.sendError(player.id, BAD_TAP, "No such tile")
        }
        val isRight = index == current.grid.oddIndex
        current.taps[player.id] = Tap(player, index, isRight, reaction)
        if (isRight) {
            current.closesAt = minOf(current.closesAt, time + LINE_CREDIT_MS)
        } else {
            context.broadcast(OddOneOutFrame.Out(current.number, player.hex))
        }
    }

    private fun countedReaction(claimed: Long, arrivedAfter: Long): Long =
        claimed.coerceIn(arrivedAfter - LINE_CREDIT_MS, arrivedAfter).coerceAtLeast(FASTEST_REACTION_MS)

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
            OddOneOutFrame.Snapshot(
                round = current.number,
                rounds = rounds,
                grid = current.grid,
                startsAt = current.startsAt,
                endsAt = current.endsAt,
                standings = standings(),
                outUserIds = current.taps.values.filter { !it.isRight }.map { it.player.hex },
                myTap = current.taps[userId]?.index,
                lastRoundEnd = lastRoundEnd,
            ),
        )
    }

    override val botSeats: List<BotSeat> get() = context.botSeats(players.values.sortedWith(ORDER).map { it.id })

    /** Viewers had more time to look at the grid. */
    override val canTakeSeatNow: Boolean get() = round.end != null

    // ── Rounds ──

    override fun tick(nowMillis: Long) {
        val current = round
        val end = current.end
        when {
            end == null -> if (nowMillis >= current.closesAt || hasEverybodyTapped(current)) endRound(current)
            end.nextAt != null && nowMillis >= end.nextAt -> startRound(current.number + 1, LEAD_MS)
        }
    }

    /** With nobody connected the round runs until its time is up. */
    private fun hasEverybodyTapped(current: Round): Boolean {
        val awaited = players.values.filter { it.presence.isAwaited(now()) }
        return awaited.isNotEmpty() && awaited.all { it.id in current.taps }
    }

    private fun startRound(number: Int, leadMillis: Long) {
        val startsAt = now() + leadMillis
        val next = Round(number, level.grid(number - 1, random), startsAt, startsAt + level.roundMillis(number - 1))
        round = next
        context.broadcast(OddOneOutFrame.RoundStart(number, rounds, next.grid, next.startsAt, next.endsAt, standings()))
    }

    private fun endRound(current: Round) {
        // Equally fast: the first of them, which is the one that arrived first
        val rightTaps = current.taps.values.filter { it.isRight }
        rightTaps.forEach { tap -> tap.player.bestReaction = minOf(tap.player.bestReaction ?: tap.reaction, tap.reaction) }
        val winner = rightTaps.minByOrNull { it.reaction }?.player
        winner?.let { it.points++ }
        val isLast = current.number == rounds
        val end = OddOneOutFrame.RoundEnd(
            round = current.number,
            winnerId = winner?.hex,
            oddIndex = current.grid.oddIndex,
            taps = current.taps.values.map { OddOneOutFrame.Tap(it.player.hex, it.index, it.isRight, it.reaction) },
            standings = standings(),
            nextAt = if (isLast) null else now() + RESULT_MS,
        )
        current.end = end
        lastRoundEnd = end
        context.broadcast(end)
        if (isLast) finish()
    }

    // ── Bots ──

    inner class Bots : BotPlayer {
        override fun task(botId: ObjectId): Any? = round.takeIf { it.end == null }?.number

        /** The less the odd tile stands out and the more tiles there are, the longer it takes. Too long: no tap at all. */
        override fun plan(botId: ObjectId, random: Random): BotMove? {
            val current = round
            val grid = current.grid
            val typical = BOT_LOOK_MS + BOT_SEARCH_MS * grid.size * grid.size / TILES_OF_MEDIUM * (BOT_EASY_DELTA / grid.oddDelta)
            val reaction = random.humanMillis(typical.toLong())
            if (reaction > current.endsAt - current.startsAt) return null
            val index = if (random.chance(BOT_WRONG)) (0 until grid.size * grid.size).minus(grid.oddIndex).random(random) else grid.oddIndex
            return BotMove(current.startsAt + reaction) { mapOf("t" to "tap", "round" to current.number, "index" to index, "reactionMillis" to reaction) }
        }
    }

    private fun finish() {
        val standings = standings()
        val winners = standings.filter { it.place == 1 && it.points > 0 }.map { it.userId }
        val matchEnd = OddOneOutFrame.MatchEnd(winners, standings)
        context.finish(matchEnd, matchEnd.winnerIds)
    }

    /** Best first; players who are equal in everything share a place. */
    private fun standings(): List<Standing> =
        players.values.ranked(ORDER) { player, place -> Standing(player.hex, place, player.points, player.bestReaction) }

    companion object {
        const val FIRST_ROUND_MS = 3_000L

        /** From roundStart to the moment the grid is shown. */
        const val LEAD_MS = 800L
        const val RESULT_MS = 1_200L
        const val LINE_CREDIT_MS = 300L

        /** Nobody sees and taps faster. */
        const val FASTEST_REACTION_MS = 150L

        private const val BOT_LOOK_MS = 700L
        private const val BOT_SEARCH_MS = 700L
        private const val TILES_OF_MEDIUM = 16.0
        private const val BOT_EASY_DELTA = 0.3
        private const val BOT_WRONG = 0.07

        const val WRONG_ROUND = "WRONG_ROUND"
        const val ALREADY_TAPPED = "ALREADY_TAPPED"
        const val BAD_TAP = "BAD_TAP"

        private val ORDER = compareByDescending<Player> { it.points }.thenBy(nullsLast()) { it.bestReaction }
    }
}
