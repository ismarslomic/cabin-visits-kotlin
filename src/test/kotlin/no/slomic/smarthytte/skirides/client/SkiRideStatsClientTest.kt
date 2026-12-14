package no.slomic.smarthytte.skirides.client

import com.sksamuel.hoplite.Masked
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.ShouldSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.datetime.LocalDate
import no.slomic.smarthytte.properties.SkiRideAppHeadersProperties
import no.slomic.smarthytte.skirides.DayEntry
import no.slomic.smarthytte.skirides.FakeSkiRideServer
import no.slomic.smarthytte.skirides.FakeSkiRideTokenRepository
import no.slomic.smarthytte.skirides.SkiReply
import no.slomic.smarthytte.skirides.TEST_PERIODS_PATH
import no.slomic.smarthytte.skirides.authService
import no.slomic.smarthytte.skirides.dayJson
import no.slomic.smarthytte.skirides.failing
import no.slomic.smarthytte.skirides.jsonReply
import no.slomic.smarthytte.skirides.noContent
import no.slomic.smarthytte.skirides.oauthError
import no.slomic.smarthytte.skirides.statsClient
import no.slomic.smarthytte.skirides.testApiProperties
import no.slomic.smarthytte.skirides.testAppHeaders
import no.slomic.smarthytte.skirides.tokenReply
import no.slomic.smarthytte.utils.getResourceFilePath
import java.io.File
import java.io.IOException
import kotlin.time.Instant

private val DAY = LocalDate(2026, 12, 5)

private fun fixture(name: String) = File(getResourceFilePath("skirides/$name")).readText()

