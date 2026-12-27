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
        "RacerPhysics" to "cd3971eff7154b424e255ca65a3069a88f6e2c43b0ad83da1f56036258e3c202",
        "RacerCars" to "6dfb0a5132881f33af76cc572a9bb4a45d590c7c1bea59b4f29eb0c89fb5ae3d",
        "RacerTraffic" to "83c3f68f071d837a94e7552a08ebc43a61363bdda075276623b5fd7689a20706",
        "RacerHits" to "8a6771220841fbcc54733ab8af0fceadc6f551abbfe594c26da044043eba967e",
        "RacerCar" to "a872855a3692371db6925a40b9dc5c22b800554ba664879d822ef14e3a753cbc",
        "RacerLean" to "7a40baf00960116459b3cd4222504d9d1a582a368a73d6b55dc430f5cba68216",
        "RacerRoad" to "f88cb3bd7b8be1f6f0ac0e1ecf16aa90d1cd862ca566d7a730e4e31d5dd61007",
        "RacerShortcuts" to "731ad2df4979d0fd7e9349fc8f59faa8fcdb0e63e0d4386034470b94595532fd",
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
