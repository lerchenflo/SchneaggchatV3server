package com.lerchenflo.schneaggchatv3server.games.live

import com.lerchenflo.schneaggchatv3server.repository.RefreshTokenRepository
import com.lerchenflo.schneaggchatv3server.repository.UserRepository
import org.springframework.stereotype.Component

/**
 * Which connections may no longer be open: the device was logged out or ended, or the account is gone.
 * The same rule as for every request (JwtAuthFilter), asked again while the socket is open.
 */
@Component
class LiveSessions(
    private val refreshTokenRepository: RefreshTokenRepository,
    private val userRepository: UserRepository,
) {
    /** One read for all device sessions, and one for the users whose token has none. */
    fun ended(connections: Collection<LiveConnection>): List<LiveConnection> {
        val (withSession, withoutSession) = connections.partition { it.sessionId != null }
        val sessionIds = withSession.mapNotNull { it.sessionId }.distinct()
        val userIds = withoutSession.map { it.userId }.distinct()
        val sessions = if (sessionIds.isEmpty()) emptySet() else refreshTokenRepository.findAllById(sessionIds).map { it.id }.toSet()
        val users = if (userIds.isEmpty()) emptySet() else userRepository.findAllById(userIds).map { it.id }.toSet()
        return withSession.filter { it.sessionId !in sessions } + withoutSession.filter { it.userId !in users }
    }
}
