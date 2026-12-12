package no.slomic.smarthytte.reservations

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.ShouldSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.mockk.mockk
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import no.slomic.smarthytte.ApiDependencies
import no.slomic.smarthytte.auth.ACCESS_JWT_HEADER
import no.slomic.smarthytte.auth.API_KEY_HEADER
import no.slomic.smarthytte.auth.AppUserService
import no.slomic.smarthytte.auth.CloudflareAccessConfig
import no.slomic.smarthytte.auth.accessToken
import no.slomic.smarthytte.auth.sha256Hex
import no.slomic.smarthytte.auth.testCloudflareAccess
import no.slomic.smarthytte.auth.testGuest
import no.slomic.smarthytte.auth.toConfig
import no.slomic.smarthytte.common.SYSTEM_ACTOR
import no.slomic.smarthytte.guests.AppRole
import no.slomic.smarthytte.guests.GuestAdminService
import no.slomic.smarthytte.guests.GuestAvatarService
import no.slomic.smarthytte.guests.GuestProfileService
import no.slomic.smarthytte.guests.GuestQueryService
import no.slomic.smarthytte.guests.SqliteGuestRepository
import no.slomic.smarthytte.properties.ApiKeyProperties
import no.slomic.smarthytte.statistics.StatsService
import no.slomic.smarthytte.utils.TestDbSetup
import no.slomic.smarthytte.utils.configureTestApiRoutes
import no.slomic.smarthytte.vehicletrips.SqliteVehicleTripRepository
import no.slomic.smarthytte.vehicletrips.createTrip

private const val MIRROR_KEY = "test-mirror-key"
private const val PATH = "/api/reservations/vehicle-trips"

