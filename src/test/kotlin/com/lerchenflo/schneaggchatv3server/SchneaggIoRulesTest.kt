package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.EndReason
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.ExtraType
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.FeedEvent
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.FeedType
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.HeldExtra
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.IoTuning
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.OwnerRun
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.RegionOwner
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.RespawnMode
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.ZoneMode
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.bot.BotSenses
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.map.IoMap
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.map.IoRegion
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.map.MapPoint
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.map.RegionType
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.map.Ring
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.map.SliceGeometry
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.map.TileType
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim.Drive
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim.Extras
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim.Homes
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim.LandClaim
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim.Lives
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim.Movement
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim.Pose
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim.Scoring
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim.Snail
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim.World
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim.ZoneKeeper
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim.ZonePlan
import org.junit.jupiter.api.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The rules of Schneagg.io one by one, on a flat round board without obstacles unless a test adds one. */
class SchneaggIoRulesTest {

    private val geometry = SliceGeometry(radius = 20.0, sliceCount = 2)

    /** A board with one snail per entry in [teams]; all wait in the south until a test places them. */
    private inner class Board(
        vararg teams: Int,
        obstacles: Set<Int> = emptySet(),
        zone: ZoneMode = ZoneMode.OFF,
        respawn: RespawnMode = RespawnMode.OFF,
        spots: Map<ExtraType, List<List<Int>>> = emptyMap(),
    ) {
        val map = flatMap(obstacles)
        val world = World(map, teams.mapIndexed { slot, team -> Snail(slot, team, slice = slot % 2, Pose(22.5, 35.5, 0.0)) }, teams.max() + 1)
        private val zonePlan = ZonePlan.create(zone, map.radius, startsAt = 0, roundMillis = 100_000)
        val zoneKeeper = ZoneKeeper(world, zonePlan)
        val homes = Homes(world, zonePlan)
        val lives = Lives(world, homes, respawn)
        val extras = Extras(world, spots)
        private val drive = Drive(world, lives, zoneKeeper, extras)

        fun senses() = BotSenses(world, zonePlan, RespawnMode.OFF)

        fun snail(slot: Int) = world.snails[slot]

        fun give(slot: Int, columns: IntRange, rows: IntRange) = tiles(columns, rows).forEach { world.claimTile(it, slot) }

        fun trail(slot: Int, columns: IntRange, rows: IntRange) = tiles(columns, rows).forEach { world.extendTrail(snail(slot), it) }

        /** Slot 0's trail around columns 10 to 20 and rows 15 to 19, above its land in row 20. */
        fun openLoop() {
            give(0, 10..20, 20..20)
            trail(0, 10..10, 15..19)
            trail(0, 11..20, 15..15)
            trail(0, 20..20, 16..19)
        }

        /** Puts a snail on a tile so that its next step enters the tile to the right. */
        fun aimRight(slot: Int, column: Int, row: Int) = place(slot, Pose(column + 0.9, row + 0.5, 0.0))

        fun aimLeft(slot: Int, column: Int, row: Int) = place(slot, Pose(column + 0.1, row + 0.5, PI))

        fun place(slot: Int, pose: Pose) {
            snail(slot).pose = pose
            snail(slot).targetAngle = pose.angle
        }

        fun step(now: Long = 50_000) = drive.moveAll(now, IoTuning.TICK_MILLIS)

        fun hold(slot: Int, type: ExtraType) { snail(slot).held = HeldExtra(slot, type, expiresAt = 90_000) }

        fun pickupTiles(): List<Int> = extras.state().pickups.map { it.tile }

        fun feed(): List<FeedEvent> = world.changes.drain().feed
    }

    private fun tile(column: Int, row: Int) = row * geometry.size + column

    private fun tiles(columns: IntRange, rows: IntRange) = rows.flatMap { row -> columns.map { tile(it, row) } }

    private fun flatMap(obstacles: Set<Int> = emptySet()): IoMap {
        val distances = (0 until geometry.tileCount).map { geometry.middle.distanceTo(geometry.tileMiddle(it)) }
        return IoMap(
            geometry = geometry,
            sizeModifier = 1.0,
            regions = listOf(
                IoRegion(0, RegionType.HOME, Ring.OUTER, slice = 0, distances.count { it > CENTER_RADIUS && it <= geometry.radius }),
                IoRegion(1, RegionType.CENTER, Ring.CENTER, slice = null, distances.count { it <= CENTER_RADIUS }),
            ),
            tiles = distances.mapIndexed { index, distance ->
                if (distance > geometry.radius) TileType.VOID else if (index in obstacles) TileType.WATER else TileType.GRASS
            },
            regionIds = distances.map { if (it > geometry.radius) IoMap.NO_REGION else if (it <= CENTER_RADIUS) 1 else 0 }.toIntArray(),
        )
    }

