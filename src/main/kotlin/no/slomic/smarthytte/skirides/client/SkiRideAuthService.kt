package no.slomic.smarthytte.skirides.client

import io.ktor.client.HttpClient
import io.ktor.client.request.forms.FormDataContent
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.http.parameters
import io.ktor.util.logging.KtorSimpleLogger
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import no.slomic.smarthytte.plugins.NoRetry
import no.slomic.smarthytte.properties.SkiRideAuthProperties
import no.slomic.smarthytte.skirides.SkiRideTokenRepository
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** The access token is renewed this long before it expires, so a call never starts with a token about to expire. */
private val TOKEN_MARGIN = 60.seconds

/**
 * The refresh token is used at least this often, also when there is nothing to fetch. A refresh token that is not used
 * for a while may expire, for example between two visits or over the summer.
 */
val KEEP_ALIVE_INTERVAL = 24.hours

private val ERRORS_THAT_NEED_NEW_LOGIN = setOf("invalid_grant", "invalid_client", "unauthorized_client")

internal val skiRideJson = Json { ignoreUnknownKeys = true }

/**
 * Gives a valid access token for the ski resort app API.
 *
 * - The access token is cached in memory, with a [TOKEN_MARGIN]. One caller at a time renews (mutex), so a rotated
 *   refresh token is never spent twice.
 * - The refresh token is read from [SkiRideTokenRepository]. While the table is empty it is seeded from the configured
 *   refresh token. A new refresh token from the server is stored before anything else happens, and kept in memory when
 *   the write fails.
 * - A rejected refresh token (`invalid_grant`) deletes the stored row and blocks the service until the application
 *   restarts: the owner captures a new refresh token and sets it in the configuration. See [isBlocked].
 * - The token call is never retried after a network failure, because the server may have rotated the token already and
 *   a retry would send the spent one.
 *
 * Tokens are never logged or put in a message.
 */
class SkiRideAuthService(
    private val httpClient: HttpClient,
    private val tokenRepository: SkiRideTokenRepository,
    private val auth: SkiRideAuthProperties,
    private val clock: Clock = Clock.System,
) {
    private val logger = KtorSimpleLogger(SkiRideAuthService::class.java.name)
    private val mutex = Mutex()
    private var cachedToken: CachedToken? = null

    // Kept in memory as well, so a rotated token survives a failed write and is stored with the next renewal
    private var currentRefreshToken: String? = null
    private var persistedRefreshToken: String? = null
    private var isRefreshTokenLoaded = false
    private var lastRenewedAt: Instant? = null

    /** True after a rejected refresh token. Nothing works until the application restarts with a new token. */
    @Volatile
    var isBlocked: Boolean = false
        private set

    /**
     * Uses the refresh token when it was not used during the last [KEEP_ALIVE_INTERVAL] (also right after the start),
     * so it does not expire from being idle. A renewal for a fetch counts as a use. Does nothing when blocked.
     *
     * @return true when the refresh token was used now, false when it was used recently or the login is blocked
     */
    suspend fun keepAlive(): Boolean = mutex.withLock {
        val isRecent = lastRenewedAt?.let { clock.now() - it < KEEP_ALIVE_INTERVAL } == true
        val isDue = !isBlocked && !isRecent
        if (isDue) renew()
        isDue
    }

    /** A valid access token, renewed first if needed. */
    suspend fun accessToken(): String = mutex.withLock { cachedOrRenewed() }

    /**
     * Call when the API rejected [rejectedToken] (401). Renews unless another caller already did, so two rejected
     * calls renew once.
     */
    suspend fun accessTokenAfterRejection(rejectedToken: String): String = mutex.withLock {
        if (cachedToken?.value == rejectedToken) cachedToken = null
        cachedOrRenewed()
    }

    private suspend fun cachedOrRenewed(): String {
        if (isBlocked) throw SkiRideAuthException("The ski ride stats login is blocked until the application restarts")
        val usable = cachedToken?.takeIf { it.expiresAt - TOKEN_MARGIN > clock.now() }
        return usable?.value ?: renew()
    }

    private suspend fun renew(): String {
        loadRefreshToken()
        val stored = currentRefreshToken ?: throw SkiRideAuthException(
            "No ski ride stats refresh token is stored, set SKI_RIDE_STATS_REFRESH_TOKEN and restart",
        )
        val (accessToken, refreshToken, expiresIn) = refresh(stored)

        // The rotated token first, before the access token is used for anything
        refreshToken?.let { currentRefreshToken = it }
        persistIfChanged()
        logger.info("Ski ride stats token renewed: expires_in=$expiresIn rotated=${refreshToken != null}")
        lastRenewedAt = clock.now()
        cachedToken = CachedToken(accessToken, clock.now() + expiresIn.seconds)
        return accessToken
    }

    private suspend fun loadRefreshToken() {
        if (isRefreshTokenLoaded) return
        persistedRefreshToken = tokenRepository.findRefreshToken()
        currentRefreshToken = persistedRefreshToken ?: auth.refreshToken.value.takeIf { it.isNotBlank() }
        persistIfChanged()
        isRefreshTokenLoaded = true
    }

    private suspend fun persistIfChanged() {
        val current = currentRefreshToken ?: return
        val isChanged = current != persistedRefreshToken
        if (isChanged) {
            tokenRepository.saveRefreshToken(current)
            persistedRefreshToken = current
        }
    }

    private suspend fun refresh(storedRefreshToken: String): SkiRideTokenResponse {
        val response = httpClient.post(auth.baseUrl + auth.tokenPath) {
            // After a timeout or a 5xx the server may have rotated the token already, a retry would send the spent one
            attributes.put(NoRetry, Unit)
            setBody(
                FormDataContent(
                    parameters {
                        append("grant_type", "refresh_token")
                        append("client_id", auth.clientId)
                        append("refresh_token", storedRefreshToken)
                        auth.scope.takeIf { it.isNotBlank() }?.let { append("scope", it) }
                    },
                ),
            )
        }
        val text = response.bodyAsText()
        val error = errorCode(text)
        if (error == "invalid_grant") {
            // The refresh token is spent or revoked: forget it and stop until the owner has set a new one. The row goes
            // first: when the delete fails nothing is blocked, so the next pass meets invalid_grant and deletes again
            tokenRepository.deleteRefreshToken()
            currentRefreshToken = null
            persistedRefreshToken = null
            isBlocked = true
        }
        return if (response.status == HttpStatusCode.OK) decodeTokens(text) else throw refreshFailure(error, response)
    }

    private fun decodeTokens(text: String): SkiRideTokenResponse =
        runCatching { skiRideJson.decodeFromString<SkiRideTokenResponse>(text) }
            // The parse error is not the cause: its message contains a piece of the body, which holds tokens
            .getOrElse { throw SkiRideRequestException("Ski ride stats token response could not be read") }

    private fun errorCode(text: String): String? =
        runCatching { skiRideJson.decodeFromString<SkiRideErrorResponse>(text).error }.getOrNull()

    // Not a data class: its toString would print the token
    private class CachedToken(val value: String, val expiresAt: Instant)
}

private fun refreshFailure(error: String?, response: HttpResponse): RuntimeException = when (error) {
    "invalid_grant" ->
        SkiRideAuthException("The ski ride stats refresh token was rejected ($error), a new one is needed")

    in ERRORS_THAT_NEED_NEW_LOGIN ->
        SkiRideAuthException("The ski ride stats client was rejected ($error), check the client id")

    else -> SkiRideRequestException("Ski ride stats token request failed: status=${response.status.value} error=$error")
}
