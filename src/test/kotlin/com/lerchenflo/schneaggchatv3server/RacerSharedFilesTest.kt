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
        "RacerPhysics" to "74912085db92e3bd52403da5bfd05b0ad8290c6ece23013ae5000bac8fc46f6e",
        "RacerCars" to "28a0c10e4c0f09398d8cd1168fe4ad498b1f8c823f907cec99799e2afc7f2e78",
        "RacerTraffic" to "2d148acf5b5bf99bce6dd82419a05b7e41d87553f59752b71d38943ac1ebe518",
        "RacerHits" to "ea68a5fdc040d26e95e00f4b8e004b5f433e7817ccf2ce1bb420718b6153f69c",
        "RacerCar" to "711b826787d86fdee611d5f8245242268c7ee8c04c5198d3396767519ec6afb8",
        "RacerLean" to "215d50f57d94e7c9872cd4c85b12924683d1e650b68392b31e76d2fc32b92dfb",
        "RacerRoad" to "398350b55eed1860e48d91f1ef9f30ce05e47807e307d8e7c66813f119b57dca",
        "RacerShortcuts" to "2cb7f9ff7da459b953a8c5cecc0b6fd2dad4f7b71b58c21bc002ef7c6b80f2c3",
        "RacerChaser" to "9c117c1d8ad25ebd038d301adc29c90c47fc57e636c97ed5acb76ddb9d7995ca",
        "RacerCourse" to "211012f1a5e58c969627ff73c82c05a5f7a5d6fb840460419e77c494a033591b",
        "RacerLand" to "63c260e0bc262d72435c2062aa08e90d907d2561273b1e00664e18ac9b402971",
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