    // Movement

    @Test
    fun `a snail turns the short way and not faster than allowed`() {
        val step = Movement.step(flatMap(), Pose(20.5, 20.5, 3.0), targetAngle = -3.0, millis = 10)

        assertEquals(3.0 + IoTuning.TURN_RATE * 0.01, step.pose.angle, 1e-9)
        assertEquals(IoTuning.SPEED * 0.01, step.pose.point.distanceTo(MapPoint(20.5, 20.5)), 1e-9)
    }

    @Test
    fun `a snail slides along an obstacle without turning along it`() {
        val wall = flatMap((15..25).map { tile(21, it) }.toSet())
        var pose = Pose(20.95, 20.5, 0.2)
        repeat(3) {
            val step = Movement.step(wall, pose, targetAngle = 0.2, millis = 66)
            assertTrue(step.isBlocked)
            assertEquals(20.95, step.pose.x, "exactly where it was")
            assertEquals(pose.y + sin(0.2) * IoTuning.SPEED * 0.066, step.pose.y, 1e-9, "not faster than the heading allows")
            assertEquals(0.2, step.pose.angle, 1e-9)
            pose = step.pose
        }
    }

    @Test
    fun `sliding enters tiles like driving does`() {
        val step = Movement.step(flatMap(setOf(tile(21, 20), tile(21, 21))), Pose(20.95, 20.95, PI / 4), targetAngle = PI / 4, millis = 66)

        assertEquals(listOf(tile(20, 21)), step.entered)
    }

    @Test
    fun `at a single corner the longer direction counts`() {
        val corner = flatMap(setOf(tile(21, 21)))
        fun slide(angle: Double) = Movement.step(corner, Pose(20.9, 20.9, angle), targetAngle = angle, millis = 66).pose

        assertEquals(20.9, slide(PI / 4 - 0.1).y)
        assertEquals(20.9, slide(PI / 4 + 0.1).x)
    }

    @Test
    fun `a snail in a corner stands still but turns`() {
        val step = Movement.step(flatMap(setOf(tile(21, 20), tile(20, 21))), Pose(20.95, 20.95, 0.5), targetAngle = 0.7, millis = 66)

        assertTrue(step.isBlocked)
        assertEquals(MapPoint(20.95, 20.95), step.pose.point)
        assertEquals(0.7, step.pose.angle, 1e-9)
    }

    @Test
    fun `driving over a corner enters the tile beside it`() {
        val step = Movement.step(flatMap(), Pose(20.95, 20.9, PI / 4), targetAngle = PI / 4, millis = 66)

        assertEquals(listOf(tile(21, 20), tile(21, 21)), step.entered)
    }

    // Claim

    @Test
    fun `leaving land starts a trail and coming back claims it`() {
        val board = Board(0, 1)
        board.give(0, 10..12, 20..20)
        board.aimRight(0, 12, 20)
        board.step()
        assertEquals(listOf(tile(13, 20)), board.snail(0).trail)

        board.aimLeft(0, 13, 20)
        board.step()
        assertTrue(board.snail(0).trail.isEmpty())
        assertEquals(4, board.world.landOf(0))
    }

    @Test
    fun `a closed loop claims the trail and everything inside, enemy land too`() {
        val board = Board(0, 1)
        board.give(1, 14..15, 17..18)
        board.openLoop()

        LandClaim(board.world).claim(board.snail(0))

        tiles(10..20, 15..20).forEach { assertEquals(0, board.world.ownerAt(it)) }
        assertEquals(11 * 6, board.world.landOf(0))
        assertEquals(0, board.world.landOf(1))
        assertTrue(board.snail(0).trail.isEmpty())
    }

    @Test
    fun `a claim leaves out obstacles, teammates' land and frozen tiles`() {
        val board = Board(0, 0, obstacles = setOf(tile(12, 17)))
        board.give(1, 15..15, 17..17)
        board.openLoop()
        board.world.zoneRadius = board.map.centerDistance(tile(11, 18))

        LandClaim(board.world).claim(board.snail(0))

        assertEquals(World.NOBODY, board.world.ownerAt(tile(12, 17)))
        assertEquals(1, board.world.ownerAt(tile(15, 17)))
        assertEquals(World.NOBODY, board.world.ownerAt(tile(11, 16)))
        assertEquals(0, board.world.ownerAt(tile(11, 18)))
    }

