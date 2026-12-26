package com.lerchenflo.schneaggchatv3server

import org.junit.jupiter.api.Test
import java.io.File
import java.security.MessageDigest
import kotlin.test.assertEquals

/**
 * A phone and the server only see the same run with the same three files. The app has the same test with the same
 * checksums: whoever changes one of the files copies it and its checksum to the other side.
 */
class RunnerSharedFilesTest {

    private val checksums = mapOf(
        "RunnerPhysics" to "1ee1024587a2b25610522840aeca8ec2de9574c4741fffe84332d887197fa34e",
        "RunnerObjects" to "ad7698bb7e6673938dcd6fcca310e2611d9e5081c86e805d6ad48a35da1afc45",
        "RunnerBody" to "e7375781a8980f2b5c6854c158f5eb367c669529717c5731c23ecb34846036b9",
    )

    /** SHA-256 of the lines without the package, which is the only difference between the two sides. */
    private fun checksum(file: File): String {
        val text = file.readText().replace("\r\n", "\n").split("\n").filterNot { it.startsWith("package ") }.joinToString("\n")
        return MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    @Test
    fun `the files the app has too are unchanged`() {
        val folder = File("src/main/kotlin/com/lerchenflo/schneaggchatv3server/games/live/runner")
        assertEquals(checksums, checksums.keys.associateWith { checksum(folder.resolve("$it.kt")) })
    }
}
