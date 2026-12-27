package com.lerchenflo.schneaggchatv3server.games.live.schneaggio

import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.bot.BotBrain
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.bot.BotSenses
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.bot.BotSkill
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.map.ExtraSpots
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.map.IoMap
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.map.MapGenerator
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.map.MapPoint
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim.Drive
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim.Extras
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim.Homes
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim.Lives
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim.Pose
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim.Scoring
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim.Snail
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim.World
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim.ZoneKeeper
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim.ZonePhase
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim.ZonePlan
import kotlin.random.Random

/**
 * One round of Schneagg.io from the start to the result. Pure game logic: the caller brings the time and the seed,
 * calls [tick] every [IoTuning.TICK_MILLIS] and sends out what it returns. Not thread-safe, the caller locks.
 *
 * [seats] are sorted by team (see [SeatPlanner.plan]); a seat's index is its slot. Same input, same round.
 */
class SchneaggIoRound(seats: List<IoSeat>, private val settings: IoSettings, seed: Long, val startsAt: Long) {
    val teamCount: Int = seats.maxOf { it.team } + 1
    val map: IoMap = MapGenerator.generate(seed, seats.size, settings.mapSize.sizeModifier)
    val protectionUntil: Long = startsAt + IoTuning.START_PROTECTION_MILLIS
    val endsAt: Long = startsAt + settings.roundSeconds * 1000L

    private val random = Random(seed)
    private val zonePlan = ZonePlan.create(settings.zone, map.radius, startsAt, roundMillis = endsAt - startsAt)
    val zonePhases: List<ZonePhase> get() = zonePlan.phases

    var slots: List<IoSlot> = createSlots(seats)
        private set

    private val world = World(map, slots.map(::createSnail), teamCount)
    private val zone = ZoneKeeper(world, zonePlan)
    private val homes = Homes(world, zonePlan)
    private val lives = Lives(world, homes, settings.respawn)
    private val extras = Extras(world, if (settings.extras) ExtraSpots.choose(map, Random(seed)) else emptyMap())
    private val drive = Drive(world, lives, zone, extras)
    private val scoring = Scoring(world, startsAt)

    /** How well the bot of each slot plays. */
    val botSkills: List<BotSkill> = BotSkill.deal(slots, settings.botLevel, random)

    /** Every slot has one: it steers bots and stands in for disconnected humans. */
    private val brains = createBrains()

    private var tickNumber = 0L
    private var lastTickAt = startsAt
    private var lastScores = scoring.rows()
    private var regionChanges: List<RegionOwner> = emptyList()
    private var haveSlotsChanged = false
    private var lastExtras = ExtraState(emptyList(), emptyList(), emptyList())

    /** Set when the round is over. */
    var result: RoundResult? = null
        private set

    init {
        homes.placeStartHomes()
        extras.advance(startsAt)
        world.changes.drain()
    }

    /** Heading a human wants, in radians, and where their app has the snail (null: it doesn't tell). False when the snail is dead, a bot steers it or the angle is no number. */
    fun steer(slot: Int, angle: Double, position: MapPoint? = null): Boolean {
        val snail = world.snails.getOrNull(slot) ?: return false
        if (!snail.isAlive || isSteeredByBot(slots[slot]) || !angle.isFinite()) return false
        snail.targetAngle = angle
        if (position != null && lastTickAt > startsAt) snail.reportedPath.report(snail.pose, position)
        return true
    }

    /** False when the snail is dead or holds nothing it can use. */
    fun useExtra(slot: Int, now: Long): Boolean = result == null && world.snails[slot].let { it.isAlive && extras.use(it, now) }

    /** Lets a bot steer for a human who lost the connection, until they are back. */
    fun setStandIn(slot: Int, isStandIn: Boolean) {
        val current = slots[slot]
        if (current.isBot || current.standIn == isStandIn) return
        slots = slots.map { if (it.slot == slot) it.copy(standIn = isStandIn) else it }
        world.snails[slot].reportedPath.reset()
        haveSlotsChanged = true
    }

    /** Moves the round to [now]. Before [startsAt] and after the end nothing changes any more. */
    fun tick(now: Long): TickResult {
        if (now >= startsAt && result == null) advance(now)
        return report()
    }

    /** Ends the round without a winner. */
    fun abort(): RoundResult = result ?: scoring.result(EndReason.ABORTED, candidates = emptyList(), teamsInGame()).also { result = it }

    fun snapshot(): RoundSnapshot = RoundSnapshot(
        tick = tickNumber,
        owners = world.ownerRuns(),
        frozenRadius = world.zoneRadius.takeIf { it.isFinite() },
        trails = world.snails.filter { it.trail.isNotEmpty() }.map { TrailTiles(it.slot, it.trail.toList()) },
        snails = snailRows(),
        scores = scoring.rows(),
        regionOwners = scoring.ownedRegions(),
        extras = extras.state(),
        slots = slots,
        dead = world.snails.filter { !it.isAlive }.map { DeadRow(it.slot, it.respawnAt) },
    )

