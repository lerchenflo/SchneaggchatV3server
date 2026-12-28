package com.lerchenflo.schneaggchatv3server

import org.junit.jupiter.api.Test
import java.io.File
import java.security.MessageDigest
import kotlin.test.assertEquals

/**
 * A phone and the server only see the same run with the same files, and the app builds the track of its solo
 * run with them. The app has the same test with the same checksums: whoever changes one of the files copies it and
 * its checksum to the other side.
 */
class RunnerSharedFilesTest {

    private val checksums = mapOf(
        "RunnerPhysics" to "0475bcffaf593f08c6ba4a1f5af559de4ed110962baf347dd3142536c9830018",
        "RunnerObjects" to "613f8446b616dd0c294f98d0b8dcc510bfcd0573418bec9027dbdfd50076dfd2",
        "RunnerBody" to "9b244eb005e57137caa55baf2cab7806036bcdf8df2aad7a69d58f628671a09b",
        "RunnerTrack" to "f0835658571a3e7eb37cc7f3dc06ed6405af2cee34959a240fa4c55c878a8ec3",
        "RunnerPatterns" to "986eb6aa5fe1ce8a80454908382128cc963cf96d44a6325edc96ac752cb90818",
    )

    /**
     * SHA-256 of the lines without package and imports, which name the server's or the app's own packages.
     * Keywords: checksum, sha256, hash, shared files, app, imports
     */
    private fun checksum(file: File): String {
        val text = file.readText().replace("\r\n", "\n").split("\n")
            .filterNot { it.startsWith("package ") || it.startsWith("import ") }.joinToString("\n")
        return MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    @Test
    fun `the files the app has too are unchanged`() {
        val folder = File("src/main/kotlin/com/lerchenflo/schneaggchatv3server/games/live/runner")
        assertEquals(checksums, checksums.keys.associateWith { checksum(folder.resolve("$it.kt")) })
    }
}
