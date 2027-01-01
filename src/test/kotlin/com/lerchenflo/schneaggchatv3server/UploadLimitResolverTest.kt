package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.core.UploadLimitResolver
import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockPart
import org.springframework.web.multipart.MaxUploadSizeExceededException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** Only the file route may take more than [UploadLimitResolver]'s small limits. */
class UploadLimitResolverTest {

    private val resolver = UploadLimitResolver()
    private val mb = 1024 * 1024

    private fun upload(path: String, vararg sizes: Int, declaredSize: Int? = null): Int {
        val request = MockHttpServletRequest("POST", path)
        request.contentType = "multipart/form-data"
        declaredSize?.let { request.setContent(ByteArray(it)) }
        sizes.forEachIndexed { index, size -> request.addPart(MockPart("file$index", "a.bin", ByteArray(size))) }
        return resolver.resolveMultipart(request).multiFileMap.size
    }

    @Test
    fun `the file route takes big files`() {
        assertEquals(1, upload("/messages/send/file", 25 * mb, declaredSize = 26 * mb))
    }

    @Test
    fun `other routes keep 6 MB per file and 10 MB per request`() {
        assertEquals(1, upload("/messages/send/image", 6 * mb))
        assertFailsWith<MaxUploadSizeExceededException> { upload("/messages/send/image", 6 * mb + 1) }
        assertFailsWith<MaxUploadSizeExceededException> { upload("/auth/register", 5 * mb, 5 * mb, 1) }
        assertFailsWith<MaxUploadSizeExceededException> { upload("/auth/register", 1, declaredSize = 10 * mb + 1) }
    }

    @Test
    fun `another way to write the path does not lift the limit`() {
        listOf("/messages/send/file/", "//messages/send/file", "/messages/send/%66ile").forEach {
            assertFailsWith<MaxUploadSizeExceededException>(it) { upload(it, 7 * mb) }
        }
    }
}