    private fun advance(now: Long) {
        val teamsBefore = teamsInGame()
        val isPhaseEnd = zone.advance(now)
        lives.respawnDueSnails(now)
        extras.advance(now)
        steerBots(now)
        val steeredByPlayers = slots.filter { !isSteeredByBot(it) && world.snails[it.slot].isAlive }
        drive.moveAll(now, millis = (now - lastTickAt).coerceIn(0, IoTuning.MAX_STEP_MILLIS))
        if (settings.respawn == RespawnMode.BOT) steeredByPlayers.filter { !world.snails[it.slot].isAlive }.forEach { takeOverBot(it, now) }
        homes.replaceLostHomes(now, isPhaseEnd)
        lastTickAt = now
        regionChanges = scoring.updateRegionOwners()
        scoring.payIncomeWhenDue(now)
        result = judge(now, teamsBefore)
    }

    private fun steerBots(now: Long) {
        world.snails.filter { it.isAlive && isSteeredByBot(slots[it.slot]) }.forEach { snail ->
            val brain = brains[snail.slot]
            snail.targetAngle = brain.steer(now)
            if (brain.isThreatened && snail.held?.type == ExtraType.BOOST) extras.use(snail, now)
        }
    }

    /** The player of the dead snail [lost] goes on as a bot, with everything that bot has. Without a bot left they are out. */
    private fun takeOverBot(lost: IoSlot, now: Long) {
        val bot = slots.filter { it.isBot && (settings.mode == IoMode.SOLO || it.team == lost.team) && world.snails[it.slot].isAlive }.randomOrNull(random) ?: return
        giveBot(bot.slot, checkNotNull(lost.userId), now)
        world.changes.happened(FeedEvent(FeedType.BOT_TAKEN, slot = bot.slot, by = lost.slot))
    }

    /** Living bots, best first. */
    fun botSlotsByRank(): List<IoSlot> = slots.filter { it.isBot && world.snails[it.slot].isAlive }.sortedByDescending { world.snails[it.slot].points }

    /** The bot in [slot] is [userId] from now on. An old snail of the same player becomes a bot. */
    fun giveBot(slot: Int, userId: String, now: Long) {
        slots = slots.map {
            when {
                it.slot == slot -> it.copy(userId = userId)
                it.userId == userId -> it.copy(userId = null, standIn = false)
                else -> it
            }
        }
        haveSlotsChanged = true
        world.snails[slot].apply {
            targetAngle = pose.angle
            reportedPath.reset()
            protectedUntil = maxOf(protectedUntil, now + IoTuning.RESPAWN_PROTECTION_MILLIS)
        }
    }

    /** Null while the round goes on. When the last teams die together, the best of them wins. */
    private fun judge(now: Long, teamsBefore: List<Int>): RoundResult? {
        val teams = teamsInGame()
        val candidates = teams.ifEmpty { teamsBefore }
        return when {
            teams.size <= 1 -> scoring.result(EndReason.LAST_TEAM, candidates, teams)
            now >= endsAt -> scoring.result(EndReason.TIMER, candidates, teams)
            else -> null
        }
    }

    private fun report(): TickResult {
        val changes = world.changes.drain()
        val scores = scoring.rows()
        val extraState = extras.state()
        return TickResult(
            tick = tickNumber++,
            snails = snailRows(),
            clearedTrails = changes.clearedTrails,
            addedTrails = changes.addedTrails,
            ownerChanges = world.ownerRuns(changes.changedTiles),
            scores = scores.takeIf { it != lastScores },
            regionOwners = regionChanges.takeIf { it.isNotEmpty() },
            pickups = extraState.pickups.takeIf { it != lastExtras.pickups },
            held = extraState.held.takeIf { it != lastExtras.held },
            effects = extraState.effects.takeIf { it != lastExtras.effects },
            slots = slots.takeIf { haveSlotsChanged },
            feed = changes.feed,
            roundEnd = result,
        ).also {
            lastScores = scores
            lastExtras = extraState
            regionChanges = emptyList()
            haveSlotsChanged = false
        }
    }

    private fun teamsInGame(): List<Int> = (0 until teamCount).filter(lives::isTeamInGame)

    private fun snailRows(): List<SnailRow> = world.snails.filter { it.isAlive }
        .map { SnailRow(it.slot, it.pose.x, it.pose.y, it.pose.angle, it.isProtected(lastTickAt), it.isBoosted) }

    private fun isSteeredByBot(slot: IoSlot): Boolean = slot.isBot || slot.standIn

    /** Teams get neighbouring slices, starting at a random one. */
    private fun createSlots(seats: List<IoSeat>): List<IoSlot> {
        val firstSlice = random.nextInt(seats.size)
        return seats.mapIndexed { index, seat ->
            IoSlot(
                slot = index,
                userId = seat.userId,
                standIn = false,
                team = seat.team,
                shade = seats.take(index).count { it.team == seat.team },
                slice = (firstSlice + index) % seats.size,
            )
        }
    }

    private fun createSnail(slot: IoSlot): Snail {
        val spawn = map.spawnPoint(slot.slice)
        return Snail(slot.slot, slot.team, slot.slice, Pose(spawn.x, spawn.y, spawn.angleTo(map.geometry.middle)))
            .apply { protectedUntil = protectionUntil }
    }

    private fun createBrains(): List<BotBrain> {
        val senses = BotSenses(world, zonePlan, settings.respawn)
        return world.snails.map { BotBrain(senses, it, botSkills[it.slot], Random(random.nextLong())) }
    }
}
