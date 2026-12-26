package com.lerchenflo.schneaggchatv3server.games.live.salt

import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGame
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameContext
import com.lerchenflo.schneaggchatv3server.games.live.engine.ranked
import com.lerchenflo.schneaggchatv3server.games.live.engine.refuseSpectator
import com.lerchenflo.schneaggchatv3server.games.live.maze.MazeRound
import com.lerchenflo.schneaggchatv3server.games.live.protocol.ErrorCode
import com.lerchenflo.schneaggchatv3server.games.live.protocol.FrameFields
import com.lerchenflo.schneaggchatv3server.games.live.protocol.refuse
import com.lerchenflo.schneaggchatv3server.games.live.walk.PositionsFrame
import com.lerchenflo.schneaggchatv3server.games.live.walk.PutFrame
import com.lerchenflo.schneaggchatv3server.games.live.walk.Spot
import com.lerchenflo.schneaggchatv3server.games.live.walk.ofSnail
import com.lerchenflo.schneaggchatv3server.games.live.walk.rounded
import org.bson.types.ObjectId
import tools.jackson.databind.JsonNode
import kotlin.random.Random

data class SaltSetup(val impostors: Int, val tasks: Int, val meetingSeconds: Int, val hasVents: Boolean)

/**
 * "Salz!": snails do tasks on a farm, an impostor salts them, meetings vote somebody out.
 *
 * Nobody may learn a role or anything about somebody out of sight. So every receiver has a [View], and
 * whatever happens to an actor goes only to the views that see it. The texts are only in memory and
 * must not get into a log.
 */