    @Test
    fun `an enemy trail inside a claim stays, only the head decides`() {
        val board = Board(0, 1)
        board.trail(1, 14..15, 17..17)
        board.openLoop()

        assertTrue(LandClaim(board.world).claim(board.snail(0)).isEmpty())
        assertEquals(tiles(14..15, 17..17), board.snail(1).trail)
    }

    // Deaths

    @Test
    fun `who drives over an enemy trail kills its owner, whose land stays`() {
        val board = Board(0, 1)
        board.give(1, 5..8, 20..20)
        board.trail(1, 14..14, 10..20)
        board.aimRight(0, 13, 15)

        board.step()

        assertFalse(board.snail(1).isAlive)
        assertTrue(board.snail(1).trail.isEmpty())
        assertEquals(4, board.world.landOf(1))
        assertEquals(1, board.snail(0).kills)
        assertEquals(IoTuning.KILL_POINTS, board.snail(0).points)
        assertEquals(listOf(FeedEvent(FeedType.TRAIL_CUT, slot = 1, by = 0), FeedEvent(FeedType.TEAM_OUT, team = 1)), board.feed())
    }

    @Test
    fun `a trail is cut on the cutter's own land too`() {
        val board = Board(0, 1)
        board.give(0, 5..15, 10..20)
        board.trail(1, 10..10, 8..22)
        board.aimRight(0, 9, 15)
        board.step()
        assertFalse(board.snail(1).isAlive)
        assertEquals(1, board.snail(0).kills)
    }

    @Test
    fun `who drives over the tile an enemy is on dies, on the enemy's land and beside it`() {
        for (hasLand in listOf(true, false)) {
            val board = Board(0, 1)
            if (hasLand) board.give(0, 5..15, 10..20)
            board.trail(1, 10..10, 8..14)
            board.place(0, Pose(10.1, 15.5, 0.0))
            board.place(1, Pose(10.5, 14.95, PI / 2))
            repeat(2) { board.step() }
            assertEquals(listOf(true, false), listOf(0, 1).map { board.snail(it).isAlive }, "land: $hasLand")
        }
    }

    @Test
    fun `with two trails the one who was there first dies, both when they came at once`() {
        val first = Board(0, 1)
        first.trail(0, 9..10, 15..15)
        first.place(0, Pose(10.1, 15.5, 0.0))
        first.place(1, Pose(10.5, 14.95, PI / 2))
        repeat(2) { first.step() }
        assertEquals(listOf(false, true), listOf(0, 1).map { first.snail(it).isAlive })

        val both = Board(0, 1)
        both.aimRight(0, 9, 15)
        both.aimLeft(1, 11, 15)
        repeat(2) { both.step() }
        assertEquals(listOf(false, false), listOf(0, 1).map { both.snail(it).isAlive })
    }

    @Test
    fun `a teammate or a protected snail may drive over the tile somebody is on`() {
        val team = Board(0, 0)
        team.place(0, Pose(10.1, 15.5, 0.0))
        team.place(1, Pose(10.5, 14.95, PI / 2))
        repeat(8) { team.step() }
        assertTrue(team.world.snails.all { it.isAlive })

        val protected = Board(0, 1)
        protected.give(0, 5..15, 10..20)
        protected.place(0, Pose(10.1, 15.5, 0.0))
        protected.place(1, Pose(10.5, 14.95, PI / 2))
        protected.snail(1).protectedUntil = 60_000
        repeat(2) { protected.step() }
        assertTrue(protected.snail(1).isAlive)
    }

    @Test
    fun `land claimed under a snail - its trail begins right there`() {
        val board = Board(0, 1)
        board.give(1, 5..15, 10..20)
        board.place(1, Pose(10.5, 15.5, 0.0))
        board.give(0, 5..15, 10..20)
        assertEquals(listOf(tile(10, 15)), board.snail(1).trail)
        repeat(8) { board.step() }
        assertEquals((10..13).map { tile(it, 15) }, board.snail(1).trail)
    }

