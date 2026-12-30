package com.lerchenflo.schneaggchatv3server

import org.junit.jupiter.api.Test
import java.io.File
import java.security.MessageDigest
import kotlin.test.assertEquals

/**
 * A phone and the server only see the same run with the same eleven files. The app has no such
 * test: whoever changes one of the files copies it to the other side and compares the checksum.
 */
class RacerSharedFilesTest {

    private val checksums = mapOf(
        "RacerPhysics" to "50f5162533c102c53979e2823b8d92ca964e9d7392672dc05ab15f15c93c13e8",
        "RacerCars" to "ce1f5475a9876568a109df44c31353b495f784b2dc998c0174d84131615123f3",
        "RacerTraffic" to "2d148acf5b5bf99bce6dd82419a05b7e41d87553f59752b71d38943ac1ebe518",
        "RacerHits" to "c1bb79a4ff38c681fd288777158526fdddf3ebfc13eeb200026d7273a3d1833b",
        "RacerCar" to "2b9488885a9b4c68b66f440a4b89570b8006f759b006d8816865b4d772d1b9fc",
        "RacerLean" to "5013ec2dc7166fa73d72f1a142e813226302dae58535c1334827f667b72ac093",
        "RacerRoad" to "4d16af5ba9eecb10fe2f813aa1a86cf88d135a0b6918c502ec4e1eaacafd878d",
        "RacerShortcuts" to "6b909eade9b52cfa56ed50d13ad00775a81bc9dd4e5c3375a1f394a99511629d",
        "RacerChaser" to "9c117c1d8ad25ebd038d301adc29c90c47fc57e636c97ed5acb76ddb9d7995ca",
        "RacerCourse" to "5c837363d9fc801ff4800aadebd3f85c8f2e57979318c2c9d35c52337b33f554",
        "RacerLand" to "ea08fe83f905120f9e2f716c15b5fbc946fe77e88a383fd3b244212089c01409",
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
