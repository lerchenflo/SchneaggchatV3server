package com.lerchenflo.schneaggchatv3server.games.schneaggguess

import java.util.Base64
import kotlin.math.abs

/**
 * The part of the picture, from 0 to 1, that a detection of Mapillary covers. [geometry] is its `detections.geometry`: a vector tile
 * (https://github.com/mapbox/vector-tile-spec) in Base64 with polygons in it. 0 when it can't be read.
 * Keywords: detection, area, share, covered, picture, polygon, vector tile, size
 */
internal fun coveredShare(geometry: String): Double = try {
    ProtobufFields(Base64.getDecoder().decode(geometry)).messages(TILE_LAYER).sumOf(::coveredShareOfLayer)
} catch (_: IllegalArgumentException) {
    0.0
} catch (_: IndexOutOfBoundsException) {
    0.0
}

/**
 * The same for one layer of the tile, whose coordinates go from 0 to its extent.
 * Keywords: layer, extent, area, share, vector tile
 */
private fun coveredShareOfLayer(layer: ProtobufFields): Double {
    val extent = (layer.numbers(LAYER_EXTENT).lastOrNull() ?: DEFAULT_EXTENT).toDouble()
    if (extent <= 0) return 0.0
    val area = layer.messages(LAYER_FEATURE).sumOf { feature -> feature.messages(FEATURE_GEOMETRY).sumOf { polygonArea(it.packedNumbers()) } }
    return area / (extent * extent)
}

/**
 * The area inside of the rings that [commands] draw, in square units of the tile. Holes turn the other way around, so they are subtracted.
 * Keywords: polygon, area, ring, hole, commands, shoelace
 */
private fun polygonArea(commands: List<Long>): Double {
    var doubled = 0.0
    var x = 0L
    var y = 0L
    var startX = 0L
    var startY = 0L
    val rest = commands.iterator()
    fun nextOffset(): Long = rest.next().let { (it ushr 1) xor -(it and 1) }
    while (rest.hasNext()) {
        val command = rest.next()
        val kind = (command and 7).toInt()
        if (kind == CLOSE_PATH) {
            doubled += (x * startY - startX * y).toDouble()
            continue
        }
        repeat((command ushr 3).toInt()) {
            if (!rest.hasNext()) throw IndexOutOfBoundsException("Command without its points")
            val nextX = x + nextOffset()
            if (!rest.hasNext()) throw IndexOutOfBoundsException("Point without y")
            val nextY = y + nextOffset()
            if (kind == MOVE_TO) {
                startX = nextX
                startY = nextY
            } else doubled += (x * nextY - nextX * y).toDouble()
            x = nextX
            y = nextY
        }
    }
    return abs(doubled) / 2
}

/** The fields of one Protocol Buffers message, as far as a vector tile needs them. Used by [coveredShare] only. */
private class ProtobufFields(private val bytes: ByteArray) {
    private var position = 0

    /**
     * The messages (or packed lists) in the field with this [number].
     * Keywords: protobuf, message, nested, field, read
     */
    fun messages(number: Int): List<ProtobufFields> = fields().filter { it.first == number }.mapNotNull { (it.second as? ByteArray)?.let(::ProtobufFields) }

    /**
     * The numbers in the field with this [number].
     * Keywords: protobuf, varint, number, field, read
     */
    fun numbers(number: Int): List<Long> = fields().filter { it.first == number }.mapNotNull { it.second as? Long }

    /**
     * The whole content as a list of numbers.
     * Keywords: protobuf, packed, varint, list, read
     */
    fun packedNumbers(): List<Long> {
        position = 0
        return buildList { while (position < bytes.size) add(varint()) }
    }

    /**
     * Number and content of every field: a [Long], a [ByteArray], or null for the kinds a vector tile has no use for here.
     * Keywords: protobuf, fields, parse, wire type, read
     */
    private fun fields(): List<Pair<Int, Any?>> {
        position = 0
        return buildList {
            while (position < bytes.size) {
                val key = varint()
                val content: Any? = when ((key and 7).toInt()) {
                    VARINT -> varint()
                    LENGTH_DELIMITED -> taken(varint())
                    FIXED_64 -> null.also { taken(8) }
                    FIXED_32 -> null.also { taken(4) }
                    else -> throw IllegalArgumentException("No Protocol Buffers message")
                }
                add((key ushr 3).toInt() to content)
            }
        }
    }

    /**
     * The next [count] bytes.
     * Keywords: bytes, slice, next, read
     */
    private fun taken(count: Long): ByteArray {
        if (count < 0 || count > bytes.size - position) throw IndexOutOfBoundsException("$count bytes are not there")
        return bytes.copyOfRange(position, position + count.toInt()).also { position += count.toInt() }
    }

    /**
     * The next number, 7 bits in each byte.
     * Keywords: varint, number, decode, next, read
     */
    private fun varint(): Long {
        var value = 0L
        var shift = 0
        while (true) {
            val byte = bytes[position++].toInt()
            value = value or ((byte and 0x7F).toLong() shl shift)
            if (byte >= 0) return value
            shift += 7
            if (shift > 63) throw IllegalArgumentException("Number too long")
        }
    }

    private companion object {
        const val VARINT = 0
        const val FIXED_64 = 1
        const val LENGTH_DELIMITED = 2
        const val FIXED_32 = 5
    }
}

// Field numbers of the vector tile specification
private const val TILE_LAYER = 3
private const val LAYER_FEATURE = 2
private const val LAYER_EXTENT = 5
private const val FEATURE_GEOMETRY = 4
private const val DEFAULT_EXTENT = 4096L

private const val MOVE_TO = 1
private const val CLOSE_PATH = 7