    @Test
    fun `closing a loop fills free gaps of one or two tiles beside it, not of three`() {
        for ((width, isFilled) in listOf(1 to true, 2 to true, 3 to false)) {
            val board = Board(0, 1)
            board.openLoop()
            val land = 21 + width
            board.give(0, land..land + 1, 14..22)
            LandClaim(board.world).claim(board.snail(0))
            val gap = tiles(21 until land, 15..19)
            assertEquals(isFilled, gap.all { board.world.ownerAt(it) == 0 }, "$width")
            assertTrue(tiles(21 until land, 13..14).none { board.world.ownerAt(it) == 0 }, "only beside the new land")
            if (!isFilled) assertTrue(gap.none { board.world.ownerAt(it) == 0 })
        }
    }

    @Test
    fun `a gap is only free ground, and nobody in it is harmed`() {
        val water = tile(21, 16)
        val board = Board(0, 1, 0, obstacles = setOf(water))
        board.openLoop()
        board.give(2, 22..23, 14..22) // a teammate's land
        board.give(1, 21..21, 17..17)
        board.trail(1, 21..21, 18..19)
        board.place(1, Pose(21.5, 19.5, PI / 2))
        assertTrue(LandClaim(board.world).claim(board.snail(0)).isEmpty())
        assertEquals(World.NOBODY, board.world.ownerAt(water))
        assertEquals(1, board.world.ownerAt(tile(21, 17)), "enemy land stays")
        assertEquals(listOf(0, 0, 0), listOf(15, 18, 19).map { board.world.ownerAt(tile(21, it)) })
        assertTrue(board.snail(1).isAlive && board.world.hasTrail(tile(21, 18), 1))
        assertEquals(2, board.world.ownerAt(tile(22, 16)), "the teammate keeps the land")

        val frozen = Board(0, 1)
        frozen.openLoop()
        frozen.give(0, 22..23, 14..22)
        frozen.world.zoneRadius = 1.0
        LandClaim(frozen.world).claim(frozen.snail(0))
        assertEquals(World.NOBODY, frozen.world.ownerAt(tile(21, 16)))
    }

    @Test
    fun `a teammate's trail is harmless`() {
        val board = Board(0, 0, 1)
        board.trail(1, 14..14, 10..20)
        board.aimRight(0, 13, 15)

        board.step()

        assertTrue(board.snail(1).isAlive)
        assertEquals(0, board.snail(0).kills)
    }

    @Test
    fun `a protected snail can't be cut but can cut`() {
        val board = Board(0, 1)
        board.trail(0, 10..12, 15..15)
        board.trail(1, 14..14, 10..20)
        board.snail(1).protectedUntil = 60_000

        board.aimRight(0, 13, 15)
        board.step(now = 59_999)
        assertTrue(board.snail(1).isAlive)
        assertEquals(0, board.snail(0).kills)

        board.aimLeft(1, 11, 15)
        board.step(now = 59_999)
        assertFalse(board.snail(0).isAlive)
        assertEquals(1, board.snail(1).kills)
    }

    @Test
    fun `two snails that cut each other in the same step both die`() {
        val board = Board(0, 1)
        board.trail(0, 10..13, 15..15)
        board.trail(1, 12..12, 20..25)
        board.aimRight(0, 11, 22)
        board.aimLeft(1, 14, 15)

        board.step()

        assertTrue(board.world.snails.none { it.isAlive })
        assertEquals(listOf(1, 1), board.world.snails.map { it.kills })
    }

    @Test
    fun `a snail dies on its own trail, but not on its newest tiles`() {
        val board = Board(0, 1)
        board.trail(0, 10..14, 15..15)

        board.aimRight(0, 13, 15)
        board.step()
        assertTrue(board.snail(0).isAlive)

        board.aimRight(0, 9, 15)
        board.step()
        assertFalse(board.snail(0).isAlive)
        assertEquals(FeedType.SELF_CRASH, board.feed().first().type)
    }

    // Extras

    /** A boost lies in row 15, the next one in row 25. */
    private val boostSpots = mapOf(ExtraType.BOOST to listOf(listOf(tile(14, 15)), listOf(tile(14, 25))))

    @Test
    fun `driving over an extra takes it in place of the held one, the next comes later at another spot`() {
        val board = Board(0, 1, spots = boostSpots)
        board.extras.advance(50_000)
        assertEquals(listOf(tile(14, 15)), board.pickupTiles())
        board.hold(0, ExtraType.LANTERN)
        board.aimRight(0, 13, 15)
        board.step(now = 50_000)

        assertEquals(HeldExtra(0, ExtraType.BOOST, expiresAt = 50_000 + IoTuning.HELD_MILLIS), board.snail(0).held)
        board.extras.advance(50_000 + IoTuning.PICKUP_PAUSE_MILLIS - 1)
        assertTrue(board.pickupTiles().isEmpty())
        board.extras.advance(50_000 + IoTuning.PICKUP_PAUSE_MILLIS)
        assertEquals(listOf(tile(14, 25)), board.pickupTiles())
    }

