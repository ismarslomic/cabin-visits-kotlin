package no.slomic.smarthytte.skirides

import com.sksamuel.hoplite.Masked
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.forms.FormDataContent
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.http.headersOf
import no.slomic.smarthytte.plugins.installRetry
import no.slomic.smarthytte.properties.SkiRideApiProperties
import no.slomic.smarthytte.properties.SkiRideAppHeadersProperties
import no.slomic.smarthytte.properties.SkiRideAuthProperties
import no.slomic.smarthytte.skirides.client.SkiRideAuthService
import no.slomic.smarthytte.skirides.client.SkiRideStatsClient
import kotlin.time.Clock
import kotlin.time.Instant

/** Made-up hosts and paths: nothing in the tests points to a real service. */
internal const val TEST_API_HOST = "api.example.test"
internal const val TEST_AUTH_HOST = "auth.example.test"
internal const val TEST_DAY_PATH = "/ski/day/{date}"
internal const val TEST_PERIODS_PATH = "/ski/periods"
internal const val TEST_TOKEN_PATH = "/oauth/token"

internal val TEST_NOW = Instant.parse("2026-12-13T10:00:00Z")

internal class TestClock(var current: Instant = TEST_NOW) : Clock {
    override fun now(): Instant = current
}

internal class SkiReply(
    val status: HttpStatusCode,
    val body: String = "",
    val headers: List<Pair<String, String>> = emptyList(),
    val failure: Throwable? = null,
)

internal fun jsonReply(body: String, status: HttpStatusCode = HttpStatusCode.OK) = SkiReply(status, body)

internal fun noContent() = SkiReply(HttpStatusCode.NoContent)

internal fun failing(throwable: Throwable) = SkiReply(HttpStatusCode.OK, failure = throwable)

internal fun tokenReply(access: String, refresh: String? = null, expiresIn: Long = 3600) = jsonReply(
    buildString {
        append("""{"access_token":"$access","token_type":"Bearer","expires_in":$expiresIn,"id_token":"id-token"""")
        refresh?.let { append(""","refresh_token":"$it"""") }
        append("}")
    },
)

internal fun oauthError(error: String, status: HttpStatusCode = HttpStatusCode.BadRequest) =
    jsonReply("""{"error":"$error"}""", status)

internal class DayEntry(val profileId: Long, val value: Int?, val isPrivate: Boolean = false)

/** A day response. Every entry has a made-up name, which the app must not read. */
internal fun dayJson(
    date: String,
    entries: List<DayEntry>,
    isFrozen: Boolean = true,
    seasonId: String = "31",
    updatedAt: String = "2026-12-06T02:16:43+00:00",
): String {
    val entriesJson = entries.joinToString(",") {
        """{"position":1,"profileId":${it.profileId},"isPrivate":${it.isPrivate},"name":"Name ${it.profileId}",""" +
            """"value":${it.value}}"""
    }
    return """{"periodData":{"periodType":"Day","startDate":"$date","seasonId":"$seasonId","weekId":"3149"},""" +
        """"entries":[$entriesJson],"updatedAtUtc":"$updatedAt","frozen":$isFrozen}"""
}

internal fun periodsJson(vararg seasons: Triple<Int, String, List<String>>): String = """{"seasons":[""" +
    seasons.joinToString(",") { (id, type, days) ->
        """{"id":"$id","name":"Season $id","type":"$type","weeks":[{"id":"w$id","year":2026,"weekNumber":1,""" +
            """"days":[${days.joinToString(",") { "\"$it\"" }}]}]}"""
    } + "]}"

internal class RecordedCall(val host: String, val path: String, val authorization: String?, val form: Parameters?)

/**
 * A fake of the ski resort app API and its auth server on one [MockEngine]. Scripted answers are used in order, the
 * [dayReplies] fallback after that. A request without an answer fails the test.
 */
internal class FakeSkiRideServer(withRetry: Boolean = false) {
    val calls = mutableListOf<RecordedCall>()
    val tokenScript = ArrayDeque<SkiReply>()
    val periodsScript = ArrayDeque<SkiReply>()
    val dayScript = mutableMapOf<String, ArrayDeque<SkiReply>>()

    /** The answer for a day without scripted answers left. */
    val dayReplies = mutableMapOf<String, SkiReply>()
    var defaultToken: SkiReply = tokenReply("access-1")

    private val engine = MockEngine { request ->
        val path = request.url.encodedPath
        val isAuth = request.url.host == TEST_AUTH_HOST
        val form = (request.body as? FormDataContent)?.formData
        calls += RecordedCall(request.url.host, path, request.headers[HttpHeaders.Authorization], form)
        val reply = when {
            isAuth -> tokenScript.removeFirstOrNull() ?: defaultToken

            path == TEST_PERIODS_PATH -> periodsScript.removeFirstOrNull() ?: error("No periods reply")

            else -> {
                val date = path.substringAfterLast('/')
                dayScript[date]?.removeFirstOrNull() ?: dayReplies[date] ?: noContent()
            }
        }
        reply.failure?.let { throw it }
        respond(
            content = reply.body,
            status = reply.status,
            headers = headersOf(
                HttpHeaders.ContentType to listOf("application/json"),
                *reply.headers.map { (name, value) -> name to listOf(value) }.toTypedArray(),
            ),
        )
    }

    val httpClient = HttpClient(engine) { if (withRetry) installRetry(maxDelayMillis = 1, randomizationMillis = 0) }

    val dayCalls: List<String> get() = calls.filter { it.host == TEST_API_HOST && it.path != TEST_PERIODS_PATH }
        .map { it.path.substringAfterLast('/') }
    val periodsCalls: Int get() = calls.count { it.path == TEST_PERIODS_PATH }
    val tokenCalls: List<RecordedCall> get() = calls.filter { it.host == TEST_AUTH_HOST }
}

internal fun testApiProperties() = SkiRideApiProperties("https://$TEST_API_HOST", TEST_DAY_PATH, TEST_PERIODS_PATH)

internal fun testAuthProperties(bootstrapRefreshToken: String = "", scope: String = "") = SkiRideAuthProperties(
    "https://$TEST_AUTH_HOST",
    TEST_TOKEN_PATH,
    "client-1",
    Masked(bootstrapRefreshToken),
    scope,
)

internal fun testAppHeaders(instanceId: String = "instance-1", userAgent: String = "TestAgent/1.0") =
    SkiRideAppHeadersProperties(Masked(instanceId), userAgent, "9.9.9")

internal fun authService(
    server: FakeSkiRideServer,
    repository: SkiRideTokenRepository = FakeSkiRideTokenRepository("refresh-1"),
    clock: Clock = TestClock(),
    bootstrapRefreshToken: String = "",
    scope: String = "",
) = SkiRideAuthService(server.httpClient, repository, testAuthProperties(bootstrapRefreshToken, scope), clock)

internal fun statsClient(server: FakeSkiRideServer, authService: SkiRideAuthService = authService(server)) =
    SkiRideStatsClient(server.httpClient, authService, testApiProperties(), testAppHeaders())
