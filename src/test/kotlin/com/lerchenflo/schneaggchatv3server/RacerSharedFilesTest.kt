package com.lerchenflo.schneaggchatv3server

import org.junit.jupiter.api.Test
import java.io.File
import java.security.MessageDigest
import kotlin.test.assertEquals

/**
 * A phone and the server only see the same run with the same nine files. The app has no such
 * test: whoever changes one of the files copies it to the other side and compares the checksum.
 */
class RacerSharedFilesTest {

    private val checksums = mapOf(
        "RacerPhysics" to "0bade7229906d6bf19789eb816d522de2e7bd16b7d24838cca44a30e1bf43d76",
        "RacerCars" to "04f78c36dc604f96120f1dc06056f508f30672bf6f723e71eef872f7e70e78bd",
        "RacerTraffic" to "2d148acf5b5bf99bce6dd82419a05b7e41d87553f59752b71d38943ac1ebe518",
        "RacerHits" to "ea68a5fdc040d26e95e00f4b8e004b5f433e7817ccf2ce1bb420718b6153f69c",
        "RacerCar" to "f5d2a63045abada104bc65b86519f33f3b4a0b56aed72ad950c6e9309ac5854e",
        "RacerLean" to "215d50f57d94e7c9872cd4c85b12924683d1e650b68392b31e76d2fc32b92dfb",
        "RacerRoad" to "398350b55eed1860e48d91f1ef9f30ce05e47807e307d8e7c66813f119b57dca",
        "RacerShortcuts" to "14f03b1e83cad386bf66787309698a94e905391a09826a33faedc7bac8272452",
        "RacerChaser" to "8271969bc242f898cd7ea25147a775ffbc56e26c30147904b5769668d1a722ef",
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
