package com.lerchenflo.schneaggchatv3server

import org.junit.jupiter.api.Test
import java.io.File
import java.security.MessageDigest
import kotlin.test.assertEquals

/**
 * A phone and the server only see the same run with the same eleven files. The app has no such
 * test: whoever changes one of the files copies it to the other side and compares the checksum.
 */
class RacerSharedFilesTest {

    private val checksums = mapOf(
        "RacerPhysics" to "842594f236c7156850df85f0209abed8a95a39decf285cdf59cdcf62e6938df7",
        "RacerCars" to "ce1f5475a9876568a109df44c31353b495f784b2dc998c0174d84131615123f3",
        "RacerTraffic" to "5367a2c079f1f146b0db3076f8f58c4979193a43240199113b489a0f2d6ff364",
        "RacerHits" to "64e1e86162815e28d2b162d96680df5aed8ebb18908c353d2915bcd169bc229b",
        "RacerCar" to "1084f6b39f13580243b501cfaa0ebba61178f5203a31cdc0c2ff4247ed0639af",
        "RacerLean" to "5013ec2dc7166fa73d72f1a142e813226302dae58535c1334827f667b72ac093",
        "RacerRoad" to "ae49bb9b044d89ee8fa2c1c60c4a439a98cd2edb59f8ba5792a0cdab78dea70b",
        "RacerShortcuts" to "de36f0de7da1f0910ea65f4840aa85cdb2f7523df57a36c8d962b29c6d90d4fc",
        "RacerChaser" to "9c117c1d8ad25ebd038d301adc29c90c47fc57e636c97ed5acb76ddb9d7995ca",
        "RacerCourse" to "5c837363d9fc801ff4800aadebd3f85c8f2e57979318c2c9d35c52337b33f554",
        "RacerLand" to "879c5904f429e9e06fc7c72c221462f34ff4df38899f68badd368768e428edf6",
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
