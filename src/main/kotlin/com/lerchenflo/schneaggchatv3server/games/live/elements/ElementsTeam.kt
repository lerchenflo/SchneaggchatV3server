package com.lerchenflo.schneaggchatv3server.games.live.elements

import com.lerchenflo.schneaggchatv3server.games.live.protocol.FrameFields

/** What a finished or skipped level brought. */
class ElementsLevelScore(val number: Int, val stars: Int, val millis: Long, val deaths: Int, val isSkipped: Boolean)

/**
 * One team in its own world, on its way through the levels of [journey]. The phones decide where their own figure and the box it pushes
 * are and when it dies; machines, gems, doors, new starts and the clock are decided here.
 */
class ElementsTeam(
    val index: Int,
    val seats: List<ElementsSeat>,
    private val journey: List<ElementsLevelFile>,
    val isRespawning: Boolean,
    private val outlet: Outlet,
    private val now: () -> Long,
) {
    /** What a team tells the match. */
    interface Outlet {
        /** To the team and whoever watches it. */
        fun tell(team: ElementsTeam, frame: ElementsFrame)

        fun tellEverybody(frame: ElementsFrame)

        fun refuse(seat: ElementsSeat, message: String)

        fun levelFrame(team: ElementsTeam): ElementsFrame.Level

        fun onLevelEnd(team: ElementsTeam)

        fun maySkip(team: ElementsTeam): Boolean
    }

    private class Box(val trace: ElementsTrace) {
        var pushedBy: ElementsSeat? = null
    }

    var epoch = 0
        private set

    /** Counts from 1. */
    var number = 0
        private set
    var startsAt = 0L
        private set
    var penaltyMillis = 0L
        private set
    val scores = mutableListOf<ElementsLevelScore>()

    /** Gave up or took too long. */
    var isOut = false
        private set

    val file: ElementsLevelFile get() = journey[number - 1]
    val levelCount: Int get() = journey.size
    val isThrough: Boolean get() = scores.size == journey.size
    val stars: Int get() = scores.sumOf { it.stars }

    private val level: ElementsLevel get() = file.level
    private var board = ElementsSwitchboard(journey.first().level)
    private var boxes: Map<String, Box> = emptyMap()
    private val takenGems = sortedMapOf<Int, String>()
    private var deaths = 0

    /** The first start of the level, a new one doesn't give more time. */
    private var levelSince = 0L
    private var restartAt: Long? = null
    private var levelEnd: ElementsFrame.LevelEnd? = null

    private var toldActiveIds: Set<String> = emptySet()
    private var toldStones: List<String> = emptyList()

    private val stones: List<String> get() = seats.filter { it.isStone(now()) }.map { it.hex }

    /** Nobody dies, takes or opens anything before the start, after the end or once the level is lost. */
    private val isPlaying: Boolean get() = now() >= startsAt && restartAt == null && levelEnd == null

    // ── Levels ──

    fun nextLevel() {
        number++
        deaths = 0
        levelEnd = null
        seats.forEach { it.givesUp = false }
        begin(now() + LEVEL_LEAD_MS)
        levelSince = startsAt
        outlet.tell(this, outlet.levelFrame(this))
        tellSwitches()
    }

    private fun startAgain() {
        begin(now() + RESTART_LEAD_MS)
        outlet.tell(this, ElementsFrame.Restart(epoch, startsAt, deaths))
        tellSwitches()
    }

    private fun begin(at: Long) {
        epoch++
        startsAt = at
        restartAt = null
        penaltyMillis = 0
        board = ElementsSwitchboard(level)
        boxes = level.boxes.associate { it.id to Box(ElementsTrace(it.x, it.y, at)) }
        takenGems.clear()
        toldActiveIds = emptySet()
        seats.forEach { seat ->
            seat.toStart(level, at)
            seat.diedAt = 0
            seat.wantsAgain = false
        }
    }

    private fun endLevel(isSkipped: Boolean) {
        val millis = now() - startsAt + penaltyMillis
        val stars = if (isSkipped) 0 else 1 + (if (hasAllGems()) 1 else 0) + (if (millis <= file.targetSeconds * 1000L) 1 else 0)
        scores += ElementsLevelScore(number, stars, millis, deaths, isSkipped)
        val end = ElementsFrame.LevelEnd(epoch, stars, millis, takenGems.size, nextAt = if (isThrough) null else now() + LEVEL_PAUSE_MS)
        levelEnd = end
        outlet.tell(this, end)
        outlet.onLevelEnd(this)
    }

    /** Nobody can take the gems of a stone. */
    private fun hasAllGems(): Boolean {
        val there = seats.filterNot { it.isStone(now()) }.map { it.element }
        return level.gems.withIndex().all { (id, gem) -> id in takenGems || gem.element != null && gem.element !in there }
    }

    // ── Time ──

    fun tick() {
        val time = now()
        tellStones()
        val end = levelEnd
        val restart = restartAt
        when {
            isOut || isThrough -> Unit
            end != null -> if (time >= (end.nextAt ?: time)) nextLevel()
            restart != null -> if (time >= restart) startAgain()
            time - levelSince >= LONGEST_LEVEL_MS -> isOut = true
            time >= startsAt -> {
                work()
                followWishes()
                if (!isOut && isPlaying && isEverybodyInDoor()) endLevel(isSkipped = false)
            }
        }
        tellPlaces()
    }

    private fun isEverybodyInDoor(): Boolean = seats.filterNot { it.isStone(now()) }.let { there -> there.isNotEmpty() && there.all { it.isInDoor } }

    private fun followWishes() {
        val awaited = seats.filter { it.isAwaited(now()) }
        if (awaited.isEmpty()) return
        if (awaited.all { it.wantsAgain }) return startAgain()
        if (!awaited.all { it.givesUp }) return
        val isIncomplete = awaited.size < seats.size
        when {
            !isIncomplete -> isOut = true
            outlet.maySkip(this) -> endLevel(isSkipped = true)
        }
    }

    // ── Machines ──

    private fun work() {
        val time = now()
        val started = board.update(time.toDouble()) { button ->
            seats.any { button.isUnder(it.trace.x, it.trace.y, FIGURE_WIDTH) } || boxes.values.any { button.isUnder(it.trace.x, it.trace.y, BOX_SIZE) }
        }
        started.forEach { outlet.tell(this, machineFrame(it)) }
        tellSwitches()
    }

    private fun machineFrame(mover: Int): ElementsFrame.Machine {
        val run = board.runOf(mover)
        return ElementsFrame.Machine(epoch, level.movers[mover].id, run.from, run.to, run.startedAt.toLong())
    }

    private fun tellSwitches() {
        if (board.activeSwitchIds == toldActiveIds) return
        toldActiveIds = board.activeSwitchIds
        outlet.tell(this, ElementsFrame.Switches(epoch, toldActiveIds))
    }

    private fun tellStones() {
        val current = stones
        if (current == toldStones) return
        toldStones = current
        outlet.tell(this, ElementsFrame.Stones(epoch, current))
    }

    private fun tellPlaces() {
        val moved = seats.filter { it.hasMoved }
        if (moved.isEmpty()) return
        moved.forEach { it.hasMoved = false }
        outlet.tellEverybody(ElementsFrame.Moved(epoch, index, number, moved.mapNotNull { it.place }))
    }

    // ── Input ──

    /** Frames of an older start come too late, that is no mistake. */
    fun onInput(seat: ElementsSeat, type: String, fields: FrameFields) {
        val isCurrent = fields.int("epoch") == epoch
        when (type) {
            "moves" -> readPlace(seat, fields)?.takeIf { isCurrent }?.let { move(seat, it) }
            "gem" -> fields.int("id").let { if (isCurrent && isPlaying) takeGem(seat, it) }
            "lever" -> turnLever(seat, fields.string("id"), fields.boolean("isOn"), isCurrent)
            "died" -> {
                fields.enum<ElementsPool>("cause")
                val at = fields.double("at").toLong()
                if (isCurrent && isPlaying) die(seat, at)
            }
            "door" -> fields.boolean("isInside").let { if (isCurrent && isPlaying) stepIntoDoor(seat, it) }
            "again" -> fields.boolean("isWanted").let { if (isCurrent) wish(isNew = seat.wantsAgain != it) { seat.wantsAgain = it } }
            "giveUp" -> fields.boolean("isWanted").let { if (isCurrent) wish(isNew = seat.givesUp != it) { seat.givesUp = it } }
            else -> fields.bad("Unknown game frame")
        }
    }

    private fun wish(isNew: Boolean, change: () -> Unit) {
        if (!isNew || levelEnd != null) return
        change()
        outlet.tell(this, ElementsFrame.Wishes(epoch, wantAgain(), wantToGiveUp()))
    }

    private fun wantAgain() = seats.filter { it.wantsAgain }.map { it.hex }

    private fun wantToGiveUp() = seats.filter { it.givesUp }.map { it.hex }

    private fun readPlace(seat: ElementsSeat, fields: FrameFields) = ElementsFrame.Place(
        userId = seat.hex,
        at = fields.double("at").toLong(),
        x = fields.double("x"),
        y = fields.double("y"),
        vx = fields.double("vx").coerceIn(-FASTEST_SHOWN, FASTEST_SHOWN),
        vy = fields.double("vy").coerceIn(-FASTEST_SHOWN, FASTEST_SHOWN),
        isGrounded = fields.boolean("isGrounded"),
        onLift = if (fields.has("onLift")) fields.string("onLift") else null,
        box = if (fields.has("box")) FrameFields(fields.obj("box")).let { ElementsFrame.BoxPlace(it.string("id"), it.double("x"), it.double("y")) } else null,
    )

    private fun move(seat: ElementsSeat, place: ElementsFrame.Place) {
        val isFromTheFuture = place.at > now() + CLOCK_DIFFERENCE_MS
        if (isFromTheFuture || !isInside(place.x, place.y) || !seat.trace.moveTo(place.x, place.y, place.at)) return
        seat.place = place.copy(onLift = place.onLift?.takeIf { id -> level.movers.any { it.id == id } }, box = place.box?.takeIf { push(seat, it, place.at) })
        seat.hasMoved = true
        if (seat.isInDoor && !isAtDoor(seat)) seat.isInDoor = false
        if (isPlaying) work()
    }

    private fun isInside(x: Double, y: Double): Boolean = x in 0.0..level.columns.toDouble() && y in 0.0..level.rowCount.toDouble()

    /** The box belongs to whoever pushed it last, and to them also while it falls away from them. */
    private fun push(seat: ElementsSeat, place: ElementsFrame.BoxPlace, at: Long): Boolean {
        val box = boxes[place.id] ?: return false
        val isTheirs = box.pushedBy === seat || box.trace.distanceTo(seat.trace.x, seat.trace.y) <= PUSH_REACH
        if (!isTheirs || !isInside(place.x, place.y) || !box.trace.moveTo(place.x, place.y, at)) return false
        box.pushedBy = seat
        return true
    }

    private fun takeGem(seat: ElementsSeat, id: Int) {
        val gem = level.gems.getOrNull(id) ?: return outlet.refuse(seat, "There is no such gem")
        val isTheirs = gem.element == null || gem.element == seat.element
        if (!isTheirs || !seat.trace.canBeNear(gem.x, gem.y, now())) return outlet.refuse(seat, "This gem is out of reach")
        if (takenGems.putIfAbsent(id, seat.hex) == null) outlet.tell(this, ElementsFrame.Taken(epoch, id, seat.hex))
    }

    private fun turnLever(seat: ElementsSeat, id: String, isOn: Boolean, isCurrent: Boolean) {
        if (!isCurrent || !isPlaying) return
        val lever = level.levers.find { it.id == id } ?: return outlet.refuse(seat, "There is no such lever")
        if (!seat.trace.canBeNear(lever.x, lever.y, now())) return outlet.refuse(seat, "This lever is out of reach")
        board.turn(id, isOn)
        work()
    }

    private fun doorOf(seat: ElementsSeat) = level.doors.first { it.element == seat.element }

    /** Nobody stays in the door and holds a button somewhere else. */
    private fun isAtDoor(seat: ElementsSeat): Boolean = doorOf(seat).let { seat.trace.distanceTo(it.x, it.y) <= DOOR_REACH }

    private fun stepIntoDoor(seat: ElementsSeat, isInside: Boolean) {
        val door = doorOf(seat)
        if (isInside && !seat.trace.canBeNear(door.x, door.y, now())) return outlet.refuse(seat, "The door is out of reach")
        seat.isInDoor = isInside
    }

    private fun die(seat: ElementsSeat, at: Long) {
        val time = now()
        if (time - seat.diedAt < RESPAWN_MS) return
        seat.diedAt = time
        deaths++
        val penalty = if (isRespawning) PENALTY_MS else 0
        val shownAt = if (at in seat.trace.at..time) at else time
        outlet.tell(this, ElementsFrame.Died(epoch, seat.hex, shownAt, seat.trace.x, seat.trace.y, penalty))
        if (isRespawning) {
            penaltyMillis += penalty
            // Until then the phone may still tell the place where the figure died
            seat.toStart(level, shownAt + RESPAWN_MS)
        } else {
            restartAt = time + LOOK_AT_DEATH_MS
        }
    }

    // ── Coming back ──

    fun snapshot() = ElementsFrame.Snapshot(
        level = outlet.levelFrame(this),
        machines = level.movers.indices.filter { board.runOf(it) != ElementsRun.AT_START }.map(::machineFrame),
        activeIds = board.activeSwitchIds,
        taken = takenGems.map { (id, userId) -> ElementsFrame.Taken(epoch, id, userId) },
        boxes = boxes.map { (id, box) -> ElementsFrame.BoxPlace(id, box.trace.x, box.trace.y) },
        figures = seats.mapNotNull { it.place?.copy(userId = it.hex) },
        deaths = deaths,
        stoneIds = stones,
        again = wantAgain(),
        giveUp = wantToGiveUp(),
        levelEnd = levelEnd,
    )

    private companion object {
        /** To read the level's name and find the own figure. */
        const val LEVEL_LEAD_MS = 3_000L
        const val RESTART_LEAD_MS = 1_000L

        /** Everybody sees who died and where before all are back at the start. */
        const val LOOK_AT_DEATH_MS = 500L
        const val LEVEL_PAUSE_MS = 5_000L
        const val LONGEST_LEVEL_MS = 10 * 60_000L

        const val PENALTY_MS = 5_000L

        /** The phone puts a dead figure back to the start after this time. */
        const val RESPAWN_MS = 1_000L

        const val CLOCK_DIFFERENCE_MS = 1_000L
        const val PUSH_REACH = 3.0
        const val DOOR_REACH = 3.0
        const val FASTEST_SHOWN = 30.0
    }
}
