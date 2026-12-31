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
        "RacerPhysics" to "44e31f699adaa6c5b6bbba9012d4a07b07228f9ba45a6585ab9ac4dc90acd578",
        "RacerCars" to "ce1f5475a9876568a109df44c31353b495f784b2dc998c0174d84131615123f3",
        "RacerTraffic" to "5367a2c079f1f146b0db3076f8f58c4979193a43240199113b489a0f2d6ff364",
        "RacerHits" to "64e1e86162815e28d2b162d96680df5aed8ebb18908c353d2915bcd169bc229b",
        "RacerCar" to "3ead3b4588bff265e76111fc85bb0573f4b88a156f506185c8e7e3bdf269d4c9",
        "RacerLean" to "5013ec2dc7166fa73d72f1a142e813226302dae58535c1334827f667b72ac093",
        "RacerRoad" to "ae49bb9b044d89ee8fa2c1c60c4a439a98cd2edb59f8ba5792a0cdab78dea70b",
        "RacerShortcuts" to "9be4c9eb5e1a11e602e998b1406646729efc6b04a0b91893f5a05ab1b6058b53",
        "RacerChaser" to "9c117c1d8ad25ebd038d301adc29c90c47fc57e636c97ed5acb76ddb9d7995ca",
        "RacerCourse" to "4db60219adf2e081b4a765b723f9d7e5f0cdf87a175035ff8411f21889c6d4c3",
        "RacerLand" to "c2cc57a2629676b33a94e2c6d10b80b56b4d54767f286f286e7cfeb7343eeed9",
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