    @Test
    fun `an extra nobody takes moves on, and none comes where the land is frozen`() {
        val board = Board(0, 1, spots = boostSpots)
        board.extras.advance(0)
        board.extras.advance(IoTuning.PICKUP_MILLIS)
        assertTrue(board.pickupTiles().isEmpty())
        board.extras.advance(IoTuning.PICKUP_MILLIS + IoTuning.PICKUP_PAUSE_MILLIS)
        assertEquals(listOf(tile(14, 25)), board.pickupTiles())

        board.world.zoneRadius = 2.0
        board.extras.advance(100_000)
        board.extras.advance(200_000)
        assertTrue(board.pickupTiles().isEmpty())
    }

    @Test
    fun `when two reach an extra at once the nearer one gets it`() {
        val board = Board(0, 1, spots = boostSpots)
        board.extras.advance(50_000)
        board.aimRight(0, 13, 15)
        board.place(1, Pose(15.05, 15.5, PI))
        board.step()

        assertNull(board.snail(0).held)
        assertEquals(ExtraType.BOOST, board.snail(1).held?.type)
    }

    @Test
    fun `a boost makes faster for its time and is used up`() {
        val board = Board(0, 1)
        board.place(0, Pose(10.5, 15.5, 0.0))
        board.hold(0, ExtraType.BOOST)
        assertTrue(board.extras.use(board.snail(0), now = 50_000))
        assertFalse(board.extras.use(board.snail(0), now = 50_000))
        board.step()
        assertEquals(10.5 + IoTuning.SPEED * IoTuning.BOOST_FACTOR * IoTuning.TICK_MILLIS / 1000, board.snail(0).pose.x, 1e-9)

        board.extras.advance(50_000 + IoTuning.BOOST_MILLIS - 1)
        assertTrue(board.snail(0).isBoosted)
        board.extras.advance(50_000 + IoTuning.BOOST_MILLIS)
        assertEquals(IoTuning.SPEED, board.snail(0).speed)
    }

    @Test
    fun `an unused extra runs out`() {
        val board = Board(0, 1)
        board.hold(0, ExtraType.LANTERN)
        board.extras.advance(89_999)
        assertTrue(board.snail(0).held != null)
        board.extras.advance(90_000)
        assertNull(board.snail(0).held)
    }

    @Test
    fun `an extra life costs only the trail, once`() {
        val board = Board(0, 1)
        fun cut() {
            board.trail(1, 14..14, 10..20)
            board.aimRight(0, 13, 15)
            board.step()
        }
        board.hold(1, ExtraType.EXTRA_LIFE)
        assertFalse(board.extras.use(board.snail(1), now = 50_000), "it works by itself")

        cut()
        assertTrue(board.snail(1).isAlive)
        assertTrue(board.snail(1).trail.isEmpty())
        assertEquals(0, board.snail(0).kills)
        assertEquals(listOf(FeedEvent(FeedType.EXTRA_SAVED, slot = 1, by = 0)), board.feed())

        cut()
        assertFalse(board.snail(1).isAlive)
    }

    @Test
    fun `who dies loses the effects and leaves the held extra behind`() {
        val board = Board(0, 1)
        board.trail(1, 14..14, 10..20)
        board.hold(1, ExtraType.BOOST)
        board.extras.use(board.snail(1), now = 50_000)
        board.hold(1, ExtraType.LANTERN)
        board.place(1, Pose(22.1, 35.5, 0.0))
        board.aimRight(0, 13, 15)
        board.step()

        val state = board.extras.state()
        assertEquals(listOf(ExtraType.LANTERN to tile(22, 35)), state.pickups.map { it.type to it.tile })
        assertTrue(state.held.isEmpty() && state.effects.isEmpty())
    }

    // Enclosed

    /** Slot 0's next step closes its loop, slot 1 drives inside it. */
    private fun Board.aimToClose() {
        openLoop()
        place(0, Pose(20.5, 19.9, PI / 2))
        place(1, Pose(14.5, 17.5, 0.0))
    }

