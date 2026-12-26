package com.lerchenflo.schneaggchatv3server

import org.junit.jupiter.api.Test
import java.io.File
import java.security.MessageDigest
import kotlin.test.assertEquals

/**
 * A phone and the server only see the same run with the same four files. The app has the same test with the same
 * checksums: whoever changes one of the files copies it and its checksum to the other side.
 */
class RacerSharedFilesTest {

    private val checksums = mapOf(
        "RacerPhysics" to "0a91d914a37f15e460d3bbea43e25a411a6e4039467b1262c502cda537eb617e",
        "RacerTraffic" to "dc4412513bed94df700a5e1f5d922dd42972995d236164f6df09dafbb99517a7",
        "RacerHits" to "842bbc077fa3e19234cf39af3ba5e318e7942e628379c9fc3869b271312b1fef",
        "RacerCar" to "80b98f942a14d2273230f975f92e4d8d2eea84c85f4a2255667e350214ed0bdb",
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
