package com.lerchenflo.schneaggchatv3server.games.live.schneaggio.map

import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.IoTuning
import kotlin.io.encoding.Base64

enum class TileType(val code: Char, val blocks: Boolean = false) {
    VOID('.', blocks = true),
    GRASS('g'),
    MOUNTAIN('m', blocks = true),
    WATER('w', blocks = true),
    FOREST('f'),
    HILL('h'),
    FIELD('e'),
    HOUSE('H'),
    LANDMARK('L'),
}

enum class RegionType { HOME, FIELD, FOREST, VILLAGE, HILL, MOUNTAIN, CENTER }

enum class Ring { OUTER, MIDDLE, CENTER }

/** [slice] is null for the shared center. [claimableTiles] counts the tiles that don't block. */
data class IoRegion(val id: Int, val type: RegionType, val ring: Ring, val slice: Int?, val claimableTiles: Int) {

    /** What this region pays its owner at every income. */
    val points: Int = when {
        ring == Ring.CENTER -> IoTuning.CENTER_POINTS
        type == RegionType.VILLAGE -> IoTuning.MIDDLE_POINTS + IoTuning.VILLAGE_BONUS
        ring == Ring.MIDDLE -> IoTuning.MIDDLE_POINTS
        else -> IoTuning.OUTER_POINTS
    }
}

/** The ground of one round; it never changes while playing. The outermost tiles are always VOID. */
class IoMap(
    val geometry: SliceGeometry,
    val sizeModifier: Double,
    val regions: List<IoRegion>,
    private val tiles: List<TileType>,
    private val regionIds: IntArray,
) {
    val size: Int = geometry.size
    val tileCount: Int = geometry.tileCount
    val radius: Double = geometry.radius

    private val blocking = BooleanArray(tileCount) { tiles[it].blocks }
    private val centerDistances = DoubleArray(tileCount) { geometry.middle.distanceTo(geometry.tileMiddle(it)) }

    fun tile(index: Int): TileType = tiles[index]

    fun isBlocking(index: Int): Boolean = blocking[index]

    /** Region id of a tile, [NO_REGION] for VOID. */
    fun regionOf(index: Int): Int = regionIds[index]

    /** Distance of a tile's middle from the middle of the map. */
    fun centerDistance(index: Int): Double = centerDistances[index]

    fun spawnPoint(slice: Int): MapPoint = geometry.onCenterLine(slice, IoTuning.SPAWN_RING * radius)

    /** One character per tile, see [TileType.code]. */
    fun encodeTiles(): String = String(CharArray(tileCount) { tiles[it].code })

    /** Base64 of one byte per tile, [NO_REGION] = none. */
    fun encodeRegionIds(): String = Base64.encode(ByteArray(tileCount) { regionIds[it].toByte() })

    companion object {
        const val NO_REGION = 255
    }
}
