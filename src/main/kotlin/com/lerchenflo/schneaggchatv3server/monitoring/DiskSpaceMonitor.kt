package com.lerchenflo.schneaggchatv3server.monitoring

import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.io.File
import java.util.Locale

/**
 * Looks at the free space of the disk with the uploads and has the first admin mailed through
 * [AdminWarningService], once for each of [WARNING_LEVELS_GB].
 */
@Component
class DiskSpaceMonitor(
    private val adminWarningService: AdminWarningService,
) {
    companion object {
        const val PROBLEM = "disk_space"
        const val GB = 1024L * 1024 * 1024
        /** Level 1 is the first one, every further one is worse (user 2027-01-01). */
        val WARNING_LEVELS_GB = listOf(20, 15, 10, 5)
        /** So much more than the limit has to be free again before a level counts as over: no mails for a value that swings. */
        private const val RECOVERY_BYTES = GB
        private const val UPLOADS_DIR = "/app/images_messages"

        /**
         * Free bytes on the disk that holds the uploads.
         * Keywords: free, disk, space, storage, bytes, left
         */
        fun freeBytes(): Long =
            // A folder that does not exist (yet) would answer 0
            generateSequence(File(UPLOADS_DIR)) { it.parentFile }.first { it.exists() }.usableSpace
    }

    /**
     * Checks the disk every 10 minutes.
     * Keywords: check, disk, space, storage, schedule, monitor
     */
    @Scheduled(fixedDelay = 600_000, initialDelay = 60_000)
    fun checkDisk() = check(freeBytes())

    /**
     * Mails when [freeBytes] fell below a further limit, and lowers the level again once there is space.
     * Keywords: check, disk, free, space, warning, limit, level
     */
    internal fun check(freeBytes: Long) {
        val level = levelFor(freeBytes)
        if (level > adminWarningService.levelOf(PROBLEM)) {
            val free = String.format(Locale.ROOT, "%.1f GB", freeBytes.toDouble() / GB)
            adminWarningService.warn(
                problem = PROBLEM,
                level = level,
                subject = "Server disk: only $free free",
                text = "The disk of the Schneaggchat server has $free left. " +
                    "Below ${WARNING_LEVELS_GB.last()} GB nobody can send files, pictures and voice messages any more, texts still work.\n\n" +
                    "These mails come once each below ${WARNING_LEVELS_GB.joinToString(", ")} GB.",
            )
        } else {
            adminWarningService.settle(PROBLEM, levelFor(freeBytes - RECOVERY_BYTES))
        }
    }

    /**
     * How many of the limits [freeBytes] is below, 0 = enough space.
     * Keywords: level, disk, free, space, limit
     */
    private fun levelFor(freeBytes: Long): Int = WARNING_LEVELS_GB.count { freeBytes < it * GB }
}
