package no.slomic.smarthytte.skirides

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.mockk.mockk
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import no.slomic.smarthytte.ApiDependencies
import no.slomic.smarthytte.auth.ACCESS_JWT_HEADER
import no.slomic.smarthytte.auth.API_KEY_HEADER
import no.slomic.smarthytte.auth.ApiKeyConfig
import no.slomic.smarthytte.auth.AppUserService
import no.slomic.smarthytte.auth.CloudflareAccessConfig
import no.slomic.smarthytte.auth.accessToken
import no.slomic.smarthytte.auth.sha256Hex
import no.slomic.smarthytte.auth.testCloudflareAccess
import no.slomic.smarthytte.auth.testGuest
import no.slomic.smarthytte.auth.toConfig
import no.slomic.smarthytte.guests.AppRole
import no.slomic.smarthytte.guests.GuestAdminService
import no.slomic.smarthytte.guests.GuestAvatarService
import no.slomic.smarthytte.guests.GuestProfileService
import no.slomic.smarthytte.guests.GuestQueryService
import no.slomic.smarthytte.guests.SqliteGuestRepository
import no.slomic.smarthytte.properties.ApiKeyProperties
import no.slomic.smarthytte.reservations.ReservationService
import no.slomic.smarthytte.statistics.StatsService
import no.slomic.smarthytte.utils.TestDbSetup
import no.slomic.smarthytte.utils.configureTestApiRoutes
import kotlin.time.Instant

private const val TEST_API_KEY = "test-mirror-key"
private val testApiKeys: ApiKeyConfig = ApiKeyProperties("mirror:${sha256Hex(TEST_API_KEY)}").toConfig()
private const val PATH = "/api/stats/ski-rides"

