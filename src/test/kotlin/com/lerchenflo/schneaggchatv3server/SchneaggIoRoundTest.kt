package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.EndReason
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.ExtraState
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.ExtraType
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.FeedType
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.IoMode
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.IoSeat
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.IoSettings
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.IoSlot
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.IoTuning
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.RespawnMode
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.SchneaggIoRound
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.TickResult
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.ZoneMode
import org.junit.jupiter.api.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A whole round from the outside: start, control, reports and end. */
class SchneaggIoRoundTest {

    private val startsAt = 1_000_000L

    /** Anna and a bot against two bots. */
    private val seats = listOf(IoSeat("anna", 0), IoSeat(null, 0), IoSeat(null, 1), IoSeat(null, 1))

    private fun round(seats: List<IoSeat> = this.seats, settings: IoSettings = IoSettings(), seed: Long = 5) =
        SchneaggIoRound(seats, settings, seed, startsAt)

    private fun ticks(from: Long = startsAt) = generateSequence(from + IoTuning.TICK_MILLIS) { it + IoTuning.TICK_MILLIS }

    private fun playToEnd(round: SchneaggIoRound): List<TickResult> =
        ticks().takeWhile { round.result == null }.map(round::tick).toList()

    @Test
    fun `the same seed and input give the same round`() {
        assertEquals(playToEnd(round(seed = 5)), playToEnd(round(seed = 5)))
        assertNotEquals(playToEnd(round(seed = 5)), playToEnd(round(seed = 6)))
    }

    @Test
    fun `nothing moves before the start and nobody dies in the first seconds`() {
        val round = round()
        val before = round.snapshot()
        round.tick(startsAt - 1_000)
        assertEquals(before.snails, round.snapshot().snails)

        val protected = ticks().takeWhile { it < round.protectionUntil }.map(round::tick).toList()
        assertTrue(protected.all { tick -> tick.snails.size == 4 && tick.snails.all { it.isProtected } })
    }

    @Test
    fun `a snapshot plus the following ticks equals a later snapshot`() {
        val round = round()
        ticks().take(300).forEach { round.tick(it) }
        val board = ReceivedBoard(round)
        ticks(startsAt + 300 * IoTuning.TICK_MILLIS).takeWhile { round.result == null }.take(900).forEach { board.receive(round.tick(it)) }

        assertEquals(ReceivedBoard(round), board)
    }

    /** What a client knows after a snapshot and the ticks behind it. */
    private class ReceivedBoard(round: SchneaggIoRound) {
        private val snapshot = round.snapshot()
        private val owners = snapshot.owners.flatMap { run -> List(run.length) { run.start + it to run.ownerSlot } }.toMap().toMutableMap()
        private val trails = snapshot.trails.associate { it.slot to it.tiles }.toMutableMap()
        private val regionOwners = snapshot.regionOwners.associate { it.regionId to it.team }.toMutableMap()
        private var scores = snapshot.scores
        private var extras = snapshot.extras

        fun receive(tick: TickResult) {
            tick.clearedTrails.forEach(trails::remove)
            tick.addedTrails.forEach { trails[it.slot] = trails[it.slot].orEmpty() + it.tiles }
            tick.ownerChanges.forEach { run -> repeat(run.length) { owners[run.start + it] = run.ownerSlot } }
            tick.regionOwners?.forEach { if (it.team < 0) regionOwners.remove(it.regionId) else regionOwners[it.regionId] = it.team }
            tick.scores?.let { scores = it }
            extras = ExtraState(tick.pickups ?: extras.pickups, tick.held ?: extras.held, tick.effects ?: extras.effects)
        }

        private fun state() = listOf(owners, trails, regionOwners, scores, extras)

        override fun equals(other: Any?) = other is ReceivedBoard && state() == other.state()

        override fun hashCode() = state().hashCode()

        override fun toString() = state().toString()
    }

