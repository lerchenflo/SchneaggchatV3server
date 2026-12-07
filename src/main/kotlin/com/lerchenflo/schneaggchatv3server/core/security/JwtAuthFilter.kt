package com.lerchenflo.schneaggchatv3server.core.security

import com.lerchenflo.schneaggchatv3server.repository.RefreshTokenRepository
import com.lerchenflo.schneaggchatv3server.repository.UserRepository
import com.lerchenflo.schneaggchatv3server.util.RequestLogContext
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.bson.types.ObjectId
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter

@Component
class JwtAuthFilter(
    private val jwtService: JwtService,
    private val refreshTokenRepository: RefreshTokenRepository,
    private val userRepository: UserRepository,
): OncePerRequestFilter() {


    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain
    ) {

        //Filter all other requests
        // Authorization: Bearer <Token>
        val authHeader = request.getHeader("Authorization")
        if (authHeader != null && authHeader.startsWith("Bearer ")) {
            if (jwtService.validateAccessToken(authHeader)) {
                val userId = jwtService.getUserIdFromToken(authHeader)
                val sessionId = jwtService.getSessionIdFromToken(authHeader)
                if (!isAlive(userId, sessionId)) {
                    filterChain.doFilter(request, response)
                    return
                }

                val auth = UsernamePasswordAuthenticationToken(userId, null, emptyList())
                auth.details = sessionId
                SecurityContextHolder.getContext().authentication = auth
                //Kept on the log context too: Spring Security clears its own context before
                //RequestLogFilter writes the failed-request row.
                RequestLogContext.current()?.userId = userId

            }
        }

        filterChain.doFilter(request, response)
    }

    /**
     * A valid signature is not enough: the token's device session must still exist, so ending a
     * device, logging out and deleting the account stop its access token at once, not when it
     * expires. Admin panel tokens carry no session (see AuthService login for WEB): for them the
     * user must still exist.
     */
    private fun isAlive(userId: String, sessionId: String?): Boolean = when {
        sessionId != null -> ObjectId.isValid(sessionId) && refreshTokenRepository.existsById(ObjectId(sessionId))
        else -> ObjectId.isValid(userId) && userRepository.existsById(ObjectId(userId))
    }
}