    @Test
    fun `who is inside a loop when an enemy closes it dies at once`() {
        val board = Board(0, 1)
        board.give(1, 13..15, 17..17)
        board.give(1, 5..8, 20..20)
        board.aimToClose()
        board.step()
        assertFalse(board.snail(1).isAlive, "on own land too")
        assertTrue(board.snail(1).trail.isEmpty())
        assertEquals(4, board.world.landOf(1), "the land outside stays")
        assertEquals(listOf(1, IoTuning.KILL_POINTS), listOf(board.snail(0).kills, board.snail(0).points))
        assertEquals(listOf(FeedEvent(FeedType.ENCLOSED, slot = 1, by = 0), FeedEvent(FeedType.TEAM_OUT, team = 1)), board.feed())
    }

    @Test
    fun `teammates, protected snails and those outside live on when a loop is closed`() {
        val board = Board(0, 1, 0, 1)
        board.aimToClose()
        board.snail(1).protectedUntil = 60_000
        board.place(2, Pose(16.5, 17.5, 0.0))
        // On the land the loop began on
        board.place(3, Pose(12.5, 20.5, 0.0))
        board.step()
        assertTrue(board.world.snails.all { it.isAlive })
        assertEquals(0, board.world.ownerAt(tile(14, 17)))
        assertEquals(0, board.snail(0).kills)
        repeat(8) { board.step() }
        assertTrue(board.snail(1).trail.size > 1, "the protected one drives on with a trail")
    }

    @Test
    fun `an extra life saves once from being enclosed`() {
        val board = Board(0, 1)
        board.aimToClose()
        board.hold(1, ExtraType.EXTRA_LIFE)
        board.step()
        assertTrue(board.snail(1).isAlive)
        assertEquals(0, board.snail(0).kills)
        assertEquals(listOf(FeedEvent(FeedType.EXTRA_SAVED, slot = 1, by = 0)), board.feed())
    }

    @Test
    fun `who dies in a loop takes no extra any more and leaves the own one behind`() {
        val inside = tile(15, 17)
        val board = Board(0, 1, spots = mapOf(ExtraType.BOOST to listOf(listOf(inside))))
        board.aimToClose()
        board.aimRight(1, 14, 17)
        board.hold(1, ExtraType.LANTERN)
        board.extras.advance(50_000)
        board.step()
        val state = board.extras.state()
        assertTrue(state.held.isEmpty())
        assertEquals(setOf(ExtraType.BOOST, ExtraType.LANTERN), state.pickups.map { it.type }.toSet())
    }

    // Zone

    @Test
    fun `the zone shrinks in three phases and then stops`() {
        val plan = ZonePlan.create(ZoneMode.SHRINK_AND_STOP, mapRadius = 100.0, startsAt = 1_000, roundMillis = 100_000)

        assertEquals(listOf(9_000L to 26_000L, 34_000L to 51_000L, 59_000L to 76_000L), plan.phases.map { it.startAt to it.endAt })
        assertEquals(Double.POSITIVE_INFINITY, plan.radiusAt(8_999))
        assertEquals(100.0, plan.radiusAt(9_000), 1e-9)
        assertEquals(85.0, plan.radiusAt(17_500), 1e-9)
        assertEquals(70.0, plan.radiusAt(30_000), 1e-9)
        assertEquals(50.0, plan.nextRadius(30_000), 1e-9)
        assertEquals(30.0, plan.radiusAt(101_000), 1e-9)
    }

    @Test
    fun `the zone can close completely or stay away`() {
        val closing = ZonePlan.create(ZoneMode.CLOSE_COMPLETELY, mapRadius = 100.0, startsAt = 0, roundMillis = 100_000)
        val off = ZonePlan.create(ZoneMode.OFF, mapRadius = 100.0, startsAt = 0, roundMillis = 100_000)

        assertEquals(4, closing.phases.size)
        assertEquals(0.0, closing.radiusAt(100_000), 1e-9)
        assertTrue(off.phases.isEmpty())
        assertEquals(Double.POSITIVE_INFINITY, off.radiusAt(100_000))
    }

    @Test
    fun `outside the zone snails die, trails stay and land is frozen`() {
        val board = Board(0, 1, zone = ZoneMode.SHRINK_AND_STOP)
        board.give(0, 21..21, 3..3)
        board.place(0, Pose(21.5, 3.5, 0.0))
        board.trail(1, 21..21, 4..20)
        board.place(1, Pose(21.5, 20.5, 0.0))

        board.zoneKeeper.advance(FIRST_SHRINK_END)
        assertEquals(tiles(21..21, 4..20), board.snail(1).trail)
        board.step(FIRST_SHRINK_END)
        board.world.claimTile(tile(21, 3), 1)

        assertFalse(board.snail(0).isAlive)
        assertTrue(board.snail(1).isAlive)
        assertEquals(0, board.world.ownerAt(tile(21, 3)))
        assertTrue(FeedEvent(FeedType.ZONE_DEATH, slot = 0) in board.feed())
    }

