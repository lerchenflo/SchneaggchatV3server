package com.lerchenflo.schneaggchatv3server.games.live.lobby

import com.lerchenflo.schneaggchatv3server.games.live.LiveLimits
import com.lerchenflo.schneaggchatv3server.games.live.engine.BotIds
import com.lerchenflo.schneaggchatv3server.games.live.engine.JoinRunning
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameDefinition
import com.lerchenflo.schneaggchatv3server.games.live.engine.LobbyPlayer
import com.lerchenflo.schneaggchatv3server.games.live.engine.RunningMatch
import com.lerchenflo.schneaggchatv3server.games.live.engine.isKnownTo
import com.lerchenflo.schneaggchatv3server.games.live.engine.joinRunningIn
import com.lerchenflo.schneaggchatv3server.games.live.party.Party
import com.lerchenflo.schneaggchatv3server.games.live.party.PartyGame
import com.lerchenflo.schneaggchatv3server.games.live.party.PartyGuest
import com.lerchenflo.schneaggchatv3server.games.live.party.PartyLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.protocol.ErrorCode
import com.lerchenflo.schneaggchatv3server.games.live.protocol.KickVoteResult
import com.lerchenflo.schneaggchatv3server.games.live.protocol.LobbyPhase
import com.lerchenflo.schneaggchatv3server.games.live.protocol.MemberRole
import com.lerchenflo.schneaggchatv3server.games.live.protocol.PlayerLook
import com.lerchenflo.schneaggchatv3server.games.live.protocol.Visibility
import com.lerchenflo.schneaggchatv3server.games.live.protocol.refuse
import org.bson.types.ObjectId
import java.util.concurrent.ConcurrentHashMap

class LobbyMember(val userId: ObjectId, var role: MemberRole, var choseToWatch: Boolean, val joinedAt: Long) {
    var ready = false
    var team: Int? = null

    /** For the game of the lobby, also in a rematch. */
    var look: PlayerLook? = null

    /** Of the app that is or was connected last. */
    var features: Set<String> = emptySet()

    /** Null while connected. */
    var disconnectedAt: Long? = null

    val connected: Boolean get() = disconnectedAt == null
    val isPlayer: Boolean get() = role == MemberRole.PLAYER
}

class LobbyInvite(val userId: ObjectId, val invitedBy: ObjectId, val message: String, val expiresAt: Long) {
    var declined = false
}

/**
 * State and rules of one lobby (plan section 5). Not thread-safe: [LobbyManager] guards every lobby
 * with its lock. The functions refuse with a LiveRefusal before they change anything.
 */
