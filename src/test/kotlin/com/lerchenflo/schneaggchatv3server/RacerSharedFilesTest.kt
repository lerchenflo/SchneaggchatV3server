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
        "RacerPhysics" to "669d7f3190dba91347142a35105309798d3c6bab9b12258d577ce7779edee330",
        "RacerCars" to "6dfb0a5132881f33af76cc572a9bb4a45d590c7c1bea59b4f29eb0c89fb5ae3d",
        "RacerTraffic" to "2d148acf5b5bf99bce6dd82419a05b7e41d87553f59752b71d38943ac1ebe518",
        "RacerHits" to "2b8f3ea2a2c5a48c50f2a888f9b8a8d609a9941dec92e2770caa7dd8d0c414a3",
        "RacerCar" to "6a7d256c0dc6e4da4e95863a38851487ae791eae33cba8234b11f7557f6263c9",
        "RacerLean" to "76546a078ac06e752f4e6f314fac836a108f77ec7e3dc8260e006b89e8b22c4e",
        "RacerRoad" to "840ad9b8dbebc27c2bd3359873d67c757d74dbe0e77b40562994bf1c67a0a32e",
        "RacerShortcuts" to "9de20e498838e1b220e399aa798e118562600d782016e9281c2e137f063e388e",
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