class SaltMatch(
    private val context: LiveGameContext,
    playerIds: List<ObjectId>,
    private val setup: SaltSetup,
    private val random: Random,
    private val now: () -> Long,
) : LiveGame {

    /** What one player has on the screen, or all spectators together ([actor] is null). */
    private class View(val actor: SaltActor?) {
        var seenIds = emptySet<Int>()
        val puddles = mutableSetOf<SaltFrame.Puddle>()

        val trails = mutableSetOf<SaltFrame.TrailPiece>()
    }

    private var phase = SaltPhase.PLAY
    private var startsAt = now() + LEAD_MS

    /** Everything on the farm has happened until then. */
    private var time = now()
    private val actors = cast(playerIds)

    /** When somebody last did something, an app that is only open doesn't count. */
    private var playedAt = startsAt
    private var lastPutNumber = 0
    private val views = actors.map(::View) + View(null)
    private val puddles = mutableListOf<SaltFrame.Puddle>()

    /** The slime of the living, each piece for [TRAIL_MS]. */
    private val trails = ArrayDeque<SaltFrame.TrailPiece>()
    private var sabotage: SaltFrame.Sabotage? = null

    /** The impostors share it. */
    private var sabotageAt = startsAt + FIRST_SALT_MS
    private var meeting: SaltMeeting? = null
    private var voteEnd: SaltFrame.VoteEnd? = null

    /** What everybody knows since the last meeting. */
    private var knownOutIds = emptySet<Int>()

    /** Why somebody was out most recently. */
    private var lastLoss = SaltEndReason.LEFT

    private val living: List<SaltActor> get() = actors.filterNot { it.isOut }

    /** Ghosts go on with their tasks, those of leavers don't count. */
    private val realTasks: List<SaltTask> get() = actors.filterNot { it.isImpostor || it.hasLeft }.flatMap { it.tasks }

    override val tickMillis = MazeRound.TICK_MS

    /** Order, ids, places and roles are independent of each other. */
    private fun cast(playerIds: List<ObjectId>): List<SaltActor> {
        val ids = playerIds.shuffled(random)
        val count = if (ids.size >= PLAYERS_FOR_TWO) setup.impostors else 1
        val impostors = ids.shuffled(random).take(count).toSet()
        val homes = SaltMap.STARTS.shuffled(random)
        return ids.mapIndexed { id, userId ->
            val tasks = SaltMap.STATIONS.keys.shuffled(random).take(setup.tasks).map(::SaltTask)
            SaltActor(id, userId, userId in impostors, tasks, homes[id]).also(::beginPauses)
        }
    }

    /** From the start of the match, and from every return to the start. */
    private fun beginPauses(actor: SaltActor) {
        if (!actor.isImpostor) return
        actor.saltAt = startsAt + FIRST_SALT_MS
        actor.ventAt = startsAt
    }

    override fun start() {
        views.forEach { view ->
            view.seenIds = visibleTo(view).map { it.id }.toSet()
            send(view, startFor(view))
        }
        actors.forEach { put(it, startsAt) }
    }

    // ── Walking ──

    /** Moves from before the newest [put] were still on the way. */
    private fun move(actor: SaltActor, spot: Spot, putNumber: Int) {
        val time = now()
        if (phase != SaltPhase.PLAY || time < startsAt || putNumber != actor.putNumber || actor.hiding != null) return
        val goalBefore = actor.walker.goal
        if (!actor.walker.goTo(spot, SaltActor.MILLIS_PER_TILE)) put(actor, time)
        if (actor.walker.goal != goalBefore) playedAt = time
    }

    /** Tells the player that the server has decided where the snail is. */
    private fun put(actor: SaltActor, at: Long) {
        actor.putNumber = ++lastPutNumber
        sendPut(actor, at)
    }

    private fun sendPut(actor: SaltActor, at: Long) {
        val (x, y) = actor.walker.goal.rounded()
        context.send(actor.userId, PutFrame(actor.putNumber, x, y, at))
    }

    private fun walk(actor: SaltActor) {
        val (spot, tile) = actor.spot to actor.tile
        actor.walker.walk(time, MazeRound.TICK_MS, SaltActor.MILLIS_PER_TILE, canCatchUp = true)
        if (actor.tile != tile && !actor.isOut) trails += SaltFrame.TrailPiece(actor.id, tile, actor.tile, time)
        actor.hasMoved = actor.spot != spot
        actor.work?.let { if (!actor.isAt(SaltMap.STATIONS.getValue(it.station))) setWork(actor, null) }
    }

    // ── Input ──

    override fun onInput(userId: ObjectId, payload: JsonNode) {
        val actor = actorOf(userId) ?: return context.refuseSpectator(userId)
        val fields = FrameFields(payload)
        val type = fields.string("t")
        when (type) {
            "move" -> move(actor, Spot(fields.double("x"), fields.double("y")), fields.int("put"))
            "taskStart" -> fields.int("station").let { inPhase(actor, SaltPhase.PLAY) { startTask(actor, it) } }
            "taskDone" -> fields.int("station").let { inPhase(actor, SaltPhase.PLAY) { finishTask(actor, it) } }
            "salt" -> fields.int("id").let { inPhase(actor, SaltPhase.PLAY) { salt(actor, it) } }
            "sabotage" -> fields.enum<SaltSabotage>("kind").let { inPhase(actor, SaltPhase.PLAY) { startSabotage(actor, it) } }
            "ventIn" -> inPhase(actor, SaltPhase.PLAY) { goIntoVent(actor) }
            "ventOut" -> fields.int("tile").let { inPhase(actor, SaltPhase.PLAY) { chooseVent(actor, it) } }
            "report" -> inPhase(actor, SaltPhase.PLAY) { report(actor) }
            "bell" -> inPhase(actor, SaltPhase.PLAY) { ringBell(actor) }
            "say" -> fields.optionalLine("text", MAX_SENT_TEXT).let { inPhase(actor, SaltPhase.MEETING) { say(actor, it) } }
            "vote" -> (if (fields.has("id")) fields.int("id") else null).let { inPhase(actor, SaltPhase.MEETING) { vote(actor, it) } }
            else -> refuse(ErrorCode.BAD_MESSAGE, "Unknown game frame")
        }
        if (type != "move") playedAt = now()
    }

    private fun inPhase(actor: SaltActor, wanted: SaltPhase, action: () -> Unit) =
        if (phase == wanted) action() else refuseTo(actor, ErrorCode.WRONG_PHASE.name)

    /** The code is all there is to say: it must not tell more than the player sees. */
    private fun refuseTo(actor: SaltActor, code: String) = context.sendError(actor.userId, code, "This is not possible now")

    private fun startTask(actor: SaltActor, station: Int) {
        val isOpen = actor.tasks.any { it.station == station && !it.isDone }
        when {
            actor.hiding != null -> refuseTo(actor, NOT_READY)
            !isOpen -> refuseTo(actor, BAD_TASK)
            !actor.isAt(SaltMap.STATIONS.getValue(station)) -> refuseTo(actor, TOO_FAR)
            else -> setWork(actor, SaltWork(station, now()))
        }
    }

    private fun finishTask(actor: SaltActor, station: Int) {
        val work = actor.work?.takeIf { it.station == station } ?: return refuseTo(actor, BAD_TASK)
        if (now() < work.since + TASK_MS - LAG_MS) return refuseTo(actor, NOT_READY)
        actor.tasks.first { it.station == station }.isDone = true
        setWork(actor, null)
        context.send(actor.userId, SaltFrame.TaskDone(station))
        if (!actor.isImpostor) broadcastProgress()
    }

    private fun setWork(actor: SaltActor, work: SaltWork?) {
        if (actor.work?.station == work?.station) return
        actor.work = work
        views.filter { actor.id in it.seenIds }.forEach { send(it, SaltFrame.Busy(actor.id, work?.station)) }
    }

    /** The view of the impostor counts: the others are where the impostor's app shows them. */
    private fun salt(actor: SaltActor, id: Int) {
        val time = now()
        if (!canAct(actor) || time < actor.saltAt) return refuseTo(actor, NOT_READY)
        val victim = living.find { it.id == id && !it.isImpostor && canReach(actor, it.walker.shownSpot(time)) } ?: return refuseTo(actor, TOO_FAR)
        actor.saltedCount++
        actor.saltAt = time + SALT_PAUSE_MS
        puddles += SaltFrame.Puddle(victim.id, victim.tile)
        val outBefore = outIds()
        lose(victim, SaltEndReason.SALTED)
        for (view in views) {
            val viewer = view.actor
            if (knowsLosses(view) || viewer === actor) send(view, SaltFrame.Salted(victim.id, actor.id.takeIf { viewer != null }))
            if (viewer === victim) outBefore.forEach { send(view, SaltFrame.Salted(it, byId = null)) }
        }
        context.send(actor.userId, SaltFrame.SaltAt(actor.saltAt))
        showChanges()
    }

    private fun canAct(actor: SaltActor): Boolean = actor.isImpostor && !actor.isOut && actor.hiding == null

    private fun canReach(actor: SaltActor, place: Spot): Boolean = actor.distanceTo(place) <= SALT_TILES + LAG_TILES && SaltSight.canSee(actor.spot, place)

    private fun startSabotage(actor: SaltActor, kind: SaltSabotage) {
        val time = now()
        if (!canAct(actor) || time < sabotageAt) return refuseTo(actor, NOT_READY)
        sabotageAt = time + SABOTAGE_PAUSE_MS
        sabotage = SaltFrame.Sabotage(kind, time + SABOTAGE_MS, nextAt = null)
        views.forEach { view -> sabotageFor(view)?.let { send(view, it) } }
    }

    // ── Vents ──

    private fun goIntoVent(actor: SaltActor) {
        val time = now()
        if (!setup.hasVents || !canAct(actor) || time < actor.ventAt) return refuseTo(actor, NOT_READY)
        val tile = SaltMap.VENTS.keys.find(actor::isAt) ?: return refuseTo(actor, TOO_FAR)
        setWork(actor, null)
        actor.walker.placeAt(SaltMap.spotOf(tile))
        val hiding = SaltHiding(tile, time + HIDING_MS)
        actor.hiding = hiding
        moveLid(tile)
        context.send(actor.userId, SaltFrame.Vent(tile, hiding.until))
        showChanges()
    }

    private fun chooseVent(actor: SaltActor, tile: Int) {
        val hiding = actor.hiding ?: return refuseTo(actor, NOT_READY)
        if (tile !in SaltMap.VENTS.getValue(hiding.tile)) return refuseTo(actor, BAD_VENT)
        comeOut(actor, tile)
    }

    private fun comeOut(actor: SaltActor, tile: Int) {
        val time = now()
        actor.placeAt(tile)
        actor.ventAt = time + VENT_PAUSE_MS
        moveLid(tile)
        put(actor, time)
        context.send(actor.userId, SaltFrame.VentAt(actor.ventAt))
        showChanges()
    }

    /** Whoever has not chosen a vent in time comes out of a random other one. */
    private fun endHiding(nowMillis: Long) = actors.forEach { actor ->
        actor.hiding?.takeIf { nowMillis >= it.until + LAG_MS }?.let { comeOut(actor, (SaltMap.VENTS.getValue(it.tile) - it.tile).random(random)) }
    }

    private fun moveLid(tile: Int) = views.filter { isInSight(it, tile, tile) }.forEach { send(it, SaltFrame.Lid(tile)) }

    // ── Meetings ──

    private fun report(actor: SaltActor) {
        if (actor.isOut || actor.hiding != null) return refuseTo(actor, NOT_READY)
        val known = views.first { it.actor === actor }.puddles
        val puddle = known.filter { actor.distanceTo(it.tile) <= REPORT_TILES + LAG_TILES && SaltSight.canSee(actor.spot, it.tile) }.minByOrNull { actor.distanceTo(it.tile) }
        if (puddle == null) refuseTo(actor, TOO_FAR) else startMeeting(actor, puddle)
    }

    private fun ringBell(actor: SaltActor) {
        if (actor.isOut || actor.hiding != null || actor.bellLeft == 0 || now() < startsAt + BELL_BLOCKED_MS) return refuseTo(actor, NOT_READY)
        if (!actor.isAt(SaltMap.BELL)) return refuseTo(actor, TOO_FAR)
        actor.bellLeft--
        startMeeting(actor, puddle = null)
    }

    private fun startMeeting(by: SaltActor, puddle: SaltFrame.Puddle?) {
        phase = SaltPhase.MEETING
        sabotage = null
        actors.forEach {
            it.work = null
            it.hiding = null
        }
        knownOutIds = outIds()
        val frame = SaltFrame.Meeting(by.id, puddle?.id, now() + setup.meetingSeconds * 1000L, living.map { it.id }, knownOutIds.toList())
        meeting = SaltMeeting(frame)
        context.broadcast(frame)
    }

    private fun say(actor: SaltActor, text: String) {
        if (actor.isOut) return refuseTo(actor, NOT_READY)
        if (text.length !in 1..MAX_TEXT) return refuseTo(actor, BAD_TEXT)
        val line = SaltFrame.Said(actor.id, text)
        meeting?.say(line)
        context.broadcast(line)
    }

    private fun vote(actor: SaltActor, forId: Int?) {
        val current = meeting ?: return
        if (actor.isOut || actor.id in current.votedIds) return refuseTo(actor, NOT_READY)
        if (forId != null && living.none { it.id == forId }) return refuseTo(actor, BAD_VOTE)
        current.vote(actor.id, forId)
        context.broadcast(SaltFrame.Voted(actor.id))
    }

    private fun endMeeting(current: SaltMeeting) {
        val votes = current.votesOf(living.map { it.id }.toSet())
        val out = living.find { it.id == SaltMeeting.outOf(votes) }
        out?.let { lose(it, SaltEndReason.VOTED) }
        knownOutIds = outIds()
        phase = SaltPhase.RESULT
        val result = SaltFrame.VoteEnd(votes, out?.id, out?.isImpostor, now() + RESULT_MS)
        voteEnd = result
        context.broadcast(result)
    }

    /** Everybody is back at the start, ghosts too. */
    private fun goBack() {
        phase = SaltPhase.PLAY
        meeting = null
        voteEnd = null
        puddles.clear()
        trails.clear()
        knownOutIds = outIds()
        time = now()
        startsAt = time + LEAD_MS
        val homes = SaltMap.STARTS.shuffled(random)
        actors.forEach {
            it.placeAt(homes[it.id])
            beginPauses(it)
        }
        for (view in views) {
            val visible = visibleTo(view)
            view.puddles.clear()
            view.trails.clear()
            view.seenIds = visible.map { it.id }.toSet()
            send(view, SaltFrame.Back(startsAt, visible.map { it.spot.ofSnail(it.id) }, knownOutIds.toList(), saltAtOf(view), ventAtOf(view), view.actor?.bellLeft ?: 0))
        }
        actors.forEach { put(it, startsAt) }
    }

    // ── Connections ──

    override fun onDisconnect(userId: ObjectId) {
        actorOf(userId)?.presence?.lost(now())
    }

    override fun onLeave(userId: ObjectId) {
        actorOf(userId)?.presence?.left(now())
    }

    override fun onArrive(userId: ObjectId) {
        val actor = actorOf(userId)
        actor?.presence?.back()
        context.send(userId, snapshotFor(views.first { it.actor === actor }))
        // With the number it already has: an app that was there all the time goes on walking
        if (actor != null && phase == SaltPhase.PLAY && actor.hiding == null) sendPut(actor, maxOf(now(), startsAt))
    }

    /** Can watch as a ghost after coming back. */
    override fun isOut(userId: ObjectId): Boolean = actorOf(userId)?.hasLeft == true

    override fun chatInsiders(): Set<ObjectId> = living.map { it.userId }.toSet()

    private fun removeGone(nowMillis: Long) {
        val gone = actors.filter { !it.hasLeft && !it.presence.isAwaited(nowMillis) }
        if (gone.isEmpty()) return
        gone.forEach {
            it.hasLeft = true
            if (!it.isOut) {
                lose(it, SaltEndReason.LEFT)
                views.filter(::knowsLosses).forEach { view -> send(view, SaltFrame.Salted(it.id, byId = null)) }
            }
        }
        if (phase != SaltPhase.PLAY) knownOutIds = outIds()
        broadcastProgress()
    }

    // ── Time ──

    override fun tick(nowMillis: Long) {
        if (nowMillis - playedAt >= IDLE_MS) return context.abort(ErrorCode.MATCH_ABORTED.name, "Nobody is playing any more")
        removeGone(nowMillis)
        when (phase) {
            SaltPhase.PLAY -> {
                play(nowMillis)
                endHiding(nowMillis)
                finishIfOver()
            }
            SaltPhase.MEETING -> meeting?.let { if (!finishIfOver() && (nowMillis > it.frame.endsAt + LAG_MS || haveAllVoted(it))) endMeeting(it) }
            // The result of the vote stays for a moment, also when it is the last one
            SaltPhase.RESULT -> if (nowMillis >= (voteEnd?.nextAt ?: 0) && !finishIfOver()) goBack()
        }
    }

    private fun haveAllVoted(current: SaltMeeting): Boolean = living.all { it.id in current.votedIds }

    private fun play(nowMillis: Long) {
        while (time + MazeRound.TICK_MS <= nowMillis) {
            time += MazeRound.TICK_MS
            if (sabotage.let { it != null && time >= it.until }) sabotage = null
            trails.removeIf { it.at <= time - TRAIL_MS }
            actors.forEach(::walk)
            showChanges(actors.filter { it.hasMoved })
        }
    }

    private fun lose(actor: SaltActor, reason: SaltEndReason) {
        actor.isOut = true
        actor.hiding = null
        setWork(actor, null)
        lastLoss = reason
    }

    /** Null while the match goes on. */
    private fun ending(): Pair<SaltWinner, SaltEndReason>? {
        val (impostors, snails) = living.partition { it.isImpostor }
        return when {
            impostors.isEmpty() -> SaltWinner.SNAILS to lastLoss
            impostors.size >= snails.size -> SaltWinner.IMPOSTORS to lastLoss
            realTasks.all { it.isDone } -> SaltWinner.SNAILS to SaltEndReason.TASKS
            else -> null
        }
    }

    private fun finishIfOver(): Boolean = ending()?.let { (winner, reason) -> finish(winner, reason) } != null

    private fun finish(winner: SaltWinner, reason: SaltEndReason) {
        fun hasWon(actor: SaltActor) = !actor.hasLeft && actor.isImpostor == (winner == SaltWinner.IMPOSTORS)
        val standings = actors.ranked(compareByDescending(::hasWon)) { actor, place ->
            SaltFrame.Standing(actor.hex, place, if (actor.isImpostor) 0 else actor.tasks.count { it.isDone }, actor.saltedCount, actor.isImpostor)
        }
        val matchEnd = SaltFrame.MatchEnd(winner, reason, actors.filter { it.isImpostor }.map { it.hex }, actors.filter(::hasWon).map { it.hex }, standings)
        context.finish(matchEnd, matchEnd.winnerIds)
    }

    // ── Sight ──

    /** Ghosts and spectators see everybody, the living only the living near them. Nobody sees who is in a vent. */
    private fun visibleTo(view: View): List<SaltActor> {
        val viewer = view.actor
        val shown = actors.filter { it === viewer || it.hiding == null }
        if (viewer == null || viewer.isOut) return shown
        return shown.filter { it === viewer || !it.isOut && viewer.distanceTo(it.spot) <= sightOf(viewer) && SaltSight.canSee(viewer.spot, it.spot) }
    }

    /** While they walk, the living only hear of a loss at the next meeting. */
    private fun knowsLosses(view: View): Boolean = phase != SaltPhase.PLAY || view.actor.let { it == null || it.isOut }

    private fun sightOf(viewer: SaltActor): Double = when {
        viewer.isImpostor -> IMPOSTOR_SIGHT
        sabotage?.kind == SaltSabotage.DARK -> DARK_SIGHT
        else -> SIGHT
    }

    private fun showChanges(moved: List<SaltActor> = emptyList()) = views.forEach { view ->
        val visible = visibleTo(view)
        val ids = visible.map { it.id }.toSet()
        val entered = visible.filter { it.id !in view.seenIds }
        val gone = view.seenIds - ids
        val shown = visible.filter { it in entered || it in moved }
        view.seenIds = ids
        if (gone.isNotEmpty()) send(view, SaltFrame.Gone(gone.toList()))
        if (shown.isNotEmpty()) send(view, PositionsFrame(time, shown.map { it.spot.ofSnail(it.id) }))
        entered.forEach { actor -> actor.work?.let { send(view, SaltFrame.Busy(actor.id, it.station)) } }
        findPuddles(view).forEach { send(view, it) }
        findTrails(view).takeIf { it.isNotEmpty() }?.let { send(view, SaltFrame.Trails(it)) }
    }

    /** The new ones in sight. They stay known until the next meeting. */
    private fun findPuddles(view: View): List<SaltFrame.Puddle> = puddles.filter { isInSight(view, it.tile, it.tile) }.filter(view.puddles::add)

    /** The new ones in sight, own ones too. */
    private fun findTrails(view: View): List<SaltFrame.TrailPiece> {
        view.trails.removeIf { it.at <= time - TRAIL_MS }
        return trails.filter { it !in view.trails && isInSight(view, it.tile, it.to) }.onEach(view.trails::add)
    }

    /** Something that lies from [tile] to [end]. */
    private fun isInSight(view: View, tile: Int, end: Int): Boolean {
        val viewer = view.actor
        if (viewer == null || viewer.isOut) return true
        return viewer.distanceTo(tile) <= sightOf(viewer) && (SaltSight.canSee(viewer.spot, tile) || SaltSight.canSee(viewer.spot, end))
    }

    // ── Frames ──

    private fun actorOf(userId: ObjectId): SaltActor? = actors.find { it.userId == userId }

    private fun outIds(): Set<Int> = actors.filter { it.isOut }.map { it.id }.toSet()

    private fun send(view: View, frame: Any) {
        val actor = view.actor
        if (actor != null) context.send(actor.userId, frame) else context.broadcastTo(frame) { actorOf(it) == null }
    }

    private fun broadcastProgress() = context.broadcast(SaltFrame.Progress(realTasks.count { it.isDone }, realTasks.size))

    private fun saltAtOf(view: View): Long? = view.actor?.takeIf { it.isImpostor && !it.isOut }?.saltAt

    private fun ventAtOf(view: View): Long? = view.actor?.takeIf { setup.hasVents && it.isImpostor && !it.isOut }?.ventAt

    private fun sabotageAtOf(view: View): Long? = sabotageAt.takeIf { view.actor.let { it != null && it.isImpostor && !it.isOut } }

    private fun sabotageFor(view: View): SaltFrame.Sabotage? = sabotage?.copy(nextAt = sabotageAtOf(view))

    private fun partnersOf(view: View): List<Int> {
        val viewer = view.actor?.takeIf { it.isImpostor } ?: return emptyList()
        return actors.filter { it.isImpostor && it !== viewer }.map { it.id }
    }

    private fun playersFor(view: View) = actors.map { actor ->
        val spot = actor.spot.rounded().takeIf { actor.id in view.seenIds }
        SaltFrame.Player(actor.id, actor.hex, spot?.x, spot?.y)
    }

    private fun tasksOf(view: View) = view.actor?.tasks.orEmpty().map { SaltFrame.Task(it.station, it.isDone) }

    private fun startFor(view: View) = SaltFrame.Start(
        startsAt = startsAt,
        columns = SaltMap.COLUMNS,
        map = if (setup.hasVents) SaltMap.LAYOUT else SaltMap.LAYOUT_WITHOUT_VENTS,
        players = playersFor(view),
        isImpostor = view.actor?.isImpostor == true,
        partnerIds = partnersOf(view),
        tasks = tasksOf(view),
        done = realTasks.count { it.isDone },
        total = realTasks.size,
        saltAt = saltAtOf(view),
        ventAt = ventAtOf(view),
        sabotageAt = sabotageAtOf(view),
        bellLeft = view.actor?.bellLeft ?: 0,
        meetingSeconds = setup.meetingSeconds,
    )

    private fun snapshotFor(view: View): SaltFrame.Snapshot {
        val visible = visibleTo(view)
        view.seenIds = visible.map { it.id }.toSet()
        findPuddles(view)
        findTrails(view)
        val start = startFor(view)
        return SaltFrame.Snapshot(
            phase = phase,
            startsAt = start.startsAt,
            columns = start.columns,
            map = start.map,
            players = start.players,
            isImpostor = start.isImpostor,
            partnerIds = start.partnerIds,
            tasks = start.tasks,
            done = start.done,
            total = start.total,
            saltAt = start.saltAt,
            ventAt = start.ventAt,
            sabotageAt = start.sabotageAt,
            bellLeft = start.bellLeft,
            meetingSeconds = start.meetingSeconds,
            busy = visible.mapNotNull { actor -> actor.work?.let { SaltFrame.Busy(actor.id, it.station) } },
            aliveIds = actors.map { it.id } - (if (knowsLosses(view)) outIds() else knownOutIds),
            puddles = view.puddles.toList(),
            trails = view.trails.toSet(),
            meeting = meeting?.frame,
            said = meeting?.said.orEmpty(),
            votedIds = meeting?.votedIds.orEmpty(),
            voteEnd = voteEnd,
            sabotage = sabotageFor(view),
            vent = view.actor?.hiding?.let { SaltFrame.Hiding(it.tile, it.until) },
        )
    }

    companion object {
        /** From start and back until everybody can walk. */
        const val LEAD_MS = 4_000L

        /** No clock ends this game, and an idle one would keep its place on the server for ever. */
        const val IDLE_MS = 10 * 60_000L
        const val FIRST_SALT_MS = 20_000L
        const val SALT_PAUSE_MS = 25_000L
        const val SABOTAGE_MS = 12_000L
        const val SABOTAGE_PAUSE_MS = 40_000L
        const val HIDING_MS = 4_000L
        const val VENT_PAUSE_MS = 15_000L
        const val BELL_BLOCKED_MS = 15_000L
        const val TASK_MS = 4_000L
        const val RESULT_MS = 5_000L
        const val TRAIL_MS = 15_000L
        const val PLAYERS_FOR_TWO = 7

        /** In tiles. */
        const val SIGHT = 6.0
        const val DARK_SIGHT = 2.5
        const val IMPOSTOR_SIGHT = 7.0
        const val SALT_TILES = 1.5
        const val REPORT_TILES = 2.0

        /** What the app sends takes a moment. */
        const val LAG_TILES = 0.3
        const val LAG_MS = 300L

        const val MAX_TEXT = 120

        /** Longer ones are not even cleaned up. */
        private const val MAX_SENT_TEXT = 1_000

        const val TOO_FAR = "TOO_FAR"
        const val NOT_READY = "NOT_READY"
        const val BAD_TASK = "BAD_TASK"
        const val BAD_TEXT = "BAD_TEXT"
        const val BAD_VOTE = "BAD_VOTE"
        const val BAD_VENT = "BAD_VENT"
    }
}
