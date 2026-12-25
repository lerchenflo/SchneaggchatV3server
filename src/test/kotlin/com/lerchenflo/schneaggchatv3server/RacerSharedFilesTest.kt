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
        "RacerPhysics" to "8e307697381bb3797f17763fd9c01ecaeb234b34479b5d6ed5d8fd9e2d2b51fc",
        "RacerTraffic" to "0468a73a26ac705995557ff6890710025e33d6aa3037491d3a349894310ff062",
        "RacerHits" to "879a9b816641f269bb715f2cce07d9fcda7338c6b9361cbea443489b89ad86e7",
        "RacerCar" to "7be3e2265c9a35efd5cf17645e2add669f85482f04150cdb04702b0756de030d",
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
