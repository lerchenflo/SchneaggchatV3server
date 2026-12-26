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
        "RacerPhysics" to "095f383ba721f2cd1a0fa9b93360ac612a829e1787ed2847c0b1f88f34c7ce35",
        "RacerTraffic" to "dc4412513bed94df700a5e1f5d922dd42972995d236164f6df09dafbb99517a7",
        "RacerHits" to "879a9b816641f269bb715f2cce07d9fcda7338c6b9361cbea443489b89ad86e7",
        "RacerCar" to "c562f4b057e4b1906e899b2e0f16361a5181e22ee1b6c46df2de62083ee87232",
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
