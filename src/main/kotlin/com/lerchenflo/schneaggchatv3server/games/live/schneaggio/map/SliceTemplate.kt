package com.lerchenflo.schneaggchatv3server.games.live.schneaggio.map

import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.IoTuning
import kotlin.math.PI
import kotlin.math.sqrt
import kotlin.random.Random

/** What one slice looks like. Every slice reads the same template at its own rotation, so all are equal. */
class SliceTemplate(random: Random, private val radius: Double, sliceCount: Int, sizeModifier: Double) {

    /** A region of the slice: from [inner] to [outer] in shares of the radius, from [from] to [to] in shares of the slice angle. */
    class Cell(val type: RegionType, val ring: Ring, val inner: Double, val outer: Double, val from: Double, val to: Double) {
        fun contains(ringShare: Double, angleShare: Double): Boolean =
            ringShare >= inner && ringShare < outer && angleShare >= from && angleShare < to
    }

    /** A round obstacle or house inside one cell. */
    private class Blob(val cell: Int, val type: TileType, val center: MapPoint, val radius: Double)

    private val halfAngle = PI / sliceCount
    private val blobScale = sqrt(sizeModifier)
    private val borderWaves = ValueNoise(random, scale = 7.0)
    private val groundCover = ValueNoise(random, scale = 4.0)

    /** The index is the region's number inside the slice. */
    val cells: List<Cell> = createCells(random)

    private val blobs: List<Blob> = createBlobs(random)

    /** Index in [cells], or [CENTER_CELL]. Borders are wavy but never leave the slice. */
    fun cellAt(position: SlicePosition): Int {
        val ringShare = position.distance / radius
        if (ringShare < IoTuning.CENTER_RING) return CENTER_CELL
        val local = local(position.distance, position.angle)
        val wave = borderWaves.at(local.x, local.y)
        val angleShare = (position.angle / halfAngle + 1) / 2
        return cells.indexOfFirst {
            it.contains(
                ringShare = (ringShare + wave * RING_WAVE).coerceIn(IoTuning.CENTER_RING, LAST_SHARE),
                angleShare = (angleShare + wave * ANGLE_WAVE).coerceIn(0.0, LAST_SHARE),
            )
        }
    }

    fun tileAt(position: SlicePosition, cell: Int): TileType {
        val local = local(position.distance, position.angle)
        val cover = groundCover.at(local.x, local.y)
        val blob = blobs.firstOrNull {
            it.cell == cell && local.distanceTo(it.center) < it.radius * (1 + BLOB_WAVE * cover)
        }
        return blob?.type ?: ground(cell, covered = cover > COVER_LIMIT)
    }

    private fun ground(cell: Int, covered: Boolean): TileType {
        if (cell == CENTER_CELL || !covered) return TileType.GRASS
        return when (cells[cell].type) {
            RegionType.FIELD -> TileType.FIELD
            RegionType.FOREST -> TileType.FOREST
            RegionType.HILL, RegionType.MOUNTAIN -> TileType.HILL
            RegionType.HOME, RegionType.VILLAGE, RegionType.CENTER -> TileType.GRASS
        }
    }

    /** The village sits in the middle of the slice and away from the center: high-value regions never touch. */
    private fun createCells(random: Random): List<Cell> {
        val around = listOf(RegionType.FOREST, RegionType.HILL, RegionType.MOUNTAIN, RegionType.FIELD).shuffled(random)
        val center = IoTuning.CENTER_RING
        val outer = IoTuning.OUTER_RING
        return listOf(
            Cell(RegionType.HOME, Ring.OUTER, outer, 1.0, 0.0, HOME_SHARE),
            Cell(RegionType.FIELD, Ring.OUTER, outer, 1.0, HOME_SHARE, 1.0),
            Cell(around[0], Ring.MIDDLE, VILLAGE_RING, outer, 0.0, 0.33),
            Cell(RegionType.VILLAGE, Ring.MIDDLE, VILLAGE_RING, outer, 0.33, 0.67),
            Cell(around[1], Ring.MIDDLE, VILLAGE_RING, outer, 0.67, 1.0),
            Cell(around[2], Ring.MIDDLE, center, VILLAGE_RING, 0.0, 0.5),
            Cell(around[3], Ring.MIDDLE, center, VILLAGE_RING, 0.5, 1.0),
        )
    }

    private fun createBlobs(random: Random): List<Blob> =
        cells.indices.flatMap { blobsOf(it, random) } + centerPonds(random)

    private fun blobsOf(cell: Int, random: Random): List<Blob> = when (cells[cell].type) {
        RegionType.MOUNTAIN -> List(3) { blobIn(cell, TileType.MOUNTAIN, random.nextDouble(2.4, 3.8), random) }
        RegionType.HILL -> listOf(blobIn(cell, TileType.MOUNTAIN, random.nextDouble(1.6, 2.4), random))
        RegionType.VILLAGE -> List(7) { blobIn(cell, TileType.HOUSE, random.nextDouble(0.8, 1.0), random) }
        RegionType.FIELD if cells[cell].ring == Ring.MIDDLE ->
            listOf(blobIn(cell, TileType.WATER, random.nextDouble(2.2, 3.5), random))
        else -> emptyList()
    }

    private fun blobIn(index: Int, type: TileType, blobRadius: Double, random: Random): Blob {
        val cell = cells[index]
        val ringShare = cell.inner + (cell.outer - cell.inner) * random.nextDouble(0.2, 0.8)
        val angleShare = cell.from + (cell.to - cell.from) * random.nextDouble(0.15, 0.85)
        return Blob(index, type, local(ringShare * radius, (angleShare * 2 - 1) * halfAngle), blobRadius * blobScale)
    }

    /** Two of three maps have ponds around the landmark, one per slice. */
    private fun centerPonds(random: Random): List<Blob> {
        if (random.nextInt(3) == 0) return emptyList()
        val center = local(CENTER_POND_RING * radius, random.nextDouble(-0.5, 0.5) * halfAngle)
        return listOf(Blob(CENTER_CELL, TileType.WATER, center, random.nextDouble(1.35, 2.15) * blobScale))
    }

    private fun local(distance: Double, angle: Double) = MapPoint(0.0, 0.0).moved(angle, distance)

    companion object {
        const val CENTER_CELL = -1
        private const val HOME_SHARE = 0.7
        private const val VILLAGE_RING = 0.54
        private const val CENTER_POND_RING = 0.21
        private const val RING_WAVE = 0.02
        private const val ANGLE_WAVE = 0.04
        private const val BLOB_WAVE = 0.15
        private const val LAST_SHARE = 0.9999
        /** Ground noise above this is covered with the region's own tiles, the rest stays grass. */
        private const val COVER_LIMIT = -0.35
    }
}
