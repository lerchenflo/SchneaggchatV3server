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
        "RacerPhysics" to "70114556eef0086b75b9e79a77121b3bcf67001fbe328995dac7dd7db3cc2ae5",
        "RacerCars" to "ce1f5475a9876568a109df44c31353b495f784b2dc998c0174d84131615123f3",
        "RacerTraffic" to "2d148acf5b5bf99bce6dd82419a05b7e41d87553f59752b71d38943ac1ebe518",
        "RacerHits" to "c1bb79a4ff38c681fd288777158526fdddf3ebfc13eeb200026d7273a3d1833b",
        "RacerCar" to "566d8c43446e59f3cd9515674fd34861f5f73cd244199e9fa827d1871d0a514b",
        "RacerLean" to "5013ec2dc7166fa73d72f1a142e813226302dae58535c1334827f667b72ac093",
        "RacerRoad" to "398350b55eed1860e48d91f1ef9f30ce05e47807e307d8e7c66813f119b57dca",
        "RacerShortcuts" to "6b909eade9b52cfa56ed50d13ad00775a81bc9dd4e5c3375a1f394a99511629d",
        "RacerChaser" to "9c117c1d8ad25ebd038d301adc29c90c47fc57e636c97ed5acb76ddb9d7995ca",
        "RacerCourse" to "233b0342bd859943d3eb343bebf175350c8cd7a04ba36e20db8e9c4ca8f8ef72",
        "RacerLand" to "68f371b52d10980d7dc050f862dc9703015725e65ce12ef52c4b3a447451025a",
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
