package com.lerchenflo.schneaggchatv3server.games.live.schneaggio

import com.lerchenflo.schneaggchatv3server.games.live.engine.BotSeat
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGame
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameContext
import com.lerchenflo.schneaggchatv3server.games.live.engine.refuseSpectator
import com.lerchenflo.schneaggchatv3server.games.live.protocol.ErrorCode
import com.lerchenflo.schneaggchatv3server.games.live.protocol.FrameFields
import com.lerchenflo.schneaggchatv3server.games.live.protocol.refuse
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.map.MapPoint
import org.bson.types.ObjectId
import tools.jackson.databind.JsonNode
import kotlin.random.Random

/** Plays one [SchneaggIoRound] after the other: the steering of the players goes in, what changed goes out. */
class SchneaggIoMatch(
    private val context: LiveGameContext,
    seats: List<IoSeat>,
    private val settings: IoSettings,
    seed: Long,
    private val now: () -> Long,
) : LiveGame {

    private var seats = seats
    private val playerIds: Set<String> get() = seats.mapNotNull { it.userId }.toSet()

    /** Players without a connection: a bot steers for them. */
    private val gone = HashSet<String>()

    /** Every round has its own map. */
    private val seeds = Random(seed)
    private val score = MatchScore(settings.bestOf)
    private var roundNumber = 0

    /** Null until the first map is made. After its end a round stays until the next one is there. */
    private var round: SchneaggIoRound? = null
    private var roundEnd: IoFrame.RoundEnd? = null
    private var livingSlots: Set<Int> = emptySet()

    /** After a round: when the next one or the end of the match comes. */
    private var goesOnAt: Long? = null

    override val tickMillis = IoTuning.TICK_MILLIS

    override fun start() = prepareRound()

    /** Making the map takes a moment, so it doesn't happen under the lock. */
    private fun prepareRound() {
        val seed = seeds.nextLong()
        context.runInBackground(work = { SchneaggIoRound(seats, settings, seed, startsAt = now() + LEAD_MS) }, then = ::begin)
    }

    private fun begin(created: SchneaggIoRound) {
        round = created
        roundNumber++
        roundEnd = null
        gone.forEach { created.setStandIn(created.slotOf(it), true) }
        context.broadcast(created.toRoundStart(roundNumber, score))
        // The homes everybody starts with
        context.broadcast(created.snapshot().also(::rememberLiving).toFrame())
    }

    override fun onInput(userId: ObjectId, payload: JsonNode) {
        val player = userId.toHexString()
        if (player !in playerIds) return context.refuseSpectator(userId)
        val fields = FrameFields(payload)
        when (fields.string("t")) {
            // Nothing happens when the snail is dead: the app may not know yet
            "steer" -> steer(player, fields.double("angle"), fields.positionOrNull())
            "useExtra" -> if (round?.let { it.useExtra(it.slotOf(player), now()) } != true) context.sendError(userId, NO_EXTRA, "Nothing to use")
            else -> refuse(ErrorCode.BAD_MESSAGE, "Unknown game frame")
        }
    }

    private fun steer(player: String, angle: Double, position: MapPoint?) {
        round?.let { it.steer(it.slotOf(player), angle, position) }
    }

    private fun FrameFields.positionOrNull(): MapPoint? = if (has("x") || has("y")) MapPoint(double("x"), double("y")) else null

    override fun onDisconnect(userId: ObjectId) = setGone(userId, true)

    override fun onArrive(userId: ObjectId) {
        setGone(userId, false)
        val current = round ?: return // roundStart reaches them as well
        context.send(userId, current.toRoundStart(roundNumber, score))
        context.send(userId, current.snapshot().toFrame())
        roundEnd?.let { context.send(userId, it) }
    }

    private fun setGone(userId: ObjectId, isGone: Boolean) {
        val player = userId.toHexString()
        if (player !in playerIds) return
        if (isGone) gone += player else gone -= player
        round?.let { it.setStandIn(it.slotOf(player), isGone) }
    }

    /** Of the running round, so nobody gets a snail that is out. */
    override val botSeats: List<BotSeat> get() {
        val current = round ?: return emptyList()
        val people = current.slots.filterNot { it.isBot }.groupingBy { it.team }.eachCount()
        return current.botSlotsByRank().map { bot ->
            val team = bot.team.takeIf { settings.mode == IoMode.TEAMS }
            BotSeat(team, peopleInTeam = people[team] ?: 0) { userId -> takeSnail(current, bot.slot, userId.toHexString()) }
        }
    }

    /** Between two rounds the next map is already being made for the old seats. */
    override val canTakeSeatNow: Boolean get() = round?.result == null && round != null

    override val isStateForAllAfterTakeover = false

    private fun takeSnail(current: SchneaggIoRound, slot: Int, player: String) {
        seats = seats.mapIndexed { index, seat ->
            when {
                index == slot -> seat.copy(userId = player)
                seat.userId == player -> seat.copy(userId = null)
                else -> seat
            }
        }
        current.giveBot(slot, player, now())
    }

    /** In a best of three the next round brings everybody back. */
    override fun isOut(userId: ObjectId): Boolean {
        val current = round ?: return false
        val player = userId.toHexString()
        return settings.bestOf == 1 && settings.respawn != RespawnMode.FREE && player in playerIds && current.slotOf(player) !in livingSlots
    }

    override fun tick(nowMillis: Long) {
        val current = round ?: return
        val pauseEnd = goesOnAt
        when {
            pauseEnd != null -> if (nowMillis >= pauseEnd) goOn(current)
            current.result == null && nowMillis >= current.startsAt -> move(current, nowMillis)
        }
    }

    private fun move(current: SchneaggIoRound, nowMillis: Long) {
        val changes = current.tick(nowMillis)
        livingSlots = changes.snails.map { it.slot }.toSet()
        if (changes.slots != null) keepNewSlots(changes.slots)
        context.broadcast(changes.toFrame())
        changes.roundEnd?.let { endRound(it, current.slots, nowMillis) }
    }

    /** Whoever went on as a bot keeps that slot in the next rounds, or their rounds would count for two different slots. */
    private fun keepNewSlots(slots: List<IoSlot>) {
        seats.forEachIndexed { index, seat ->
            val slot = slots.find { it.userId != null && it.userId == seat.userId } ?: return@forEachIndexed
            if (slot.slot != index) score.move(old = slots[index], new = slot)
        }
        seats = slots.map { IoSeat(it.userId, it.team) }
    }

    private fun endRound(result: RoundResult, slots: List<IoSlot>, nowMillis: Long) {
        score.add(result)
        val nextAt = if (score.isDecided) null else nowMillis + BREAK_MS
        goesOnAt = nextAt ?: (nowMillis + MATCH_END_MS)
        val frame = result.toRoundEnd(roundNumber, slots, settings.mode, score, nextAt)
        roundEnd = frame
        context.broadcast(frame)
    }

    private fun goOn(ended: SchneaggIoRound) {
        goesOnAt = null
        if (!score.isDecided) return prepareRound()
        val matchEnd = score.toMatchEnd(ended.slots, settings.mode)
        context.finish(matchEnd, winnerIds = ended.slots.filter { it.team == matchEnd.winnerTeam }.mapNotNull { it.userId })
    }

    private fun rememberLiving(snapshot: RoundSnapshot) {
        livingSlots = snapshot.snails.map { it.slot }.toSet()
    }

    private fun SchneaggIoRound.slotOf(player: String): Int = slots.first { it.userId == player }.slot

    companion object {
        /** From roundStart to the first move: time to look at the map. */
        const val LEAD_MS = 3_000L

        /** Time to see how the last round ended. */
        const val MATCH_END_MS = 2_000L
        /** Between two rounds. */
        const val BREAK_MS = 5_000L

        const val NO_EXTRA = "NO_EXTRA"
    }
}
