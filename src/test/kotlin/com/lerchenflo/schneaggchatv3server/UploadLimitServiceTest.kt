package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.message.Upload
import com.lerchenflo.schneaggchatv3server.message.UploadLimitService
import com.lerchenflo.schneaggchatv3server.monitoring.DiskSpaceMonitor
import com.lerchenflo.schneaggchatv3server.util.UserMistakeStatusException
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import org.bson.Document
import org.bson.types.ObjectId
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.data.mongodb.core.MongoTemplate
import org.springframework.data.mongodb.core.aggregation.Aggregation
import org.springframework.data.mongodb.core.aggregation.AggregationResults
import org.springframework.data.mongodb.core.query.Query
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** The two refusals of [UploadLimitService]. That it counts per user and day is covered by api_test.py. */
class UploadLimitServiceTest {

    private val mb = 1024L * 1024
    private val mongoTemplate = mockk<MongoTemplate>(relaxed = true)
    private val service = UploadLimitService(mongoTemplate)

    @AfterEach
    fun cleanUp() = unmockkObject(DiskSpaceMonitor.Companion)

    /** [total] is what the database sums up, the new upload included. */
    private fun upload(bytes: Long, freeBytes: Long = 100 * DiskSpaceMonitor.GB, total: Long = bytes) {
        mockkObject(DiskSpaceMonitor.Companion)
        every { DiskSpaceMonitor.freeBytes() } returns freeBytes
        every { mongoTemplate.aggregate(any<Aggregation>(), Upload::class.java, Document::class.java) } returns
            AggregationResults(listOf(Document("total", total)), Document())
        service.reserve(ObjectId(), ObjectId(), bytes)
    }

    private fun refusalOf(block: () -> Unit) = assertFailsWith<UserMistakeStatusException> { block() }.let { it.statusCode.value() to it.text }

    @Test
    fun `250 MB fit in a day, not one byte more`() {
        upload(25 * mb, total = 250 * mb)
        verify(exactly = 0) { mongoTemplate.remove(any<Query>(), Upload::class.java) }

        assertEquals(429 to "UPLOAD_DAILY_LIMIT", refusalOf { upload(1, total = 250 * mb + 1) })
        // The refused one does not count
        verify(exactly = 1) { mongoTemplate.remove(any<Query>(), Upload::class.java) }
    }

    @Test
    fun `5 GB always stay free on the disk`() {
        val limit = 5 * DiskSpaceMonitor.GB
        upload(25 * mb, freeBytes = limit + 25 * mb)
        assertEquals(507 to "UPLOAD_STORAGE_FULL", refusalOf { upload(25 * mb, freeBytes = limit + 25 * mb - 1) })
        verify(exactly = 1) { mongoTemplate.insert(any<Upload>()) }
    }
}