class SkiRideStatsClientTest :
    ShouldSpec({
        context("fetchDay") {
            should("decode the day response, call the day path with the date and send the app headers") {
                val server = FakeSkiRideServer()
                server.tokenScript += tokenReply("access-1")
                val captured = mutableMapOf<String, String?>()
                val engine = MockEngine { request ->
                    listOf(
                        HttpHeaders.Authorization,
                        HttpHeaders.Accept,
                        HttpHeaders.AcceptLanguage,
                        HttpHeaders.UserAgent,
                        "x-app-platform",
                        "x-build-type",
                        "x-app-instanceid",
                        "x-app-version",
                    ).forEach { captured[it] = request.headers[it] }
                    captured["url"] = request.url.toString()
                    respond(fixture("day-response.json"), HttpStatusCode.OK)
                }
                val client = SkiRideStatsClient(
                    HttpClient(engine),
                    authService(server),
                    testApiProperties(),
                    testAppHeaders(),
                )

                val day = client.fetchDay(DAY)!!

                day.updatedAtUtc shouldBe Instant.parse("2026-12-06T02:16:43Z")
                day.periodData.startDate shouldBe DAY
                day.periodData.seasonId shouldBe "31"
                day.entries.map { it.profileId } shouldContainExactly listOf(1001L, 9001L, 1002L, 1003L)
                day.entries.last().value.shouldBeNull()
                captured["url"] shouldBe "https://api.example.test/ski/day/2026-12-05"
                captured[HttpHeaders.Authorization] shouldBe "Bearer access-1"
                captured[HttpHeaders.Accept] shouldBe "application/json"
                captured[HttpHeaders.AcceptLanguage] shouldBe "no"
                captured[HttpHeaders.UserAgent] shouldBe "TestAgent/1.0"
                captured["x-app-platform"] shouldBe "ios"
                captured["x-build-type"] shouldBe "release"
                captured["x-app-instanceid"] shouldBe "instance-1"
                captured["x-app-version"] shouldBe "9.9.9"
            }

            should("leave out the headers that are not configured") {
                val server = FakeSkiRideServer()
                val captured = mutableListOf<String?>()
                val engine = MockEngine { request ->
                    captured += request.headers["x-app-instanceid"]
                    captured += request.headers["x-app-version"]
                    respond("", HttpStatusCode.NoContent)
                }
                val client = SkiRideStatsClient(
                    HttpClient(engine),
                    authService(server),
                    testApiProperties(),
                    SkiRideAppHeadersProperties(Masked(""), "", ""),
                )

                client.fetchDay(DAY).shouldBeNull()

                captured shouldBe listOf(null, null)
            }

            should("give null for 204, when nobody skied") {
                val server = FakeSkiRideServer()
                server.dayReplies["2026-12-05"] = noContent()

                statsClient(server).fetchDay(DAY).shouldBeNull()
            }

            should("not read the names of the entries") {
                val server = FakeSkiRideServer()
                server.dayReplies["2026-12-05"] = jsonReply(dayJson("2026-12-05", listOf(DayEntry(1001, 10))))

                val day = statsClient(server).fetchDay(DAY)!!

                day.entries.single().toString() shouldNotContain "Name"
            }

            should("throw a request exception without the parse error for an answer with another shape") {
                val server = FakeSkiRideServer()
                server.dayReplies["2026-12-05"] = jsonReply("""{"secretField":true}""")

                val failure = shouldThrow<SkiRideRequestException> { statsClient(server).fetchDay(DAY) }

                failure.message shouldContain "could not be read"
                failure.message shouldNotContain "secret"
                failure.cause.shouldBeNull()
            }

            should("throw a request exception for a periods answer with another shape") {
                val server = FakeSkiRideServer()
                server.periodsScript += jsonReply("""{"seasons":"secret"}""")

                shouldThrow<SkiRideRequestException> { statsClient(server).fetchPeriods() }
                    .message shouldNotContain "secret"
            }

            should("renew the access token once on 401 and send the request again") {
                val server = FakeSkiRideServer()
                server.tokenScript += tokenReply("access-1")
                server.tokenScript += tokenReply("access-2")
                server.dayScript["2026-12-05"] = ArrayDeque(listOf(SkiReply(HttpStatusCode.Unauthorized)))
                server.dayReplies["2026-12-05"] = jsonReply(dayJson("2026-12-05", emptyList()))

                statsClient(server).fetchDay(DAY)!!.entries shouldHaveSize 0

                server.tokenCalls shouldHaveSize 2
                server.calls.filter { it.path.endsWith("2026-12-05") }.map { it.authorization } shouldContainExactly
                    listOf("Bearer access-1", "Bearer access-2")
            }

            should("stop with an auth exception when a renewed token is rejected too, after one refresh") {
                val server = FakeSkiRideServer()
                server.tokenScript += tokenReply("access-1")
                server.tokenScript += tokenReply("access-2")
                server.dayReplies["2026-12-05"] = SkiReply(HttpStatusCode.Unauthorized)

                shouldThrow<SkiRideAuthException> { statsClient(server).fetchDay(DAY) }

                server.tokenCalls shouldHaveSize 2
                server.dayCalls shouldHaveSize 2
            }

            should("throw a request exception with the status for any other status") {
                val server = FakeSkiRideServer()
                server.dayReplies["2026-12-05"] = SkiReply(HttpStatusCode.Forbidden, "secret body")

                val failure = shouldThrow<SkiRideRequestException> { statsClient(server).fetchDay(DAY) }

                failure.message shouldContain "status=403"
                failure.message shouldNotContain "secret body"
            }

            should("retry a server error through the shared client and then give the answer") {
                val server = FakeSkiRideServer(withRetry = true)
                server.dayScript["2026-12-05"] = ArrayDeque(listOf(SkiReply(HttpStatusCode.BadGateway)))
                server.dayReplies["2026-12-05"] = noContent()

                statsClient(server).fetchDay(DAY).shouldBeNull()

                server.dayCalls shouldHaveSize 2
            }

            should("turn a network failure into a request exception without the URL") {
                val server = FakeSkiRideServer()
                server.dayScript["2026-12-05"] = ArrayDeque(listOf(failing(IOException("failed https://secret.test"))))

                val failure = shouldThrow<SkiRideRequestException> { statsClient(server).fetchDay(DAY) }

                failure.message shouldContain "IOException"
                failure.message shouldNotContain "secret.test"
            }

            should("let a blocked login through as an auth exception without calling the API") {
                val server = FakeSkiRideServer()
                server.tokenScript += oauthError("invalid_grant")
                val client = statsClient(server, authService(server, FakeSkiRideTokenRepository("refresh-1")))
                shouldThrow<SkiRideAuthException> { client.fetchDay(DAY) }

                client.isBlocked shouldBe true
                shouldThrow<SkiRideAuthException> { client.fetchDay(DAY) }

                server.dayCalls shouldHaveSize 0
            }
        }

        context("keepLoginAlive") {
            should("turn a network failure of the token call into a request exception without its text") {
                val server = FakeSkiRideServer()
                server.tokenScript += failing(IOException("failed https://secret.test"))
                val client = statsClient(server)

                val failure = shouldThrow<SkiRideRequestException> { client.keepLoginAlive() }

                failure.message shouldContain "IOException"
                failure.message shouldNotContain "secret.test"
            }
        }

        context("fetchPeriods") {
            should("decode the seasons with their weeks and days") {
                val server = FakeSkiRideServer()
                server.periodsScript += jsonReply(fixture("periods-response.json"))

                val periods = statsClient(server).fetchPeriods()

                periods.seasons.map { it.id to it.type } shouldContainExactly listOf("30" to "Summer", "31" to "Winter")
                periods.seasons.last().weeks.flatMap { it.days } shouldContainExactly
                    listOf(LocalDate(2026, 12, 5), LocalDate(2026, 12, 4), LocalDate(2026, 12, 13))
                server.calls.last().path shouldBe TEST_PERIODS_PATH
            }

            should("throw a request exception for 204") {
                val server = FakeSkiRideServer()
                server.periodsScript += noContent()

                shouldThrow<SkiRideRequestException> { statsClient(server).fetchPeriods() }
            }
        }
    })
