package com.lerchenflo.schneaggchatv3server

import org.junit.jupiter.api.Test
import java.io.File
import java.security.MessageDigest
import kotlin.test.assertEquals

/**
 * A phone and the server only see the same run with the same eight files. The app has no such
 * test: whoever changes one of the files copies it to the other side and compares the checksum.
 */
class RacerSharedFilesTest {

    private val checksums = mapOf(
        "RacerPhysics" to "2d73461d56884126dfcf76acaa980317ddc9b0729febb23dcc6230cfe9f12d73",
        "RacerCars" to "6dfb0a5132881f33af76cc572a9bb4a45d590c7c1bea59b4f29eb0c89fb5ae3d",
        "RacerTraffic" to "83c3f68f071d837a94e7552a08ebc43a61363bdda075276623b5fd7689a20706",
        "RacerHits" to "8a6771220841fbcc54733ab8af0fceadc6f551abbfe594c26da044043eba967e",
        "RacerCar" to "8a9b77b64b53535b42741c50e5de94807233b14a84d500f7e5290e38d968a1f0",
        "RacerLean" to "7a40baf00960116459b3cd4222504d9d1a582a368a73d6b55dc430f5cba68216",
        "RacerRoad" to "055f6476fa19037fab134f78d20fc11d9726cfb79d44624d2eb128a3d74ebe4d",
        "RacerShortcuts" to "aa854a96241a07cd72f1d1294eff9071407c0a4435b924ef8f9c3afbda3d53ec",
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
