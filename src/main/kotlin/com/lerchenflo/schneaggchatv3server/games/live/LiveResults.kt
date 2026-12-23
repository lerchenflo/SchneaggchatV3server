package com.lerchenflo.schneaggchatv3server.games.live

import com.lerchenflo.schneaggchatv3server.games.GamesService
import com.lerchenflo.schneaggchatv3server.games.model.ServerScore
import com.lerchenflo.schneaggchatv3server.util.AppLogger
import jakarta.annotation.PreDestroy
import org.springframework.stereotype.Component
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Writes match results to the highscore boards on its own thread, so no match waits for the database. */
@Component
class LiveResults(private val gamesService: GamesService) {

    private val executor = Executors.newSingleThreadExecutor { Thread(it, "live-results").apply { isDaemon = true } }

    fun write(scores: List<ServerScore>) {
        if (scores.isEmpty()) return
        executor.execute {
            try {
                gamesService.recordServerScores(scores)
            } catch (e: Exception) {
                AppLogger.error("Could not save the results of a live match", tag = "live_results_failed", error = e)
            }
        }
    }

    @PreDestroy
    fun stop() {
        executor.shutdown()
        executor.awaitTermination(5, TimeUnit.SECONDS)
    }
}
