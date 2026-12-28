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
        "RacerPhysics" to "e3e9a273147604f9a6a9b4a9d1344e6c2833b5021c361e95a6ba4d847c85b60c",
        "RacerCars" to "6dfb0a5132881f33af76cc572a9bb4a45d590c7c1bea59b4f29eb0c89fb5ae3d",
        "RacerTraffic" to "83c3f68f071d837a94e7552a08ebc43a61363bdda075276623b5fd7689a20706",
        "RacerHits" to "72451e045da3888dd0f27beb3d6d7ec6584fae7ffb9b7ff42fa1ac9cae89c735",
        "RacerCar" to "8f5ed9f2071954e7ae63bb8904bab8eccf65d4300c24083e2add3de09bc9596a",
        "RacerLean" to "7a40baf00960116459b3cd4222504d9d1a582a368a73d6b55dc430f5cba68216",
        "RacerRoad" to "441eb6a069911dc73e7390c6cff050c1230daef044dd66618f39c3b6b7755d21",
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
