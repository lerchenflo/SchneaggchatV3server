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
        "RacerPhysics" to "74912085db92e3bd52403da5bfd05b0ad8290c6ece23013ae5000bac8fc46f6e",
        "RacerCars" to "04f78c36dc604f96120f1dc06056f508f30672bf6f723e71eef872f7e70e78bd",
        "RacerTraffic" to "2d148acf5b5bf99bce6dd82419a05b7e41d87553f59752b71d38943ac1ebe518",
        "RacerHits" to "ea68a5fdc040d26e95e00f4b8e004b5f433e7817ccf2ce1bb420718b6153f69c",
        "RacerCar" to "f5dd239be961ea198762a20f231f7e6d1ed20eeb2b0a51ea54e4e691ba3d268a",
        "RacerLean" to "215d50f57d94e7c9872cd4c85b12924683d1e650b68392b31e76d2fc32b92dfb",
        "RacerRoad" to "398350b55eed1860e48d91f1ef9f30ce05e47807e307d8e7c66813f119b57dca",
        "RacerShortcuts" to "14f03b1e83cad386bf66787309698a94e905391a09826a33faedc7bac8272452",
        "RacerChaser" to "9c117c1d8ad25ebd038d301adc29c90c47fc57e636c97ed5acb76ddb9d7995ca",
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
