package com.lerchenflo.schneaggchatv3server.games.live.schneaggio

import com.lerchenflo.schneaggchatv3server.games.live.engine.GameResults
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGame
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameContext
import com.lerchenflo.schneaggchatv3server.games.live.protocol.ErrorCode
import com.lerchenflo.schneaggchatv3server.games.live.protocol.FrameFields
import com.lerchenflo.schneaggchatv3server.games.live.protocol.refuse
import org.bson.types.ObjectId
import tools.jackson.databind.JsonNode

/** Connects a [SchneaggIoRound] with the players: their steering goes in, what changed goes out. */
class SchneaggIoMatch(
    private val context: LiveGameContext,
    private val seats: List<IoSeat>,
    private val settings: IoSettings,
    private val seed: Long,
    private val now: () -> Long,
) : LiveGame {

    private val playerIds = seats.mapNotNull { it.userId }.toSet()

    /** Players without a connection: a bot steers for them. */
    private val gone = HashSet<String>()

    /** Null until the map is made. */
    private var round: SchneaggIoRound? = null
    private var livingSlots: Set<Int> = emptySet()
    private var endsAt: Long? = null

    override val tickMillis = IoTuning.TICK_MILLIS

    /** Making the map takes a moment, so it doesn't happen under the lock. */
    override fun start() = context.runInBackground(
        work = { SchneaggIoRound(seats, settings, seed, startsAt = now() + LEAD_MS) },
        then = ::begin,
    )

    private fun begin(created: SchneaggIoRound) {
        round = created
        gone.forEach { created.setStandIn(created.slotOf(it), true) }
        context.broadcast(created.toRoundStart(ROUND, ROUNDS_TO_WIN))
        // The homes everybody starts with
        context.broadcast(created.snapshot().also(::rememberLiving).toFrame())
    }

    override fun onInput(userId: ObjectId, payload: JsonNode) {
        val player = userId.toHexString()
        if (player !in playerIds) return context.sendError(userId, NOT_PLAYER, "Only players can do that")
        val fields = FrameFields(payload)
        when (fields.string("t")) {
            // Nothing happens when the snail is dead: the app may not know yet
            "steer" -> fields.double("angle").let { angle -> round?.let { it.steer(it.slotOf(player), angle) } }
            else -> refuse(ErrorCode.BAD_MESSAGE, "Unknown game frame")
        }
    }

    override fun onDisconnect(userId: ObjectId) = setGone(userId, true)

    override fun onArrive(userId: ObjectId) {
        setGone(userId, false)
        val current = round ?: return // roundStart reaches them as well
        context.send(userId, current.toRoundStart(ROUND, ROUNDS_TO_WIN))
        context.send(userId, current.snapshot().toFrame())
        current.result?.let { context.send(userId, it.toRoundEnd(ROUND, current.slots)) }
    }

    private fun setGone(userId: ObjectId, isGone: Boolean) {
        val player = userId.toHexString()
        if (player !in playerIds) return
        if (isGone) gone += player else gone -= player
        round?.let { it.setStandIn(it.slotOf(player), isGone) }
    }

    override fun isOut(userId: ObjectId): Boolean {
        val current = round ?: return false
        val player = userId.toHexString()
        return settings.respawn == RespawnMode.OFF && player in playerIds && current.slotOf(player) !in livingSlots
    }

    override fun tick(nowMillis: Long) {
        val current = round ?: return
        val result = current.result
        when {
            result != null -> if (nowMillis >= (endsAt ?: nowMillis)) finish(result, current.slots)
            nowMillis >= current.startsAt -> move(current, nowMillis)
        }
    }

    private fun move(current: SchneaggIoRound, nowMillis: Long) {
        val changes = current.tick(nowMillis)
        livingSlots = changes.snails.map { it.slot }.toSet()
        context.broadcast(changes.toFrame())
        changes.roundEnd?.let {
            endsAt = nowMillis + ROUND_END_MS
            context.broadcast(it.toRoundEnd(ROUND, current.slots))
        }
    }

    private fun finish(result: RoundResult, slots: List<IoSlot>) {
        val matchEnd = result.toMatchEnd(slots)
        context.broadcast(matchEnd)
        context.finish(GameResults(matchEnd, scores = emptyList()))
    }

    private fun rememberLiving(snapshot: RoundSnapshot) {
        livingSlots = snapshot.snails.map { it.slot }.toSet()
    }

    private fun SchneaggIoRound.slotOf(player: String): Int = slots.first { it.userId == player }.slot

    companion object {
        /** From roundStart to the first move: time to look at the map. */
        const val LEAD_MS = 3_000L

        /** Time to see how the round ended. */
        const val ROUND_END_MS = 2_000L

        // Best of three comes later
        private const val ROUND = 1
        private const val ROUNDS_TO_WIN = 1

        const val NOT_PLAYER = "NOT_PLAYER"
    }
}