    @Test
    fun `extras lie there from the start, unless they are switched off`() {
        val slots = seats.size
        val types = round().snapshot().extras.pickups.groupingBy { it.type }.eachCount()
        assertEquals(ExtraType.entries.associateWith { slots }, types, "one of each for every slice")
        assertFalse(round().useExtra(slot = 0, now = startsAt), "nothing in the hand")

        val without = round(settings = IoSettings(extras = false))
        val nothing = ExtraState(emptyList(), emptyList(), emptyList())
        assertEquals(nothing, without.snapshot().extras)
        assertTrue(playToEnd(without).all { it.pickups == null && it.held == null && it.effects == null })
    }

    @Test
    fun `a human steers only the own living snail with a real angle`() {
        val round = round()

        assertTrue(round.steer(slot = 0, angle = PI / 2))
        ticks().take(20).forEach { round.tick(it) }
        assertEquals(PI / 2, round.snapshot().snails.first { it.slot == 0 }.angle, 1e-9)

        assertFalse(round.steer(slot = 0, angle = Double.NaN))
        assertFalse(round.steer(slot = 1, angle = 0.0), "a bot's snail")
        assertFalse(round.steer(slot = 9, angle = 0.0), "no such snail")
    }

    @Test
    fun `a bot steers while the human is away and stops when they are back`() {
        val round = round()
        round.steer(slot = 0, angle = 0.0)
        ticks().take(10).forEach { round.tick(it) }

        round.setStandIn(slot = 0, isStandIn = true)
        val takenOver = round.tick(startsAt + 11 * IoTuning.TICK_MILLIS)
        assertEquals(listOf(true, false, false, false), takenOver.slots?.map { it.standIn })
        assertFalse(round.steer(slot = 0, angle = 0.0))
        val angles = ticks(startsAt + 11 * IoTuning.TICK_MILLIS).take(60).map { now -> round.tick(now).snails.first().angle }.toList()
        assertTrue(angles.any { abs(it) > 0.1 })

        round.setStandIn(slot = 0, isStandIn = false)
        assertTrue(round.steer(slot = 0, angle = 0.0))
        assertNotNull(round.tick(startsAt + 72 * IoTuning.TICK_MILLIS).slots)
        assertNull(round.tick(startsAt + 73 * IoTuning.TICK_MILLIS).slots)
    }

    @Test
    fun `the last living team wins`() {
        val round = round()
        val last = playToEnd(round).last()
        val result = assertNotNull(last.roundEnd)

        assertEquals(EndReason.LAST_TEAM, result.reason)
        assertTrue(last.feed.any { it.type == FeedType.TEAM_OUT })
        assertEquals(result.winnerTeam, result.teamResults.single { it.isAlive }.team)
        assertEquals(result.teamResults.map { it.score }, listOf(0, 1).map { team -> result.results.filter { seats[it.slot].team == team }.sumOf { it.points } })
        assertEquals(result, round.result)
    }

    @Test
    fun `the round ends at the timer when more teams live`() {
        val humans = List(2) { IoSeat("user$it", it) }
        val round = round(humans, IoSettings(mode = IoMode.SOLO, zone = ZoneMode.OFF, roundSeconds = 10, bots = 0))
        round.snapshot().snails.forEach { round.steer(it.slot, it.angle + PI) } // away from each other, up to the edge

        val last = playToEnd(round).last()

        assertEquals(EndReason.TIMER, last.roundEnd?.reason)
        assertTrue(assertNotNull(last.roundEnd).teamResults.all { it.isAlive })
    }

    @Test
    fun `an aborted round has no winner and stays over`() {
        val round = round()
        ticks().take(100).forEach { round.tick(it) }
        val result = round.abort()

        assertEquals(EndReason.ABORTED, result.reason)
        assertNull(result.winnerTeam)
        assertEquals(result, round.tick(startsAt + 101 * IoTuning.TICK_MILLIS).roundEnd)
        assertEquals(result, round.abort())
    }

