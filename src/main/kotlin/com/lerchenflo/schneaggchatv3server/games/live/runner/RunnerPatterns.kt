package com.lerchenflo.schneaggchatv3server.games.live.runner

import com.lerchenflo.schneaggchatv3server.games.live.runner.RunnerScene.FOREST
import com.lerchenflo.schneaggchatv3server.games.live.runner.RunnerScene.MEADOW
import com.lerchenflo.schneaggchatv3server.games.live.runner.RunnerScene.SNOW
import com.lerchenflo.schneaggchatv3server.games.live.runner.RunnerScene.TUNNEL
import com.lerchenflo.schneaggchatv3server.games.live.runner.RunnerScene.VILLAGE

/** REST: only coins. MOMENT: the big piece every half a minute. */
enum class PatternKind { REST, EASY, MEDIUM, HARD, MOMENT }

/**
 * A hand-made piece of track. One line of the [picture] is one beat of running, the runners come from above:
 *
 * `.` free, `o` coins, `*` an item, or coins when none is due, `L` LOW, `l` LOW with coins in a bow over it,
 * `H` HIGH, `B` BLOCK, `/` RAMP, `#` PLATFORM, `@` PLATFORM with
 * coins on it, `+` PLATFORM with an item on it, or coins, `j` a gap between two platforms with coins in a bow
 * over it, `d` coins that fall from the end of a platform to the ground, `T` a PLATFORM that comes towards them.
 *
 * In every picture (`LiveRunnerTest` checks them, and the finished tracks):
 * - From every lane there is a way through with one change per two lines, and no free lane is a dead end.
 * - Four free lines behind the end of a platform: who comes down needs time.
 * - Eight lines before a `T` nothing in its lane that could hide it.
 */
class RunnerPattern(val name: String, val kind: PatternKind, val scenes: Set<RunnerScene>, val canShift: Boolean = false, picture: String) {
    val lines: List<String> = picture.trimIndent().lines()

    /** Mirrored, and with [canShift] also moved sideways. What falls off on one side comes in on the other. */
    val shapes: List<PatternShape> = (if (canShift) 0 until LANES else 0..0)
        .map { shift -> lines.map { it.drop(shift) + it.take(shift) } }
        .flatMap { shifted -> listOf(shifted, shifted.map { it.reversed() }) }
        .distinct().map(::PatternShape)
}

class PatternShape(val lines: List<String>) {

    /** By line and lane: whether somebody gets through from there who can change at once, and who changed just now. */
    private val ways: List<Ways> = buildList {
        var next = Ways(BooleanArray(LANES) { true }, BooleanArray(LANES) { true })
        for (line in lines.indices.reversed()) add(0, waysAt(line, next).also { next = it })
    }

    /** So many free lines have to be before it, or somebody would not get to a way through in time. */
    val linesBefore: Int by lazy {
        generateSequence(0 to ways.first()) { (before, next) -> before + 1 to waysAt(-before - 1, next) }
            .take(MOST_LINES_BEFORE).first { (_, ways) -> ways.canChange.all { it } }.first
    }

    fun at(line: Int, lane: Int): Char = lines.getOrNull(line)?.get(lane) ?: '.'

    fun hasWayFrom(line: Int, lane: Int): Boolean = ways[line].canChange[lane]

    private class Ways(val canChange: BooleanArray, val hasChanged: BooleanArray)

    private fun waysAt(line: Int, next: Ways): Ways {
        val on = BooleanArray(LANES) { isPassable(line + 1, it) && next.canChange[it] }
        val over = BooleanArray(LANES) { lane ->
            listOf(lane - 1, lane + 1).any { it in 0 until LANES && at(line, it) !in SOLID && at(line + 1, it) !in SOLID && next.hasChanged[it] }
        }
        return Ways(BooleanArray(LANES) { on[it] || over[it] }, on)
    }

    /** On the ground, or up a ramp and over the platforms behind it. */
    private fun isPassable(line: Int, lane: Int): Boolean {
        if (at(line, lane) !in SOLID) return true
        var before = line - 1
        while (at(before, lane) in ROOF) before--
        return at(line, lane) in ROOF && at(before, lane) == '/'
    }

    private companion object {
        const val SOLID = "BT#@+"
        const val ROOF = "#@+j"
        const val MOST_LINES_BEFORE = 12
    }
}

private val ALL = RunnerScene.entries.toSet()