    /** Slot 0's trail from its land in row 20 through the frozen north and back down to row 19. */
    private fun Board.loopThroughTheNorth() {
        trail(0, 18..18, 4..19)
        trail(0, 19..24, 4..4)
        trail(0, 24..24, 5..19)
        zoneKeeper.advance(FIRST_SHRINK_END)
    }

    @Test
    fun `a loop that goes through the frozen land counts inside the zone`() {
        val board = Board(0, 1, zone = ZoneMode.SHRINK_AND_STOP)
        board.give(0, 18..24, 20..20)
        board.loopThroughTheNorth()
        board.place(0, Pose(24.5, 19.9, PI / 2))
        board.step(FIRST_SHRINK_END)

        val (frozen, inside) = tiles(18..24, 4..19).partition(board.world::isFrozen)
        assertTrue(frozen.isNotEmpty() && inside.isNotEmpty())
        assertTrue(inside.all { board.world.ownerAt(it) == 0 })
        assertTrue(frozen.all { board.world.ownerAt(it) == World.NOBODY })
        assertTrue(board.snail(0).trail.isEmpty() && frozen.none { board.world.hasTrail(it, 0) })
    }

    @Test
    fun `a loop closes with the frozen land it began on`() {
        val board = Board(0, 1, zone = ZoneMode.SHRINK_AND_STOP)
        board.give(0, 18..24, 3..3)
        board.give(0, 24..24, 4..20)
        board.trail(0, 18..18, 4..20)
        board.trail(0, 19..23, 20..20)
        board.zoneKeeper.advance(FIRST_SHRINK_END)
        board.aimRight(0, 23, 20)
        board.step(FIRST_SHRINK_END)

        assertTrue(board.snail(0).isAlive && board.snail(0).trail.isEmpty())
        assertTrue(tiles(18..23, 4..20).filterNot(board.world::isFrozen).all { board.world.ownerAt(it) == 0 })
    }

    @Test
    fun `with all land frozen the trail becomes land at the new home`() {
        val board = Board(0, 1, zone = ZoneMode.SHRINK_AND_STOP)
        board.give(0, 18..24, 3..3)
        board.give(1, 10..11, 25..26)
        board.trail(0, 18..18, 4..20)
        val isPhaseEnd = board.zoneKeeper.advance(FIRST_SHRINK_END)
        board.homes.replaceLostHomes(FIRST_SHRINK_END, isPhaseEnd)
        val home = board.world.usableLandOf(0).toArray().first { board.world.teamAt(it - 1) != 0 }
        board.aimRight(0, home % geometry.size - 1, home / geometry.size)
        board.step(FIRST_SHRINK_END)

        assertTrue(board.snail(0).isAlive && board.snail(0).trail.isEmpty())
        assertTrue(tiles(18..18, 4..20).filterNot(board.world::isFrozen).all { board.world.ownerAt(it) == 0 })
    }

    @Test
    fun `a loop that is completely frozen gives nothing and is gone`() {
        val board = Board(0, 1, zone = ZoneMode.SHRINK_AND_STOP)
        board.give(0, 18..24, 4..4)
        board.trail(0, 18..18, 3..3)
        board.trail(0, 19..24, 3..3)
        board.zoneKeeper.advance(FIRST_SHRINK_END)
        val before = board.world.landOf(0)
        LandClaim(board.world).claim(board.snail(0))

        assertEquals(before, board.world.landOf(0))
        assertTrue(board.snail(0).trail.isEmpty())
    }

    @Test
    fun `computer players only go after the part of a trail inside the zone`() {
        val board = Board(0, 1, zone = ZoneMode.SHRINK_AND_STOP)
        board.give(1, 20..24, 30..30)
        board.trail(1, 21..21, 3..20)
        board.place(1, Pose(21.5, 20.5, 0.0))
        board.place(0, Pose(22.5, 10.5, 0.0))
        val senses = board.senses()
        assertEquals(10, geometry.tileMiddle(senses.findPrey(board.snail(0), 50.0, 50_000)!!.tile).y.toInt())
        board.world.zoneRadius = 5.0
        val prey = senses.findPrey(board.snail(0), 50.0, 50_000)!!
        assertFalse(board.world.isFrozen(prey.tile))
    }