class SkiRideStatsRoutesTest :
    StringSpec({
        val testDbSetup = TestDbSetup()
        val guestRepository = SqliteGuestRepository()

        beforeTest {
            testDbSetup.setupDb()
            guestRepository.addOrUpdate(testGuest("ola", firstName = "Ola"))
            SqliteSkiRideDayStatRepository().upsertDay(
                listOf(
                    SkiRideDayStat("ola", LocalDate(2026, 12, 5), 3682, 31, Instant.parse("2026-12-06T02:16:43Z")),
                ),
                "system",
            )
        }
        afterTest { testDbSetup.teardownDb() }

        fun withApp(
            cloudflareAccess: CloudflareAccessConfig? = testCloudflareAccess,
            block: suspend ApplicationTestBuilder.() -> Unit,
        ) = testApplication {
            application {
                configureTestApiRoutes(
                    ApiDependencies(
                        guestQueryService = GuestQueryService(guestRepository),
                        guestAvatarService = GuestAvatarService(guestRepository),
                        guestProfileService = GuestProfileService(guestRepository),
                        guestAdminService = GuestAdminService(guestRepository),
                        statsService = mockk<StatsService>(),
                        reservationService = mockk<ReservationService>(),
                        appUserService = AppUserService(GuestQueryService(guestRepository)),
                        cloudflareAccess = cloudflareAccess,
                        apiKeys = testApiKeys,
                        skiRideStatsQueryService = SkiRideStatsQueryService(
                            SqliteSkiRideDayStatRepository(),
                            SqliteSkiRideSeasonRepository(),
                            GuestQueryService(guestRepository),
                        ),
                    ),
                )
            }
            block()
        }

        suspend fun givenUser(id: String, role: AppRole?): String {
            guestRepository.addOrUpdate(testGuest(id, firstName = id.replaceFirstChar { it.uppercase() }, role = role))
            return accessToken("$id@example.com")
        }

        suspend fun ApplicationTestBuilder.get(path: String, token: String? = null, apiKey: String? = null) =
            client.get(path) {
                token?.let { header(ACCESS_JWT_HEADER, it) }
                apiKey?.let { header(API_KEY_HEADER, it) }
            }

        suspend fun HttpResponse.errorCode() =
            Json.parseToJsonElement(bodyAsText()).jsonObject["code"]?.jsonPrimitive?.content

        val range = "$PATH?from=2026-12-01&to=2026-12-15"

        "an admin should get the family per day, week and season with names and positions" {
            val admin = givenUser("admin", AppRole.ADMIN)

            withApp {
                val response = get(range, admin)

                response.status shouldBe HttpStatusCode.OK
                val body = Json.parseToJsonElement(response.bodyAsText()).jsonObject
                body.keys shouldBe setOf("from", "to", "days", "weeks", "seasons")
                body["from"]?.jsonPrimitive?.content shouldBe "2026-12-01"
                body["to"]?.jsonPrimitive?.content shouldBe "2026-12-15"
                val day = body.getValue("days").jsonArray.single().jsonObject
                day.keys shouldBe setOf("date", "entries")
                day["date"]?.jsonPrimitive?.content shouldBe "2026-12-05"
                val entry = day.getValue("entries").jsonArray.single().jsonObject
                entry.keys shouldBe setOf("guestId", "firstName", "lastName", "dropHeight", "position")
                entry["guestId"]?.jsonPrimitive?.content shouldBe "ola"
                entry["firstName"]?.jsonPrimitive?.content shouldBe "Ola"
                entry["dropHeight"]?.jsonPrimitive?.int shouldBe 3682
                entry["position"]?.jsonPrimitive?.int shouldBe 1
                body.getValue("weeks").jsonArray.single().jsonObject.keys shouldBe
                    setOf("weekYear", "weekNumber", "entries")
                body.getValue("seasons").jsonArray.single().jsonObject.keys shouldBe
                    setOf("seasonId", "name", "type", "entries")
                val seasonEntry = body.getValue("seasons").jsonArray.single().jsonObject
                    .getValue("entries").jsonArray.single().jsonObject
                seasonEntry.getValue("dropHeight").jsonObject.toMap() shouldBe
                    mapOf(
                        "current" to JsonPrimitive(3682),
                        "previous" to JsonPrimitive(0),
                        "diff" to JsonPrimitive(3682),
                    )
                seasonEntry.getValue("skiDays").jsonObject.toMap() shouldBe
                    mapOf("current" to JsonPrimitive(1), "previous" to JsonPrimitive(0), "diff" to JsonPrimitive(1))
                val position = seasonEntry.getValue("position").jsonObject
                position["current"]?.jsonPrimitive?.int shouldBe 1
                (position["previous"] ?: JsonNull) shouldBe JsonNull
                (position["diff"] ?: JsonNull) shouldBe JsonNull
            }
        }

        "a family user should be allowed" {
            val family = givenUser("kari", AppRole.FAMILY_USER)

            withApp { get(range, family).status shouldBe HttpStatusCode.OK }
        }

        "the service user with an API key should be allowed" {
            withApp { get(range, apiKey = TEST_API_KEY).status shouldBe HttpStatusCode.OK }
        }

        "a guest user should get 403" {
            val guest = givenUser("gunnar", AppRole.GUEST_USER)

            withApp { get(range, guest).status shouldBe HttpStatusCode.Forbidden }
        }

        "a user without a role should get 403" {
            val none = givenUser("norole", null)

            withApp { get(range, none).status shouldBe HttpStatusCode.Forbidden }
        }

        "no token and a wrong API key should get 401" {
            withApp {
                get(range).status shouldBe HttpStatusCode.Unauthorized
                get(range, apiKey = "wrong-key").status shouldBe HttpStatusCode.Unauthorized
            }
        }

        "an unconfigured Cloudflare Access should get 503" {
            val admin = givenUser("admin", AppRole.ADMIN)

            withApp(cloudflareAccess = null) {
                get(range, admin).status shouldBe HttpStatusCode.ServiceUnavailable
                get(range, apiKey = TEST_API_KEY).status shouldBe HttpStatusCode.OK
            }
        }

        "a missing or invalid from or to should get 400 INVALID_REQUEST" {
            val admin = givenUser("admin", AppRole.ADMIN)

            withApp {
                listOf(
                    PATH,
                    "$PATH?from=2026-12-01",
                    "$PATH?to=2026-12-15",
                    "$PATH?from=yesterday&to=2026-12-15",
                    "$PATH?from=2026-12-01&to=2026-13-45",
                ).forEach {
                    val response = get(it, admin)
                    response.status shouldBe HttpStatusCode.BadRequest
                    response.errorCode() shouldBe "INVALID_REQUEST"
                }
            }
        }

        "a window where to is not after from, or that is too long, should get 400 INVALID_REQUEST" {
            val admin = givenUser("admin", AppRole.ADMIN)

            withApp {
                listOf(
                    "$PATH?from=2026-12-15&to=2026-12-15",
                    "$PATH?from=2026-12-15&to=2026-12-01",
                    "$PATH?from=2020-01-01&to=2026-12-01",
                ).forEach {
                    val response = get(it, admin)
                    response.status shouldBe HttpStatusCode.BadRequest
                    response.errorCode() shouldBe "INVALID_REQUEST"
                }
            }
        }

        "a window without stored days should give empty lists" {
            val admin = givenUser("admin", AppRole.ADMIN)

            withApp {
                val response = get("$PATH?from=2020-01-01&to=2020-01-10", admin)

                response.status shouldBe HttpStatusCode.OK
                val body = Json.parseToJsonElement(response.bodyAsText()).jsonObject
                listOf("days", "weeks", "seasons").forEach { body.getValue(it).jsonArray.size shouldBe 0 }
            }
        }
    })