val RUNNER_PATTERNS: List<RunnerPattern> = listOf(
    // ── Rest ──
    RunnerPattern("coin line", PatternKind.REST, ALL, canShift = true, picture = """
        ..o..
        ..o..
        ..o..
        ..o..
    """),
    RunnerPattern("coin snake", PatternKind.REST, ALL, picture = """
        .o...
        .o...
        ..o..
        ..o..
        ...o.
        ...o.
        ....o
        ....o
        ...o.
        ...o.
        ..o..
        ..o..
        .o...
        .o...
    """),
    RunnerPattern("coin gate", PatternKind.REST, ALL, picture = """
        .o.o.
        .o.o.
        .o.o.
        .o.o.
        .o.o.
    """),
    RunnerPattern("coin hop", PatternKind.REST, ALL, canShift = true, picture = """
        ..o..
        ..o..
        .....
        ..l..
        .....
        ..o..
    """),
    RunnerPattern("coin crossing", PatternKind.REST, ALL, picture = """
        o...o
        o...o
        .o.o.
        .o.o.
        ..o..
        ..o..
        .....
        ..l..
        .....
        ..o..
    """),

    // ── Easy ──
    RunnerPattern("gate", PatternKind.EASY, ALL, canShift = true, picture = """
        ..o..
        ..o..
        BBoBB
        ..o..
    """),
    RunnerPattern("over and under", PatternKind.EASY, ALL, picture = """
        ..o..
        B.HB.
        ..o..
        .....
        .....
        .LB.L
        .....
        .o...
    """),
    RunnerPattern("two gates", PatternKind.EASY, setOf(MEADOW, VILLAGE, SNOW), picture = """
        .o...
        BoB.B
        .o...
        ..o..
        ..o..
        .BoB.
        ..o..
    """),
    RunnerPattern("hay bales", PatternKind.EASY, setOf(MEADOW, VILLAGE), picture = """
        B..B.
        .o...
        .o...
        .oB.B
        .o...
        ..o..
        B.o..
        ..o.B
    """),
    RunnerPattern("fence", PatternKind.EASY, setOf(MEADOW, FOREST), picture = """
        .....
        LLlLL
        .....
        ..o..
        ..o..
        ..o..
    """),
    RunnerPattern("fence with a cow", PatternKind.EASY, setOf(MEADOW), picture = """
        ...o.
        .....
        LBLlB
        .....
        ...o.
        ...o.
    """),
    RunnerPattern("first roof", PatternKind.EASY, setOf(MEADOW, VILLAGE, TUNNEL), canShift = true, picture = """
        ../..
        ../..
        ..@..
        ..@..
        B.@.B
        ..@..
        ..@..
        ..d..
        ..o..
        ..o..
        .....
    """),
    RunnerPattern("roof to roof", PatternKind.EASY, ALL, picture = """
        ./...
        ./...
        .@..B
        .@...
        .@@..
        .#@..
        ..@..
        ..@.B
        ..d..
        .....
        ..o..
        ..o..
        .....
    """),
    RunnerPattern("two bars", PatternKind.EASY, setOf(TUNNEL, SNOW), picture = """
        B.HHB
        .o...
        .o...
        .o...
        HHB.B
        ...o.
        ...o.
    """),

    // ── Medium ──
    RunnerPattern("slalom", PatternKind.MEDIUM, setOf(SNOW, FOREST), picture = """
        BBo.B
        ..o..
        .o...
        .oBBB
        .o...
        ..o..
        BBo.B
        ..o..
        ...o.
        BBBo.
        ...o.
    """),
    RunnerPattern("wide slalom", PatternKind.MEDIUM, setOf(SNOW), picture = """
        .oBB.
        .o...
        ..o..
        ..o..
        ...o.
        .BBo.
        ...o.
        ..o..
        ..o..
        .o...
        .oBB.
        .o...
    """),
    RunnerPattern("wall with one gap", PatternKind.MEDIUM, setOf(VILLAGE, TUNNEL, MEADOW), canShift = true, picture = """
        ..o..
        ..o..
        ##o##
        ##o##
        ##o##
        .....
        .....
        .....
        .....
    """),
    RunnerPattern("logs", PatternKind.MEDIUM, setOf(FOREST), picture = """
        LLlLB
        .....
        .....
        .o...
        BlLBL
        .....
        .....
        ...o.
        LLBlL
        .....
    """),
    RunnerPattern("logs and trees", PatternKind.MEDIUM, setOf(FOREST), picture = """
        B.o.B
        ..o..
        .....
        LBlBL
        .....
        .o...
        .oB..
        Bo..B
        .o...
        .....
        LlLLL
        .....
    """),
    RunnerPattern("low ceiling", PatternKind.MEDIUM, setOf(TUNNEL), picture = """
        HHHHH
        .....
        ..o..
        ..o..
        BHoHB
        .....
        .o...
        .o...
        HHBHH
        .....
    """),
    RunnerPattern("two ways", PatternKind.MEDIUM, setOf(VILLAGE, MEADOW, SNOW), picture = """
        .....
        ..Boo
        ..#oo
        ..#L.
        ..#oo
        B.#oo
        ..#.H
        ..#o.
        ..#o*
        .....
        .....
        .....
        .....
    """),
    RunnerPattern("village street", PatternKind.MEDIUM, setOf(VILLAGE), picture = """
        #.o.#
        #.o.#
        #Bo.#
        #.o.#
        #..o#
        #.Bo#
        #..o#
        #..o#
        .....
        .....
        .....
        .....
    """),
    RunnerPattern("oncoming train", PatternKind.MEDIUM, setOf(VILLAGE, TUNNEL, MEADOW), picture = """
        ..o..
        ..o..
        .Bo.B
        ..o..
        ..o..
        B....
        .....
        .....
        o.T.o
        o.T.o
        oBT.o
        o.T.o
        .....
    """),
    RunnerPattern("roof with a guard", PatternKind.MEDIUM, setOf(TUNNEL, SNOW, VILLAGE), picture = """
        ./...
        ./.B.
        .@...
        .@B.B
        .@...
        .j...
        .@.B.
        .@...
        .@B..
        .d...
        .....
        .....
        .....
    """),

    RunnerPattern("three roofs", PatternKind.MEDIUM, ALL, picture = """
        /....
        /..B.
        @....
        @..B.
        @@...
        #@..B
        .@...
        .j...
        .@@.B
        .#@..
        ..@..
        B.@..
        ..d..
        .....
        .....
        .....
    """),

    // ── Hard ──
    RunnerPattern("low, high, low", PatternKind.HARD, setOf(TUNNEL, FOREST, VILLAGE), canShift = true, picture = """
        ##o##
        ##.##
        ##l##
        ##.##
        ##.##
        ##H##
        ##o##
        ##.##
        ##l##
        ##.##
        .....
        .....
        .....
        .....
    """),
    RunnerPattern("fast slalom", PatternKind.HARD, setOf(SNOW, FOREST), picture = """
        BoBBB
        .o...
        ..o..
        BBoBB
        ..o..
        ...o.
        BBBoB
        ...o.
        ..o..
        BBoBB
        ..o..
        .o...
        BoBBB
        .o...
    """),
    RunnerPattern("log jam", PatternKind.HARD, setOf(FOREST), picture = """
        LlLLL
        .....
        .....
        LLBlB
        .....
        .....
        BLlLB
        .....
        .....
        BlBLL
        .....
        .....
        LLLlL
        .....
    """),
    RunnerPattern("two trains", PatternKind.HARD, setOf(TUNNEL, VILLAGE, SNOW), picture = """
        .o.o.
        .o.o.
        .o.o.
        B...B
        .....
        ..o..
        ..o..
        .....
        .T.T.
        .ToT.
        LToT.
        .ToTH
        .....
    """),
    RunnerPattern("risky roof", PatternKind.HARD, setOf(VILLAGE, TUNNEL, SNOW), picture = """
        .B./.
        .../.
        B.B@.
        ...@B
        ..B@.
        .B.j.
        ...+.
        ..B@L
        ...j.
        B.B@.
        ...@.
        ...d.
        .....
        .....
        .....
    """),
    RunnerPattern("narrow lane", PatternKind.HARD, setOf(TUNNEL, VILLAGE), picture = """
        .#o#.
        L#o#.
        .#.#H
        .#H#.
        .#.#.
        .#o#L
        H#.#.
        .#l#.
        .#.#.
        .....
        .....
        .....
        .....
    """),

    // ── Moments ──
    RunnerPattern("long roof run", PatternKind.MOMENT, ALL, picture = """
        ./...
        ./.B.
        .@...
        L@.B.
        .@...
        .j..B
        .@...
        .@B..
        .@..B
        .j...
        H@.B.
        .@...
        .@B..
        .j..B
        .@...
        .@.B.
        L@...
        .d...
        .o...
        .o...
        .....
    """),
    RunnerPattern("over the roofs", PatternKind.MOMENT, ALL, picture = """
        ./..B
        ./...
        .@..B
        L@...
        .@...
        .@@..
        .#@..
        ..@..
        ..j..
        B.@..
        ..@@.
        ..#@.
        .B.@.
        ...@.
        B..j.
        ...@.
        .B.@.
        ...@.
        ...d.
        .....
        .....
        .....
    """),
    RunnerPattern("train yard", PatternKind.MOMENT, ALL, picture = """
        #.#o#
        #.#o#
        #.#o#
        #..o#
        ..oo.
        ..o..
        ..o..
        ..o..
        #o..#
        #o.##
        #o###
        #o#..
        .o#..
        .o#..
        .o...
        .oo.#
        ..o.#
        #.oB#
        #.o.#
        #.o.#
        .....
        .....
        .....
        .....
    """),
)
