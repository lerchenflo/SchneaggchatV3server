package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.EndReason
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.FeedType
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.IoBotLevel
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.IoMode
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.IoSeat
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.IoSettings
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.IoTuning
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.RespawnMode
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.RoundResult
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.SchneaggIoRound
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.TickResult
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.ZoneMode
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.bot.BotSkill
import org.junit.jupiter.api.Test
import java.lang.management.ManagementFactory
import kotlin.math.floor
import kotlin.math.sqrt
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Plays whole rounds with bots only and checks that they are fair, end properly and stay fast. */
class SchneaggIoSimulationTest {

    private class Setup(val name: String, val teams: Int, val teamSize: Int, val settings: IoSettings) {
        val seats = List(teams * teamSize) { IoSeat(userId = null, team = it / teamSize) }
    }

    /** What one round looked like. */
    private class PlayedRound(
        val setup: Setup,
        val seconds: Double,
        val result: RoundResult,
        val winnerSlices: List<Int>,
        val feed: List<FeedType>,
        val firstDeathSecond: Double?,
        val landShare: Double,
        val stuckSnails: Int,
        val winnerSkills: List<BotSkill>,
    )

    /** Counts snails that stay on one tile for too long. */
    private class StuckWatch {
        private val lastTile = mutableMapOf<Int, Pair<Int, Int>>()
        private val sinceTick = mutableMapOf<Int, Long>()
        val stuckSlots = mutableSetOf<Int>()

        fun look(tick: TickResult) = tick.snails.forEach { snail ->
            val tile = floor(snail.x).toInt() to floor(snail.y).toInt()
            if (lastTile.put(snail.slot, tile) != tile) sinceTick[snail.slot] = tick.tick
            if (tick.tick - sinceTick.getValue(snail.slot) > STUCK_TICKS) stuckSlots.add(snail.slot)
        }
    }

    private val setups = listOf(
        Setup("2 teams of 2", 2, 2, IoSettings()),
        Setup("2 teams of 4", 2, 4, IoSettings()),
        Setup("4 teams of 2", 4, 2, IoSettings(teamCount = 4, zone = ZoneMode.CLOSE_COMPLETELY)),
        Setup("solo with 4", 4, 1, IoSettings(mode = IoMode.SOLO)),
        Setup("classic solo with 8", 8, 1, IoSettings(mode = IoMode.SOLO, zone = ZoneMode.OFF, respawn = RespawnMode.FREE, roundSeconds = 300)),
    )

    @Test
    fun `200 bot rounds are fair and end properly`() {
        val rounds = setups.flatMap { setup -> (1..ROUNDS_PER_SETUP).toList().parallelStream().map { play(setup, seed = it.toLong()) }.toList() }
        setups.forEach { setup -> printReport(setup.name, rounds.filter { it.setup == setup }) }

        val feed = rounds.flatMap { it.feed }
        val ownFaults = feed.count { it == FeedType.SELF_CRASH || it == FeedType.ZONE_DEATH }
        assertTrue(feed.count { it == FeedType.TRAIL_CUT } > 4 * ownFaults, "bots die mostly by being cut")
        assertTrue(rounds.all { it.result.reason != EndReason.ABORTED })
        assertTrue(rounds.count { it.result.winnerTeam == null } <= rounds.size / 20, "draws are rare")
        assertTrue(rounds.sumOf { it.stuckSnails } <= rounds.size / 20, "bots don't get stuck")
        assertTrue(rounds.count { round -> round.result.teamResults.none { it.isAlive } } <= rounds.size / 50, "all snails rarely die together")
        assertTrue(medianSeconds(rounds.filter { it.setup == setups.first() }) > 110, "small rounds use most of their time")
        setups.forEach { setup -> assertFairSlices(rounds.filter { it.setup == setup }) }
    }

    @Test
    fun `the bot level decides how good all bots are`() {
        val skillsOf = IoBotLevel.entries.associateWith { level -> SchneaggIoRound(setups[1].seats, IoSettings(botLevel = level), seed = 1, startsAt = 0).botSkills }
        assertEquals(setOf(BotSkill.EASY), skillsOf.getValue(IoBotLevel.EASY).toSet())
        assertEquals(BotSkill.entries.toSet(), skillsOf.getValue(IoBotLevel.MEDIUM).toSet())
        assertEquals(setOf(BotSkill.HARD), skillsOf.getValue(IoBotLevel.HARD).toSet())
        for (level in listOf(IoBotLevel.EASY, IoBotLevel.HARD)) {
            val setup = Setup("solo with 4, $level", 4, 1, IoSettings(mode = IoMode.SOLO, botLevel = level))
            val rounds = (1..ROUNDS_PER_SETUP).toList().parallelStream().map { play(setup, seed = it.toLong()) }.toList()
            printReport(setup.name, rounds)
            assertTrue(rounds.sumOf { it.stuckSnails } <= rounds.size / 20)
        }
    }

