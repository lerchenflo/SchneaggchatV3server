package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.authentication.EmailService
import com.lerchenflo.schneaggchatv3server.monitoring.AdminWarning
import com.lerchenflo.schneaggchatv3server.monitoring.AdminWarningService
import com.lerchenflo.schneaggchatv3server.monitoring.DiskSpaceMonitor
import com.lerchenflo.schneaggchatv3server.user.UserLookupService
import com.lerchenflo.schneaggchatv3server.user.usermodel.User
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Test
import org.springframework.data.mongodb.core.MongoTemplate
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Clock

/** [DiskSpaceMonitor] together with [AdminWarningService]: which free space sends the admin a mail. */
class DiskSpaceMonitorTest {

    private var stored: AdminWarning? = null
    private val mails = mutableListOf<String>()
    private var mailWorks = true

    private val mongoTemplate = mockk<MongoTemplate> {
        every { findById(any(), AdminWarning::class.java) } answers { stored }
        every { save(any<AdminWarning>()) } answers { firstArg<AdminWarning>().also { stored = it } }
    }
    private val admin = mockk<User> { every { emailVerifiedAt } returns Clock.System.now() }
    private val users = mockk<UserLookupService> { every { findFirstAdmin() } returns admin }
    private val emails = mockk<EmailService> {
        every { sendAdminWarning(admin, any(), any()) } answers { if (mailWorks) mails += secondArg<String>(); mailWorks }
    }

    private fun mailsFor(vararg freeGb: Double): List<String> {
        mails.clear()
        // A new service every time: nothing may depend on a server that keeps running
        freeGb.forEach {
            DiskSpaceMonitor(AdminWarningService(mongoTemplate, users, emails)).check((it * DiskSpaceMonitor.GB).toLong())
        }
        return mails.map { it.substringAfter("only ").substringBefore(" GB") }
    }

    @Test
    fun `one mail per limit, none while nothing changes`() {
        assertEquals(listOf("19.9", "14.0", "9.5", "4.9"), mailsFor(25.0, 20.0, 19.9, 19.0, 14.0, 11.0, 9.5, 9.0, 4.9, 3.0, 0.1))
    }

    @Test
    fun `a fast drop sends one mail, not four`() {
        assertEquals(listOf("3.0"), mailsFor(50.0, 3.0))
    }

    @Test
    fun `a limit only counts again after real recovery`() {
        assertEquals(listOf("4.9"), mailsFor(4.9, 5.5, 4.9))
        assertEquals(listOf("4.8"), mailsFor(8.0, 4.8))
        assertEquals(listOf("18.0"), mailsFor(40.0, 18.0))
    }

    @Test
    fun `a mail that failed is sent with the next check`() {
        mailWorks = false
        assertEquals(emptyList(), mailsFor(9.0))
        mailWorks = true
        assertEquals(listOf("9.0"), mailsFor(9.0))
    }

    @Test
    fun `without an admin nothing breaks`() {
        every { users.findFirstAdmin() } returns null
        assertEquals(emptyList(), mailsFor(3.0))
        assertTrue(DiskSpaceMonitor.freeBytes() > 0)
    }
}
