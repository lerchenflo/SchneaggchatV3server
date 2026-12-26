package com.lerchenflo.schneaggchatv3server

import org.junit.jupiter.api.Test
import java.io.File
import java.security.MessageDigest
import kotlin.test.assertEquals

/**
 * A phone and the server only see the same run with the same five files. The app has the same test with the same
 * checksums: whoever changes one of the files copies it and its checksum to the other side.
 */
class RacerSharedFilesTest {

    private val checksums = mapOf(
        "RacerPhysics" to "f211d6504d39719bdb5073d4f3ba717dffff74cdfdac42cc05d5590861f9f27b",
        "RacerCars" to "1b5ae638ba54d6f272e9a11ba83c2880eb244369a7bc5f5474a294407d1f1434",
        "RacerTraffic" to "171959780e9b491b751b9aaa094a00efeab81a64f13671731e218876a53f61f8",
        "RacerHits" to "2fcc2266a7ba828e2d3503891a2e2ee10d5b4dc6e030f8820cdc0ec7aaf0c37e",
        "RacerCar" to "1872c7222945b12246c0e889759a06a4222904c09d0d83e967c97158c5ea6479",
    )

    /** SHA-256 of the lines without the package, which is the only difference between the two sides. */
    private fun checksum(file: File): String {
        val text = file.readText().replace("\r\n", "\n").split("\n").filterNot { it.startsWith("package ") }.joinToString("\n")
        return MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    @Test
    fun `the files the app has too are unchanged`() {
        val folder = File("src/main/kotlin/com/lerchenflo/schneaggchatv3server/games/live/racer")
        assertEquals(checksums, checksums.keys.associateWith { checksum(folder.resolve("$it.kt")) })
    }
}