    @Test
    fun `a tick with 8 snails takes a small part of its time`() {
        val setup = setups[1]
        play(setup, seed = 1) // warms up the JVM
        val round = SchneaggIoRound(setup.seats, setup.settings, seed = 2, startsAt = 0)
        val ticks = generateSequence(IoTuning.TICK_MILLIS) { it + IoTuning.TICK_MILLIS }.takeWhile { round.result == null }
            .map { now -> cpuMillis { round.tick(now) } }.toList().sorted()
        println("tick ms with 8 snails: average %.2f, 99%% %.2f, slowest %.2f".format(ticks.average(), ticks[ticks.size * 99 / 100], ticks.last()))
        assertTrue(ticks[ticks.size * 99 / 100] < IoTuning.TICK_MILLIS / 4.0)
    }

    /** CPU time, so other work on the machine doesn't count. */
    private fun cpuMillis(work: () -> Unit): Double {
        val threads = ManagementFactory.getThreadMXBean()
        val before = threads.currentThreadCpuTime
        work()
        return (threads.currentThreadCpuTime - before) / 1_000_000.0
    }

    /** No slice wins more often than chance allows (4 standard deviations). */
    private fun assertFairSlices(rounds: List<PlayedRound>) {
        val chance = 1.0 / rounds.first().setup.teams
        val limit = rounds.size * chance + 4 * sqrt(rounds.size * chance * (1 - chance))
        winsPerSlice(rounds).forEach { (slice, wins) -> assertTrue(wins <= limit, "slice $slice won $wins of ${rounds.size}") }
    }

    private fun play(setup: Setup, seed: Long): PlayedRound {
        val round = SchneaggIoRound(setup.seats, setup.settings, seed, startsAt = 0)
        val feed = mutableListOf<FeedType>()
        val stuckWatch = StuckWatch()
        var firstDeathAt: Long? = null
        var now = 0L
        while (round.result == null) {
            now += IoTuning.TICK_MILLIS
            check(now <= round.endsAt + IoTuning.TICK_MILLIS) { "Round with seed $seed never ended" }
            val tick = round.tick(now)
            feed += tick.feed.map { it.type }
            stuckWatch.look(tick)
            if (firstDeathAt == null && tick.feed.any { it.type in DEATHS }) firstDeathAt = now
        }
        val result = round.result!!
        return PlayedRound(
            setup = setup,
            seconds = now / 1000.0,
            result = result,
            winnerSlices = round.slots.filter { it.team == result.winnerTeam }.map { it.slice },
            feed = feed,
            firstDeathSecond = firstDeathAt?.let { it / 1000.0 },
            landShare = result.results.sumOf { it.landTiles }.toDouble() / round.map.regions.sumOf { it.claimableTiles },
            stuckSnails = stuckWatch.stuckSlots.size,
            winnerSkills = round.botSkills.filterIndexed { slot, _ -> round.slots[slot].team == result.winnerTeam },
        )
    }

    private fun medianSeconds(rounds: List<PlayedRound>): Double = rounds.map { it.seconds }.sorted()[rounds.size / 2]

    private fun printReport(name: String, rounds: List<PlayedRound>) {
        val lengths = rounds.map { it.seconds }
        val feed = rounds.flatMap { it.feed }.groupingBy { it }.eachCount().toSortedMap()
        val wins = rounds.groupingBy { it.result.winnerTeam }.eachCount().toSortedMap(nullsLast())
        println("== $name: ${rounds.size} rounds")
        println("length s: min ${lengths.min()}, median ${medianSeconds(rounds)}, average %.0f, max ${lengths.max()}".format(lengths.average()))
        println("end: ${rounds.groupingBy { it.result.reason }.eachCount()}, wins per team $wins, wins per slice ${winsPerSlice(rounds)}, " +
            "wins per skill ${rounds.flatMap { it.winnerSkills }.groupingBy { it }.eachCount().toSortedMap()}")
        println("events per round: " + feed.map { (type, count) -> "$type %.1f".format(count.toDouble() / rounds.size) }.joinToString())
        println(
            "first death s %.0f, land share %.2f, stuck snails ${rounds.sumOf { it.stuckSnails }}".format(
                rounds.mapNotNull { it.firstDeathSecond }.average(), rounds.map { it.landShare }.average(),
            ),
        )
    }

    private fun winsPerSlice(rounds: List<PlayedRound>): Map<Int, Int> =
        rounds.flatMap { it.winnerSlices }.groupingBy { it }.eachCount().toSortedMap()

    private companion object {
        const val ROUNDS_PER_SETUP = 40
        const val STUCK_TICKS = 45L
        val DEATHS = setOf(FeedType.TRAIL_CUT, FeedType.ENCLOSED, FeedType.SELF_CRASH, FeedType.ZONE_DEATH)
    }
}
