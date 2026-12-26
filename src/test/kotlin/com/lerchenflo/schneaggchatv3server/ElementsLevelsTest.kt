package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.elements.ELEMENTS_STEPS_PER_SECOND
import com.lerchenflo.schneaggchatv3server.games.live.elements.ElementsElement
import com.lerchenflo.schneaggchatv3server.games.live.elements.ElementsLevelFile
import com.lerchenflo.schneaggchatv3server.games.live.elements.ElementsLevels
import org.junit.jupiter.api.Test
import java.io.File
import java.security.MessageDigest
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ElementsLevelsTest {

    private val files = File("src/main/resources/games/elements").listFiles().orEmpty().filter { it.extension == "level" }.sorted()

    @Test
    fun `every level can be finished with all gems within its target time`() {
        assertTrue(files.isNotEmpty())
        files.forEach { file ->
            val levelFile = ElementsLevelFile(file.readText())
            assertEquals(emptyList(), levelFile.level.mistakes(), file.name)
            val proof = ElementsProof.of(file.nameWithoutExtension)
            val trial = ElementsTrial(levelFile.level)
            // What somebody does last can be a long walk to the door
            while (!trial.isFinished && trial.death == null && trial.steps <= proof.lastStep + 5 * ELEMENTS_STEPS_PER_SECOND) trial.step(proof)
            assertNull(trial.death, file.name)
            assertTrue(trial.isFinished, "${file.name} is not finished")
            assertEquals(levelFile.level.gems.indices.toSet(), trial.takenGems, file.name)
            assertTrue(trial.millis <= levelFile.targetSeconds * 1000, "${file.name} takes ${trial.millis} ms")
        }
    }

    @Test
    fun `the game finds every level and all of a team have the same elements`() {
        val found = (2..4).associateWith { ElementsLevels.forTeamOf(it) }
        assertEquals(files.size, found.values.sumOf { it.size })
        found.forEach { (size, levels) -> levels.forEach { assertEquals(ElementsElement.entries.take(size), it.level.elements, it.name.en) } }
    }

    /** The app has the same files and the same number: change all of it on both sides. */
    @Test
    fun `the shared files are the ones the app has`() {
        val digest = MessageDigest.getInstance("SHA-256")
        listOf("ElementsLevel.kt", "ElementsPhysics.kt", "ElementsMachines.kt").forEach { name ->
            val file = File("src/main/kotlin/com/lerchenflo/schneaggchatv3server/games/live/elements", name)
            file.readLines().filterNot { it.startsWith("package ") }.forEach { digest.update("$it\n".toByteArray()) }
        }
        assertEquals("d79d2d00a48420c169a4795ea59cd0901beff5d60f5925e0aace0df88a9f14a7", digest.digest().joinToString("") { "%02x".format(it) })
    }
}