class ReservationVehicleTripsRoutesTest :
    ShouldSpec({
        val testDbSetup = TestDbSetup()

        beforeTest { testDbSetup.setupDb() }
        afterTest { testDbSetup.teardownDb() }

        val guests = SqliteGuestRepository()
        val reservations = SqliteReservationRepository()

        fun withApp(
            cloudflareAccess: CloudflareAccessConfig? = testCloudflareAccess,
            block: suspend ApplicationTestBuilder.() -> Unit,
        ) = testApplication {
            application {
                configureTestApiRoutes(
                    ApiDependencies(
                        guestQueryService = GuestQueryService(guests),
                        guestAvatarService = GuestAvatarService(guests),
                        guestProfileService = GuestProfileService(guests),
                        guestAdminService = GuestAdminService(guests),
                        statsService = mockk<StatsService>(),
                        reservationService = ReservationService(
                            reservations,
                            GuestQueryService(guests),
                            GuestAvatarService(guests),
                            fixedClock,
                        ),
                        appUserService = AppUserService(GuestQueryService(guests)),
                        cloudflareAccess = cloudflareAccess,
                        apiKeys = ApiKeyProperties("mirror:${sha256Hex(MIRROR_KEY)}").toConfig(),
                    ),
                )
            }
            block()
        }

        suspend fun ApplicationTestBuilder.get(path: String, email: String? = null, apiKey: String? = null) =
            client.get(path) {
                email?.let { header(ACCESS_JWT_HEADER, accessToken(it)) }
                apiKey?.let { header(API_KEY_HEADER, it) }
            }

        suspend fun givenUsersAndTrips() {
            givenReservations(guests, reservations)
            guests.addOrUpdate(testGuest("family", role = AppRole.FAMILY_USER))
            guests.addOrUpdate(testGuest("external"))

            val trip = createTrip("Oslo", "Flå", "2026-04-10T17:00:00Z", "2026-04-10T18:00:00Z", id = "t1")
            SqliteVehicleTripRepository().addOrUpdate(trip, SYSTEM_ACTOR)
            val r2 = checkNotNull(reservations.reservationById("r2"))
            reservations.addVehicleTripLink("r2", "t1", ReservationVehicleTripType.TO_CABIN, r2.startTime, r2.endTime)
        }

        should("respond with the visits of the year for admin, family user and the service user") {
            givenUsersAndTrips()

            withApp {
                listOf(get("$PATH?year=2026", "a@example.com"), get("$PATH?year=2026", "family@example.com"))
                    .plus(get("$PATH?year=2026", apiKey = MIRROR_KEY))
                    .forEach {
                        it.status shouldBe HttpStatusCode.OK
                        val body = Json.parseToJsonElement(it.bodyAsText()).jsonObject
                        body.getValue("year").jsonPrimitive.int shouldBe 2026
                        val visit = body.getValue("visits").jsonArray.single().jsonObject
                        visit.getValue("id").jsonPrimitive.content shouldBe "r2"
                        body.getValue("summary").jsonObject.getValue("tripCount").jsonPrimitive.int shouldBe 1
                    }
            }
        }

        should("number the visits like GET /api/reservations") {
            givenUsersAndTrips()

            withApp {
                val listed = Json.parseToJsonElement(get("/api/reservations", "a@example.com").bodyAsText()).jsonObject
                val expected = listOf("previousReservations", "currentReservations", "nextReservations")
                    .flatMap { listed.getValue(it).jsonArray }
                    .map { it.jsonObject }
                    .single { it.getValue("id").jsonPrimitive.content == "r2" }
                    .getValue("reservationOrderInYear").jsonPrimitive.int
                val visit = Json.parseToJsonElement(get("$PATH?year=2026", "a@example.com").bodyAsText())
                    .jsonObject.getValue("visits").jsonArray.single().jsonObject

                // r1 starts earlier in 2026 but has no trips, so it only counts in the order number
                visit.getValue("reservationOrderInYear").jsonPrimitive.int shouldBe expected
                expected shouldBe 2
            }
        }

        should("respond with an empty list for a year without visits") {
            givenUsersAndTrips()

            withApp {
                val response = get("$PATH?year=2025", "a@example.com")

                response.status shouldBe HttpStatusCode.OK
                Json.parseToJsonElement(response.bodyAsText()).jsonObject.getValue("visits").jsonArray.size shouldBe 0
            }
        }

        should("respond 400 for a missing, non-numeric or overflowing year") {
            givenUsersAndTrips()

            withApp {
                listOf(PATH, "$PATH?year=abc", "$PATH?year=999999999").forEach {
                    withClue(it) { get(it, "a@example.com").status shouldBe HttpStatusCode.BadRequest }
                }
            }
        }

        should("respond 403 for a guest user and a person without a role, and 401 without credentials") {
            givenUsersAndTrips()

            withApp {
                get("$PATH?year=2026", "b@example.com").status shouldBe HttpStatusCode.Forbidden
                get("$PATH?year=2026", "external@example.com").status shouldBe HttpStatusCode.Forbidden
                get("$PATH?year=2026").status shouldBe HttpStatusCode.Unauthorized
            }
        }

        should("respond 503 when Cloudflare Access is not configured") {
            givenUsersAndTrips()

            withApp(cloudflareAccess = null) {
                get("$PATH?year=2026", "a@example.com").status shouldBe HttpStatusCode.ServiceUnavailable
            }
        }

        should("keep a reservation that starts at the first instant of the year and drop the one before") {
            givenUsersAndTrips()
            listOf("new" to "2026-01-01T00:00:00Z", "old" to "2025-12-31T23:30:00Z").forEach { (id, start) ->
                reservations.addOrUpdate(createReservation(id, start, "2026-01-01T12:00:00Z", "a"))
                SqliteVehicleTripRepository().addOrUpdate(
                    createTrip("Oslo", "Flå", "2026-01-01T01:00:00Z", "2026-01-01T02:00:00Z", id = "t-$id"),
                    SYSTEM_ACTOR,
                )
                val r = checkNotNull(reservations.reservationById(id))
                reservations.addVehicleTripLink(
                    id,
                    "t-$id",
                    ReservationVehicleTripType.AT_CABIN,
                    r.startTime,
                    r.endTime,
                )
            }

            withApp {
                val body = Json.parseToJsonElement(get("$PATH?year=2026", "a@example.com").bodyAsText()).jsonObject
                body.getValue("visits").jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.content } shouldBe
                    listOf("r2", "new").sortedByDescending { if (it == "new") "2026-01-01" else "2026-04-10" }
            }
        }
    })
