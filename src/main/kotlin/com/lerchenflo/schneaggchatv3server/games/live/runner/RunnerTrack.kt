package com.lerchenflo.schneaggchatv3server.games.live.runner

import com.lerchenflo.schneaggchatv3server.games.live.engine.chance
import kotlin.math.abs
import kotlin.math.round
import kotlin.random.Random

/** What is new on the track between [from] and [to]. */
class TrackPiece(val from: Double, val to: Double, val sections: List<RunnerSection>, val objects: List<RunnerObject>)

/**
 * Builds the track in rows across all lanes. There is always a way through: every row leaves a lane open (free,
 * or to jump or duck) that is near enough to be reached from every other one since the row before.
 */
class RunnerTrack(speed: RunnerSpeed, private val hasItems: Boolean, private val random: Random) {

    private enum class Cell(val weight: Int, val isOpen: Boolean) {
        FREE(28, true), BLOCK(34, false), LOW(14, true), HIGH(12, true), RAMP(8, true), PLATFORM(4, false)
    }

    private val pace = RunnerPace(speed)
    private val all = ArrayDeque<RunnerObject>()
    private var piece = mutableListOf<RunnerObject>()
    private var pieceSections = mutableListOf<RunnerSection>()
    private var lastId = 0

    /** Everything up to here is built. */
    var until = 0.0
        private set
    private var sectionUntil = 0.0
    private var scene: RunnerScene? = null

    /** Up to there is a platform in the lane. */
    private val wallUntil = DoubleArray(LANES)

    /** Up to there something comes towards the runners in this lane. */
    private val trafficUntil = DoubleArray(LANES)
    private var rowEnd = COIN_START
    private var nextRow = START_FREE
    private var nextItemAt = pace.distanceAt(ITEM_PAUSE_MS)

    val objects: List<RunnerObject> get() = all
    val sections = ArrayDeque<RunnerSection>()

    fun find(id: Int): RunnerObject? = all.find { it.id == id }

    fun build(): TrackPiece {
        val from = until
        val to = from + PIECE_LENGTH
        while (sectionUntil < to) addSection()
        while (nextRow < to) addRow()
        until = to
        return TrackPiece(from, to, pieceSections, piece).also {
            piece = mutableListOf()
            pieceSections = mutableListOf()
        }
    }

    /** A puddle somebody threw. */
    fun addSlime(lane: Int, at: Double, by: String): RunnerObject = newObject(ObjectKind.SLIME, lane, at, length = SLIME_LENGTH, by = by).also { all += it }

    fun forgetBefore(distance: Double) {
        all.removeAll { it.at + (it.length ?: 0.0) < distance }
        while (sections.size > 1 && sections[1].from <= distance) sections.removeFirst()
    }

    private fun addSection() {
        val next = RunnerScene.entries.filter { it != scene }.random(random)
        scene = next
        RunnerSection(sectionUntil, next).let {
            sections += it
            pieceSections += it
        }
        sectionUntil += random.nextInt(250, 451)
    }

    // ── Rows ──

    private fun addRow() {
        val at = nextRow
        val speed = pace.speedAt(at)
        val pause = (at - rowEnd) / speed
        val cells = cellsAt(at, maxChanges = ((pause - PASS_SECONDS) / CHANGE_SECONDS).toInt().coerceAtMost(MOST_CHANGES))
        addCoinsBefore(at, cells)
        addItemBefore(at)
        rowEnd = at
        cells.forEach { (lane, cell) -> place(cell, lane, at, speed) }
        nextRow = rowEnd + speed * pauseAt(at)
    }

    /** Seconds up to the next row: shorter and shorter. */
    private fun pauseAt(distance: Double): Double {
        val share = (pace.secondsAt(distance) / HARDEST_AFTER_SECONDS).coerceAtMost(1.0)
        return FIRST_PAUSE + (LAST_PAUSE - FIRST_PAUSE) * share + random.nextDouble() * MORE_PAUSE
    }

    /** By lane, without those that have a platform here or had one a moment ago: who comes down needs time. */
    private fun cellsAt(at: Double, maxChanges: Int): Map<Int, Cell> {
        val landing = pace.speedAt(at) * LANDING_SECONDS
        val open = (0 until LANES).filter { at >= wallUntil[it] + landing }
        val cells = HashMap<Int, Cell>()
        val left = open.toMutableList()
        while (left.isNotEmpty()) {
            val lanes = left.takeWhile { it - left.first() == left.indexOf(it) }
            left.removeAll(lanes)
            cells += lanes.zip(cellsNextToEachOther(lanes, at, maxChanges))
        }
        return cells
    }

    private fun cellsNextToEachOther(lanes: List<Int>, at: Double, maxChanges: Int): List<Cell> {
        repeat(TRIES) {
            val cells = lanes.map { lane -> if (at < trafficUntil[lane]) Cell.FREE else randomCell() }
            val isPossible = cells.indices.all { from -> cells.indices.any { cells[it].isOpen && abs(it - from) <= maxChanges } }
            if (isPossible) return cells
        }
        return lanes.map { Cell.FREE }
    }

    private fun randomCell(): Cell {
        var left = random.nextInt(Cell.entries.sumOf { it.weight })
        return Cell.entries.first { cell -> (left < cell.weight).also { left -= cell.weight } }
    }

