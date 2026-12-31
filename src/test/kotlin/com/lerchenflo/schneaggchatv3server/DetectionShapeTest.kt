package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.schneaggguess.coveredShare
import org.junit.jupiter.api.Test
import java.util.Base64
import kotlin.test.assertEquals

/** A detection of Mapillary that covers a rectangle of [width] x [height], both from 0 to 1, and leaves out a [hole] of the same kind in its corner. */
internal fun rectangleGeometry(width: Double, height: Double, hole: Double = 0.0): String {
    fun varint(value: Int): List<Int> = if (value < 128) listOf(value) else listOf(value and 127 or 128) + varint(value ushr 7)
    fun field(number: Int, content: List<Int>) = varint(number shl 3 or 2) + varint(content.size) + content
    fun offset(value: Int) = varint(value shl 1 xor (value shr 31))
    val (w, h, inner) = listOf(width, height, hole).map { (it * 4096).toInt() }
    val outside = listOf(9) + offset(0) + offset(0) + 26 + offset(w) + offset(0) + offset(0) + offset(h) + offset(-w) + offset(0) + 15
    // Starts where the ring before it ended, at its lower left corner, and turns the other way
    val inside = if (inner == 0) emptyList() else listOf(9) + offset(0) + offset(-h) + 26 + offset(0) + offset(inner) + offset(inner) + offset(0) + offset(0) + offset(-inner) + 15
    val feature = field(4, outside + inside)
    return Base64.getEncoder().encodeToString(field(3, field(1, "mpy-or".map { it.code }) + field(2, feature)).map { it.toByte() }.toByteArray())
}

/** How much of a photo a detection covers, read from Mapillary's vector tiles. */
class DetectionShapeTest {

    @Test
    fun `a real detection of Mapillary is a small triangle`() {
        assertEquals(6.0 / (4096 * 4096), coveredShare("GiB4AgoGbXB5LW9yKIAgEhEYAwgBIgsJwiSmGRIIAAAGDw=="), 1e-12)
    }

    @Test
    fun `the share is the area of the polygon without its holes`() {
        assertEquals(0.125, coveredShare(rectangleGeometry(0.5, 0.25)), 1e-9)
        assertEquals(0.0625, coveredShare(rectangleGeometry(0.5, 0.25, hole = 0.25)), 1e-9)
    }

    @Test
    fun `what can't be read covers nothing`() {
        val whole = Base64.getDecoder().decode(rectangleGeometry(0.5, 0.5))
        assertEquals(0.0, coveredShare(""))
        assertEquals(0.0, coveredShare("no base64!"))
        for (length in 1 until whole.size) assertEquals(0.0, coveredShare(Base64.getEncoder().encodeToString(whole.copyOf(length))), "$length bytes")
    }
}
