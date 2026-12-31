package com.lerchenflo.schneaggchatv3server.games.live.runner

import com.lerchenflo.schneaggchatv3server.games.live.engine.BotSeat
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
import kotlin.math.abs
import kotlin.random.Random

/**
 * All run on the same track at the same speed. A phone decides by itself about the own crashes and coins, so
 * that everything shows at once; the server checks roughly, decides about pushes and items, and runs the
 * computer players and everybody who is offline.
 */
class RunnerMatch(
    private val context: LiveGameContext,
    playerIds: List<ObjectId>,
    private val mode: RunnerMode,
    private val speed: RunnerSpeed,
    private val matchMillis: Long,
    private val track: RunnerTrack,
    private val lanes: Int,
    private val isPushing: Boolean,
    private val random: Random,
    private val now: () -> Long,
) : LiveGame {

    private val pace = RunnerPace(speed)

    /** From the middle to the edges. */
    private val startLanes = (0 until lanes).sortedBy { abs(2 * it - (lanes - 1)) }
    private val runners = playerIds.mapIndexed { index, id -> Runner(id, startLanes[index % lanes], pace, lanes) }.toMutableList()
    private val bots = HashMap<ObjectId, RunnerBot>()
    private var startsAt = 0L
    private var coinsSentAt = 0L

    /** Since when the winner is clear. */
    private var decidedAt: Long? = null

    private val endsAt: Long get() = startsAt + matchMillis

    /** Null without a time limit the players know of. */
    private val shownEnd: Long? get() = endsAt.takeIf { mode == RunnerMode.POINTS }

    override val tickMillis = 50L

    override fun start() {
        startsAt = now() + LEAD_MS
        while (track.until < pace.distanceAt(TRACK_AHEAD_MS)) track.build()
        context.broadcast(RunnerFrame.Start(startsAt, shownEnd, mode, speed, lanes, isPushing, frames(), track.sections.toList(), track.objects.toList()))
    }

    private fun frames() = runners.map { it.toFrame(startsAt, now()) }

    // ── Input ──

    override fun onInput(userId: ObjectId, payload: JsonNode) {
        val runner = runnerOf(userId) ?: return context.refuseSpectator(userId)
        val fields = FrameFields(payload)
        val type = fields.string("t")
        if (!runner.isRunning) return context.sendError(userId, OUT, "You are out")
        if (now() < startsAt) return context.sendError(userId, ErrorCode.NOT_RUNNING.name, "The match has not started")
        when (type) {
            "move" -> move(runner, fields.int("number"), fields.int("epoch"), fields.at(), fields.enum<MoveKind>("kind"), fields.int("lane"))
            "hit" -> if (fields.int("epoch") == runner.epoch) reportHit(runner, fields.int("id"), fields.at())
            "slip" -> if (fields.int("epoch") == runner.epoch) reportSlip(runner, fields.int("id"), fields.at())
            "coins" -> collect(runner, fields.ints("ids", MAX_COINS))
            "take" -> take(runner, fields.int("id"))
            "push" -> if (isPushing) {
                val side = fields.enum<PushSide>("side")
                val markedId = if (fields.has("targetId")) fields.string("targetId") else null
                push(runner, side, marked(runner, side, markedId) ?: nearest(runner, side))
            }
            "use" -> use(runner)
            else -> refuse(ErrorCode.BAD_MESSAGE, "Unknown game frame")
        }
    }

    /** Server time on the phone; may be a bit ahead of the server's own. */
    private fun FrameFields.at(): Long {
        val at = double("at")
        return at.toLong().coerceIn(startsAt, maxOf(startsAt, now()))
    }

    private fun isRecent(at: Long): Boolean = now() - at <= MAX_AGE_MS

    // ── Moves ──

    private fun move(runner: Runner, number: Int, epoch: Int, at: Long, kind: MoveKind, lane: Int) {
        val isPossible = isRecent(at) && lane in 0 until lanes && abs(lane - runner.body.lane) <= 1 && number > (runner.lastMove?.number ?: 0)
        when {
            epoch != runner.epoch -> refuseMove(runner, number)
            !isPossible -> {
                context.sendError(runner.id, BAD_MOVE, "This move is not possible")
                refuseMove(runner, number)
            }
            else -> carryOut(runner, RunnerFrame.LastMove(number, at, kind, lane))
        }
    }

    private fun refuseMove(runner: Runner, number: Int) = context.send(runner.id, RunnerFrame.MoveRefused(number, runner.body.lane, runner.epoch))

    private fun carryOut(runner: Runner, move: RunnerFrame.LastMove) {
        val at = move.at - startsAt
        follow(runner, move.at)
        if (move.lane != runner.body.lane) runner.body.changeLane(at, move.lane, isSlow = move.at < runner.slowUntil)
        when (move.kind) {
            MoveKind.LANE -> Unit
            MoveKind.JUMP -> runner.body.jump(at, isHigh = move.at < runner.highJumpUntil)
            MoveKind.DUCK -> runner.body.duck(at)
        }
        runner.lastMove = move
        val moved = RunnerFrame.Moved(runner.hex, move.number, move.at, move.kind, move.lane)
        context.broadcastTo(moved) { it != runner.id || isRunByServer(runner, now()) }
    }

    /** Whose phone decides, is only followed. */
    private fun follow(runner: Runner, until: Long) {
        if (!isRunByServer(runner, now())) runner.body.advance(until - startsAt, near(runner, until), isJudged = false)
    }

    private fun near(runner: Runner, at: Long): List<RunnerObject> {
        val distance = runner.body.distanceAt(at - startsAt)
        return track.objects.filter { it.at + (it.length ?: 0.0) > distance - LOOK_BEHIND && it.at < distance + LOOK_AHEAD }
    }

    // ── Crashes ──

    private fun reportHit(runner: Runner, id: Int, at: Long) {
        val thing = track.find(id)?.takeIf { it.kind in CRASH_KINDS && isBeside(runner, it) && isRecent(at) } ?: return
        if (at >= runner.protectedUntil && (thing.kind == ObjectKind.PLATFORM || runner.used.add(id))) crash(runner, at, thing)
    }

    /** Into [thing], or over the edge of the track. */
    private fun crash(runner: Runner, at: Long, thing: RunnerObject?) {
        follow(runner, at)
        if (!runner.isShielded(at)) {
            runner.body.stumble(at - startsAt)
            if (mode == RunnerMode.POINTS) runner.lose(CRASH_COST) else runner.lives--
        }
        if (thing?.kind == ObjectKind.PLATFORM) runner.body.putOnPlatform()
        runner.protectedUntil = at + PROTECTED_MS
        if (runner.lives == 0) runner.outAt = at
        tellHit(runner, at, thing?.id)
    }

    private fun tellHit(runner: Runner, at: Long, id: Int?) = context.broadcast(
        RunnerFrame.Hit(runner.hex, at, id, runner.lives, runner.points, runner.protectedUntil, runner.epoch, isOut = !runner.isRunning),
    )

    private fun reportSlip(runner: Runner, id: Int, at: Long) {
        val thing = track.find(id)?.takeIf { isBeside(runner, it) && isRecent(at) } ?: return
        when (thing.kind) {
            ObjectKind.SLIME -> if (runner.used.add(id)) slip(runner, at, thing)
            ObjectKind.PLATFORM -> {
                follow(runner, at)
                runner.body.bumpBack(at - startsAt, thing.lane)
                slip(runner, at, thing)
            }
            else -> Unit
        }
    }

    /** On slime, or against the side of a platform. */
    private fun slip(runner: Runner, at: Long, thing: RunnerObject) {
        if (thing.kind == ObjectKind.SLIME && runner.isFlying(at)) return
        follow(runner, at)
        runner.body.stumble(at - startsAt)
        if (thing.kind == ObjectKind.SLIME) {
            runner.slowUntil = at + SLOW_MS
            runners.find { it.hex == thing.by && it !== runner }?.earn(SLIME_POINTS, at)
        }
        context.broadcast(RunnerFrame.Slipped(runner.hex, at, thing.id, runner.body.lane))
    }

    /** Roughly where the runner is: the phone and the server don't see the same moment. */
    private fun isBeside(runner: Runner, thing: RunnerObject): Boolean {
        val millis = now() - startsAt
        val distance = runner.body.distanceAt(millis)
        val begin = thing.placeAt(millis, pace)
        return abs(thing.lane - runner.body.lane) <= 1 && distance >= begin - ROUGHLY && distance <= begin + (thing.length ?: 0.0) + ROUGHLY
    }

    // ── Coins and items ──

    /** Unknown and far ones are ignored. */
    private fun collect(runner: Runner, ids: List<Int>) {
        val found = ids.mapNotNull(track::find).filter { it.kind == ObjectKind.COIN && isInReach(runner, it) && runner.used.add(it.id) }
        if (found.isEmpty()) return
        runner.coins += found.size
        runner.earn(found.size * COIN_POINTS, now())
        runner.hasNewCoins = true
    }

    private fun isInReach(runner: Runner, thing: RunnerObject): Boolean = abs(runner.body.distanceAt(now() - startsAt) - thing.at) <= ROUGHLY

    private fun take(runner: Runner, id: Int) {
        val thing = track.find(id)?.takeIf { it.kind == ObjectKind.ITEM && isInReach(runner, it) && runner.used.add(id) } ?: return
        val time = now()
        val item = checkNotNull(thing.item)
        val until = when (item) {
            RunnerItem.MAGNET -> (time + MAGNET_MS).also { runner.magnetUntil = it }
            RunnerItem.SHIELD -> (time + SHIELD_MS).also { runner.shieldUntil = it }
            RunnerItem.HIGH_JUMP -> (time + HIGH_JUMPS_MS).also { runner.highJumpUntil = it }
            RunnerItem.PROPELLER -> (time + FLY_MS).also {
                follow(runner, time)
                runner.fly(time, it, startsAt)
            }
            RunnerItem.DOUBLE_POINTS -> (time + DOUBLE_POINTS_MS).also { runner.doubleUntil = it }
            RunnerItem.SLIME, RunnerItem.STRONG_PUSH -> null.also { runner.held = item }
        }
        context.broadcast(RunnerFrame.Took(runner.hex, id, item, until))
    }

    /** Throws slime in front of the nearest runner who is level or ahead. */
    private fun use(runner: Runner) {
        if (runner.held != RunnerItem.SLIME) return context.sendError(runner.id, NO_ITEM, "Nothing to throw")
        runner.held = null
        val millis = now() - startsAt
        val own = runner.body.distanceAt(millis)
        val target = runners.filter { it !== runner && it.isRunning && it.body.distanceAt(millis) >= own - LEVEL }
            .minByOrNull { it.body.distanceAt(millis) - own + abs(it.body.lane - runner.body.lane) * 0.01 }
        val lane = target?.body?.lane ?: if (runner.body.lane == 0) 1 else runner.body.lane - 1
        val ahead = pace.distanceAt(millis + SLIME_AHEAD_MS) - pace.distanceAt(millis)
        val slime = track.addSlime(lane, (target?.body?.distanceAt(millis) ?: own) + ahead, by = runner.hex)
        context.broadcast(RunnerFrame.Thrown(runner.hex, slime))
    }

    // ── Pushing ──

    private fun push(runner: Runner, side: PushSide, target: Runner?) {
        val time = now()
        if (time < runner.pushReadyAt) return context.sendError(runner.id, BAD_PUSH, "Too early for another push")
        if (runner.isFlying(time)) return context.sendError(runner.id, BAD_PUSH, "Nobody is in reach up there")
        runner.pushReadyAt = time + PUSH_PAUSE_MS
        val isStrong = runner.held == RunnerItem.STRONG_PUSH
        if (target == null) return context.broadcast(RunnerFrame.Push(runner.hex, null, side, time, null, null, isHit = false, isBlocked = false, pushSafeUntil = null))
        if (isStrong) runner.held = null
        if (target.isShielded(time)) {
            target.protectedUntil = time + PROTECTED_MS
            return context.broadcast(RunnerFrame.Push(runner.hex, target.hex, side, time, target.body.lane, target.epoch, isHit = false, isBlocked = true, target.protectedUntil))
        }
        runner.pushes++
        runner.earn(PUSH_POINTS, time)
        shove(runner, target, side, by = if (isStrong) 2 else 1, time)
    }

    private val Runner.reach: Double get() = if (held == RunnerItem.STRONG_PUSH) STRONG_REACH else PUSH_REACH

    /** The one the app showed as the target. Null for an unknown id, or when they are too far away by now. */
    private fun marked(runner: Runner, side: PushSide, userId: String?): Runner? {
        if (userId == null || !ObjectId.isValid(userId)) return null
        val id = context.seatOf(ObjectId(userId))
        return inReach(runner, side, runner.reach, tolerance = MARKED_TOLERANCE).find { it.id == id }
    }

    private fun nearest(runner: Runner, side: PushSide): Runner? {
        val millis = now() - startsAt
        return inReach(runner, side, runner.reach).minByOrNull { abs(it.body.distanceAt(millis) - runner.body.distanceAt(millis)) }
    }

    private fun inReach(runner: Runner, side: PushSide, reach: Double, tolerance: Double = 0.0): List<Runner> {
        val millis = now() - startsAt
        val own = runner.body.distanceAt(millis)
        return runners.filter { other ->
            val ahead = other.body.distanceAt(millis) - own
            val isOnSide = other.body.lane == runner.body.lane || other.body.lane == runner.body.lane + side.lanes
            other !== runner && other.isRunning && now() >= maxOf(other.protectedUntil, other.pushSafeUntil) && isOnSide && abs(ahead) <= reach + tolerance && ahead <= FARTHEST_AHEAD + tolerance
        }
    }

    private fun shove(from: Runner, target: Runner, side: PushSide, by: Int, time: Long) {
        val millis = time - startsAt
        follow(target, time)
        target.pushSafeUntil = time + PUSH_PROTECTED_MS
        val before = target.body.lane
        if (lanes == NARROW && (before + side.lanes !in 0 until lanes || !target.body.hasRoom(before + side.lanes, millis, near(target, time), pace))) {
            context.broadcast(RunnerFrame.Push(from.hex, target.hex, side, time, before, target.epoch, isHit = false, isBlocked = false, target.pushSafeUntil))
            return target.body.stumble(millis)
        }
        val way = (1..if (lanes == NARROW) 1 else by).map { before + side.lanes * it }
        val obstacle = way.firstNotNullOfOrNull { lane -> obstacleAt(target, lane, millis) }
        val toLane = obstacle?.lane ?: way.last().coerceIn(0, lanes - 1)
        val isHit = obstacle != null || way.last() !in 0 until lanes
        if (toLane != before) {
            target.body.changeLane(millis, toLane)
            target.epoch++
        }
        context.broadcast(RunnerFrame.Push(from.hex, target.hex, side, time, toLane, target.epoch, isHit, isBlocked = false, target.pushSafeUntil))
        if (!isHit) return target.body.stumble(millis)
        obstacle?.let { target.used += it.id }
        crash(target, time, obstacle)
    }

    /**
     * What the pushed [runner] runs into who lands in this [lane] at [millis] of the match, null: nothing. On what is low enough they land instead, as in [RunnerBody].
     * Keywords: push, obstacle, crash, lane, landing, height
     */
    private fun obstacleAt(runner: Runner, lane: Int, millis: Long): RunnerObject? {
        val distance = runner.body.distanceAt(millis)
        val landing = distance + pace.speedAt(distance) * LANE_CHANGE_MS / 1000
        val feet = runner.body.heightAt(millis)
        return near(runner, startsAt + millis).find {
            val begin = it.placeAt(millis, pace)
            val top = when (it.kind) {
                ObjectKind.BLOCK -> BLOCK_HEIGHT - OBSTACLE_HELP
                ObjectKind.HIGH -> HIGH_BAR_TOP - OBSTACLE_HELP
                ObjectKind.PLATFORM -> PLATFORM_HEIGHT - EDGE_HELP
                else -> 0.0
            }
            it.lane == lane && feet < top && begin <= landing && begin + (it.length ?: 0.0) >= distance
        }
    }

    // ── Connections ──

    override fun onDisconnect(userId: ObjectId) {
        runnerOf(userId)?.presence?.lost(now())
    }

    override fun onLeave(userId: ObjectId) {
        runnerOf(userId)?.presence?.left(now())
    }

    override fun onArrive(userId: ObjectId) {
        val runner = runnerOf(userId)
        runner?.presence?.back()
        val snapshot = RunnerFrame.Snapshot(startsAt, shownEnd, mode, speed, lanes, isPushing, frames(), track.sections.toList(), track.objects.toList(), runner?.epoch ?: 0)
        context.send(userId, snapshot)
    }

    override fun isOut(userId: ObjectId): Boolean = runnerOf(userId)?.isRunning == false

    /** With points a free seat is as good as a computer player. In the other mode everybody has to start together. */
    override val botSeats: List<BotSeat>
        get() {
            if (mode != RunnerMode.POINTS) return emptyList()
            val seats = context.botSeats(runners.filter { it.isRunning }.sortedByDescending { it.points }.map { it.id })
                .map { seat -> BotSeat { userId -> seat.give(userId); runnerOf(context.seatOf(userId))?.let(::countMetresFromNow) } }
            return if (seats.isNotEmpty() || runners.size >= MAX_RUNNERS) seats else listOf(BotSeat(give = ::giveFreeSeat))
        }

    /** Whoever was away for too long comes back as the runner they were. */
    private fun giveFreeSeat(userId: ObjectId) {
        val known = runnerOf(userId)
        if (known != null) known.outAt = null else runners += Runner(userId, startLanes.first(), pace, lanes).also(::countMetresFromNow)
    }

    /**
     * Whoever joins late gets no points for the meters before that (user 2026-12-31).
     * Keywords: join, late, meters, points, count, seat
     */
    private fun countMetresFromNow(runner: Runner) {
        runner.metresFrom = metresOf(runner)
    }

    override fun onSeatTaken(userId: ObjectId) {
        val runner = runnerOf(userId) ?: return
        runner.presence.back()
        runner.body.advance(now() - startsAt, emptyList(), isJudged = false)
        runner.protectedUntil = maxOf(runner.protectedUntil, maxOf(startsAt, now()) + PROTECTED_MS)
        runner.epoch++
    }

    /** Computer players, and people whose phone is gone for longer than a short moment. */
    private fun isRunByServer(runner: Runner, time: Long): Boolean = context.isBot(runner.id) || !runner.presence.isAwaited(time)

    // ── Time ──

    override fun tick(nowMillis: Long) {
        if (nowMillis < startsAt) return
        val millis = nowMillis - startsAt
        while (track.until < pace.distanceAt(millis + TRACK_AHEAD_MS)) {
            val piece = track.build()
            context.broadcast(RunnerFrame.Track(piece.from, piece.to, piece.sections, piece.objects))
        }
        track.forgetBefore(pace.distanceAt(millis) - KEPT_BEHIND)
        runners.filter { it.isRunning }.forEach { runner ->
            if (isRunByServer(runner, nowMillis)) run(runner, nowMillis) else follow(runner, nowMillis - MAX_AGE_MS)
            if (runner.presence.isGoneForGood(nowMillis)) {
                runner.outAt = nowMillis
                tellHit(runner, nowMillis, id = null)
            }
        }
        tellCoins(nowMillis)
        if (isDecided(nowMillis) || nowMillis >= endsAt + LATE_MS) finish()
    }

    /** The server's own hand for a runner without a phone. */
    private fun run(runner: Runner, time: Long) {
        val millis = time - startsAt
        val objects = near(runner, time)
        val hasMagnet = time < runner.magnetUntil
        val contacts = runner.body.advance(millis, objects.filter { it.id !in runner.used }, hasMagnet)
        val pickups = contacts.filter { it.kind == ContactKind.PICKUP }.map { it.what }
        collect(runner, pickups.filter { it.kind == ObjectKind.COIN }.map { it.id })
        pickups.filter { it.kind == ObjectKind.ITEM }.forEach { take(runner, it.id) }
        contacts.forEach { contact ->
            val at = startsAt + contact.at
            when (contact.kind) {
                ContactKind.CRASH -> if (runner.isRunning && at >= runner.protectedUntil) crash(runner, at, contact.what)
                ContactKind.BUMP, ContactKind.SLIP -> slip(runner, at, contact.what)
                ContactKind.PICKUP -> Unit
            }
        }
        if (runner.isRunning && context.isBot(runner.id)) play(runner, time, objects)
    }

    private fun play(runner: Runner, time: Long, objects: List<RunnerObject>) {
        val bot = bots.getOrPut(runner.id) { RunnerBot(pace, random, RunnerSkill.random(random), lanes) }
        bot.decide(time - startsAt, runner.body, objects, runner.protectedUntil - startsAt)?.let {
            carryOut(runner, RunnerFrame.LastMove((runner.lastMove?.number ?: 0) + 1, time, it.kind, it.lane))
        }
        if (runner.held == RunnerItem.SLIME && random.chance(BOT_THROWS_PER_TICK)) use(runner)
        if (!isPushing || time < runner.pushReadyAt || runner.isFlying(time) || !random.chance(BOT_PUSHES_PER_TICK)) return
        // Many are exactly level, and the nearest of them would always be the first in the list
        PushSide.entries.flatMap { side -> inReach(runner, side, PUSH_REACH).map { side to it } }.randomOrNull(random)?.let { (side, target) -> push(runner, side, target) }
    }

    private fun tellCoins(time: Long) {
        if (time - coinsSentAt < COINS_EVERY_MS) return
        coinsSentAt = time
        runners.filter { it.hasNewCoins }.forEach {
            it.hasNewCoins = false
            context.broadcast(RunnerFrame.Collected(it.hex, it.coins, it.points))
        }
    }

    /** Nobody has to watch computer players run on. What phones sent in the last moment still counts. */
    private fun isDecided(time: Long): Boolean {
        val running = runners.filter { it.isRunning }
        val isOver = running.none { !context.isBot(it.id) } || mode == RunnerMode.LAST_RUNNER && running.size <= 1
        if (!isOver) return false.also { decidedAt = null }
        val since = decidedAt ?: time.also { decidedAt = it }
        return time - since >= LATE_MS
    }

    // ── End ──

    private fun finish() {
        val standings = runners.ranked(order()) { runner, place ->
            RunnerFrame.Standing(runner.hex, place, totalOf(runner), runner.coins, runner.pushes, metresOf(runner), runner.lives)
        }
        val matchEnd = RunnerFrame.MatchEnd(standings.filter { it.place == 1 }.map { it.userId }, standings)
        context.finish(matchEnd, matchEnd.winnerIds)
    }

    /**
     * How far a runner has come since the start of the match, until they were out or the time was up.
     * Keywords: meters, distance, way, runner, since start
     */
    private fun metresOf(runner: Runner): Int = runner.body.distanceAt((runner.outAt ?: minOf(now(), endsAt)) - startsAt).toInt().coerceAtLeast(0)

    /**
     * What decides in the end: with POINTS every meter since they joined is a point too. The phones add them up by themselves on the way.
     * Keywords: total, points, meters, sum, ranking, result
     */
    private fun totalOf(runner: Runner): Int = runner.points + if (mode == RunnerMode.POINTS) (metresOf(runner) - runner.metresFrom).coerceAtLeast(0) else 0

    private fun order(): Comparator<Runner> {
        if (mode == RunnerMode.POINTS) return compareByDescending(::totalOf)
        val outOrder = runners.outOrder(SAME_MOMENT_MS) { it.outAt }
        return compareByDescending<Runner> { outOrder.getValue(it) }.thenByDescending { it.lives }
            .thenByDescending { if (it.isRunning) it.points else it.coins }
    }

    private fun runnerOf(userId: ObjectId): Runner? = runners.find { it.id == userId }

    companion object {
        const val LEAD_MS = 3_000L
        const val LONGEST_MS = 5 * 60_000L
        const val TRACK_AHEAD_MS = 12_000L
        const val MAX_AGE_MS = 500L
        const val LATE_MS = 500L
        const val SAME_MOMENT_MS = 300L
        const val PROTECTED_MS = 2_000L
        const val COINS_EVERY_MS = 250L

        const val COIN_POINTS = 10
        const val PUSH_POINTS = 50
        const val SLIME_POINTS = 30
        const val CRASH_COST = 100

        const val PUSH_PAUSE_MS = 1_500L

        /** So long nobody can push the same one again. */
        const val PUSH_PROTECTED_MS = 3_000L
        const val PUSH_REACH = 4.0
        const val STRONG_REACH = 6.0

        /** The runners went on while the push was on its way to the server. */
        const val MARKED_TOLERANCE = 1.5

        /** Nobody gets pushed by somebody they can't see. */
        const val FARTHEST_AHEAD = 5.0

        const val MAGNET_MS = 8_000L
        const val SHIELD_MS = 20_000L
        const val HIGH_JUMPS_MS = 8_000L
        const val DOUBLE_POINTS_MS = 10_000L
        const val SLIME_AHEAD_MS = 1_400L

        /** So few lanes that a push never costs a life. */
        private const val NARROW = 2

        private const val MAX_RUNNERS = 8
        private val CRASH_KINDS = setOf(ObjectKind.BLOCK, ObjectKind.LOW, ObjectKind.HIGH, ObjectKind.PLATFORM)
        private const val MAX_COINS = 60

        /** Half a second at top speed, and some lag. */
        private const val ROUGHLY = 24.0
        private const val LEVEL = 1.0
        private const val LOOK_BEHIND = 40.0
        private const val LOOK_AHEAD = 90.0
        private const val KEPT_BEHIND = 40.0
        private const val BOT_THROWS_PER_TICK = 0.02

        /** About every eight seconds when somebody is in reach. */
        private const val BOT_PUSHES_PER_TICK = 0.006

        const val OUT = "OUT"
        const val BAD_MOVE = "BAD_MOVE"
        const val BAD_PUSH = "BAD_PUSH"
        const val NO_ITEM = "NO_ITEM"
    }
}