    private fun place(cell: Cell, lane: Int, at: Double, speed: Double) {
        when (cell) {
            Cell.FREE -> Unit
            Cell.LOW -> add(ObjectKind.LOW, lane, at, length = BAR_LENGTH)
            Cell.HIGH -> add(ObjectKind.HIGH, lane, at, length = BAR_LENGTH)
            Cell.BLOCK -> addBlock(lane, at)
            Cell.RAMP -> {
                add(ObjectKind.RAMP, lane, at, length = RAMP_LENGTH)
                addPlatform(lane, at + RAMP_LENGTH, speed)
            }
            Cell.PLATFORM -> addPlatform(lane, at, speed)
        }
    }

    private fun addBlock(lane: Int, at: Double) {
        val length = random.nextInt(2, 7) / 2.0
        val comes = pace.secondsAt(at) > TRAFFIC_AFTER_SECONDS && random.chance(TRAFFIC_CHANCE)
        add(ObjectKind.BLOCK, lane, at, length, speed = if (comes) random.nextInt(3, 7).toDouble() else null)
        rowEnd = maxOf(rowEnd, at + length)
        if (comes) trafficUntil[lane] = at + TRAFFIC_ROOM
    }

    private fun addPlatform(lane: Int, at: Double, speed: Double) {
        val length = (speed * (1.5 + 1.5 * random.nextDouble())).toInt().toDouble()
        add(ObjectKind.PLATFORM, lane, at, length, height = PLATFORM_HEIGHT)
        wallUntil[lane] = at + length
        coinLine(lane, from = at + 2, to = at + length - 2, height = PLATFORM_HEIGHT + COIN_HEIGHT)
    }

    // ── Coins and items ──

    /** They show a way: into a lane that is open in this row, over a bar in a bow. */
    private fun addCoinsBefore(at: Double, cells: Map<Int, Cell>) {
        val lane = cells.filterValues { it == Cell.FREE || it == Cell.LOW }.keys.filter { rowEnd >= wallUntil[it] }.randomOrNull(random) ?: return
        if (!random.chance(COIN_CHANCE)) return
        val isBow = cells[lane] == Cell.LOW
        val jump = pace.speedAt(at) * JUMP_MS / 1000
        val middle = at + BAR_LENGTH / 2
        coinLine(lane, from = rowEnd + 1, to = if (isBow) middle - jump / 2 else at - 1, COIN_HEIGHT)
        if (!isBow) return
        for (share in listOf(0.2, 0.35, 0.5, 0.65, 0.8)) {
            add(ObjectKind.COIN, lane, middle + jump * (share - 0.5), height = COIN_HEIGHT + 4 * JUMP_HEIGHT * share * (1 - share))
        }
    }

    private fun coinLine(lane: Int, from: Double, to: Double, height: Double) {
        val count = ((to - from) / COIN_PAUSE).toInt().coerceAtMost(MAX_COIN_LINE)
        repeat(count) { add(ObjectKind.COIN, lane, from + it * COIN_PAUSE, height = height) }
    }

    private fun addItemBefore(at: Double) {
        if (!hasItems || at < nextItemAt) return
        val lane = (0 until LANES).filter { rowEnd >= wallUntil[it] }.randomOrNull(random) ?: return
        add(ObjectKind.ITEM, lane, (rowEnd + at) / 2, height = ITEM_HEIGHT, item = RunnerItem.entries.random(random))
        nextItemAt = pace.distanceAt((pace.secondsAt(at) * 1000).toLong() + ITEM_PAUSE_MS / 2 + random.nextLong(ITEM_PAUSE_MS))
    }

    private fun add(kind: ObjectKind, lane: Int, at: Double, length: Double? = null, height: Double? = null, speed: Double? = null, item: RunnerItem? = null) {
        val thing = newObject(kind, lane, at, length, height, speed, item)
        all += thing
        piece += thing
    }

    private fun newObject(kind: ObjectKind, lane: Int, at: Double, length: Double? = null, height: Double? = null, speed: Double? = null, item: RunnerItem? = null, by: String? = null) =
        RunnerObject(++lastId, kind, lane, cm(at), length, height?.let(::cm), speed, item, by, look = random.nextInt(LOOKS))

    private fun cm(meters: Double): Double = round(meters * 100) / 100

    companion object {
        const val PIECE_LENGTH = 80.0
        const val START_FREE = 60.0
        private const val COIN_START = 25.0

        /** From each lane there is a way with one lane change in this time. */
        const val CHANGE_SECONDS = 0.6

        /** An open lane farther away is overlooked too easily. */
        private const val MOST_CHANGES = 2

        /** For the jump or duck itself. */
        private const val PASS_SECONDS = 0.35
        private const val FIRST_PAUSE = 1.65
        private const val LAST_PAUSE = 1.0
        private const val MORE_PAUSE = 0.6
        private const val HARDEST_AFTER_SECONDS = 150.0
        private const val LANDING_SECONDS = 1.3
        private const val TRIES = 12

        private const val BAR_LENGTH = 1.0
        private const val RAMP_LENGTH = 8.0
        private const val SLIME_LENGTH = 1.5

        private const val TRAFFIC_AFTER_SECONDS = 25.0
        private const val TRAFFIC_CHANCE = 0.2
        private const val TRAFFIC_ROOM = 35.0

        private const val COIN_CHANCE = 0.7
        private const val COIN_PAUSE = 2.0
        private const val COIN_HEIGHT = 0.5
        private const val MAX_COIN_LINE = 10
        private const val ITEM_HEIGHT = 0.8
        private const val ITEM_PAUSE_MS = 8_000L
        private const val LOOKS = 8
    }
}
