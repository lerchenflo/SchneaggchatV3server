package com.lerchenflo.schneaggchatv3server.games.live.schneaggio

/** Adds up the rounds of a match. A drawn round counts for nobody. */
class MatchScore(private val bestOf: Int) {
    val roundsToWin: Int = bestOf / 2 + 1

    private val rounds = mutableListOf<RoundResult>()
    /** Draws and many teams must not make a match endless. */
    private val maxRounds = if (bestOf == 1) 1 else bestOf + EXTRA_ROUNDS

    fun add(result: RoundResult) {
        rounds += result
    }

    /** The player of [old] goes on in [new], and what they did in the rounds before goes with them. */
    fun move(old: IoSlot, new: IoSlot) = rounds.replaceAll { it.withSwapped(old, new) }

    private fun RoundResult.withSwapped(one: IoSlot, other: IoSlot): RoundResult {
        fun swapped(index: Int, first: Int, second: Int) = when (index) {
            first -> second
            second -> first
            else -> index
        }
        return copy(
            winnerTeam = winnerTeam?.let { swapped(it, one.team, other.team) },
            results = results.mapIndexed { slot, result -> results[swapped(slot, one.slot, other.slot)].copy(slot = result.slot) },
            teamResults = teamResults.mapIndexed { team, result -> teamResults[swapped(team, one.team, other.team)].copy(team = result.team) },
        )
    }

    fun roundsWon(team: Int): Int = rounds.count { it.winnerTeam == team }

    val isDecided: Boolean get() = rounds.size == maxRounds || rounds.any { round -> round.winnerTeam?.let(::roundsWon) == roundsToWin }

    /** Points and kills of all rounds together, everything else as in the last one. The team with the most rounds wins, equal ones draw. */
    fun total(): RoundResult {
        val last = rounds.last()
        val best = rounds.mapNotNull { it.winnerTeam }.distinct().let { winners -> winners.filter { roundsWon(it) == winners.maxOf(::roundsWon) } }
        return last.copy(
            winnerTeam = best.singleOrNull(),
            results = last.results.mapIndexed { slot, result ->
                result.copy(points = rounds.sumOf { it.results[slot].points }, kills = rounds.sumOf { it.results[slot].kills })
            },
            teamResults = last.teamResults.mapIndexed { team, result -> result.copy(score = rounds.sumOf { it.teamResults[team].score }) },
        )
    }

    private companion object {
        const val EXTRA_ROUNDS = 2
    }
}
