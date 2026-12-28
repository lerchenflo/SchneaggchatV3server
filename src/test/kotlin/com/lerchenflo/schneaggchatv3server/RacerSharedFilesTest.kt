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
        "RacerPhysics" to "a788948e46a46c5fef89541b3d426783a989214f05b6bba4d7a0d09f9c791dd6",
        "RacerCars" to "6dfb0a5132881f33af76cc572a9bb4a45d590c7c1bea59b4f29eb0c89fb5ae3d",
        "RacerTraffic" to "83c3f68f071d837a94e7552a08ebc43a61363bdda075276623b5fd7689a20706",
        "RacerHits" to "8a6771220841fbcc54733ab8af0fceadc6f551abbfe594c26da044043eba967e",
        "RacerCar" to "6ec5853e6f329b259aa051d652b9da5ce664e5acce9bc0d28aecfbc90e2a4ad7",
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
