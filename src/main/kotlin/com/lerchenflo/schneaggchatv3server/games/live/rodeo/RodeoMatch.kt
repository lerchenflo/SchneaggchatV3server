package com.lerchenflo.schneaggchatv3server.games.live.rodeo

import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGame
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameContext
import com.lerchenflo.schneaggchatv3server.games.live.engine.chance
import com.lerchenflo.schneaggchatv3server.games.live.engine.outOrder
import com.lerchenflo.schneaggchatv3server.games.live.engine.ranked
import com.lerchenflo.schneaggchatv3server.games.live.engine.refuseSpectator
import com.lerchenflo.schneaggchatv3server.games.live.protocol.ErrorCode
import com.lerchenflo.schneaggchatv3server.games.live.protocol.FrameFields
import com.lerchenflo.schneaggchatv3server.games.live.protocol.refuse
import org.bson.types.ObjectId
import tools.jackson.databind.JsonNode
import kotlin.random.Random

/**
 * Everybody rides an own run on the own phone, which tells how it goes. The server shows the riders to
 * each other, hands on their attacks and decides who is out and who wins.
 */
class RodeoMatch(
    private val context: LiveGameContext,
    playerIds: List<ObjectId>,
    private val mode: RodeoMode,
    private val level: RodeoLevel,
    private val isAttackOn: Boolean,
    private val random: Random,
    private val now: () -> Long,
) : LiveGame {

    private val riders = playerIds.map(::RodeoRider)
    private val bots = riders.filter { context.isBot(it.id) }.associateWith { RodeoBot(it, level, random) }
    private val seed = random.nextInt(Int.MAX_VALUE)
    private var startsAt = 0L
    private var endsAt = 0L
    private var lastTick = 0L
    private var lastAttackId = 0

    /** Since when the winner is clear. */
    private var decidedAt: Long? = null

    override val tickMillis = 250L

    override fun start() {
        startsAt = now() + LEAD_MS
        endsAt = startsAt + MATCH_MS
        lastTick = startsAt
        riders.forEach {
            it.reportedAt = startsAt
            it.heardAt = startsAt
        }
        context.broadcast(RodeoFrame.Start(startsAt, endsAt, mode, level, isAttackOn, seed, riders.map { it.toFrame() }))
    }

    // ── Input ──

    override fun onInput(userId: ObjectId, payload: JsonNode) {
        val rider = riderOf(userId) ?: return context.refuseSpectator(userId)
        val fields = FrameFields(payload)
        val type = fields.string("t")
        val time = now()
        if (!rider.isRiding) return context.sendError(userId, OUT, "You are out")
        if (time < startsAt) return context.sendError(userId, ErrorCode.NOT_RUNNING.name, "The match has not started")
        when (type) {
            "ride" -> ride(rider, fields.placeOf(rider), time)
            "attack" -> attack(rider, target = if (fields.has("targetId")) fields.id("targetId") else null)
            "charge" -> charge(rider, fields.int("number"))
            "struck" -> struck(rider, fields.int("id"))
            "out" -> {
                val score = fields.int("score")
                if (rider.mayHaveScored(score, time)) rider.keepScore(score)
                fallOut(rider)
            }
            else -> refuse(ErrorCode.BAD_MESSAGE, "Unknown game frame")
        }
    }

    private fun FrameFields.placeOf(rider: RodeoRider): RodeoFrame.Place {
        val ride = string("ride")
        if (!ride.matches(RIDE_NAME)) bad("ride must be a name in capitals")
        return RodeoFrame.Place(rider.hex, int("score"), int("distance"), int("height").coerceIn(0, MAX_HEIGHT), ride, int("wounds"))
    }

    /** What can't be true is only ignored: the run goes on on the phone anyway. */
    private fun ride(rider: RodeoRider, place: RodeoFrame.Place, time: Long) {
        val isPossible = rider.mayHaveScored(place.score, time) && place.distance >= rider.distance && place.wounds in 0..MAX_WOUNDS
        rider.heardAt = time
        if (isPossible) rider.report(place, time)
    }

    /**
     * The run has earned [number] attacks by now; more than [MAX_CHARGES] can't be held. A report can get lost
     * with the connection, so the next one brings the missing ones too.
     */
    private fun charge(rider: RodeoRider, number: Int) {
        val isPossible = isAttackOn && number > rider.chargesEarned && now() - startsAt >= number * MIN_CHARGE_MS
        if (!isPossible) return
        rider.charges = minOf(MAX_CHARGES, rider.charges + number - rider.chargesEarned)
        rider.chargesEarned = number
        context.send(rider.id, RodeoFrame.Charges(rider.charges))
    }

    private fun attack(from: RodeoRider, target: ObjectId?) {
        val opponents = riders.filter { it.isRiding && it !== from }
        val chosen = if (target != null) opponents.find { it.id == target } else opponents.filter { it.hasRoom }.nextTarget()
        when {
            from.charges == 0 -> context.sendError(from.id, NO_CHARGE, "No attack left")
            target != null && chosen == null -> context.sendError(from.id, BAD_TARGET, "This rider can't be attacked")
            chosen == null || !chosen.hasRoom -> context.sendError(from.id, BUSY, "Enough ravens are on their way")
            else -> send(from, chosen)
        }
    }

    private val RodeoRider.hasRoom: Boolean get() = pending.size < MAX_PENDING

    /** The best one, but not always the same. */
    private fun List<RodeoRider>.nextTarget(): RodeoRider? {
        val rested = filter { rider -> rider.attackedAt.let { it == null || now() - it >= REST_MS } }
        return rested.ifEmpty { this }.maxByOrNull { it.score }
    }

    private fun send(from: RodeoRider, to: RodeoRider) {
        val minutes = ((now() - startsAt) / 60_000).toInt()
        val attacked = RodeoFrame.Attacked(++lastAttackId, from.hex, to.hex, strength = minOf(MAX_STRENGTH, STRENGTH + minutes))
        from.charges--
        from.sent++
        to.attackedAt = now()
        to.pending += attacked
        context.broadcast(attacked)
        context.send(from.id, RodeoFrame.Charges(from.charges))
    }

    /** An unknown one is only late or came twice. */
    private fun struck(rider: RodeoRider, attackId: Int) {
        val attack = rider.pending.find { it.id == attackId } ?: return
        rider.pending -= attack
        rider.received++
        bots[rider]?.strike(attack.strength)
    }

    private fun fallOut(rider: RodeoRider) {
        rider.outAt = now()
        rider.pending.clear()
        context.broadcast(RodeoFrame.Out(rider.hex, rider.score))
    }

    // ── Connections ──

    /** The run goes on on the phone. */
    override fun onDisconnect(userId: ObjectId) = Unit

    /** Who leaves the lobby ends the run. */
    override fun onLeave(userId: ObjectId) {
        riderOf(userId)?.takeIf { it.isRiding }?.let(::fallOut)
    }

    override fun onArrive(userId: ObjectId) {
        val rider = riderOf(userId)
        val snapshot = RodeoFrame.Snapshot(
            startsAt, endsAt, mode, level, isAttackOn, seed, riders.map { it.toFrame() },
            charges = rider?.charges ?: 0,
            pending = rider?.pending.orEmpty().toList(),
        )
        context.send(userId, snapshot)
    }

    override fun isOut(userId: ObjectId): Boolean = riderOf(userId)?.isRiding == false

    // ── Time ──

    override fun tick(nowMillis: Long) {
        if (nowMillis < startsAt) return
        riders.filter { it.isRiding }.forEach { rider ->
            val bot = bots[rider]
            when {
                bot != null -> play(rider, bot, nowMillis)
                nowMillis - rider.heardAt >= SILENT_MS -> fallOut(rider)
            }
        }
        lastTick = nowMillis
        riders.mapNotNull { it.takeChange() }.takeIf { it.isNotEmpty() }?.let { context.broadcast(RodeoFrame.Riders(it)) }
        if (isDecided(nowMillis) || nowMillis >= endsAt + LATE_MS) finish()
    }

    private fun play(rider: RodeoRider, bot: RodeoBot, time: Long) {
        bot.gallop(time - lastTick, time)
        if (bot.hasFallen) return fallOut(rider)
        if (rider.chargesEarned < bot.chargesEarned) charge(rider, rider.chargesEarned + 1)
        rider.pending.firstOrNull()?.let { struck(rider, it.id) }
        if (rider.charges > 0 && random.chance(BOT_ATTACKS_PER_TICK)) attack(rider, target = null)
    }

    /** Nobody has to watch computer players ride on. Reports of others who fell at the same moment still count. */
    private fun isDecided(time: Long): Boolean {
        val riding = riders.filter { it.isRiding }
        val isOver = riding.none { !context.isBot(it.id) } || mode == RodeoMode.LAST_RIDER && riding.size <= 1
        if (!isOver) return false
        val since = decidedAt ?: time.also { decidedAt = it }
        return time - since >= LATE_MS
    }

    // ── End ──

    private fun finish() {
        val standings = riders.ranked(order()) { rider, place ->
            RodeoFrame.Standing(rider.hex, place, rider.score, (((rider.outAt ?: now()) - startsAt) / 1000).toInt().coerceAtLeast(0), rider.sent, rider.received)
        }
        val matchEnd = RodeoFrame.MatchEnd(standings.filter { it.place == 1 }.map { it.userId }, standings)
        context.finish(matchEnd, matchEnd.winnerIds)
    }

    private fun order(): Comparator<RodeoRider> {
        val byScore = compareByDescending<RodeoRider> { it.score }
        if (mode == RodeoMode.POINTS) return byScore
        val outOrder = riders.outOrder(SAME_MOMENT_MS) { it.outAt }
        return compareByDescending<RodeoRider> { outOrder.getValue(it) }.then(byScore)
    }

    private fun riderOf(userId: ObjectId): RodeoRider? = riders.find { it.id == userId }

    companion object {
        const val LEAD_MS = 3_000L
        const val MATCH_MS = 6 * 60_000L
        const val SILENT_MS = 30_000L
        const val SAME_MOMENT_MS = 300L

        /** What the phones sent in the last moment still has to arrive. */
        const val LATE_MS = 500L

        const val STRENGTH = 11
        const val MAX_STRENGTH = 15
        const val MAX_CHARGES = 3
        const val MAX_PENDING = 2
        const val REST_MS = 8_000L

        /** Three snails, at most one lasso in 0.8 seconds. */
        const val MIN_CHARGE_MS = 2_400L
        private const val MAX_WOUNDS = 4

        /** Far above everything in the app's engine. */
        const val MAX_HEIGHT = 400
        private const val BOT_ATTACKS_PER_TICK = 0.05
        private val RIDE_NAME = Regex("[A-Z][A-Z0-9_]*")

        const val OUT = "OUT"
        const val NO_CHARGE = "NO_CHARGE"
        const val BAD_TARGET = "BAD_TARGET"
        const val BUSY = "BUSY"
    }
}
