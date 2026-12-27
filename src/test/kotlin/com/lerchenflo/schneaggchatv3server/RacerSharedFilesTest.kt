package com.lerchenflo.schneaggchatv3server

import org.junit.jupiter.api.Test
import java.io.File
import java.security.MessageDigest
import kotlin.test.assertEquals

/**
 * A phone and the server only see the same run with the same six files. The app has no such
 * test: whoever changes one of the files copies it to the other side and compares the checksum.
 */
class RacerSharedFilesTest {

    private val checksums = mapOf(
        "RacerPhysics" to "a565c173dac9feb656f65acadd11f3057964e11242c8d5fa7bd2ddcf4b99ed3e",
        "RacerCars" to "6dfb0a5132881f33af76cc572a9bb4a45d590c7c1bea59b4f29eb0c89fb5ae3d",
        "RacerTraffic" to "329a3d050daef66f50e644ac613f07e6f46fedee43341a9653aafe0cf6d8659b",
        "RacerHits" to "36bb83fafd8d66a224e83b15e82a3e06f4f1b17d871dcea7348108c02f9ad463",
        "RacerCar" to "09f67cf90178354d66a05733ad84c4d4debe94eac359a8f35fb0aeca758ac1b5",
        "RacerLean" to "936376d39a58abd4b9028e6b9cfab41006c3c636a0ac494a799798b53e1b19e0",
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
