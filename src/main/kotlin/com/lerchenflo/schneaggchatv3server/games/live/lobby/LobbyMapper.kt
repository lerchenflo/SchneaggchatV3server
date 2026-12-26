package com.lerchenflo.schneaggchatv3server.games.live.lobby

import com.lerchenflo.schneaggchatv3server.games.live.LiveContacts
import com.lerchenflo.schneaggchatv3server.games.live.LiveLimits
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameDefinition
import com.lerchenflo.schneaggchatv3server.games.live.party.Party
import com.lerchenflo.schneaggchatv3server.games.live.protocol.GameInfo
import com.lerchenflo.schneaggchatv3server.games.live.protocol.InviteState
import com.lerchenflo.schneaggchatv3server.games.live.protocol.KickVoteState
import com.lerchenflo.schneaggchatv3server.games.live.protocol.LobbyListItem
import com.lerchenflo.schneaggchatv3server.games.live.protocol.Member
import com.lerchenflo.schneaggchatv3server.games.live.protocol.PartyState
import com.lerchenflo.schneaggchatv3server.games.live.protocol.ServerFrame
import com.lerchenflo.schneaggchatv3server.games.live.protocol.Suggestion
import org.bson.types.ObjectId

fun LiveGameDefinition.toGameInfo(features: Set<String>) = GameInfo(
    gameId = gameId,
    minPlayers = minPlayers,
    maxPlayers = if (featureForAllSeats.let { it == null || it in features }) maxPlayers else seatsWithoutFeature,
    supportsTeams = supportsTeams,
    settings = settings(),
)

fun Lobby.toState(visibleInvites: List<LobbyInvite>) = ServerFrame.LobbyState(
    lobbyId = id.toHexString(),
    version = version,
    gameId = definition.gameId,
    visibility = visibility,
    hostId = hostId.toHexString(),
    phase = phase,
    startsAt = startsAt,
    settings = settings,
    members = members.values.map {
        Member(
            userId = it.userId.toHexString(),
            role = it.role,
            ready = it.ready,
            team = it.team,
            connected = it.connected,
            joinedAt = it.joinedAt,
            look = it.look,
        )
    },
    minPlayers = definition.peopleNeeded(settings),
    maxPlayers = seatLimit,
    botCount = botCount,
    invites = visibleInvites.map {
        InviteState(it.userId.toHexString(), it.invitedBy.toHexString(), it.expiresAt, it.declined)
    },
    suggestions = suggestions.map { (userId, gameId) -> Suggestion(userId.toHexString(), gameId) },
    results = results,
    rematch = rematch.map { it.toHexString() },
    kickVotes = kickVotes.running.map { vote ->
        KickVoteState(
            userId = vote.targetId.toHexString(),
            startedBy = vote.startedBy.toHexString(),
            voters = kickVotes.countedVoters(vote).map { it.toHexString() },
            needed = kickVotes.needed(vote.targetId),
            expiresAt = vote.expiresAt,
        )
    },
    canJoin = canJoin.map { it.toHexString() },
    waitsToJoin = waitsToJoin.map { it.toHexString() },
    party = party?.toState(),
)

private fun Party.toState() = PartyState(
    number = gameIds.size,
    total = LiveLimits.PARTY_GAMES,
    games = gameIds,
    winners = winners.map { ids -> ids.map { it.toHexString() } },
    wins = wins.mapKeys { (userId, _) -> userId.toHexString() },
    nextAt = nextAt,
    winnerIds = winnerIds?.map { it.toHexString() },
)

fun Lobby.toListItem(viewerId: ObjectId, contacts: LiveContacts, features: Set<String>, now: Long) = LobbyListItem(
    lobbyId = id.toHexString(),
    gameId = definition.gameId,
    hostId = hostId.toHexString(),
    visibility = visibility,
    phase = phase,
    players = players.size,
    maxPlayers = seatLimit,
    spectators = members.size - players.size,
    joinAs = LobbyRules.joinAs(this, viewerId, contacts, features, now),
    invited = validInvite(viewerId, now) != null,
)
