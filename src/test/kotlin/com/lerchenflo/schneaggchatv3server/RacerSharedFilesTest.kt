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
        "RacerPhysics" to "842594f236c7156850df85f0209abed8a95a39decf285cdf59cdcf62e6938df7",
        "RacerCars" to "ce1f5475a9876568a109df44c31353b495f784b2dc998c0174d84131615123f3",
        "RacerTraffic" to "2d148acf5b5bf99bce6dd82419a05b7e41d87553f59752b71d38943ac1ebe518",
        "RacerHits" to "c1bb79a4ff38c681fd288777158526fdddf3ebfc13eeb200026d7273a3d1833b",
        "RacerCar" to "273ca3c7e6b7ae6c6187264dae9f2b0d6c88d67c00d80b139f3877cbee2628d4",
        "RacerLean" to "5013ec2dc7166fa73d72f1a142e813226302dae58535c1334827f667b72ac093",
        "RacerRoad" to "ae49bb9b044d89ee8fa2c1c60c4a439a98cd2edb59f8ba5792a0cdab78dea70b",
        "RacerShortcuts" to "6b909eade9b52cfa56ed50d13ad00775a81bc9dd4e5c3375a1f394a99511629d",
        "RacerChaser" to "9c117c1d8ad25ebd038d301adc29c90c47fc57e636c97ed5acb76ddb9d7995ca",
        "RacerCourse" to "5c837363d9fc801ff4800aadebd3f85c8f2e57979318c2c9d35c52337b33f554",
        "RacerLand" to "bcac8a05b2209913fc3ea92e5a22759faba46d076fc389c88359e20a6098c662",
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