    private val botTakeover = IoSettings(respawn = RespawnMode.BOT)

    private fun SchneaggIoRound.isAlive(slot: Int) = snapshot().snails.any { it.slot == slot }

    private fun SchneaggIoRound.slotOf(player: String) = slots.single { it.userId == player }

    /** Everybody drives straight on, which kills sooner or later. [check] sees every tick with the slots before it. */
    private fun driveIntoDeath(round: SchneaggIoRound, check: (before: List<IoSlot>, tick: TickResult) -> Unit) {
        ticks().takeWhile { round.result == null }.forEach { now ->
            val before = round.slots
            before.filter { it.userId != null }.forEach { round.steer(it.slot, angle = 0.0) }
            check(before, round.tick(now))
        }
    }

    @Test
    fun `a dead player goes on as a living bot of the own team with everything it has`() {
        var takeovers = 0
        repeat(20) { seed ->
            val round = round(settings = botTakeover, seed = seed.toLong())
            var scores = round.snapshot().scores
            driveIntoDeath(round) { before, tick ->
                tick.feed.filter { it.type == FeedType.BOT_TAKEN }.forEach { taken ->
                    takeovers++
                    val (old, new) = before[taken.by!!] to round.slots[taken.slot!!]
                    assertEquals("anna", old.userId)
                    assertEquals("anna", new.userId)
                    assertTrue(before[new.slot].isBot && round.slots[old.slot].isBot)
                    assertEquals(old.team, new.team)
                    assertFalse(round.isAlive(old.slot))
                    assertTrue(tick.snails.single { it.slot == new.slot }.isProtected)
                    assertEquals(round.slots, tick.slots)
                    assertTrue(round.snapshot().scores[new.slot].points >= scores[new.slot].points, "keeps the bot's points")
                    assertTrue(round.steer(new.slot, angle = 1.0))
                    assertFalse(round.steer(old.slot, angle = 1.0))
                }
                scores = round.snapshot().scores
            }
        }
        assertTrue(takeovers > 0)
    }

    @Test
    fun `everybody gets an own bot, and without one left players are out`() {
        val solo = listOf(IoSeat("anna", 0), IoSeat("ben", 1), IoSeat("cleo", 2), IoSeat(null, 3), IoSeat(null, 4))
        var takeovers = 0
        repeat(20) { seed ->
            val round = round(solo, IoSettings(mode = IoMode.SOLO, respawn = RespawnMode.BOT), seed.toLong())
            driveIntoDeath(round) { _, tick ->
                takeovers += tick.feed.count { it.type == FeedType.BOT_TAKEN }
                assertEquals(listOf("anna", "ben", "cleo"), round.slots.mapNotNull { it.userId }.sorted())
            }
            assertNotEquals(EndReason.ABORTED, round.result?.reason)
        }
        assertTrue(takeovers > 20, "several per round: $takeovers")
    }

    @Test
    fun `a stand-in is no bot to take over, and nobody takes one while away`() {
        val people = listOf(IoSeat("anna", 0), IoSeat("ben", 0), IoSeat("cleo", 1), IoSeat("dora", 1))
        val withoutBots = round(people, botTakeover)
        withoutBots.setStandIn(slot = 1, isStandIn = true)
        driveIntoDeath(withoutBots) { _, tick -> assertTrue(tick.feed.none { it.type == FeedType.BOT_TAKEN }) }

        val away = round(settings = botTakeover)
        away.setStandIn(away.slotOf("anna").slot, isStandIn = true)
        assertTrue(playToEnd(away).none { tick -> tick.feed.any { it.type == FeedType.BOT_TAKEN } })
    }

    @Test
    fun `without the setting nobody takes over a bot`() {
        repeat(5) { seed -> driveIntoDeath(round(seed = seed.toLong())) { _, tick -> assertTrue(tick.feed.none { it.type == FeedType.BOT_TAKEN }) } }
    }
}
