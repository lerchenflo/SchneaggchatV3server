package com.lerchenflo.schneaggchatv3server.games.live.lobby

import com.lerchenflo.schneaggchatv3server.games.live.LiveConnection
import com.lerchenflo.schneaggchatv3server.games.live.LiveContacts
import com.lerchenflo.schneaggchatv3server.games.live.LiveConnections
import com.lerchenflo.schneaggchatv3server.games.live.LiveInviteNotifier
import com.lerchenflo.schneaggchatv3server.games.live.LiveLimits
import com.lerchenflo.schneaggchatv3server.games.live.LiveResults
import com.lerchenflo.schneaggchatv3server.games.live.engine.GameResults
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameDefinition
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameScheduler
import com.lerchenflo.schneaggchatv3server.games.live.engine.RunningMatch
import com.lerchenflo.schneaggchatv3server.games.live.engine.isKnownTo
import com.lerchenflo.schneaggchatv3server.games.live.protocol.ClientFrame
import com.lerchenflo.schneaggchatv3server.games.live.protocol.ErrorCode
import com.lerchenflo.schneaggchatv3server.games.live.protocol.LeaveReason
import com.lerchenflo.schneaggchatv3server.games.live.protocol.LiveFeatures
import com.lerchenflo.schneaggchatv3server.games.live.protocol.LobbyPhase
import com.lerchenflo.schneaggchatv3server.games.live.protocol.ServerFrame
import com.lerchenflo.schneaggchatv3server.games.live.protocol.refuse
import com.lerchenflo.schneaggchatv3server.util.AppLogger
import com.lerchenflo.schneaggchatv3server.util.Json
import jakarta.annotation.PostConstruct
import org.bson.types.ObjectId
import org.springframework.stereotype.Service
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.random.Random
import kotlin.time.Clock

/**
 * All lobbies and who is in which. One lock guards them all: every change is short and nothing under
 * the lock waits for the network or the database. Calls into a running match happen after the lock is
 * released (see [RunningMatch] for the lock order).
 */
