package com.lerchenflo.schneaggchatv3server

import org.junit.jupiter.api.Test
import java.io.File
import java.security.MessageDigest
import kotlin.test.assertEquals

/**
 * A phone and the server only see the same run with the same nine files. The app has no such
 * test: whoever changes one of the files copies it to the other side and compares the checksum.
 */
class RacerSharedFilesTest {

    private val checksums = mapOf(
        "RacerPhysics" to "36dbfeafa8c89daf16fb88cb1f350279a1ebdb11731bb224d95cfa0323711f2e",
        "RacerCars" to "6dfb0a5132881f33af76cc572a9bb4a45d590c7c1bea59b4f29eb0c89fb5ae3d",
        "RacerTraffic" to "2d148acf5b5bf99bce6dd82419a05b7e41d87553f59752b71d38943ac1ebe518",
        "RacerHits" to "ea68a5fdc040d26e95e00f4b8e004b5f433e7817ccf2ce1bb420718b6153f69c",
        "RacerCar" to "326a1616bb6ed7ebbcb876326c05f49a1866380b13812b6d2145acebcb0f5dde",
        "RacerLean" to "93cb3869c3fdb081a8331db1a3d86ed97e6982b0c8df57644aa48321dde6e331",
        "RacerRoad" to "398350b55eed1860e48d91f1ef9f30ce05e47807e307d8e7c66813f119b57dca",
        "RacerShortcuts" to "14f03b1e83cad386bf66787309698a94e905391a09826a33faedc7bac8272452",
        "RacerChaser" to "8271969bc242f898cd7ea25147a775ffbc56e26c30147904b5769668d1a722ef",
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
