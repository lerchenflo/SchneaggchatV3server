package com.lerchenflo.schneaggchatv3server.monitoring

import com.lerchenflo.schneaggchatv3server.authentication.EmailService
import com.lerchenflo.schneaggchatv3server.user.UserLookupService
import com.lerchenflo.schneaggchatv3server.util.AppLogger
import org.springframework.data.annotation.Id
import org.springframework.data.annotation.TypeAlias
import org.springframework.data.mongodb.core.MongoTemplate
import org.springframework.data.mongodb.core.findById
import org.springframework.data.mongodb.core.mapping.Document
import org.springframework.stereotype.Service
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * The state of one problem the first admin gets mails about, stored by [AdminWarningService] so that a
 * restart does not send them again. [id] is the name of the problem.
 */
@TypeAlias("adminwarning")
@Document("server_warnings")
data class AdminWarning(
    @Id val id: String,
    /** How bad it is, as last mailed. 0 = fine. */
    val level: Int,
    val changedAt: Instant,
)

/**
 * Mails the first admin when something important on the server is wrong, through [EmailService]. Knows
 * nothing about the problems themselves: whoever finds one (like [DiskSpaceMonitor]) gives it a name of its
 * own and a level. One mail per level, the next one only when it gets worse or comes back after [settle].
 */
@Service
class AdminWarningService(
    private val mongoTemplate: MongoTemplate,
    private val userLookupService: UserLookupService,
    private val emailService: EmailService,
) {

    /**
     * The level [problem] was last mailed with, 0 when it is fine.
     * Keywords: level, warning, admin, problem, open, state
     */
    fun levelOf(problem: String): Int = mongoTemplate.findById<AdminWarning>(problem)?.level ?: 0

    /**
     * Mails the first admin, unless a mail of this [level] or a higher one is already out. Never throws: a mail
     * that could not be sent is logged and tried again with the next call.
     * Keywords: warn, alert, mail, email, admin, problem, level
     */
    @Synchronized // two reports at the same moment would both mail
    fun warn(problem: String, level: Int, subject: String, text: String) {
        try {
            if (level <= levelOf(problem)) return

            val admin = userLookupService.findFirstAdmin()
            if (admin?.emailVerifiedAt == null) {
                AppLogger.warn("No admin with a confirmed email for the warning: $subject", tag = "admin_warning_no_receiver")
                return
            }
            if (emailService.sendAdminWarning(admin, subject, text)) store(problem, level)
        } catch (e: Exception) {
            AppLogger.warn("Warning \"$subject\" not handled: ${e.message}", tag = "admin_warning_failed", error = e)
        }
    }

    /**
     * Notes that [problem] got better, down to [level] (0 = fine), so a mail goes out if it gets worse again.
     * Sends nothing itself.
     * Keywords: settle, resolve, clear, warning, problem, fixed, level
     */
    @Synchronized
    fun settle(problem: String, level: Int = 0) {
        if (level < levelOf(problem)) store(problem, level)
    }

    /**
     * Remembers the level of a problem.
     * Keywords: store, save, warning, level, problem
     */
    private fun store(problem: String, level: Int) {
        mongoTemplate.save(AdminWarning(id = problem, level = level, changedAt = Clock.System.now()))
    }
}
