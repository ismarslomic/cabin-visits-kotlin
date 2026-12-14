package no.slomic.smarthytte.skirides.client

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.datetime.LocalDate
import no.slomic.smarthytte.properties.SkiRideApiProperties
import no.slomic.smarthytte.properties.SkiRideAppHeadersProperties
import java.io.IOException

/** Fixed app headers: the values the app itself sends, not an operator's choice. */
private const val APP_PLATFORM = "ios"
private const val BUILD_TYPE = "release"
private const val ACCEPT_LANGUAGE = "no"
internal const val DATE_PLACEHOLDER = "{date}"

/**
 * Reads the leaderboard of the ski resort app API. Every request carries `Authorization: Bearer <access token>` and
 * the headers of the app. Built on the shared HTTP client, which retries 5xx, 429 and network failures with back-off.
 *
 * - 200 is decoded. 204 means that nobody skied: [fetchDay] gives null.
 * - 401 renews the access token through [SkiRideAuthService] once and sends the request again. A second 401 is a
 *   [SkiRideAuthException].
 * - Any other status throws [SkiRideRequestException]. The messages never contain tokens, URLs or a response body.
 * - A body with an unexpected shape throws [SkiRideRequestException] without the parse error, which holds a piece of
 *   the body.
 */
class SkiRideStatsClient(
    private val httpClient: HttpClient,
    private val authService: SkiRideAuthService,
    private val api: SkiRideApiProperties,
    private val appHeaders: SkiRideAppHeadersProperties,
) {
    /** True when the login is blocked, see [SkiRideAuthService.isBlocked]. */
    val isBlocked: Boolean get() = authService.isBlocked

    /**
     * Keeps the login alive, see [SkiRideAuthService.keepAlive].
     *
     * @return true when the refresh token was used now
     * @throws SkiRideAuthException when the login does not work
     * @throws SkiRideRequestException when the auth server fails
     */
    suspend fun keepLoginAlive(): Boolean = try {
        authService.keepAlive()
    } catch (e: IOException) {
        throw SkiRideRequestException("Ski ride stats login failed: ${e::class.simpleName}")
    }

    /**
     * The leaderboard of [date], or null when the API has nothing for the day.
     *
     * @throws SkiRideAuthException when the login does not work
     * @throws SkiRideRequestException when the API fails or answers something unexpected
     */
    suspend fun fetchDay(date: LocalDate): SkiRideDayResponse? {
        val path = api.dayPath.replace(DATE_PLACEHOLDER, date.toString())
        return fetch(path)?.let { decode<SkiRideDayResponse>(it, "day") }
    }

    /**
     * Every season, week and day with stats for the user and the friends of the user.
     *
     * @throws SkiRideAuthException when the login does not work
     * @throws SkiRideRequestException when the API fails or answers something unexpected
     */
    suspend fun fetchPeriods(): SkiRidePeriodsResponse {
        val text = fetch(api.periodsPath) ?: throw SkiRideRequestException("Ski ride stats periods answered no content")
        return decode<SkiRidePeriodsResponse>(text, "periods")
    }

    // The parse error is not the cause: its message holds a piece of the body, with names of friends
    private inline fun <reified T> decode(text: String, what: String): T =
        runCatching { skiRideJson.decodeFromString<T>(text) }
            .getOrElse { throw SkiRideRequestException("Ski ride stats $what response could not be read") }

    /** The body of a 200, null for a 204. */
    private suspend fun fetch(path: String): String? = try {
        var token = authService.accessToken()
        var response = get(path, token)
        if (response.status == HttpStatusCode.Unauthorized) {
            token = authService.accessTokenAfterRejection(token)
            response = get(path, token)
        }
        when (response.status) {
            HttpStatusCode.OK -> response.bodyAsText()

            HttpStatusCode.NoContent -> null

            HttpStatusCode.Unauthorized ->
                throw SkiRideAuthException("The ski ride stats API rejected a renewed access token (401)")

            else -> throw SkiRideRequestException("Ski ride stats request failed: status=${response.status.value}")
        }
    } catch (e: IOException) {
        // A network failure, also while the body is read, or in the login. Not the exception itself as cause: a Ktor
        // message contains the URL
        throw SkiRideRequestException("Ski ride stats request failed: ${e::class.simpleName}")
    }

    private suspend fun get(path: String, token: String): HttpResponse = httpClient.get(api.baseUrl + path) {
        header(HttpHeaders.Authorization, "Bearer $token")
        header(HttpHeaders.Accept, "application/json")
        header(HttpHeaders.AcceptLanguage, ACCEPT_LANGUAGE)
        header("x-app-platform", APP_PLATFORM)
        header("x-build-type", BUILD_TYPE)
        appHeaders.instanceId.value.takeIf { it.isNotBlank() }?.let { header("x-app-instanceid", it) }
        appHeaders.appVersion.takeIf { it.isNotBlank() }?.let { header("x-app-version", it) }
        appHeaders.userAgent.takeIf { it.isNotBlank() }?.let { header(HttpHeaders.UserAgent, it) }
    }
}
