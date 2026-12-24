package com.lerchenflo.schneaggchatv3server.games.live.boomgrid

import com.lerchenflo.schneaggchatv3server.games.live.engine.BotMove
import com.lerchenflo.schneaggchatv3server.games.live.engine.BotPlayer
import com.lerchenflo.schneaggchatv3server.games.live.engine.BotSeat
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGame
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameContext
import com.lerchenflo.schneaggchatv3server.games.live.engine.humanMillis
import com.lerchenflo.schneaggchatv3server.games.live.engine.ranked
import com.lerchenflo.schneaggchatv3server.games.live.engine.refuseSpectator
import com.lerchenflo.schneaggchatv3server.games.live.protocol.ErrorCode
import com.lerchenflo.schneaggchatv3server.games.live.protocol.FrameFields
import com.lerchenflo.schneaggchatv3server.games.live.protocol.refuse
import org.bson.types.ObjectId
import tools.jackson.databind.JsonNode
import kotlin.random.Random

/**
 * Everybody secretly chooses a move and a bomb, then all of it happens at once. The rules are in
 * [BoomGrid]; this adds the clock and keeps every choice secret until the reveal.
 */
class BoomGridMatch(
    private val context: LiveGameContext,
    playerIds: List<ObjectId>,
    random: Random,
    private val now: () -> Long,
) : LiveGame {

    private class Round(val grid: BoomGrid, val startsAt: Long) {
        val endsAt = startsAt + ROUND_MS

        /** In the order they first chose. */
        val choices = LinkedHashMap<String, BoomChoice>()

        /** Null while everybody can choose. */
        var outcome: BoomOutcome? = null
    }

    private val playerIds: Set<ObjectId> = playerIds.toSet()

    /** Left the lobby and not back. */
    private val leftIds = mutableSetOf<String>()
    private var round = Round(BoomGrid.start(random, playerIds.map { it.toHexString() }), startsAt = now() + FIRST_ROUND_MS)
    private var lastReveal: BoomGridFrame.Reveal? = null

    override val tickMillis = 50L
    override val botPlayer = Bots()

    override fun start() = context.broadcast(roundStart())

    // ── Input ──

    override fun onInput(userId: ObjectId, payload: JsonNode) {
        if (userId !in playerIds) return context.refuseSpectator(userId)
        val fields = FrameFields(payload)
        when (fields.string("t")) {
            "choose" -> choose(userId, fields.int("round"), BoomChoice(fields.optionalInt("move"), fields.optionalInt("bomb")))
            else -> refuse(ErrorCode.BAD_MESSAGE, "Unknown game frame")
        }
    }

    private fun FrameFields.optionalInt(name: String): Int? = if (has(name)) int(name) else null

    private fun choose(userId: ObjectId, number: Int, choice: BoomChoice) {
        val current = round
        val hex = userId.toHexString()
        val isOpen = current.outcome == null && now() in current.startsAt..current.endsAt + LATE_CHOICE_MS
        when {
            number != current.grid.round || !isOpen -> return context.sendError(userId, WRONG_ROUND, "This round is not running")
            !current.grid.isAllowed(hex, choice) -> return context.sendError(userId, BAD_MOVE, "This is not allowed")
        }
        val isFirst = current.choices.put(hex, choice) == null
        if (isFirst) context.broadcast(BoomGridFrame.Chosen(number, hex))
    }

    // ── Connections ──

    /** What was chosen before still counts. */
    override fun onDisconnect(userId: ObjectId) = Unit

    override fun onLeave(userId: ObjectId) {
        if (userId in playerIds) leftIds += userId.toHexString()
    }

    override fun onArrive(userId: ObjectId) {
        leftIds -= userId.toHexString()
        context.send(userId, snapshotFor(userId.toHexString()))
    }

    private val livingIds: List<String> get() = (round.outcome?.next ?: round.grid).players.filter { it.isAlive }.map { it.userId }

    override fun isOut(userId: ObjectId): Boolean = userId in playerIds && userId.toHexString() !in livingIds

    /** Whoever is alive is as good as the others. */
    override val botSeats: List<BotSeat> get() = context.botSeats(livingIds.map(::ObjectId))

    // ── Rounds ──

    override fun tick(nowMillis: Long) {
        val current = round
        val outcome = current.outcome
        when {
            outcome == null -> if (nowMillis >= current.endsAt + LATE_CHOICE_MS) reveal(current)
            nowMillis >= (lastReveal?.nextAt ?: return) -> {
                round = Round(outcome.next, startsAt = nowMillis)
                context.broadcast(roundStart())
            }
        }
    }

    private fun reveal(current: Round) {
        val outcome = current.grid.reveal(current.choices, leftIds)
        current.outcome = outcome
        val reveal = BoomGridFrame.Reveal(
            round = current.grid.round,
            moves = outcome.moves,
            bombs = outcome.bombs,
            hitIds = outcome.hitIds,
            ringFalls = outcome.ringFalls,
            fallenIds = outcome.fallenIds,
            leftIds = outcome.leftIds,
            players = playerFrames(outcome.next),
            nextAt = if (outcome.isOver) null else now() + if (outcome.ringFalls) REVEAL_WITH_FALL_MS else REVEAL_MS,
        )
        lastReveal = reveal
        context.broadcast(reveal)
        if (outcome.isOver) finish(outcome.next, roundsPlayed = current.grid.round)
    }

    private fun finish(end: BoomGrid, roundsPlayed: Int) {
        fun survived(player: BoomPlayer): Int = player.outIn?.minus(1) ?: roundsPlayed
        val standings = end.players.ranked(compareByDescending(::survived)) { player, place -> BoomGridFrame.Standing(player.userId, place, survived(player)) }
        val matchEnd = BoomGridFrame.MatchEnd(end.winnerId, standings)
        context.finish(matchEnd)
    }

    // ── Bots ──

    inner class Bots : BotPlayer {
        override fun task(botId: ObjectId): Any? = round.takeIf { it.outcome == null }?.grid?.round

        override fun plan(botId: ObjectId, random: Random): BotMove {
            val grid = round.grid
            val choice = BoomGridBot.choose(grid, botId.toHexString(), random)
            val at = round.startsAt + random.humanMillis(BOT_THINKS_MS).coerceAtMost(ROUND_MS)
            return BotMove(at) { mapOf("t" to "choose", "round" to grid.round, "move" to choice.move, "bomb" to choice.bomb) }
        }
    }

    // ── Frames ──

    private fun roundStart() = BoomGridFrame.RoundStart(
        round = round.grid.round,
        gridSize = round.grid.size,
        rings = round.grid.rings,
        fallsAfter = round.grid.fallsAfter,
        startsAt = round.startsAt,
        endsAt = round.endsAt,
        players = playerFrames(round.grid),
    )

    private fun snapshotFor(userId: String): BoomGridFrame.Snapshot {
        val current = round
        val grid = current.outcome?.next ?: current.grid
        val own = current.choices[userId]
        return BoomGridFrame.Snapshot(
            round = current.grid.round,
            gridSize = grid.size,
            rings = grid.rings,
            fallsAfter = current.grid.fallsAfter,
            startsAt = current.startsAt,
            endsAt = current.endsAt,
            players = playerFrames(grid),
            chosenIds = current.choices.keys.toList(),
            myMove = own?.move,
            myBomb = own?.bomb,
            lastReveal = lastReveal,
        )
    }

    private fun playerFrames(grid: BoomGrid): List<BoomGridFrame.Player> = grid.players.map { BoomGridFrame.Player(it.userId, it.tile, it.isAlive) }

    companion object {
        const val FIRST_ROUND_MS = 3_000L
        const val ROUND_MS = 5_000L
        const val BOT_THINKS_MS = 2_200L

        /** What was chosen in the last moment still has to arrive. */
        const val LATE_CHOICE_MS = 300L
        const val REVEAL_MS = 3_500L
        const val REVEAL_WITH_FALL_MS = 4_500L

        const val WRONG_ROUND = "WRONG_ROUND"
        const val BAD_MOVE = "BAD_MOVE"
    }
}
