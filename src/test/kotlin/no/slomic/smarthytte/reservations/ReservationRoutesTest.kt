package no.slomic.smarthytte.reservations

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.mockk.mockk
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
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
import no.slomic.smarthytte.checkinouts.CheckIn
import no.slomic.smarthytte.checkinouts.CheckInOutSource
import no.slomic.smarthytte.checkinouts.CheckOut
import no.slomic.smarthytte.guests.GuestAdminService
import no.slomic.smarthytte.guests.GuestAvatarService
import no.slomic.smarthytte.guests.GuestProfileService
import no.slomic.smarthytte.guests.GuestQueryService
import no.slomic.smarthytte.guests.SqliteGuestRepository
import no.slomic.smarthytte.properties.ApiKeyProperties
import no.slomic.smarthytte.statistics.StatsService
import no.slomic.smarthytte.statistics.calculator.guestDaysRankComparator
import no.slomic.smarthytte.utils.TestDbSetup
import no.slomic.smarthytte.utils.configureTestApiRoutes
import kotlin.time.Instant

private const val MIRROR_KEY = "test-mirror-key"

class ReservationRoutesTest :
    StringSpec({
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
                            guestOrder = ::guestDaysRankComparator,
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

        fun String.json(): JsonObject = Json.parseToJsonElement(this).jsonObject

        fun List<JsonElement>.ids() = map { it.jsonObject.getValue("id").jsonPrimitive.content }

        fun JsonObject.group(name: String) = getValue(name).jsonArray

        /** The ids of all groups in the order of the sorted reservations: previous, then current, then next. */
        fun ids(text: String): List<String> {
            val body = text.json()

            return buildList {
                addAll(body.group("previousReservations").ids())
                addAll(body.group("currentReservations").ids())
                addAll(body.group("nextReservations").ids())
            }
        }

        "list should respond with every reservation for admin, family user and the service user" {
            givenReservations(guests, reservations)
            guests.addOrUpdate(testGuest("family", role = no.slomic.smarthytte.guests.AppRole.FAMILY_USER))

            withApp {
                listOf(get("/api/reservations", "a@example.com"), get("/api/reservations", "family@example.com"))
                    .plus(get("/api/reservations", apiKey = MIRROR_KEY))
                    .forEach {
                        it.status shouldBe HttpStatusCode.OK
                        ids(it.bodyAsText()) shouldBe listOf("r1", "r2", "r0", "r3a", "r3b")
                    }
            }
        }

        "list should respond with the guests, status, check-in, version and audit fields" {
            givenReservations(guests, reservations)
            guests.saveAvatar("a", byteArrayOf(1, 2, 3), "a")
            val avatarTime = guests.avatarById("a")!!.versionTime.toEpochMilliseconds()
            val r1 = reservations.reservationById("r1")!!
            reservations.setCheckIn(
                CheckIn(Instant.parse("2026-03-30T17:00:00Z"), CheckInOutSource.CHECK_IN_SENSOR, "source-id"),
                "r1",
                r1.startTime,
                r1.endTime,
            )
            reservations.setCheckOut(
                CheckOut(Instant.parse("2026-04-02T12:00:00Z"), CheckInOutSource.VEHICLE_TRIP, "trip-id"),
                "r1",
                r1.startTime,
                r1.endTime,
            )

            withApp {
                val response = get("/api/reservations?to=2026-04-11", "a@example.com")

                val body = response.bodyAsText().json()
                val previous = body.group("previousReservations").map { it.jsonObject }
                val first = previous.first()
                first["status"]?.jsonPrimitive?.content shouldBe "COMPLETED"
                first["version"]?.jsonPrimitive?.content shouldBe "1"
                first["createdBy"]?.jsonPrimitive?.content shouldBe "system"
                first["updatedTime"]?.jsonPrimitive?.contentOrNull shouldBe null
                first.containsKey("updatedTime") shouldBe true
                first["checkIn"]?.jsonObject?.get("sourceName")?.jsonPrimitive?.content shouldBe "CHECK_IN_SENSOR"
                first["checkOut"]?.jsonObject?.get("sourceName")?.jsonPrimitive?.content shouldBe "VEHICLE_TRIP"
                val guestList = first.getValue("guests").jsonArray.map { it.jsonObject }
                // b has the most days this year (r1 and r2), so b is listed before a, like in the live statistics
                guestList.map { it["guestId"]?.jsonPrimitive?.content } shouldBe listOf("b", "a")
                guestList.last()["firstName"]?.jsonPrimitive?.content shouldBe "First"
                guestList.last()["avatarUrl"]?.jsonPrimitive?.content shouldBe "/api/guests/a/avatar?v=$avatarTime"
                guestList.first()["avatarUrl"]?.jsonPrimitive?.contentOrNull shouldBe null
                // A guest without own dates follows the dates of the reservation, and the dates are never null
                guestList.map { it.getValue("stayStartDate").jsonPrimitive.content } shouldBe
                    listOf("2026-03-30", "2026-03-30")
                guestList.map { it.getValue("stayEndDate").jsonPrimitive.content } shouldBe
                    listOf("2026-04-02", "2026-04-02")

                val current = body.group("currentReservations").single().jsonObject
                current["status"]?.jsonPrimitive?.content shouldBe "ONGOING"
                // A reservation without check-out sends null, not a missing property
                current.containsKey("checkOut") shouldBe true
                current["checkOut"]?.jsonPrimitive?.contentOrNull shouldBe null
            }
        }

        "list should group the reservations by status and number them among all reservations" {
            givenReservations(guests, reservations)

            withApp {
                val body = get("/api/reservations", "a@example.com").bodyAsText().json()

                body.group("previousReservations").ids() shouldBe listOf("r1")
                body.group("currentReservations").ids() shouldBe listOf("r2")
                body.group("nextReservations").ids() shouldBe listOf("r0", "r3a", "r3b")

                val all = buildList {
                    addAll(body.group("previousReservations"))
                    addAll(body.group("currentReservations"))
                    addAll(body.group("nextReservations"))
                }
                val byId = all.map { it.jsonObject }.associateBy { it.getValue("id").jsonPrimitive.content }
                fun JsonObject.int(name: String) = getValue(name).jsonPrimitive.int

                // r1 is completed, r2 ongoing until 12 April, r0 starts 4 May and r3a/r3b on 1 June
                byId.getValue("r1").let { it.int("reservationOrder") to it.int("reservationOrderInYear") } shouldBe
                    (1 to 1)
                byId.getValue("r2").let { it.int("reservationOrder") to it.int("reservationOrderInYear") } shouldBe
                    (2 to 2)
                // A reservation that has not started is numbered after the started ones of its year
                byId.getValue("r0").let { it.int("reservationOrder") to it.int("reservationOrderInYear") } shouldBe
                    (3 to 3)
                byId.getValue("r3b").let { it.int("reservationOrder") to it.int("reservationOrderInYear") } shouldBe
                    (5 to 3)

                // Today is 11 April: r2 has one night left, r1 is over, r0 starts in 23 days
                byId.getValue("r2").let { it.int("remainingNights") to it.int("daysUntil") } shouldBe (1 to 0)
                byId.getValue("r1").let { it.int("remainingNights") to it.int("daysUntil") } shouldBe (0 to 0)
                byId.getValue("r0").int("daysUntil") shouldBe 23
                byId.getValue("r0").getValue("startDate").jsonPrimitive.content shouldBe "2026-05-04"
                byId.getValue("r0").getValue("endDate").jsonPrimitive.content shouldBe "2026-05-04"
            }
        }

        "list should number a guest user's reservations among all reservations, also those they do not see" {
            givenReservations(guests, reservations)

            withApp {
                val body = get("/api/reservations", "c@example.com").bodyAsText().json()

                body.group("previousReservations") shouldBe emptyList()
                body.group("currentReservations") shouldBe emptyList()
                body.group("nextReservations").map {
                    it.jsonObject.getValue("reservationOrder").jsonPrimitive.int
                } shouldBe
                    listOf(4, 5)
            }
        }

        "list should give a guest user only the reservations of their own guest, whole or part of the stay" {
            givenReservations(guests, reservations)

            withApp {
                val b = get("/api/reservations", "b@example.com")
                ids(b.bodyAsText()) shouldBe listOf("r1", "r2")
                val c = get("/api/reservations?from=2026-05-01", "c@example.com")
                ids(c.bodyAsText()) shouldBe listOf("r3a", "r3b")
                val outsider = get("/api/reservations", "outsider@example.com")
                outsider.status shouldBe HttpStatusCode.OK
                ids(outsider.bodyAsText()) shouldBe emptyList()
            }
        }

        "list should respond 400 for an invalid date and for to that is not after from" {
            givenReservations(guests, reservations)

            withApp {
                listOf(
                    "/api/reservations?from=2026-13-01",
                    "/api/reservations?to=yesterday",
                    "/api/reservations?from=2026-04-02&to=2026-04-02",
                    "/api/reservations?from=2026-04-03&to=2026-04-02",
                ).forEach {
                    withClue(it) {
                        val response = get(it, "a@example.com")

                        response.status shouldBe HttpStatusCode.BadRequest
                        response.bodyAsText().json()["code"]?.jsonPrimitive?.content shouldBe "INVALID_REQUEST"
                    }
                }
            }
        }

        "get should respond with the reservation, also for a guest user who is a guest of it" {
            givenReservations(guests, reservations)

            withApp {
                listOf("a@example.com", "b@example.com").forEach {
                    val response = get("/api/reservations/r1", it)

                    response.status shouldBe HttpStatusCode.OK
                    response.bodyAsText().json()["id"]?.jsonPrimitive?.content shouldBe "r1"
                }
                get("/api/reservations/r1", apiKey = MIRROR_KEY).status shouldBe HttpStatusCode.OK
            }
        }

        "get should respond 404 for an unknown id and for a guest user who is not a guest of it" {
            givenReservations(guests, reservations)

            withApp {
                val unknown = get("/api/reservations/nope", "a@example.com")
                unknown.status shouldBe HttpStatusCode.NotFound
                unknown.bodyAsText().json()["code"]?.jsonPrimitive?.content shouldBe "NOT_FOUND"

                val other = get("/api/reservations/r3a", "b@example.com")
                other.status shouldBe HttpStatusCode.NotFound
                other.bodyAsText() shouldBe unknown.bodyAsText()
            }
        }

        "reservation routes should respond 401 without credentials and 403 for a person without a role" {
            guests.addOrUpdate(testGuest("external"))

            withApp {
                listOf("/api/reservations", "/api/reservations/r1").forEach {
                    withClue(it) {
                        get(it).status shouldBe HttpStatusCode.Unauthorized
                        get(it, "external@example.com").status shouldBe HttpStatusCode.Forbidden
                    }
                }
            }
        }

        "reservation routes should respond 503 when Cloudflare Access is not configured" {
            guests.addOrUpdate(testGuest("a", role = no.slomic.smarthytte.guests.AppRole.ADMIN))

            withApp(cloudflareAccess = null) {
                listOf("/api/reservations", "/api/reservations/r1").forEach {
                    withClue(it) { get(it, "a@example.com").status shouldBe HttpStatusCode.ServiceUnavailable }
                }
            }
        }
    })
