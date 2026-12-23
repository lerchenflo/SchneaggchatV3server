package com.lerchenflo.schneaggchatv3server.games.live.blockfall

/** One to one the app's pieces (games/domain/tetris/Tetromino.kt): (row, column) offsets from the pivot, one list per rotation. */
enum class Piece(private vararg val rotations: List<Pair<Int, Int>>) {
    I(
        listOf(0 to -1, 0 to 0, 0 to 1, 0 to 2),
        listOf(-1 to 1, 0 to 1, 1 to 1, 2 to 1),
    ),
    J(
        listOf(-1 to -1, 0 to -1, 0 to 0, 0 to 1),
        listOf(-1 to 1, -1 to 0, 0 to 0, 1 to 0),
        listOf(0 to -1, 0 to 0, 0 to 1, 1 to 1),
        listOf(1 to -1, 1 to 0, 0 to 0, -1 to 0),
    ),
    L(
        listOf(0 to -1, 0 to 0, 0 to 1, -1 to 1),
        listOf(-1 to 0, 0 to 0, 1 to 0, 1 to 1),
        listOf(1 to -1, 0 to -1, 0 to 0, 0 to 1),
        listOf(-1 to -1, -1 to 0, 0 to 0, 1 to 0),
    ),
    O(listOf(0 to 0, 0 to 1, 1 to 0, 1 to 1)),
    S(
        listOf(0 to -1, 0 to 0, -1 to 0, -1 to 1),
        listOf(-1 to 0, 0 to 0, 0 to 1, 1 to 1),
    ),
    T(
        listOf(0 to -1, 0 to 0, 0 to 1, -1 to 0),
        listOf(-1 to 0, 0 to 0, 1 to 0, 0 to 1),
        listOf(0 to -1, 0 to 0, 0 to 1, 1 to 0),
        listOf(-1 to 0, 0 to 0, 1 to 0, 0 to -1),
    ),
    Z(
        listOf(-1 to -1, -1 to 0, 0 to 0, 0 to 1),
        listOf(1 to 0, 0 to 0, 0 to 1, -1 to 1),
    ),
    ;

    val rotationCount: Int get() = rotations.size

    fun shape(rotation: Int): List<Pair<Int, Int>> = rotations[rotation % rotations.size]
}

/** A piece with its pivot at a place of the board. */
data class Placement(val piece: Piece, val rotation: Int, val row: Int, val col: Int) {
    val cells: List<Pair<Int, Int>> get() = piece.shape(rotation).map { (rowOffset, colOffset) -> row + rowOffset to col + colOffset }

    companion object {
        /** Where the app lets a new piece appear. */
        fun spawn(piece: Piece) = Placement(piece, rotation = 0, row = SPAWN_ROW, col = 4)

        const val SPAWN_ROW = 1
        const val ROTATIONS = 4
    }
}

/** The field of one player, row 0 at the top. */
class BlockfallBoard private constructor(private val rows: MutableList<CharArray>) {
    constructor() : this(MutableList(ROWS) { CharArray(COLUMNS) { EMPTY } })

    fun copy() = BlockfallBoard(rows.mapTo(mutableListOf()) { it.copyOf() })

    /** Of every column, up to its highest square. */
    fun heights(): List<Int> = (0 until COLUMNS).map { col -> ROWS - (rows.indexOfFirst { it[col] != EMPTY }.takeIf { it >= 0 } ?: ROWS) }

    /** Empty squares with something above them. */
    fun holes(): Int = heights().withIndex().sumOf { (col, height) -> (ROWS - height until ROWS).count { rows[it][col] == EMPTY } }

    fun fits(placement: Placement): Boolean =
        placement.cells.all { (row, col) -> row in 0 until ROWS && col in 0 until COLUMNS && rows[row][col] == EMPTY }

    /** Whether the piece fits there and can't fall any further. */
    fun rests(placement: Placement): Boolean = fits(placement) && !fits(placement.copy(row = placement.row + 1))

    /** Straight down from where the piece is. */
    fun dropped(placement: Placement): Placement {
        var current = placement
        while (!rests(current)) current = current.copy(row = current.row + 1)
        return current
    }

    /** Puts the piece there and removes the full rows; how many there were. */
    fun lock(placement: Placement): Int {
        placement.cells.forEach { (row, col) -> rows[row][col] = placement.piece.name.single() }
        rows.removeAll { row -> EMPTY !in row }
        val cleared = ROWS - rows.size
        repeat(cleared) { rows.add(0, emptyRow()) }
        return cleared
    }

    /** Pushes [count] rows with one [hole] in from below. False when something was pushed out at the top. */
    fun rise(count: Int, hole: Int): Boolean {
        val pushedOut = List(count) { rows.removeFirst() }
        repeat(count) { rows += CharArray(COLUMNS) { col -> if (col == hole) EMPTY else GARBAGE } }
        return pushedOut.all { row -> row.all { it == EMPTY } }
    }

    /** Row by row as one text, without the empty rows at the top. */
    fun encoded(): String = rows.dropWhile { row -> row.all { it == EMPTY } }.joinToString("") { it.concatToString() }

    private fun emptyRow() = CharArray(COLUMNS) { EMPTY }

    companion object {
        const val ROWS = 20
        const val COLUMNS = 10
        private const val EMPTY = '.'
        private const val GARBAGE = 'X'
    }
}
