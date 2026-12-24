package com.lerchenflo.schneaggchatv3server.games.live.lobby

import com.lerchenflo.schneaggchatv3server.games.live.LiveLimits
import com.lerchenflo.schneaggchatv3server.games.live.protocol.KickVoteResult
import org.bson.types.ObjectId

class KickVote(val targetId: ObjectId, val startedBy: ObjectId, val expiresAt: Long) {
    /** Also those who can't vote at the moment, see [KickVotes.countedVoters]. */
    val voters = LinkedHashSet<ObjectId>()
}

class EndedKickVote(val targetId: ObjectId, val result: KickVoteResult)

/** The running votes of one lobby to kick somebody. [eligibleVoters] are the people who can vote right now. */
class KickVotes(private val eligibleVoters: () -> List<ObjectId>) {
    private val votes = LinkedHashMap<ObjectId, KickVote>()
    private val ended = mutableListOf<EndedKickVote>()

    val running: Collection<KickVote> get() = votes.values

    fun votersAgainst(targetId: ObjectId): List<ObjectId> = eligibleVoters() - targetId

    fun countedVoters(vote: KickVote): List<ObjectId> = vote.voters.filter(votersAgainst(vote.targetId)::contains)

    fun needed(targetId: ObjectId): Int {
        val twoThirdsRoundedUp = (2 * votersAgainst(targetId).size + 2) / 3
        return maxOf(MIN_VOTES, twoThirdsRoundedUp)
    }

    fun decided(): List<ObjectId> = running.filter { countedVoters(it).size >= needed(it.targetId) }.map { it.targetId }

    fun add(voterId: ObjectId, targetId: ObjectId, now: Long) {
        votes.getOrPut(targetId) { KickVote(targetId, startedBy = voterId, expiresAt = now + LiveLimits.KICK_VOTE_MS) }.voters += voterId
    }

    fun takeBack(voterId: ObjectId, targetId: ObjectId) {
        val vote = votes[targetId] ?: return
        vote.voters -= voterId
        if (vote.voters.isEmpty()) end(targetId, KickVoteResult.WITHDRAWN)
    }

    fun memberGone(userId: ObjectId) {
        end(userId, KickVoteResult.LEFT)
        votes.keys.toList().forEach { takeBack(userId, it) }
    }

    fun end(targetId: ObjectId, result: KickVoteResult) {
        if (votes.remove(targetId) != null) ended += EndedKickVote(targetId, result)
    }

    /** True when a vote ran out. */
    fun endExpired(now: Long): Boolean {
        val expired = running.filter { it.expiresAt <= now }
        expired.forEach { end(it.targetId, KickVoteResult.EXPIRED) }
        return expired.isNotEmpty()
    }

    fun clear() = votes.keys.toList().forEach { end(it, KickVoteResult.CLEARED) }

    /** Everything that ended since the last call. */
    fun drainEnded(): List<EndedKickVote> = ended.toList().also { ended.clear() }

    companion object {
        const val MIN_VOTES = 2
    }
}
