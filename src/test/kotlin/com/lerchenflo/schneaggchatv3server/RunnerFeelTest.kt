package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.runner.ContactKind
import com.lerchenflo.schneaggchatv3server.games.live.runner.LANES
import com.lerchenflo.schneaggchatv3server.games.live.runner.LANE_COUNTS
import com.lerchenflo.schneaggchatv3server.games.live.runner.MoveKind
import com.lerchenflo.schneaggchatv3server.games.live.runner.ObjectKind
import com.lerchenflo.schneaggchatv3server.games.live.runner.RunnerBody
import com.lerchenflo.schneaggchatv3server.games.live.runner.RunnerBot
import com.lerchenflo.schneaggchatv3server.games.live.runner.RunnerObject
import com.lerchenflo.schneaggchatv3server.games.live.runner.RunnerPace
import com.lerchenflo.schneaggchatv3server.games.live.runner.RunnerSkill
import com.lerchenflo.schneaggchatv3server.games.live.runner.RunnerSpeed
import com.lerchenflo.schneaggchatv3server.games.live.runner.RunnerTrack
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.random.Random
import kotlin.test.assertTrue

/** How hard the runner is, measured with players who make mistakes. */
class RunnerFeelTest {

    private class Run(val seconds: Double, val causes: List<String>)

    private fun runWithThreeLives(seed: Int, speed: RunnerSpeed, skill: RunnerSkill, lanes: Int = LANES): Run {
        val random = Random(seed)
        val pace = RunnerPace(speed)
        val track = RunnerTrack(speed, items = emptyList(), random, lanes)
        val body = RunnerBody(seed % lanes, pace, lanes)
        val bot = RunnerBot(pace, random, skill, lanes)
        val causes = mutableListOf<String>()
        var protectedUntil = 0L
        for (now in 0L..LONGEST_MS step 50) {
            while (track.until < pace.distanceAt(now + 12_000)) track.build()
            track.forgetBefore(pace.distanceAt(now) - 40)
            val distance = body.distanceAt(now)
            val near = track.objects.filter { it.at + (it.length ?: 0.0) > distance - 40 && it.at < distance + 90 }
            for (contact in body.advance(now, near)) {
                if (contact.kind == ContactKind.BUMP) body.stumble(now)
                if (contact.kind != ContactKind.CRASH || now < protectedUntil) continue
                causes += causeOf(contact.what, bot)
                if (causes.size == 3) return Run(now / 1000.0, causes)
                body.stumble(now)
                protectedUntil = now + 2_000
            }
            bot.decide(now, body, near, protectedUntil)?.let {
                when (it.kind) {
                    MoveKind.LANE -> body.changeLane(now, it.lane)
                    MoveKind.JUMP -> body.jump(now)
                    MoveKind.DUCK -> body.duck(now)
                }
            }
        }
        return Run(LONGEST_MS / 1000.0, causes)
    }

    private fun causeOf(thing: RunnerObject, bot: RunnerBot): String {
        val name = if (thing.speed != null) "oncoming ${thing.kind}" else "${thing.kind}"
        return if (bot.hasOverlooked(thing)) "$name overlooked" else if (thing.kind == ObjectKind.LOW || thing.kind == ObjectKind.HIGH) "$name badly timed" else "$name too late"
    }

    @Test
    fun `how long three lives last`() {
        val report = StringBuilder()
        val medians = HashMap<RunnerSpeed, Double>()
        for (speed in RunnerSpeed.entries) {
            val runs = (1..200).toList().parallelStream().map { runWithThreeLives(it, speed, RunnerSkill.MIDDLING) }.toList()
            val seconds = runs.map { it.seconds }.sorted()
            medians[speed] = seconds[100]
            val causes = runs.flatMap { it.causes }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }
            report.appendLine("$speed: median %.0f s, a quarter below %.0f, a quarter above %.0f, longest %.0f".format(seconds[100], seconds[50], seconds[150], seconds.last()))
            report.appendLine(causes.joinToString("\n") { "   %4d  %s".format(it.value, it.key) })
        }
        File("build/runner-feel.txt").writeText(report.toString())
        println(report)
        // Alone on the track. In a match with seven others and their pushes it is about two thirds of that
        assertTrue(medians.getValue(RunnerSpeed.EASY) in 130.0..210.0, "$medians")
        assertTrue(medians.getValue(RunnerSpeed.NORMAL) in 75.0..115.0, "$medians")
        assertTrue(medians.getValue(RunnerSpeed.HARD) in 50.0..80.0, "$medians")
    }

    @Test
    fun `about as hard with every number of lanes`() {
        val medians = LANE_COUNTS.associateWith { lanes ->
            RunnerSpeed.entries.map { speed ->
                (1..200).toList().parallelStream().map { runWithThreeLives(it, speed, RunnerSkill.MIDDLING, lanes).seconds }.toList().sorted()[100]
            }
        }
        val report = medians.entries.joinToString("\n") { (lanes, seconds) -> "$lanes lanes: " + RunnerSpeed.entries.zip(seconds).joinToString { (speed, median) -> "$speed %.0f s".format(median) } }
        File("build/runner-feel-lanes.txt").writeText(report)
        println(report)
        val usual = medians.getValue(LANES)
        for ((lanes, seconds) in medians) for ((median, normal) in seconds.zip(usual)) assertTrue(median / normal in 0.7..1.8, "$lanes lanes\n$report")
    }

    private companion object {
        const val LONGEST_MS = 300_000L
    }
}
