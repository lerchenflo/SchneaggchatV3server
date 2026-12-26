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

data class BoomGridSetup(val rounds: Int, val mustMove: Boolean)

/**
 * Everybody secretly chooses a move and a bomb, then all of it happens at once. The rules are in
 * [BoomGrid]; this adds the clock and keeps every choice secret until the reveal.
 */
class BoomGridMatch(
    private val context: LiveGameContext,
    playerIds: List<ObjectId>,
    private val setup: BoomGridSetup,
    private val random: Random,
    private val now: () -> Long,
) : LiveGame {

    /** Of a round, which is a whole grid until it is decided. */
    private class Turn(val grid: BoomGrid, val startsAt: Long) {
        val endsAt = startsAt + TURN_MS

        /** In the order they first chose. */
        val choices = LinkedHashMap<String, BoomChoice>()

        /** Null while everybody can choose. */
        var outcome: BoomOutcome? = null
    }

    private val playerIds: Set<ObjectId> = playerIds.toSet()

    /** Left the lobby and not back. */
    private val leftIds = mutableSetOf<String>()
    private val hexIds = playerIds.map { it.toHexString() }
    private val totals = hexIds.associateWith { 0 }.toMutableMap()
    private var round = 1
    private var turn = Turn(newGrid(), startsAt = now() + FIRST_TURN_MS)
    private var lastReveal: BoomGridFrame.Reveal? = null

    override val tickMillis = 50L
    override val botPlayer = Bots()

    override fun start() = context.broadcast(turnStart())

    private fun newGrid() = BoomGrid.start(random, hexIds, missingIds = leftIds, mustMove = setup.mustMove)

    // ── Input ──

    override fun onInput(userId: ObjectId, payload: JsonNode) {
        if (userId !in playerIds) return context.refuseSpectator(userId)
        val fields = FrameFields(payload)
        when (fields.string("t")) {
            "choose" -> choose(userId, fields.int("round"), fields.int("turn"), BoomChoice(fields.optionalInt("move"), fields.optionalInt("bomb")))
            else -> refuse(ErrorCode.BAD_MESSAGE, "Unknown game frame")
        }
    }

    private fun FrameFields.optionalInt(name: String): Int? = if (has(name)) int(name) else null

    private fun choose(userId: ObjectId, number: Int, turnNumber: Int, choice: BoomChoice) {
        val current = turn
        val hex = userId.toHexString()
        val isOpen = current.outcome == null && now() in current.startsAt..current.endsAt + LATE_CHOICE_MS
        when {
            number != round || turnNumber != current.grid.turn || !isOpen -> return context.sendError(userId, WRONG_ROUND, "This turn is not running")
            !current.grid.isAllowed(hex, choice) -> return context.sendError(userId, BAD_MOVE, "This is not allowed")
        }
        val isFirst = current.choices.put(hex, choice) == null
        if (isFirst) context.broadcast(BoomGridFrame.Chosen(number, turnNumber, hex))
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

    /** With another round to come everybody plays on. */
    override fun isOut(userId: ObjectId): Boolean {
        val grid = turn.outcome?.next ?: turn.grid
        return round == setup.rounds && grid.players.any { it.userId == userId.toHexString() && !it.isAlive }
    }

    /** Between two rounds everybody is as good as alive. */
    override val botSeats: List<BotSeat> get() {
        val outcome = turn.outcome
        val players = (outcome?.next ?: turn.grid).players.filter { it.isAlive || outcome?.isOver == true }
        return context.botSeats(players.sortedByDescending { totals.getValue(it.userId) }.map { ObjectId(it.userId) })
    }

    // ── Turns and rounds ──

    override fun tick(nowMillis: Long) {
        val current = turn
        val outcome = current.outcome
        when {
            outcome == null -> if (nowMillis >= current.endsAt + LATE_CHOICE_MS) reveal(current)
            nowMillis >= (lastReveal?.nextAt ?: return) -> {
                if (outcome.isOver) round++
                turn = Turn(if (outcome.isOver) newGrid() else outcome.next, startsAt = nowMillis)
                context.broadcast(turnStart())
            }
        }
    }

    private fun reveal(current: Turn) {
        val outcome = current.grid.reveal(current.choices, leftIds, random)
        current.outcome = outcome
        if (outcome.isOver) outcome.next.players.forEach { totals.merge(it.userId, outcome.next.pointsOf(it), Int::plus) }
        val isMatchOver = outcome.isOver && (round == setup.rounds || (hexIds - leftIds).size < 2)
        val reveal = BoomGridFrame.Reveal(
            round = round,
            turn = current.grid.turn,
            moves = outcome.moves,
            bombs = outcome.bombs,
            hitIds = outcome.hitIds,
            ringFalls = outcome.ringFalls,
            fallenIds = outcome.fallenIds,
            leftIds = outcome.leftIds,
            players = playerFrames(outcome.next),
            isRoundOver = outcome.isOver,
            nextAt = if (isMatchOver) null else now() + if (outcome.ringFalls) REVEAL_WITH_FALL_MS else REVEAL_MS,
        )
        lastReveal = reveal
        context.broadcast(reveal)
        if (isMatchOver) finish()
    }

    private fun finish() {
        val standings = hexIds.ranked(compareByDescending(totals::getValue)) { userId, place -> BoomGridFrame.Standing(userId, place, totals.getValue(userId)) }
        val matchEnd = BoomGridFrame.MatchEnd(standings.filter { it.place == 1 && it.points > 0 }.map { it.userId }, standings)
        context.finish(matchEnd, matchEnd.winnerIds)
    }

    // ── Bots ──

    inner class Bots : BotPlayer {
        override fun task(botId: ObjectId): Any? = turn.takeIf { it.outcome == null }?.let { round to it.grid.turn }

        override fun plan(botId: ObjectId, random: Random): BotMove {
            val grid = turn.grid
            val number = round
            val choice = BoomGridBot.choose(grid, botId.toHexString(), random)
            val at = turn.startsAt + random.humanMillis(BOT_THINKS_MS).coerceAtMost(TURN_MS)
            return BotMove(at) { mapOf("t" to "choose", "round" to number, "turn" to grid.turn, "move" to choice.move, "bomb" to choice.bomb) }
        }
    }

    // ── Frames ──

    private fun turnStart() = BoomGridFrame.TurnStart(
        round = round,
        rounds = setup.rounds,
        turn = turn.grid.turn,
        gridSize = turn.grid.size,
        rings = turn.grid.rings,
        fallsAfter = turn.grid.fallsAfter,
        startsAt = turn.startsAt,
        endsAt = turn.endsAt,
        players = playerFrames(turn.grid),
    )

    private fun snapshotFor(userId: String): BoomGridFrame.Snapshot {
        val current = turn
        val grid = current.outcome?.next ?: current.grid
        val own = current.choices[userId]
        return BoomGridFrame.Snapshot(
            round = round,
            rounds = setup.rounds,
            turn = current.grid.turn,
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
        const val FIRST_TURN_MS = 3_000L
        const val TURN_MS = 5_000L
        const val BOT_THINKS_MS = 2_200L

        /** What was chosen in the last moment still has to arrive. */
        const val LATE_CHOICE_MS = 300L
        const val REVEAL_MS = 3_500L
        const val REVEAL_WITH_FALL_MS = 4_500L

        const val WRONG_ROUND = "WRONG_ROUND"
        const val BAD_MOVE = "BAD_MOVE"
    }
}
