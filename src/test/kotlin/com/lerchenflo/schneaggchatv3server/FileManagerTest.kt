package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.util.FileManager
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** What [FileManager] makes of the names and types a sender claims. Storing is covered by api_test.py. */
class FileManagerTest {

    private val fileManager = FileManager()

    @Test
    fun `a normal name stays as it is`() {
        listOf("Rechnung 2026.pdf", "Müller & Söhne (1).docx", ".gitignore", "archiv.tar.gz", "ohne Endung", "👨‍👩‍👧.png")
            .forEach { assertEquals(it, fileManager.cleanFileName(it)) }
    }

    @Test
    fun `a path is cut off`() {
        assertEquals("passwd", fileManager.cleanFileName("../../etc/passwd"))
        assertEquals("a.txt", fileManager.cleanFileName("C:\\Users\\x\\a.txt"))
    }

    @Test
    fun `invisible and reserved characters do not get through`() {
        // Shown as "rechnungexe.pdf" with the direction character
        assertEquals("rechnungfdp.exe", fileManager.cleanFileName("rechnung\u202Efdp.exe"))
        assertEquals("ab.txt", fileManager.cleanFileName("a\r\n\u0000\u2028b.txt"))
        assertEquals("a_b_c_.txt", fileManager.cleanFileName("a:b\"c?.txt"))
    }

    @Test
    fun `a name with nothing left becomes file`() {
        listOf(null, "", "   ", ".", "..", "a/", "\u202E").forEach { assertEquals("file", fileManager.cleanFileName(it)) }
    }

    @Test
    fun `a long name keeps its ending and no half characters`() {
        listOf("x", "ü", "😀").forEach { letter ->
            val name = fileManager.cleanFileName(letter.repeat(500) + ".pdf")
            assertTrue(name.encodeToByteArray().size in 190..200, name)
            assertEquals(letter.repeat((name.length - 4) / letter.length) + ".pdf", name)
        }
        assertEquals(200, fileManager.cleanFileName("a." + "b".repeat(500)).length)
    }

    @Test
    fun `the type loses its parameters and falls back when it is no type`() {
        assertEquals("application/pdf", fileManager.cleanMimeType("application/PDF"))
        assertEquals("text/plain", fileManager.cleanMimeType("text/plain; charset=utf-8"))
        listOf(null, "", "nonsense", "image/*", "*/*", "a/" + "b".repeat(200))
            .forEach { assertEquals("application/octet-stream", fileManager.cleanMimeType(it)) }
    }
}
