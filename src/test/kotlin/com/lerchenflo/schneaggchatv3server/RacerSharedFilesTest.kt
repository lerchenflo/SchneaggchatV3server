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
        "RacerPhysics" to "8ecf40e4f50df792d229fbbaa5a106d6bac26489b9d897049012f9089d69932f",
        "RacerCars" to "6dfb0a5132881f33af76cc572a9bb4a45d590c7c1bea59b4f29eb0c89fb5ae3d",
        "RacerTraffic" to "171959780e9b491b751b9aaa094a00efeab81a64f13671731e218876a53f61f8",
        "RacerHits" to "f260ae0157956b1f3a22ad46142b2e41eac6493d468896ab6080ac6142385d7c",
        "RacerCar" to "7cf70fccbda0cffbb751515e3a64808a89d5c162d8b7ff6bafa599417fb74d0e",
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
