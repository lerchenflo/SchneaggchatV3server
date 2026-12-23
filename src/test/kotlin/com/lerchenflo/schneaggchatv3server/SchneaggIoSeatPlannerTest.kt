package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.IoHuman
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.IoMode
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.IoSettings
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.SeatPlanner
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.SeatProblem
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Who plays in which team and how many bots join. */
class SchneaggIoSeatPlannerTest {

    private fun humans(count: Int) = List(count) { IoHuman("user$it") }

    private fun teamSizes(humans: List<IoHuman>, settings: IoSettings) =
        SeatPlanner.plan(humans, settings, seed = 1).groupingBy { it.team }.eachCount().toSortedMap().values.toList()

    @Test
    fun `teams are filled with bots to the size of the largest`() {
        assertEquals(listOf(2, 2), teamSizes(humans(1), IoSettings()))
        assertEquals(listOf(3, 3), teamSizes(humans(5), IoSettings()))
        assertEquals(listOf(2, 2, 2, 2), teamSizes(humans(3), IoSettings(teamCount = 4)))
        assertEquals(3, SeatPlanner.botCount(humans(1), IoSettings()))
    }

    @Test
    fun `solo has at least four snails, each in its own team`() {
        val solo = IoSettings(mode = IoMode.SOLO)

        assertEquals(listOf(1, 1, 1, 1), teamSizes(humans(2), solo))
        assertEquals(6, SeatPlanner.plan(humans(6), solo, seed = 1).size)
        assertEquals(0, SeatPlanner.botCount(humans(6), solo))
    }

    @Test
    fun `picked teams stay, the others go where there is room`() {
        val humans = listOf(IoHuman("anna", team = 1), IoHuman("ben", team = 1), IoHuman("cleo"))
        val seats = SeatPlanner.plan(humans, IoSettings(), seed = 1)

        assertEquals(listOf(0, 0, 1, 1), seats.map { it.team })
        assertEquals(setOf<String?>("anna", "ben"), seats.filter { it.team == 1 }.map { it.userId }.toSet())
        assertEquals(setOf("cleo", null), seats.filter { it.team == 0 }.map { it.userId }.toSet())
    }

    @Test
    fun `every human gets exactly one seat`() {
        val seats = SeatPlanner.plan(humans(7), IoSettings(), seed = 1)

        assertEquals(humans(7).map { it.userId }.toSet(), seats.mapNotNull { it.userId }.toSet())
        assertEquals(8, seats.size)
    }

    @Test
    fun `players that don't fit are refused`() {
        val noBots = IoSettings(fillWithBots = false)

        assertEquals(SeatProblem.TOO_MANY_PLAYERS, SeatPlanner.problem(humans(9), IoSettings()))
        assertEquals(SeatProblem.TOO_MANY_PLAYERS, SeatPlanner.problem(humans(7), IoSettings(teamCount = 3)))
        assertEquals(SeatProblem.TOO_MANY_PLAYERS, SeatPlanner.problem(List(3) { IoHuman("user$it", team = 0) }, IoSettings(teamCount = 3)))
        assertEquals(SeatProblem.UNKNOWN_TEAM, SeatPlanner.problem(listOf(IoHuman("anna", team = 2)), IoSettings()))
        assertEquals(SeatProblem.NOT_ENOUGH_PLAYERS, SeatPlanner.problem(emptyList(), IoSettings()))
        assertEquals(SeatProblem.NOT_ENOUGH_PLAYERS, SeatPlanner.problem(humans(1), noBots))
        assertEquals(SeatProblem.NOT_ENOUGH_PLAYERS, SeatPlanner.problem(List(2) { IoHuman("user$it", team = 0) }, noBots))
        assertNull(SeatPlanner.problem(humans(2), noBots))
        assertNull(SeatPlanner.problem(humans(8), IoSettings()))
    }
}
