package com.lerchenflo.schneaggchatv3server

import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.scheduling.annotation.Scheduled
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Runs against a real Mongo (scripts/docker-test/run.sh unit): proves that `@Scheduled` tasks run side
 * by side on Spring Boot's scheduler pool (spring.task.scheduling.pool.size), so a slow job (event
 * reminders and sign-up resolution, chat cleanup) can not hold up the socket ping and the log flush.
 */
@SpringBootTest
@Import(SchedulingPoolTest.TwoJobs::class)
class SchedulingPoolTest {

    @Autowired
    lateinit var jobs: TwoJobs

    @Test
    fun `two scheduled tasks run at the same time on the scheduling pool`() {
        assertTrue(jobs.bothMet.await(15, TimeUnit.SECONDS), "the two @Scheduled tasks never ran at the same time: ${jobs.threads}")
        val threads = jobs.threads.toSet()
        assertEquals(2, threads.size, "two different threads: $threads")
        assertTrue(threads.all { it.startsWith("scheduling-") }, "Spring Boot's scheduler pool runs them, not another scheduler: $threads")
    }

    /** Two tasks that wait for each other: on a single scheduler thread the second one only starts after the first gave up. */
    class TwoJobs {
        val started = CountDownLatch(2)
        val bothMet = CountDownLatch(2)
        val threads: MutableList<String> = Collections.synchronizedList(mutableListOf())

        @Scheduled(fixedDelay = 600_000)
        fun first() = meet()

        @Scheduled(fixedDelay = 600_000)
        fun second() = meet()

        private fun meet() {
            threads += Thread.currentThread().name
            started.countDown()
            if (started.await(5, TimeUnit.SECONDS)) bothMet.countDown()
        }
    }
}
