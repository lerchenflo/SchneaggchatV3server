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
        "RacerPhysics" to "507421b5bfbbabad3681eb0db4893797d803ddcc7487227230fcd9c427e21648",
        "RacerCars" to "d0a2cdf6598011cc1a2ce4085ddf4e19671d4b00c13ac9d24a529f32d72451f0",
        "RacerTraffic" to "9c280326d93af47e917e02e171a34245f40ee3c6fdb5d4660a50b86fe77febc7",
        "RacerHits" to "2ac3ddae71609c3857660b992c4133ab25953d30f1dd3e32a6a847c50a469a05",
        "RacerCar" to "164f4e9615058e68e5a93a491f78f9f2279fe038330ea42b75b0739093398a78",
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