    @Test
    fun `a team whose land froze gets a new home when the shrink ends`() {
        val board = Board(0, 1, zone = ZoneMode.SHRINK_AND_STOP)
        board.give(0, 21..21, 3..3)
        board.give(1, 20..22, 20..22)

        val isPhaseEnd = board.zoneKeeper.advance(FIRST_SHRINK_END)
        board.homes.replaceLostHomes(FIRST_SHRINK_END, isPhaseEnd)

        assertTrue(isPhaseEnd)
        assertTrue(board.world.hasUsableLand(0))
        assertEquals(listOf<Int?>(0), board.feed().filter { it.type == FeedType.NEW_HOME }.map { it.team })
    }

    @Test
    fun `a team that lost all land gets a new home after a while`() {
        val board = Board(0, 1)
        board.give(1, 20..22, 20..22)

        board.homes.replaceLostHomes(10_000, isPhaseEnd = false)
        assertFalse(board.world.hasUsableLand(0))
        board.homes.replaceLostHomes(10_000 + IoTuning.LANDLESS_MILLIS, isPhaseEnd = false)
        assertTrue(board.world.hasUsableLand(0))
    }

    // Respawn

    @Test
    fun `a snail comes back protected on own land, far from enemies`() {
        val board = Board(0, 1, respawn = RespawnMode.FREE)
        board.give(0, 10..30, 20..20)
        board.trail(0, 14..14, 10..19)
        board.aimRight(1, 13, 15)
        board.step(now = 50_000)
        assertFalse(board.snail(0).isAlive)

        board.lives.respawnDueSnails(50_000 + IoTuning.RESPAWN_MILLIS - 1)
        assertFalse(board.snail(0).isAlive)
        board.lives.respawnDueSnails(50_000 + IoTuning.RESPAWN_MILLIS)

        assertTrue(board.snail(0).isAlive)
        assertTrue(board.snail(0).isProtected(54_999))
        assertFalse(board.snail(0).isProtected(55_000))
        assertEquals(MapPoint(30.5, 20.5), board.snail(0).pose.point)
    }

    // Scores

    @Test
    fun `a region pays the member with most of its tiles once the team has more than half`() {
        val board = Board(0, 0, 1)
        val scoring = Scoring(board.world, startsAt = 0)
        val center = (0 until board.map.tileCount).filter { board.map.regionOf(it) == 1 }
        val half = center.size / 2
        center.take(half).forEach { board.world.claimTile(it, 1) }
        assertTrue(scoring.updateRegionOwners().isEmpty())

        center.drop(half).take(3).forEach { board.world.claimTile(it, 0) }
        assertEquals(listOf(RegionOwner(1, team = 0)), scoring.updateRegionOwners())
        scoring.payIncomeWhenDue(9_999)
        assertEquals(0, board.snail(1).points)
        scoring.payIncomeWhenDue(20_000)

        assertEquals(2 * IoTuning.CENTER_POINTS, board.snail(1).points)
        assertEquals(0, board.snail(0).points)
    }

    @Test
    fun `points decide, then land in the center, then all land, else it is a draw`() {
        val board = Board(0, 1)
        val scoring = Scoring(board.world, startsAt = 0)
        fun winner(vararg candidates: Int) = scoring.result(EndReason.TIMER, candidates.toList(), aliveTeams = listOf(0, 1)).winnerTeam

        assertNull(winner(0, 1))
        board.give(0, 5..8, 20..20)
        assertEquals(0, winner(0, 1))
        board.give(1, 21..21, 21..21)
        assertEquals(1, winner(0, 1))
        board.snail(0).points = 1
        assertEquals(0, winner(0, 1))
        assertEquals(1, winner(1))
    }

    // Reports

    @Test
    fun `changed tiles are reported as runs with their new owner`() {
        val board = Board(0, 1)
        board.give(0, 10..14, 20..20)
        board.give(1, 13..14, 20..20)

        val runs = board.world.ownerRuns(board.world.changes.drain().changedTiles)

        assertEquals(listOf(OwnerRun(0, tile(10, 20), 3), OwnerRun(1, tile(13, 20), 2)), runs)
        assertEquals(runs, board.world.ownerRuns())
    }

    private companion object {
        const val CENTER_RADIUS = 4.0
        /** The zone has just shrunk to 14 of 20 tiles. */
        const val FIRST_SHRINK_END = 25_000L
    }
}