class Lobby(
    val id: ObjectId,
    definition: LiveGameDefinition,
    var visibility: Visibility,
    creatorId: ObjectId,
    /** What a party draws from. */
    private val catalog: Collection<LiveGameDefinition> = emptyList(),
) {
    /** What is played: during a party the game that was drawn. */
    var definition: LiveGameDefinition = definition
        private set
    var hostId: ObjectId = creatorId
        private set
    var settings: Map<String, Any> = definition.defaults()
        private set
    var phase = LobbyPhase.LOBBY
        private set
    var startsAt: Long? = null
        private set
    var endedAt: Long? = null
        private set
    var results: Any? = null
        private set
    var match: RunningMatch? = null
        private set

    /** From the first countdown until the lobby opens again. */
    var party: Party? = null
        private set

    /** Players of the running match: whoever of them comes back gets the seat again. */
    private var seatHolders: Set<ObjectId> = emptySet()

    /** Those of them who can only watch until the end, as of the last [refreshOutPlayers]. */
    private var outPlayers: Set<ObjectId> = emptySet()

    /** [canJoin] and [waitsToJoin] as of the last [refreshJoining]. */
    private var joining: Pair<List<ObjectId>, List<ObjectId>> = emptyList<ObjectId>() to emptyList()

    /** The countdown began because everybody wanted to play again. */
    private var isRematch = false

    /** With bots, from the countdown to the end of the results. */
    private var seatsOfMatch = 0

    /** Since when no player of the running match is connected. */
    private var abandonedSince: Long? = null
    private var matchStartedAt = 0L

    var version = 0L

    /** In join order. */
    val members = LinkedHashMap<ObjectId, LobbyMember>()
    val invites = LinkedHashMap<ObjectId, LobbyInvite>()

    /** Everybody who ever got an invite to this lobby, also after joining. */
    private val everInvited = HashSet<ObjectId>()
    val suggestions = LinkedHashMap<ObjectId, String>()
    private val kicked = HashSet<ObjectId>()

    /** Players who want to play again after a match. */
    val rematch = LinkedHashSet<ObjectId>()

    /** What games remember for their next match here, by game id. Matches write it under their own lock. */
    val keptByGame = ConcurrentHashMap<String, Any>()

    val kickVotes = KickVotes { players.filter { it.connected }.map { it.userId } }

    val players: List<LobbyMember> get() = members.values.filter { it.isPlayer }
    val seatLimit: Int get() = if (isAfterPartyGame) checkNotNull(party).definition.maxPlayers else definition.seatLimit(settings).let { all ->
        if (members.values.all { definition.canShowAllSeats(it.features) }) all else minOf(all, definition.seatsWithoutFeature)
    }
    val botCount: Int get() = lobbyPlayers().let { people ->
        val wanted = definition.botCount(people, settings)
        if (definition.haveBotsSeats) minOf(wanted, seatLimit - people.size).coerceAtLeast(0) else wanted
    }
    val hasFreeSeat: Boolean get() = players.size < seatLimit
    val isFull: Boolean get() = members.size >= LiveLimits.MAX_MEMBERS

    /** The next game of the party has other seats than the one before. */
    private val isAfterPartyGame: Boolean get() = party != null && phase == LobbyPhase.ENDED

    /** A new member can take a seat at once. */
    private val isOpenForPlayers: Boolean get() = phase == LobbyPhase.LOBBY || isAfterPartyGame

    /** The first countdown is like any other. */
    private val isPartyUnderway: Boolean get() = party?.isAfterFirstGame == true
    val isBusy: Boolean get() = phase == LobbyPhase.STARTING || phase == LobbyPhase.RUNNING

    fun isKicked(userId: ObjectId): Boolean = userId in kicked

    fun invite(invite: LobbyInvite) {
        invites[invite.userId] = invite
        everInvited += invite.userId
    }

    fun wasInvited(userId: ObjectId): Boolean = userId in everInvited

    fun validInvite(userId: ObjectId, now: Long): LobbyInvite? =
        invites[userId]?.takeIf { !it.declined && it.expiresAt > now }

    fun lobbyPlayers(): List<LobbyPlayer> = players.map { LobbyPlayer(it.userId, it.team, it.look) }

    /** Everybody who sits in the next match, bots last. */
    fun matchPlayers(): List<LobbyPlayer> {
        val people = lobbyPlayers()
        if (!definition.haveBotsSeats) return people
        return people + List(botCount) { LobbyPlayer(BotIds.of(it + 1), team = null) }
    }

    fun isUnknownTo(features: Set<String>): Boolean = !(party?.definition ?: definition).isKnownTo(features)

    /** The app is too old for this game or for the number of seats that are taken, also for watching. */
    fun isTooNewFor(features: Set<String>): Boolean {
        if (isUnknownTo(features)) return true
        if (definition.canShowAllSeats(features)) return false
        val taken = if (isBusy || phase == LobbyPhase.ENDED) seatsOfMatch else players.size
        return taken > definition.seatsWithoutFeature
    }

    private fun LiveGameDefinition.canShowAllSeats(features: Set<String>): Boolean = featureForAllSeats.let { it == null || it in features }

    fun requireHost(userId: ObjectId) {
        if (userId != hostId) refuse(ErrorCode.NOT_HOST, "Only the host can do that")
    }

    fun requirePhase(expected: LobbyPhase) {
        if (phase != expected) refuse(ErrorCode.WRONG_PHASE, "Not possible in phase $phase")
    }

    private fun member(userId: ObjectId): LobbyMember =
        members[userId] ?: refuse(ErrorCode.NOT_MEMBER, "Not a member of this lobby")

    // ── Members ──

    fun add(userId: ObjectId, asSpectator: Boolean, now: Long, features: Set<String> = emptySet()) {
        val takesSeat = when {
            phase == LobbyPhase.RUNNING -> userId in seatHolders
            else -> isOpenForPlayers && hasFreeSeat && !asSpectator
        }
        members[userId] = LobbyMember(
            userId = userId,
            role = if (takesSeat) MemberRole.PLAYER else MemberRole.SPECTATOR,
            choseToWatch = asSpectator && !takesSeat,
            joinedAt = now,
        ).also { it.features = features }
        if (phase == LobbyPhase.LOBBY) fillSeats()
        invites.remove(userId)
    }

    /** What joining now would mean. Whoever is out gets the seat back as well, but only for the next match. */
    fun wouldPlay(userId: ObjectId): Boolean = when {
        isOpenForPlayers -> hasFreeSeat
        phase == LobbyPhase.RUNNING -> userId in seatHolders && userId !in outPlayers
        else -> false
    }

    /** True when it changed. */
    fun refreshOutPlayers(): Boolean {
        val newest = match?.outPlayers.orEmpty()
        return (newest != outPlayers).also { outPlayers = newest }
    }

    // ── Joining a match or the rematch ──

    /** For whom joining works right now. */
    val canJoin: List<ObjectId> get() = when {
        phase == LobbyPhase.RUNNING -> if (match?.hasBotSeats == true) members.values.filter { it.connected && mayJoinRunning(it) }.map { it.userId } - waitsToJoin.toSet() else emptyList()
        isBeforeRematch && hasFreeSeat -> members.values.filter { it.connected && !it.isPlayer }.map { it.userId }
        else -> emptyList()
    }

    /** Who plays from the next round on. */
    val waitsToJoin: List<ObjectId> get() = match?.waitingUsers.orEmpty().filter(members::containsKey)

    private val isBeforeRematch: Boolean get() = phase == LobbyPhase.ENDED || (phase == LobbyPhase.STARTING && isRematch)

    /** Whoever is out already has a seat. */
    private fun mayJoinRunning(member: LobbyMember): Boolean = when (joinRunningIn(settings)) {
        JoinRunning.NOBODY -> false
        JoinRunning.NEW_VIEWERS -> !member.isPlayer && hasFreeSeat
        JoinRunning.EVERYONE -> if (member.isPlayer) member.userId in match?.outPlayers.orEmpty() else hasFreeSeat
    }

    /** True when it changed. */
    fun refreshJoining(): Boolean {
        val newest = canJoin to waitsToJoin
        return (newest != joining).also { joining = newest }
    }

    fun requireMayJoinRunning(userId: ObjectId) {
        if (!mayJoinRunning(member(userId))) refuse(ErrorCode.NOT_ALLOWED, "Joining this match is not possible")
    }

    /** The match has a seat for them. False when they are gone or may not join any more. */
    fun claimSeat(userId: ObjectId): Boolean {
        val member = members[userId]?.takeIf { phase == LobbyPhase.RUNNING && it.connected && mayJoinRunning(it) } ?: return false
        member.role = MemberRole.PLAYER
        member.choseToWatch = false
        seatHolders += userId
        party?.playsAlong(userId)
        return true
    }

    /** A viewer plays the rematch and doesn't have to say so again. */
    fun joinRematch(userId: ObjectId) {
        val member = member(userId)
        if (!isBeforeRematch) refuse(ErrorCode.WRONG_PHASE, "Not possible in phase $phase")
        if (member.isPlayer) refuse(ErrorCode.NOT_ALLOWED, "Already a player")
        if (!hasFreeSeat) refuse(ErrorCode.NO_FREE_SEAT, "No free seat")
        if (party == null) definition.startCheck(lobbyPlayers() + LobbyPlayer(userId, team = null), settings)?.let { refuse(it, "The match can't start like this") }
        member.role = MemberRole.PLAYER
        member.choseToWatch = false
        if (phase == LobbyPhase.ENDED) {
            rematch += userId
        } else {
            member.ready = true
            seatsOfMatch = matchPlayers().size
        }
    }

    fun remove(userId: ObjectId) {
        val gone = members.remove(userId) ?: return
        suggestions.remove(userId)
        rematch.remove(userId)
        kickVotes.memberGone(userId)
        if (gone.isPlayer && !isPartyUnderway) cancelCountdown()
        if (hostId == userId) {
            // The longest member, connected ones first
            (members.values.find { it.connected } ?: members.values.firstOrNull())?.let { hostId = it.userId }
        }
    }

    fun kick(userId: ObjectId, by: ObjectId) {
        requireHost(by)
        if (userId == by) refuse(ErrorCode.NOT_ALLOWED, "The host can't kick themselves")
        member(userId)
        // Else the host could win by kicking the opponent
        if (phase == LobbyPhase.RUNNING) refuse(ErrorCode.WRONG_PHASE, "During a match only a vote can kick")
        expel(userId)
    }

    /** Removes the member for good. */
    fun expel(userId: ObjectId) {
        kicked += userId
        kickVotes.end(userId, KickVoteResult.KICKED)
        remove(userId)
    }

    fun voteKick(by: ObjectId, userId: ObjectId, isFor: Boolean, now: Long) {
        if (!member(by).isPlayer) refuse(ErrorCode.NOT_ALLOWED, "Spectators can't vote")
        if (userId == by) refuse(ErrorCode.NOT_ALLOWED, "Nobody can vote against themselves")
        member(userId)
        if (!isFor) return kickVotes.takeBack(by, userId)
        if (kickVotes.votersAgainst(userId).size < KickVotes.MIN_VOTES) refuse(ErrorCode.TOO_FEW_PLAYERS, "Not enough players for a vote")
        kickVotes.add(by, userId, now)
    }

    fun connectionLost(userId: ObjectId, now: Long) {
        val member = members[userId] ?: return
        member.disconnectedAt = now
        if (member.isPlayer && !isPartyUnderway) cancelCountdown()
    }

    fun connectionBack(userId: ObjectId, features: Set<String> = emptySet()) {
        val member = members[userId] ?: return
        member.disconnectedAt = null
        member.features = features
        if (phase == LobbyPhase.LOBBY) fillSeats()
    }

    fun setRole(userId: ObjectId, role: MemberRole) {
        requirePhase(LobbyPhase.LOBBY)
        val member = member(userId)
        if (role == member.role) return
        if (role == MemberRole.PLAYER && !hasFreeSeat) refuse(ErrorCode.NO_FREE_SEAT, "No free seat")
        member.role = role
        member.choseToWatch = role == MemberRole.SPECTATOR
        member.ready = false
        member.team = null
    }

    fun setReady(userId: ObjectId, ready: Boolean) {
        val member = member(userId)
        if (phase != LobbyPhase.LOBBY && phase != LobbyPhase.STARTING) refuse(ErrorCode.WRONG_PHASE, "Not possible in phase $phase")
        if (isPartyUnderway) refuse(ErrorCode.WRONG_PHASE, "A party goes on by itself")
        if (!member.isPlayer) refuse(ErrorCode.NOT_ALLOWED, "Spectators can't be ready")
        member.ready = ready
        if (!ready) cancelCountdown()
    }

    fun setLook(userId: ObjectId, look: PlayerLook?) {
        val member = member(userId)
        if (isBusy) refuse(ErrorCode.WRONG_PHASE, "Not possible in phase $phase")
        member.look = look
    }

    private fun resetReady() = members.values.forEach { it.ready = false }

    // ── Game and settings ──

    fun setGame(userId: ObjectId, game: LiveGameDefinition) {
        requireHost(userId)
        requirePhase(LobbyPhase.LOBBY)
        if (members.values.any { !game.isKnownTo(it.features) }) refuse(ErrorCode.NOT_ALLOWED, "Somebody here has an app without this game")
        definition = game
        settings = game.defaults()
        suggestions.clear()
        resetReady()
        members.values.forEach {
            it.team = null
            it.look = null
        }
        fillSeats()
    }

    fun setSettings(userId: ObjectId, patch: Map<String, Any>) {
        requireHost(userId)
        requirePhase(LobbyPhase.LOBBY)
        val before = settings
        val seatsBefore = seatLimit
        settings = definition.patch(before, patch)
        if (seatLimit != seatsBefore) fillSeats()
        val changed = settings.filter { (key, value) -> before[key] != value }.keys
        if (definition.settings().any { it.resetsReady && it.key in changed }) resetReady()
        val teams = definition.teamCount(settings)
        members.values.forEach { member -> if (member.team?.let { it >= teams } == true) member.team = null }
    }

    fun suggest(userId: ObjectId, gameId: String?) {
        member(userId)
        if (gameId == null) suggestions.remove(userId) else suggestions[userId] = gameId
    }

    // ── Teams ──

    fun setTeam(userId: ObjectId, team: Int?) {
        requirePhase(LobbyPhase.LOBBY)
        if (!definition.playersPickTeams(settings)) refuse(ErrorCode.NOT_ALLOWED, "Teams are not chosen by the players here")
        moveToTeam(player(userId), team)
    }

    fun assignTeam(by: ObjectId, userId: ObjectId, team: Int?) {
        requireHost(by)
        requirePhase(LobbyPhase.LOBBY)
        moveToTeam(player(userId), team)
    }

    fun shuffleTeams(by: ObjectId) {
        requireHost(by)
        requirePhase(LobbyPhase.LOBBY)
        val teams = definition.teamCount(settings)
        if (teams == 0) refuse(ErrorCode.NOT_ALLOWED, "This game has no teams")
        players.shuffled().forEachIndexed { index, player -> moveToTeam(player, index % teams) }
    }

    private fun player(userId: ObjectId): LobbyMember =
        member(userId).also { if (!it.isPlayer) refuse(ErrorCode.NOT_ALLOWED, "Spectators have no team") }

    private fun moveToTeam(member: LobbyMember, team: Int?) {
        val teams = definition.teamCount(settings)
        if (teams == 0) refuse(ErrorCode.NOT_ALLOWED, "This game has no teams")
        if (team != null && team !in 0 until teams) refuse(ErrorCode.BAD_MESSAGE, "Team must be 0 to ${teams - 1}")
        if (member.team == team) return
        member.team = team
        member.ready = false
    }

    // ── Match ──

    fun startCountdown(userId: ObjectId, now: Long) {
        requireHost(userId)
        requirePhase(LobbyPhase.LOBBY)
        val current = players
        val needed = definition.peopleNeeded(settings)
        // From here on other settings would help as well, so the game says what is wrong
        if (current.size in definition.minPlayers until needed) requireStartable()
        if (current.size < needed) refuse(ErrorCode.TOO_FEW_PLAYERS, "At least $needed players needed")
        if (current.size > seatLimit) refuse(ErrorCode.TOO_MANY_PLAYERS, "At most $seatLimit players allowed")
        if (current.any { !it.ready || !it.connected }) refuse(ErrorCode.NOT_ALL_READY, "Not every player is ready")
        requireStartable()
        isRematch = false
        if (definition is PartyLiveDefinition) {
            if (!beginParty(definition, now)) refuse(ErrorCode.NOT_ALLOWED, "No game fits these players")
        } else {
            beginCountdown(now)
        }
    }

    private fun requireStartable() {
        definition.startCheck(lobbyPlayers(), settings)?.let { refuse(it, "The match can't start like this") }
    }

    private fun beginCountdown(now: Long, millis: Long = LiveLimits.COUNTDOWN_MS) {
        phase = LobbyPhase.STARTING
        startsAt = now + millis
        seatsOfMatch = matchPlayers().size
    }

    fun wantRematch(userId: ObjectId) {
        val member = member(userId)
        requirePhase(LobbyPhase.ENDED)
        if (!member.isPlayer) refuse(ErrorCode.NOT_ALLOWED, "Only players can ask for a rematch")
        if (party == null) requireStartable()
        rematch += userId
    }

    /** Every player who is there wants it, and they can play without those who left. A short connection loss doesn't cost anybody the seat. */
    fun isRematchAgreed(now: Long): Boolean {
        if (phase != LobbyPhase.ENDED) return false
        val awaited = players.filter { player -> player.disconnectedAt.let { it == null || now - it < LiveLimits.REMATCH_GRACE_MS } }
        val areAllReady = awaited.isNotEmpty() && awaited.all { it.connected && it.userId in rematch }
        // With only one left the party ends instead
        party?.let { return areAllReady && (it.isBetweenGames || awaited.size >= it.definition.minPlayers) }
        val isWanted = awaited.size >= definition.peopleNeeded(settings) && areAllReady
        return isWanted && definition.startCheck(awaited.map { LobbyPlayer(it.userId, it.team) }, settings) == null
    }

    /** Same settings, seats and teams, or a new party. The caller removes members who are not connected first. */
    fun startRematch(now: Long) {
        party?.let {
            if (!beginParty(it.definition, now)) openAgain()
            return
        }
        clearResults()
        players.forEach { it.ready = true }
        isRematch = true
        beginCountdown(now)
    }

    // ── Party ──

    private fun guests(): List<PartyGuest> = players.map { PartyGuest(it.userId, it.features) }

    /** False: no game fits, and nothing has changed. */
    private fun beginParty(chosen: LiveGameDefinition, now: Long): Boolean {
        val next = Party(chosen, catalog)
        val first = next.drawNext(guests()) ?: return false
        party = next
        countDownTo(first, now, LiveLimits.COUNTDOWN_MS)
        return true
    }

    private fun countDownTo(game: PartyGame, now: Long, millis: Long) {
        clearResults()
        isRematch = false
        definition = game.definition
        settings = game.settings
        players.forEach { it.ready = true }
        beginCountdown(now, millis)
    }

    fun isNextPartyGameDue(now: Long): Boolean = party?.nextAt?.let { now >= it || isRematchAgreed(now) } == true

    /** With too few people the party is over. The caller removes members who are gone for long first. */
    fun playNextPartyGame(now: Long) {
        val running = checkNotNull(party)
        val next = running.drawNext(guests()) ?: return endParty(running, now)
        countDownTo(next, now, LiveLimits.PARTY_COUNTDOWN_MS)
    }

    /**
     * People can leave between the draw and the start: the game gets the settings for those who are still there, or another one
     * is drawn. True when something has changed.
     */
    fun refitPartyGame(now: Long): Boolean {
        val running = party?.takeIf { it.isAfterFirstGame } ?: return false
        if (startsAt?.let { now >= it } == true) letAbsentWatch()
        val fitting = running.currentFor(guests())
        if (fitting != null) {
            if (fitting.settings == settings) return false
            settings = fitting.settings
            seatsOfMatch = matchPlayers().size
            return true
        }
        definition = checkNotNull(running.undoDraw())
        playNextPartyGame(now)
        return true
    }

    private fun endParty(running: Party, now: Long) {
        phase = LobbyPhase.ENDED
        startsAt = null
        endedAt = now
        rematch.clear()
        running.end(present(now))
    }

    /** They get a seat again after this game. */
    private fun letAbsentWatch() = players.filter { !it.connected }.forEach {
        it.role = MemberRole.SPECTATOR
        it.choseToWatch = false
    }

    /** A short connection loss doesn't cost anybody the victory. */
    private fun present(now: Long): Set<ObjectId> =
        members.values.filter { member -> member.disconnectedAt.let { it == null || now - it < LiveLimits.DISCONNECT_GRACE_MS } }.map { it.userId }.toSet()

    /** The lobby is what the host has chosen again. */
    private fun closeParty() {
        val closed = party ?: return
        party = null
        definition = closed.definition
        settings = closed.definition.defaults()
    }

    private fun clearResults() {
        results = null
        endedAt = null
        rematch.clear()
    }

    fun cancelStart(userId: ObjectId) {
        requireHost(userId)
        requirePhase(LobbyPhase.STARTING)
        if (isPartyUnderway) refuse(ErrorCode.WRONG_PHASE, "A party goes on by itself")
        cancelCountdown()
    }

    private fun cancelCountdown() {
        if (phase != LobbyPhase.STARTING) return
        phase = LobbyPhase.LOBBY
        startsAt = null
        closeParty()
    }

    fun run(newMatch: RunningMatch, now: Long) {
        matchStartedAt = now
        phase = LobbyPhase.RUNNING
        startsAt = null
        match = newMatch
        kickVotes.clear()
        seatHolders = players.map { it.userId }.toSet()
        party?.let { seatHolders.forEach(it::playsAlong) }
        abandonedSince = null
    }

    /** Nobody plays on: nobody has been connected for too long, or a game of a party doesn't come to an end. */
    fun isMatchStuck(now: Long): Boolean = isAbandoned(now) || (match != null && party != null && now - matchStartedAt >= LiveLimits.PARTY_GAME_MS)

    private fun isAbandoned(now: Long): Boolean {
        if (phase != LobbyPhase.RUNNING) return false
        if (players.any { it.connected }) {
            abandonedSince = null
            return false
        }
        val since = abandonedSince ?: now.also { abandonedSince = it }
        return now - since >= LiveLimits.ABANDONED_MATCH_MS
    }

    /** [summary] is null for a game of a party that broke off: the next one begins by itself. */
    fun showResults(summary: Any?, winners: Set<ObjectId>, now: Long) {
        leaveMatch()
        phase = LobbyPhase.ENDED
        results = summary
        endedAt = now
        party?.let {
            it.gameOver(winners, present(now), nextAt = if (summary == null) now else now + LiveLimits.PARTY_NEXT_MS)
            seatWaitingSpectators()
        }
    }

    private fun leaveMatch() {
        if (match != null) kickVotes.clear()
        match = null
        seatHolders = emptySet()
        outPlayers = emptySet()
        abandonedSince = null
    }

    /** Everybody confirms again. The caller removes members who are not connected first. */
    fun openAgain() {
        leaveMatch()
        phase = LobbyPhase.LOBBY
        startsAt = null
        clearResults()
        closeParty()
        resetReady()
        seatWaitingSpectators()
    }

    /** With fewer seats than before whoever joined last watches, with more the waiting ones play. */
    private fun fillSeats() {
        players.drop(seatLimit).forEach {
            it.role = MemberRole.SPECTATOR
            it.team = null
            it.ready = false
        }
        seatWaitingSpectators()
    }

    /** Free seats go to spectators who found none, in join order; whoever chose to watch keeps watching. */
    private fun seatWaitingSpectators() {
        members.values.filter { !it.isPlayer && !it.choseToWatch }
            .take(seatLimit - players.size)
            .forEach { it.role = MemberRole.PLAYER }
    }
}