@Service
class LobbyManager(
    definitions: List<LiveGameDefinition>,
    private val connections: LiveConnections,
    private val results: LiveResults,
    private val scheduler: LiveGameScheduler,
    private val inviteNotifier: LiveInviteNotifier,
) {
    /** Replaced in tests. */
    internal var now: () -> Long = { Clock.System.now().toEpochMilliseconds() }

    private val catalog: Map<String, LiveGameDefinition> = definitions.associateBy { it.gameId }

    private val lock = ReentrantLock()
    private val lobbies = LinkedHashMap<ObjectId, Lobby>()
    private val lobbyByUser = HashMap<ObjectId, Lobby>()

    private val inviteLimits = InviteLimits()

    private var listChanged = false
    private var listSentAt = 0L
    private var onlineChanged = false
    private var onlineSentAt = 0L

    /** What one locked step leaves to do: new lobby states to send, and calls into matches after unlocking. */
    private inner class Step {
        private val changed = LinkedHashSet<Lobby>()
        val afterwards = mutableListOf<() -> Unit>()

        fun changed(lobby: Lobby) {
            changed += lobby
        }

        fun sendStates() = changed.forEach { lobby ->
            listChanged = true
            if (lobby.id !in lobbies) return@forEach
            lobby.version++
            sendState(lobby)
            lobby.kickVotes.drainEnded().forEach { ended ->
                val frame = ServerFrame.KickVoteEnded(lobby.id.toHexString(), ended.targetId.toHexString(), ended.result)
                lobby.members.keys.forEach { connections.send(it, frame) }
            }
        }
    }

    private fun sendState(lobby: Lobby) {
        val textByInvites = HashMap<List<LobbyInvite>, String>()
        lobby.members.keys.mapNotNull(connections::of).forEach { connection ->
            val invites = LobbyRules.visibleInvites(lobby, connection.userId, connection.contacts)
            connection.sendLobbyState(textByInvites.getOrPut(invites) { Json.mapper.writeValueAsString(lobby.toState(invites)) })
        }
    }

    private fun step(action: Step.() -> Unit) {
        val step = Step()
        lock.withLock {
            try {
                step.action()
            } finally {
                step.sendStates()
            }
        }
        step.afterwards.forEach { it() }
    }

    @PostConstruct
    fun startTimers() {
        scheduler.every(SWEEP_INTERVAL_MS) { sweep() }
    }

    fun refreshCatalog() = catalog.values.forEach { it.refreshSettings() }

    // ── Connections ──

    /** After a valid hello. False when the connection was replaced meanwhile. */
    fun connected(connection: LiveConnection): Boolean {
        var greeted = false
        step {
            greeted = connections.greet(connection)
            if (!greeted) return@step
            val userId = connection.userId
            // With a newer app they were in a match that this one can't draw
            lobbyByUser[userId]?.takeIf { it.isTooNewFor(connection.features) }?.let { leave(it, userId, LeaveReason.CLOSED) }
            val lobby = lobbyByUser[userId]
            connection.send(
                ServerFrame.Welcome(
                    protocol = LiveLimits.PROTOCOL,
                    userId = userId.toHexString(),
                    serverTime = now(),
                    games = catalog.values.filter { it.isKnownTo(connection.features) }.map { it.toGameInfo(connection.features) },
                    lobbyId = lobby?.id?.toHexString(),
                    features = LiveFeatures.ALL,
                )
            )
            onlineChanged = true
            sendOnline(connection)
            sendList(connection)
            lobbies.values.filterNot { it.isUnknownTo(connection.features) }.forEach { other -> other.validInvite(userId, now())?.let { connection.send(it.toFrame(other)) } }
            if (lobby != null) {
                lobby.connectionBack(userId, connection.features)
                changed(lobby)
                lobby.match?.let { match -> afterwards += { match.arrive(userId) } }
            }
        }
        return greeted
    }

    fun disconnected(connection: LiveConnection) = step {
        if (!connections.remove(connection)) return@step
        onlineChanged = true
        val userId = connection.userId
        val lobby = lobbyByUser[userId] ?: return@step
        lobby.connectionLost(userId, now())
        changed(lobby)
        lobby.match?.let { match -> afterwards += { match.disconnect(userId, hasLeft = false) } }
    }

    /** Somebody became a friend, ended a friendship or blocked somebody. */
    fun contactsChanged(connection: LiveConnection) = step {
        sendOnline(connection)
        sendList(connection)
        lobbyByUser[connection.userId]?.takeIf { it.invites.isNotEmpty() }?.let(::changed)
    }

    /** Is the user in a match that runs or is about to start? */
    fun isPlaying(userId: ObjectId): Boolean = lock.withLock {
        lobbyByUser[userId]?.let { it.isBusy && it.members.getValue(userId).isPlayer } ?: false
    }

    fun overview(userId: ObjectId, contacts: LiveContacts): LiveOverview = lock.withLock {
        val (running, open) = lobbies.values.partition { it.isBusy }
        LiveOverview(
            playersOnline = lobbies.values.sumOf { lobby -> lobby.members.values.count { it.connected } },
            openLobbies = open.count { LobbyRules.canSee(it, userId, contacts, now()) },
            runningMatches = running.size,
        )
    }

    // ── Frames ──

    fun handle(connection: LiveConnection, frame: ClientFrame, ref: String?) {
        val userId = connection.userId
        if (frame is ClientFrame.Game) return passToMatch(connection, frame, ref)
        step {
            when (frame) {
                is ClientFrame.CreateLobby -> create(connection, frame)
                is ClientFrame.JoinLobby -> join(connection, find(frame.lobbyId), frame.asSpectator)
                is ClientFrame.AnswerInvite -> answerInvite(connection, frame)
                is ClientFrame.Hello -> refuse(ErrorCode.BAD_MESSAGE, "Hello was already said")
                is ClientFrame.Game, is ClientFrame.Time -> Unit
                is ClientFrame.LeaveLobby -> leave(lobbyOf(userId), userId, LeaveReason.LEFT)
                is ClientFrame.Kick -> kick(lobbyOf(userId), userId, frame.userId)
                is ClientFrame.VoteKick -> voteKick(lobbyOf(userId), userId, frame)
                is ClientFrame.Invite -> invite(lobbyOf(userId), connection, frame)
                is ClientFrame.Start -> start(lobbyOf(userId), userId)
                is ClientFrame.ToLobby -> lobbyOf(userId).let {
                    it.requireHost(userId)
                    it.requirePhase(LobbyPhase.ENDED)
                    openAgain(it)
                }
                is ClientFrame.SetVisibility -> change(userId) {
                    requireHost(userId)
                    visibility = frame.visibility
                }
                is ClientFrame.SetGame -> change(userId) { setGame(userId, game(frame.gameId, connection)) }
                is ClientFrame.SetSettings -> change(userId) { setSettings(userId, frame.settings) }
                is ClientFrame.SetTeam -> change(userId) { setTeam(userId, frame.team) }
                is ClientFrame.AssignTeam -> change(userId) { assignTeam(userId, frame.userId, frame.team) }
                is ClientFrame.ShuffleTeams -> change(userId) { shuffleTeams(userId) }
                is ClientFrame.SetReady -> change(userId) { setReady(userId, frame.ready) }
                is ClientFrame.SetLook -> change(userId) { setLook(userId, frame.look) }
                is ClientFrame.SetRole -> change(userId) { setRole(userId, frame.role) }
                is ClientFrame.SuggestGame -> change(userId) { suggest(userId, frame.gameId?.let { game(it, connection).gameId }) }
                is ClientFrame.Chat -> chat(lobbyOf(userId), userId, frame.text)
                is ClientFrame.CancelStart -> change(userId) { cancelStart(userId) }
                is ClientFrame.Rematch -> change(userId) { wantRematch(userId) }
                is ClientFrame.JoinMatch -> joinMatch(lobbyOf(userId), connection, frame.join, ref)
            }
        }
    }

    private fun passToMatch(connection: LiveConnection, frame: ClientFrame.Game, ref: String?) {
        val match = lock.withLock { lobbyOf(connection.userId).match } ?: refuse(ErrorCode.NOT_RUNNING, "No match is running")
        match.input(connection.userId, connection, frame.payload, ref)
    }

    private fun chat(lobby: Lobby, userId: ObjectId, text: String) {
        if (text.isBlank()) refuse(ErrorCode.BAD_MESSAGE, "text is empty")
        val insiders = lobby.match?.chatInsiders
        val isOutOnly = insiders != null && userId !in insiders
        val message = ServerFrame.Chat(lobby.id.toHexString(), userId.toHexString(), text, isOutOnly)
        lobby.members.keys.filter { !isOutOnly || it !in insiders.orEmpty() }.forEach { connections.send(it, message) }
    }

    private fun Step.change(userId: ObjectId, action: Lobby.() -> Unit) {
        val lobby = lobbyOf(userId)
        lobby.action()
        changed(lobby)
    }

    private fun lobbyOf(userId: ObjectId): Lobby = lobbyByUser[userId] ?: refuse(ErrorCode.NOT_MEMBER, "Not in a lobby")

    private fun find(lobbyId: ObjectId): Lobby = lobbies[lobbyId] ?: refuseUnknownLobby()

    private fun refuseUnknownLobby(): Nothing = refuse(ErrorCode.LOBBY_NOT_FOUND, "This lobby does not exist")

    private fun game(gameId: String, connection: LiveConnection): LiveGameDefinition =
        catalog[gameId]?.takeIf { it.isKnownTo(connection.features) } ?: refuse(ErrorCode.UNKNOWN_GAME, "Unknown game")

    private fun Step.create(connection: LiveConnection, frame: ClientFrame.CreateLobby) {
        val userId = connection.userId
        val game = game(frame.gameId, connection)
        // A lobby the creator is alone in closes with this, so it doesn't count
        val closing = if (lobbyByUser[userId]?.members?.size == 1) 1 else 0
        if (lobbies.size - closing >= LiveLimits.MAX_LOBBIES) refuse(ErrorCode.SERVER_FULL, "Too many lobbies right now")
        lobbyByUser[userId]?.let { leave(it, userId, LeaveReason.REPLACED) }
        val lobby = Lobby(ObjectId.get(), game, frame.visibility, userId, catalog.values)
        lobbies[lobby.id] = lobby
        enter(lobby, connection, asSpectator = false)
    }

    private fun Step.join(connection: LiveConnection, lobby: Lobby, asSpectator: Boolean) {
        val userId = connection.userId
        LobbyRules.joinRefusal(lobby, userId, connection.contacts, connection.features, now())?.let { code ->
            if (code == ErrorCode.LOBBY_NOT_FOUND) refuseUnknownLobby()
            refuse(code, "Joining is not possible")
        }
        lobbyByUser[userId]?.let { leave(it, userId, LeaveReason.REPLACED) }
        enter(lobby, connection, asSpectator)
    }

    private fun Step.enter(lobby: Lobby, connection: LiveConnection, asSpectator: Boolean) {
        val userId = connection.userId
        if (lobby.invites[userId] != null) connection.send(ServerFrame.InviteGone(lobby.id.toHexString()))
        lobby.add(userId, asSpectator, now(), connection.features)
        // The connection may have ended while this frame waited for the lock
        if (!connections.isOnline(userId)) lobby.connectionLost(userId, now())
        lobbyByUser[userId] = lobby
        changed(lobby)
        lobby.match?.let { match -> afterwards += { match.arrive(userId) } }
    }

    private fun Step.leave(lobby: Lobby, userId: ObjectId, reason: LeaveReason) {
        lobby.remove(userId)
        left(lobby, userId, reason)
    }

    private fun Step.kick(lobby: Lobby, by: ObjectId, userId: ObjectId) {
        lobby.kick(userId, by)
        left(lobby, userId, LeaveReason.KICKED)
    }

    private fun Step.voteKick(lobby: Lobby, by: ObjectId, frame: ClientFrame.VoteKick) {
        lobby.voteKick(by, frame.userId, frame.vote, now())
        changed(lobby)
        kickOutvoted(lobby)
    }

    /** One after the other: with a kicked person their votes against others go too. */
    private fun Step.kickOutvoted(lobby: Lobby) {
        while (true) {
            val userId = lobby.kickVotes.decided().firstOrNull() ?: return
            lobby.expel(userId)
            left(lobby, userId, LeaveReason.KICKED)
        }
    }

    private fun Step.left(lobby: Lobby, userId: ObjectId, reason: LeaveReason) {
        lobbyByUser.remove(userId)
        connections.send(userId, ServerFrame.LobbyLeft(lobby.id.toHexString(), reason))
        changed(lobby)
        val match = lobby.match
        if (lobby.members.isEmpty()) {
            lobbies.remove(lobby.id)
            lobby.invites.values.filter { !it.declined }
                .forEach { connections.send(it.userId, ServerFrame.InviteGone(lobby.id.toHexString())) }
            if (match != null) afterwards += { match.cancel() }
        } else if (match != null) {
            afterwards += { match.disconnect(userId, hasLeft = true) }
        }
    }

    // ── Invites ──

    /** A friend in the live games area gets the invite as a frame, everybody else as a notification. */
    private fun Step.invite(lobby: Lobby, inviter: LiveConnection, frame: ClientFrame.Invite) {
        val userId = frame.userId
        val time = now()
        val isNotification = !connections.isOnline(userId)
        when {
            userId in lobby.members -> refuse(ErrorCode.ALREADY_MEMBER, "Already in this lobby")
            userId !in inviter.contacts.friends -> refuse(ErrorCode.NOT_FRIENDS, "Only friends can be invited")
            lobby.isKicked(userId) -> refuse(ErrorCode.KICKED, "This user was kicked from the lobby")
            connections.of(userId)?.let { lobby.isUnknownTo(it.features) } == true -> refuse(ErrorCode.NOT_ALLOWED, "Their app doesn't have this game")
            userId in lobby.invites -> refuse(ErrorCode.ALREADY_INVITED, "Already invited")
            lobby.invites.size >= LiveLimits.MAX_PENDING_INVITES -> refuse(ErrorCode.TOO_MANY_INVITES, "Too many open invites")
        }
        inviteLimits.refusal(inviter.userId, userId, isNotification, time)?.let { refuse(it, "Too many invites to this friend or in this hour") }
        val validFor = if (isNotification) LiveLimits.NOTIFIED_INVITE_MS else LiveLimits.INVITE_MS
        val invite = LobbyInvite(userId, inviter.userId, frame.message, time + validFor)
        lobby.invite(invite)
        inviteLimits.record(inviter.userId, userId, isNotification, time)
        if (isNotification) {
            inviteNotifier.notify(userId, inviter.userId, lobby.id, lobby.definition.gameId, invite.message, invite.expiresAt)
        } else {
            connections.send(userId, invite.toFrame(lobby))
        }
        changed(lobby)
    }

    private fun LobbyInvite.toFrame(lobby: Lobby) = ServerFrame.Invite(
        lobbyId = lobby.id.toHexString(),
        gameId = lobby.definition.gameId,
        fromUserId = invitedBy.toHexString(),
        expiresAt = expiresAt,
        message = message,
    )

    private fun Step.answerInvite(connection: LiveConnection, frame: ClientFrame.AnswerInvite) {
        val lobby = lobbies[frame.lobbyId]
        val invite = lobby?.validInvite(connection.userId, now()) ?: refuse(ErrorCode.INVITE_EXPIRED, "The invite is no longer valid")
        if (frame.accept) {
            join(connection, lobby, asSpectator = false)
        } else {
            invite.declined = true
            changed(lobby)
        }
    }

    // ── Matches ──

    private fun Step.start(lobby: Lobby, userId: ObjectId) {
        lobby.requireHost(userId)
        lobby.requirePhase(LobbyPhase.LOBBY)
        if (!hasRoomForMatch()) {
            val running = busyLobbies().groupingBy { it.definition.gameId }.eachCount()
            AppLogger.warn("No room for another match, these are running: $running", tag = "live_matches_full")
            refuse(ErrorCode.SERVER_FULL, "Too many matches right now")
        }
        lobby.startCountdown(userId, now())
        changed(lobby)
    }

    private fun hasRoomForMatch(): Boolean = busyLobbies().size < LiveLimits.MAX_RUNNING_GAMES

    private fun busyLobbies(): List<Lobby> = lobbies.values.filter { it.isBusy }

    /** So many of [LiveLimits.MAX_RUNNING_GAMES] places are taken. */
    internal val takenMatchPlaces: Int get() = lock.withLock { busyLobbies().size }

    private fun Step.joinMatch(lobby: Lobby, connection: LiveConnection, join: Boolean, ref: String?) {
        val userId = connection.userId
        val match = lobby.match
        when {
            match == null -> {
                if (!join) refuse(ErrorCode.WRONG_PHASE, "Nobody waits for a round here")
                lobby.joinRematch(userId)
                changed(lobby)
            }
            join -> {
                lobby.requireMayJoinRunning(userId)
                afterwards += { match.join(userId, connection, ref) }
            }
            else -> afterwards += { match.takeJoinBack(userId) }
        }
    }

    /** Called by the match under its own lock. */
    private fun claimSeat(lobby: Lobby, match: RunningMatch, userId: ObjectId): Boolean {
        var isClaimed = false
        step {
            isClaimed = lobby.match === match && lobby.claimSeat(userId)
            if (isClaimed) changed(lobby)
        }
        return isClaimed
    }

    private fun Step.startRematch(lobby: Lobby, time: Long) {
        removeDisconnected(lobby)
        lobby.startRematch(time)
        changed(lobby)
    }

    private fun Step.playNextPartyGame(lobby: Lobby, time: Long) {
        removeGoneForLong(lobby, time)
        lobby.playNextPartyGame(time)
        changed(lobby)
    }

    private fun Step.removeGoneForLong(lobby: Lobby, time: Long) = lobby.members.values
        .filter { member -> member.disconnectedAt?.let { time - it >= LiveLimits.DISCONNECT_GRACE_MS } ?: false }
        .forEach { leave(lobby, it.userId, LeaveReason.LEFT) }

    private fun Step.removeDisconnected(lobby: Lobby) =
        lobby.members.values.filter { !it.connected }.forEach { leave(lobby, it.userId, LeaveReason.LEFT) }

    private fun Step.launch(lobby: Lobby) {
        val match = RunningMatch(
            lobbyId = lobby.id.toHexString(),
            definition = lobby.definition,
            players = lobby.matchPlayers(),
            settings = lobby.settings,
            scheduler = scheduler,
            now = now,
            present = { presentMembers(lobby) },
            isHost = { userId -> lock.withLock { lobby.hostId == userId } },
            claimSeat = { match, userId -> claimSeat(lobby, match, userId) },
            keptByGame = lobby.keptByGame,
            onEnd = { match, results, error -> matchEnded(lobby, match, results, error) },
        )
        lobby.run(match, now())
        val people = lobby.players.map { it.userId }
        val started = "Started a match of ${lobby.definition.gameId}: ${people.size} people (${people.joinToString { AppLogger.nameOf(it) }}) and ${lobby.botCount} computer players${if (lobby.party != null) ", in a party" else ""}"
        val host = lobby.hostId
        changed(lobby)
        afterwards += {
            val seed = Random.nextLong()
            AppLogger.debug("$started, seed $seed", user = host, tag = "live_match_started")
            match.launch(seed)
        }
    }

    private fun presentMembers(lobby: Lobby): Map<ObjectId, LiveConnection> = lock.withLock {
        lobby.members.keys.mapNotNull { userId -> connections.of(userId)?.let { userId to it } }.toMap()
    }

    /** Called by the match under its own lock. */
    private fun matchEnded(lobby: Lobby, match: RunningMatch, matchResults: GameResults?, error: ServerFrame.Error?) = step {
        if (lobby.match !== match) return@step
        if (matchResults != null) {
            lobby.showResults(matchResults.summary, matchResults.winners, now())
            results.write(matchResults.scores)
            changed(lobby)
            return@step
        }
        if (error != null) lobby.members.keys.forEach { connections.send(it, error) }
        if (lobby.party == null) return@step openAgain(lobby)
        lobby.showResults(summary = null, winners = emptySet(), now())
        changed(lobby)
    }

    private fun Step.openAgain(lobby: Lobby) {
        removeDisconnected(lobby)
        lobby.openAgain()
        changed(lobby)
    }

    // ── Timers ──

    /** Everything that happens by time: countdown ends, expiries, abandoned matches, batched lists. */
    internal fun sweep() = step {
        val time = now()
        inviteLimits.forgetOld(time)
        lobbies.values.toList().forEach { lobby ->
            sweepInvites(lobby, time)
            if (lobby.kickVotes.endExpired(time)) changed(lobby)
            // Fewer votes are enough after somebody went
            kickOutvoted(lobby)
            when (lobby.phase) {
                LobbyPhase.LOBBY -> removeGoneForLong(lobby, time)
                LobbyPhase.STARTING -> {
                    if (lobby.refitPartyGame(time)) changed(lobby)
                    if (lobby.phase == LobbyPhase.STARTING && time >= (lobby.startsAt ?: time)) launch(lobby)
                }
                LobbyPhase.RUNNING -> {
                    if (lobby.refreshOutPlayers()) listChanged = true
                    if (lobby.refreshJoining()) changed(lobby)
                    if (lobby.isMatchStuck(time)) {
                        lobby.match?.let { afterwards += { it.abort(ErrorCode.MATCH_ABORTED.name, "Nobody is playing any more") } }
                    }
                }
                LobbyPhase.ENDED -> when {
                    lobby.party?.isBetweenGames == true -> if (lobby.isNextPartyGameDue(time) && hasRoomForMatch()) playNextPartyGame(lobby, time)
                    lobby.isRematchAgreed(time) && hasRoomForMatch() -> startRematch(lobby, time)
                    time - (lobby.endedAt ?: time) >= LiveLimits.ENDED_MS -> openAgain(lobby)
                }
            }
        }
        if (listChanged && time - listSentAt >= LiveLimits.LOBBY_LIST_INTERVAL_MS) {
            listChanged = false
            listSentAt = time
            connections.online().forEach(::sendList)
        }
        if (onlineChanged && time - onlineSentAt >= LiveLimits.ONLINE_INTERVAL_MS) {
            onlineChanged = false
            onlineSentAt = time
            connections.online().forEach(::sendOnline)
        }
    }

    private fun Step.sweepInvites(lobby: Lobby, time: Long) {
        val expired = lobby.invites.values.filter { it.expiresAt <= time }
        if (expired.isEmpty()) return
        expired.forEach { invite ->
            lobby.invites.remove(invite.userId)
            if (!invite.declined) connections.send(invite.userId, ServerFrame.InviteGone(lobby.id.toHexString()))
        }
        changed(lobby)
    }

    private fun sendOnline(connection: LiveConnection) {
        val frame = ServerFrame.Online(
            friendIds = connection.contacts.friends.filter(connections::isOnline).map { it.toHexString() }.sorted(),
            total = connections.online().size,
        )
        if (frame == connection.sentOnline) return
        connection.sentOnline = frame
        connection.send(frame)
    }

    private fun sendList(connection: LiveConnection) {
        val userId = connection.userId
        val time = now()
        val own = lobbyByUser[userId]
        val (first, others) = lobbies.values.reversed()
            .filter { LobbyRules.canSee(it, userId, connection.contacts, time) && !it.isUnknownTo(connection.features) }
            .partition { it === own || it.validInvite(userId, time) != null }
        val items = (first + others).take(LiveLimits.MAX_LISTED_LOBBIES).map { it.toListItem(userId, connection.contacts, connection.features, time) }
        if (items == connection.sentLobbies) return
        connection.sentLobbies = items
        connection.send(ServerFrame.Lobbies(items))
    }

    private companion object {
        const val SWEEP_INTERVAL_MS = 100L
    }
}
