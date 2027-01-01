package com.lerchenflo.schneaggchatv3server.core.security

import io.jsonwebtoken.Claims
import io.jsonwebtoken.Jwts
import io.jsonwebtoken.security.Keys
import org.bson.types.ObjectId
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.HttpStatusCode
import org.springframework.stereotype.Service
import org.springframework.web.server.ResponseStatusException
import java.security.MessageDigest
import java.util.*
import javax.crypto.SecretKey

@Service
class JwtService(
    //Inject jwt secret from .env -> docker-compose.yaml -> application.properties -> here
    @Value($$"${jwt.secret}") private val jwtSecret: String,
    /** The secret before the last change, blank when there is none. See [readRefreshToken]. */
    @Value($$"${jwt.secret-old:}") private val oldJwtSecret: String,
    @Value("\${apns.debug}") private val apnsDebug: Boolean,

    ) {
    private companion object {
        /** The id of the device's [com.lerchenflo.schneaggchatv3server.authentication.model.RefreshToken]. */
        const val SESSION_ID_CLAIM = "sid"

        /** Fingerprint of the password hash a reset token was made for. */
        const val PASSWORD_CLAIM = "pw"

        const val MIN_SECRET_BYTES = 32
    }

    // The secret signs every token: whoever guesses it can log in as any user
    init {
        check(jwtSecret.toByteArray().size >= MIN_SECRET_BYTES) { "JWT_SECRET is too short, create one with: openssl rand -hex 64" }
        check(oldJwtSecret != jwtSecret) { "JWT_SECRET_OLD and JWT_SECRET are the same" }
    }

    private val secretKey = Keys.hmacShaKeyFor(jwtSecret.toByteArray())
    private val oldSecretKey = oldJwtSecret.takeIf { it.isNotBlank() }?.let { Keys.hmacShaKeyFor(it.toByteArray()) }
    private val accessTokenValidityMs = 15L /*min*/ * 60L * 1000L    //How long a user can use his access token
    private val debugAccessTokenValidityMs = 15L /*min*/ * 60L * 1000L    //Debug same as release

    val refreshTokenValidityMs = 30L /*days*/ * 24L * 60L * 60L * 1000L
    private val emailTokenValidityMs = 24L * 60L * 60L * 1000L


    private fun generateToken(
        userId: String,
        type: String,
        expiry: Long,
        sessionId: String? = null,
    ): String {

        val now = Date()
        val expiryDate = Date(now.time + expiry)

        return Jwts.builder()
            .header().add("typ", type).and()
            .subject(userId)
            .id(UUID.randomUUID().toString())   // jti - guarantees token uniqueness even within the same millisecond
            .claim("type", type)
            .apply { sessionId?.let { claim(SESSION_ID_CLAIM, it) } }
            .issuedAt(now)
            .expiration(expiryDate)
            .signWith(secretKey, Jwts.SIG.HS256)
            .compact()
    }

    /**
     * Makes the short-lived token a device sends with every request.
     * @param sessionId id of the device's [com.lerchenflo.schneaggchatv3server.authentication.model.RefreshToken]. Null for the
     * admin panel, which has none and never opens a socket.
     * Keywords: access token, jwt, create, sign, login, session
     */
    fun generateAccessToken(userId: String, sessionId: String? = null): String {
        return generateToken(
            userId = userId,
            type = "access_token",
            expiry = if (apnsDebug) debugAccessTokenValidityMs else accessTokenValidityMs,
            sessionId = sessionId,
        )
    }

    fun generateRefreshToken(userId: String): String {

        return generateToken(
            userId = userId,
            type = "refresh_token",
            expiry = refreshTokenValidityMs
        )
    }


    fun validateAccessToken(accessToken: String): Boolean {
        val claims = parseAllClaims(accessToken) ?: return false
        val tokentype = claims["type"] as? String ?: return false
        return tokentype == "access_token"
    }

    /** @property signedWithOldSecret see [readRefreshToken] */
    data class RefreshTokenClaims(val userId: String, val signedWithOldSecret: Boolean)

    /**
     * The content of a valid refresh token, or null. The only place that also accepts the old secret, so
     * after a change of the secret every device gets new tokens with its next refresh instead of a logout.
     *
     * The old secret may be known to others, so with [RefreshTokenClaims.signedWithOldSecret] the signature
     * proves nothing: the caller has to find the token's hash in the database before it acts on it.
     */
    fun readRefreshToken(refreshToken: String): RefreshTokenClaims? {
        val currentClaims = parseAllClaims(refreshToken)
        val claims = currentClaims ?: oldSecretKey?.let { parseAllClaims(refreshToken, it) } ?: return null
        if (claims["type"] != "refresh_token") return null
        return RefreshTokenClaims(claims.subject, signedWithOldSecret = currentClaims == null)
    }

    /**
     * Expiry of a token as epoch millis, or null if it can't be read. Lets a long-lived connection
     * (the admin SSE stream) end when the credential that opened it does, instead of outliving it.
     */
    fun getExpiryMillisFromToken(token: String): Long? {
        return parseAllClaims(token)?.expiration?.time
    }

    /** The device this access token belongs to, see [generateAccessToken]. */
    fun getSessionIdFromToken(token: String): String? {
        return parseAllClaims(token)?.get(SESSION_ID_CLAIM, String::class.java)
    }

    // Authorization: Bearer <Token>
    fun getUserIdFromToken(token: String): String {
        val claims = parseAllClaims(token)
            ?: throw ResponseStatusException(HttpStatusCode.valueOf(401), "Invalid token")
        return claims.subject
    }



    private fun parseAllClaims(token: String, key: SecretKey = secretKey): Claims? {
        val rawToken = token.replace("Bearer ", "")

        if (rawToken.isBlank()) {
            return null
        }

        return try {
            Jwts.parser()
                .verifyWith(key)
                .build()
                .parseSignedClaims(rawToken)
                .payload
        } catch (e: Exception){
            null
        }
    }


    fun generateEmailToken(
        userId: String,
        email: String
    ): String {

        val now = Date()
        val expiryDate = Date(now.time + emailTokenValidityMs) //15 min valid

        return Jwts.builder()
            .subject(userId)
            .claim("type", "emailverification")
            .claim("email", email)
            .issuedAt(now)
            .expiration(expiryDate)
            .signWith(secretKey, Jwts.SIG.HS256)
            .compact()
    }

    /**
     * Validate an email token. returns either null if not valid or the email which got validated and the userid
     */
    fun validateEmailToken(token: String): Pair<String, ObjectId>? {
        val claims = parseAllClaims(token) ?: return null
        val tokentype = claims["type"] as? String ?: return null
        if (tokentype == "emailverification"
            && claims["email"] is String){

            val userid = ObjectId(getUserIdFromToken(token))
            val email = claims["email"] as String
            return Pair(email, userid)
        }
        return null
    }




    fun generateDelAccEmailToken(
        userId: String,
        email: String
    ): String {

        val now = Date()
        val expiryDate = Date(now.time + emailTokenValidityMs) //24 hours valid

        return Jwts.builder()
            .subject(userId)
            .claim("type", "accountdeletion")
            .claim("email", email)
            .issuedAt(now)
            .expiration(expiryDate)
            .signWith(secretKey, Jwts.SIG.HS256)
            .compact()
    }

    fun generateDelAccConfirmToken(
        userId: String,
        email: String
    ): String {

        val now = Date()
        val expiryDate = Date(now.time + (30 * 60 * 1000L)) //30 minutes valid

        return Jwts.builder()
            .subject(userId)
            .claim("type", "accountdeletionconfirm")
            .claim("email", email)
            .issuedAt(now)
            .expiration(expiryDate)
            .signWith(secretKey, Jwts.SIG.HS256)
            .compact()
    }

    /**
     * Validate an email token. returns either null if not valid or the email which got validated and the userid
     */
    fun validateDelAccEmailToken(token: String): Pair<String, ObjectId>? {
        val claims = parseAllClaims(token) ?: return null
        val tokentype = claims["type"] as? String ?: return null
        if (tokentype == "accountdeletion"
            && claims["email"] is String){

            val userid = ObjectId(getUserIdFromToken(token))
            val email = claims["email"] as String
            return Pair(email, userid)
        }
        return null
    }

    /**
     * Validate a confirmation token. returns either null if not valid or the email and userid
     */
    fun validateDelAccConfirmToken(token: String): Pair<String, ObjectId>? {
        val claims = parseAllClaims(token) ?: return null
        val tokentype = claims["type"] as? String ?: return null
        if (tokentype == "accountdeletionconfirm"
            && claims["email"] is String){

            val userid = ObjectId(getUserIdFromToken(token))
            val email = claims["email"] as String
            return Pair(email, userid)
        }
        return null
    }


    /**
     * @param hashedPassword the stored hash of the current password. The token carries its fingerprint,
     * so it stops working as soon as the password changes: a reset link works only once.
     */
    fun generatePasswordResetToken(
        userId: String,
        email: String,
        hashedPassword: String,
    ): String {

        val now = Date()
        val expiryDate = Date(now.time + (60 * 60 * 1000L)) //1 hour valid

        return Jwts.builder()
            .subject(userId)
            .claim("type", "passwordreset")
            .claim("email", email)
            .claim(PASSWORD_CLAIM, passwordFingerprint(hashedPassword))
            .issuedAt(now)
            .expiration(expiryDate)
            .signWith(secretKey, Jwts.SIG.HS256)
            .compact()
    }

    /** The content of a valid reset token, or null. The caller compares [PasswordResetClaims.passwordFingerprint]. */
    fun validatePasswordResetToken(token: String): PasswordResetClaims? {
        val claims = parseAllClaims(token) ?: return null
        if (claims["type"] != "passwordreset") return null

        return PasswordResetClaims(
            email = claims["email"] as? String ?: return null,
            userId = ObjectId(claims.subject),
            passwordFingerprint = claims[PASSWORD_CLAIM] as? String ?: return null,
        )
    }

    data class PasswordResetClaims(val email: String, val userId: ObjectId, val passwordFingerprint: String)

    fun passwordFingerprint(hashedPassword: String): String =
        Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(hashedPassword.toByteArray()))
}
