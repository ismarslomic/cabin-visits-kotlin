package no.slomic.smarthytte.notifications

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.mockk.mockk
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import no.slomic.smarthytte.ApiDependencies
import no.slomic.smarthytte.auth.ACCESS_JWT_HEADER
import no.slomic.smarthytte.auth.AppUserService
import no.slomic.smarthytte.auth.accessToken
import no.slomic.smarthytte.auth.testCloudflareAccess
import no.slomic.smarthytte.auth.testGuest
import no.slomic.smarthytte.guests.AppRole
import no.slomic.smarthytte.guests.GuestAdminService
import no.slomic.smarthytte.guests.GuestAvatarService
import no.slomic.smarthytte.guests.GuestProfileService
import no.slomic.smarthytte.guests.GuestQueryService
import no.slomic.smarthytte.guests.SqliteGuestRepository
import no.slomic.smarthytte.reservations.ReservationService
import no.slomic.smarthytte.statistics.StatsService
import no.slomic.smarthytte.utils.TestDbSetup
import no.slomic.smarthytte.utils.configureTestApiRoutes

class NotificationRoutesTest :
    StringSpec({
        val testDbSetup = TestDbSetup()

        beforeTest { testDbSetup.setupDb() }
        afterTest { testDbSetup.teardownDb() }

        val guestRepository = SqliteGuestRepository()
        val notificationRepository = SqliteNotificationRepository()

        fun withApp(block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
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
                        cloudflareAccess = testCloudflareAccess,
                        notificationService = NotificationService(notificationRepository),
                    ),
                )
            }
            block()
        }

        suspend fun givenUser(id: String, role: AppRole?): String {
            guestRepository.addOrUpdate(testGuest(id, firstName = "Test", role = role))
            return accessToken("$id@example.com")
        }

        val admins = listOf("admin", "admin2")

        suspend fun report(
            code: NotificationCode,
            key: String,
            message: String = "problem $key",
            cause: String? = null,
            recipients: List<String> = admins,
        ) = notificationRepository.record(code, key, message, cause, recipients, "system")

        suspend fun idOf(code: NotificationCode, key: String) =
            checkNotNull(notificationRepository.findByCodeAndKey(code, key)).id

        suspend fun ApplicationTestBuilder.get(path: String, token: String?): HttpResponse = client.get(path) {
            token?.let { header(ACCESS_JWT_HEADER, it) }
        }

        suspend fun ApplicationTestBuilder.post(path: String, token: String?): HttpResponse = client.post(path) {
            token?.let { header(ACCESS_JWT_HEADER, it) }
        }

        suspend fun ApplicationTestBuilder.put(path: String, token: String?, body: String): HttpResponse =
            client.put(path) {
                token?.let { header(ACCESS_JWT_HEADER, it) }
                header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                setBody(body)
            }

        suspend fun HttpResponse.shouldBeError(status: HttpStatusCode, code: String) {
            this.status shouldBe status
            Json.parseToJsonElement(bodyAsText()).jsonObject["code"]?.jsonPrimitive?.content shouldBe code
        }

        suspend fun HttpResponse.notifications(): JsonArray = Json.parseToJsonElement(bodyAsText()).jsonArray

        suspend fun HttpResponse.json(): JsonObject = Json.parseToJsonElement(bodyAsText()).jsonObject

        fun JsonArray.keys() = map { it.jsonObject["key"]?.jsonPrimitive?.content }

        "list should return the notifications with every property, the latest first" {
            val admin = givenUser("admin", AppRole.ADMIN)
            givenUser("admin2", AppRole.ADMIN)
            report(NotificationCode.PLACE_MISSING, "PLACE_MISSING:1", "ingen by", "PlaceLookupException")
            report(NotificationCode.JLR_AUTH_FAILED, "JLR_AUTH_FAILED")

            withApp {
                val response = get("/api/notifications", admin)

                response.status shouldBe HttpStatusCode.OK
                val notifications = response.notifications()
                notifications.keys() shouldBe listOf("JLR_AUTH_FAILED", "PLACE_MISSING:1")
                val place: JsonObject = notifications[1].jsonObject
                place["category"]?.jsonPrimitive?.content shouldBe "TECHNICAL"
                place["code"]?.jsonPrimitive?.content shouldBe "PLACE_MISSING"
                place["severity"]?.jsonPrimitive?.content shouldBe "WARN"
                place["status"]?.jsonPrimitive?.content shouldBe "OPEN"
                place["message"]?.jsonPrimitive?.content shouldBe "ingen by"
                place["causeType"]?.jsonPrimitive?.content shouldBe "PlaceLookupException"
                place["occurrenceCount"]?.jsonPrimitive?.int shouldBe 1
                place["resolvedTime"] shouldBe JsonNull
                place["readTime"] shouldBe JsonNull
                place["version"]?.jsonPrimitive?.int shouldBe 1
                notifications[0].jsonObject["severity"]?.jsonPrimitive?.content shouldBe "ERROR"
                notifications[0].jsonObject["target"] shouldBe JsonNull
                val target = place["target"]?.jsonObject
                target?.get("type")?.jsonPrimitive?.content shouldBe "VEHICLE_TRIPS"
                target?.get("id")?.jsonPrimitive?.content shouldBe "1"
                place.keys shouldBe setOf(
                    "id", "category", "code", "key", "severity", "status", "message", "causeType", "occurrenceCount",
                    "firstOccurredTime", "lastOccurredTime", "resolvedTime", "readTime", "target",
                    "version",
                )
            }
        }

        "list should show a user only the notifications it is a recipient of, with its own read state" {
            val admin = givenUser("admin", AppRole.ADMIN)
            val admin2 = givenUser("admin2", AppRole.ADMIN)
            val family = givenUser("family", AppRole.FAMILY_USER)
            val guest = givenUser("guest", AppRole.GUEST_USER)
            report(NotificationCode.PLACE_MISSING, "both")
            report(NotificationCode.PLACE_MISSING, "only admin", recipients = listOf("admin"))
            notificationRepository.setRead("admin", idOf(NotificationCode.PLACE_MISSING, "both"), 1, true, "admin")

            withApp {
                get("/api/notifications", admin).notifications().keys().toSet() shouldBe setOf("both", "only admin")
                get("/api/notifications", admin2).notifications().keys() shouldBe listOf("both")
                // The read state of admin is not the read state of admin2
                get("/api/notifications?read=true", admin).notifications().keys() shouldBe listOf("both")
                get("/api/notifications?read=true", admin2).notifications() shouldBe JsonArray(emptyList())
                // A technical notification never reaches a user that is not a recipient
                get("/api/notifications", family).notifications() shouldBe JsonArray(emptyList())
                get("/api/notifications", guest).notifications() shouldBe JsonArray(emptyList())
            }
        }

        "list should return a functional notification to its recipients, with severity INFO, and the category filter" {
            val family = givenUser("family", AppRole.FAMILY_USER)
            val admin = givenUser("admin", AppRole.ADMIN)
            notificationRepository.publish(
                NotificationCode.SKI_RIDE_STATS_NEW,
                "SKI_RIDE_STATS_NEW:2026-12-19",
                "Nye skitall",
                listOf("family"),
                "system",
            )

            withApp {
                val listed = get("/api/notifications", family).notifications()
                listed.size shouldBe 1
                val item = listed[0].jsonObject
                item["category"]?.jsonPrimitive?.content shouldBe "FUNCTIONAL"
                item["severity"]?.jsonPrimitive?.content shouldBe "INFO"
                item["status"]?.jsonPrimitive?.content shouldBe "OPEN"
                item["occurrenceCount"]?.jsonPrimitive?.int shouldBe 1
                item["causeType"] shouldBe JsonNull
                get("/api/notifications?category=FUNCTIONAL", family).notifications().size shouldBe 1
                get("/api/notifications?category=TECHNICAL", family).notifications().size shouldBe 0
                get("/api/notifications/unread-count", family).json()["count"]?.jsonPrimitive?.int shouldBe 1
                // Not a recipient
                get("/api/notifications", admin).notifications().size shouldBe 0
            }
        }

        "list should filter on read, status, category and limit" {
            val admin = givenUser("admin", AppRole.ADMIN)
            givenUser("admin2", AppRole.ADMIN)
            report(NotificationCode.PLACE_MISSING, "unread")
            report(NotificationCode.PLACE_MISSING, "read")
            report(NotificationCode.PLACE_MISSING, "resolved")
            notificationRepository.resolve(NotificationCode.PLACE_MISSING, "resolved", "system")
            notificationRepository.setRead("admin", idOf(NotificationCode.PLACE_MISSING, "read"), 1, true, "admin")

            withApp {
                get("/api/notifications?read=true", admin).notifications().keys() shouldBe listOf("read")
                get("/api/notifications?read=false&status=OPEN", admin).notifications().keys() shouldBe
                    listOf("unread")
                get("/api/notifications?status=RESOLVED", admin).notifications().keys() shouldBe listOf("resolved")
                get("/api/notifications?category=TECHNICAL", admin).notifications().size shouldBe 3
                get("/api/notifications?category=FUNCTIONAL", admin).notifications().size shouldBe 0
                get("/api/notifications?limit=2", admin).notifications().size shouldBe 2
                get("/api/notifications?limit=500", admin).notifications().size shouldBe 3
            }
        }

        "list should respond 400 for an invalid read, status, category or limit" {
            val admin = givenUser("admin", AppRole.ADMIN)

            withApp {
                listOf(
                    "read=yes",
                    "status=open",
                    "status=DONE",
                    "category=technical",
                    "category=OTHER",
                    "limit=0",
                    "limit=501",
                    "limit=-1",
                    "limit=many",
                ).forEach {
                    withClue(it) {
                        get("/api/notifications?$it", admin)
                            .shouldBeError(HttpStatusCode.BadRequest, "INVALID_REQUEST")
                    }
                }
            }
        }

        "list should return at most 100 notifications by default" {
            val admin = givenUser("admin", AppRole.ADMIN)
            givenUser("admin2", AppRole.ADMIN)
            repeat(101) { report(NotificationCode.PLACE_MISSING, "k$it") }

            withApp {
                get("/api/notifications", admin).notifications().size shouldBe 100
                get("/api/notifications?limit=101", admin).notifications().size shouldBe 101
            }
        }

        "unread count should count the notifications of the user that are open and not read" {
            val admin = givenUser("admin", AppRole.ADMIN)
            val family = givenUser("family", AppRole.FAMILY_USER)
            givenUser("admin2", AppRole.ADMIN)
            report(NotificationCode.PLACE_MISSING, "unread")
            report(NotificationCode.PLACE_MISSING, "read")
            report(NotificationCode.PLACE_MISSING, "resolved")
            notificationRepository.resolve(NotificationCode.PLACE_MISSING, "resolved", "system")
            notificationRepository.setRead("admin", idOf(NotificationCode.PLACE_MISSING, "read"), 1, true, "admin")

            withApp {
                val response = get("/api/notifications/unread-count", admin)

                response.status shouldBe HttpStatusCode.OK
                response.json()["count"]?.jsonPrimitive?.int shouldBe 1
                get("/api/notifications/unread-count", family).json()["count"]?.jsonPrimitive?.int shouldBe 0
            }
        }

        "mark all read should mark the notifications of the user only, and answer how many changed" {
            val admin = givenUser("admin", AppRole.ADMIN)
            val admin2 = givenUser("admin2", AppRole.ADMIN)
            report(NotificationCode.PLACE_MISSING, "a")
            report(NotificationCode.PLACE_MISSING, "b")
            notificationRepository.resolve(NotificationCode.PLACE_MISSING, "b", "system")

            withApp {
                val first = post("/api/notifications/mark-all-read", admin)
                first.status shouldBe HttpStatusCode.OK
                first.json()["count"]?.jsonPrimitive?.int shouldBe 2

                post("/api/notifications/mark-all-read", admin).json()["count"]?.jsonPrimitive?.int shouldBe 0
                get("/api/notifications?read=false", admin).notifications().size shouldBe 0
                get("/api/notifications?read=false", admin2).notifications().size shouldBe 2
            }
        }

        "get one should return the notification with every property and the caller's own read state" {
            val admin = givenUser("admin", AppRole.ADMIN)
            givenUser("admin2", AppRole.ADMIN)
            report(NotificationCode.PLACE_MISSING, "k", "ingen by", "PlaceLookupException")
            val id = idOf(NotificationCode.PLACE_MISSING, "k")
            notificationRepository.setRead("admin", id, 1, true, "admin")

            withApp {
                val response = get("/api/notifications/$id", admin)

                response.status shouldBe HttpStatusCode.OK
                val body = response.json()
                body["id"]?.jsonPrimitive?.int shouldBe id.toInt()
                body["category"]?.jsonPrimitive?.content shouldBe "TECHNICAL"
                body["code"]?.jsonPrimitive?.content shouldBe "PLACE_MISSING"
                body["key"]?.jsonPrimitive?.content shouldBe "k"
                body["status"]?.jsonPrimitive?.content shouldBe "OPEN"
                body["message"]?.jsonPrimitive?.content shouldBe "ingen by"
                body["causeType"]?.jsonPrimitive?.content shouldBe "PlaceLookupException"
                (body["readTime"] != JsonNull) shouldBe true
                body["version"]?.jsonPrimitive?.int shouldBe 2
            }
        }

        "get one should respond 404 for an unknown or non-numeric id and for a notification of somebody else" {
            val admin = givenUser("admin", AppRole.ADMIN)
            val family = givenUser("family", AppRole.FAMILY_USER)
            report(NotificationCode.PLACE_MISSING, "k", recipients = listOf("admin"))
            val id = idOf(NotificationCode.PLACE_MISSING, "k")

            withApp {
                get("/api/notifications/$id", family).shouldBeError(HttpStatusCode.NotFound, "NOT_FOUND")
                get("/api/notifications/999", admin).shouldBeError(HttpStatusCode.NotFound, "NOT_FOUND")
                get("/api/notifications/abc", admin).shouldBeError(HttpStatusCode.NotFound, "NOT_FOUND")
            }
        }

        "put should mark the notification read and unread, and respond with it" {
            val admin = givenUser("admin", AppRole.ADMIN)
            givenUser("admin2", AppRole.ADMIN)
            report(NotificationCode.PLACE_MISSING, "k")
            val id = idOf(NotificationCode.PLACE_MISSING, "k")

            withApp {
                val read = put("/api/notifications/$id", admin, """{"version":1,"read":true}""")
                read.status shouldBe HttpStatusCode.OK
                val readBody = read.json()
                (readBody["readTime"] != JsonNull) shouldBe true
                readBody["version"]?.jsonPrimitive?.int shouldBe 2

                val unchanged = put("/api/notifications/$id", admin, """{"version":2,"read":true}""")
                unchanged.json()["version"]?.jsonPrimitive?.int shouldBe 2

                val unreadBody = put("/api/notifications/$id", admin, """{"version":2,"read":false}""").json()
                unreadBody["readTime"] shouldBe JsonNull
                unreadBody["version"]?.jsonPrimitive?.int shouldBe 3
            }
            notificationRepository.findForRecipient("admin", id)?.readTime shouldBe null
        }

        "put should change the read state of the caller only" {
            val admin = givenUser("admin", AppRole.ADMIN)
            givenUser("admin2", AppRole.ADMIN)
            report(NotificationCode.PLACE_MISSING, "k")
            val id = idOf(NotificationCode.PLACE_MISSING, "k")

            withApp {
                put("/api/notifications/$id", admin, """{"version":1,"read":true}""").status shouldBe HttpStatusCode.OK
            }
            notificationRepository.findForRecipient("admin2", id)?.readTime shouldBe null
            notificationRepository.findForRecipient("admin2", id)?.version shouldBe 1
        }

        "put should respond 404 for an unknown or non-numeric id, 412 for an outdated version" {
            val admin = givenUser("admin", AppRole.ADMIN)
            givenUser("admin2", AppRole.ADMIN)
            report(NotificationCode.PLACE_MISSING, "k")
            val id = idOf(NotificationCode.PLACE_MISSING, "k")

            withApp {
                put("/api/notifications/${id + 1}", admin, """{"version":1,"read":true}""")
                    .shouldBeError(HttpStatusCode.NotFound, "NOT_FOUND")
                put("/api/notifications/abc", admin, """{"version":1,"read":true}""")
                    .shouldBeError(HttpStatusCode.NotFound, "NOT_FOUND")
                put("/api/notifications/unread-count", admin, "not json")
                    .shouldBeError(HttpStatusCode.NotFound, "NOT_FOUND")
                put("/api/notifications/$id", admin, """{"version":9,"read":true}""")
                    .shouldBeError(HttpStatusCode.PreconditionFailed, "VERSION_MISMATCH")
            }
        }

        "put should respond 404 for a notification of somebody else, and change nothing" {
            givenUser("admin", AppRole.ADMIN)
            val family = givenUser("family", AppRole.FAMILY_USER)
            report(NotificationCode.PLACE_MISSING, "k", recipients = listOf("admin"))
            val id = idOf(NotificationCode.PLACE_MISSING, "k")

            withApp {
                put("/api/notifications/$id", family, """{"version":1,"read":true}""")
                    .shouldBeError(HttpStatusCode.NotFound, "NOT_FOUND")
            }
            notificationRepository.findForRecipient("admin", id)?.readTime shouldBe null
        }

        "put should respond 400 for a body that is not valid or misses a property, 415 and 413" {
            val admin = givenUser("admin", AppRole.ADMIN)
            givenUser("admin2", AppRole.ADMIN)
            report(NotificationCode.PLACE_MISSING, "k")
            val id = idOf(NotificationCode.PLACE_MISSING, "k")

            withApp {
                listOf(
                    "not json",
                    """{"read":true}""",
                    """{"version":1}""",
                    """{"version":1,"read":"yes"}""",
                    """{"version":40000,"read":true}""",
                )
                    .forEach {
                        withClue(it) {
                            put("/api/notifications/$id", admin, it)
                                .shouldBeError(HttpStatusCode.BadRequest, "INVALID_REQUEST")
                        }
                    }
                client.put("/api/notifications/$id") { header(ACCESS_JWT_HEADER, admin) }.status shouldBe
                    HttpStatusCode.UnsupportedMediaType
                put(
                    "/api/notifications/$id",
                    admin,
                    """{"version":1,"read":true,"x":"${"x".repeat(70_000)}"}""",
                ).status shouldBe
                    HttpStatusCode.PayloadTooLarge
            }
        }

        "every notification route should respond 401 without a token and 403 for a user without a role" {
            val noRole = givenUser("norole", null)
            val body = """{"version":1,"read":true}"""

            withApp {
                listOf("/api/notifications", "/api/notifications/unread-count").forEach { path ->
                    withClue(path) {
                        get(path, null).status shouldBe HttpStatusCode.Unauthorized
                        get(path, noRole).status shouldBe HttpStatusCode.Forbidden
                    }
                }
                post("/api/notifications/mark-all-read", null).status shouldBe HttpStatusCode.Unauthorized
                post("/api/notifications/mark-all-read", noRole).status shouldBe HttpStatusCode.Forbidden
                get("/api/notifications/1", null).status shouldBe HttpStatusCode.Unauthorized
                get("/api/notifications/1", noRole).status shouldBe HttpStatusCode.Forbidden
                put("/api/notifications/1", null, body).status shouldBe HttpStatusCode.Unauthorized
                put("/api/notifications/1", noRole, body).status shouldBe HttpStatusCode.Forbidden
            }
        }

        "every role may call the notification routes" {
            val users = listOf(
                givenUser("admin", AppRole.ADMIN),
                givenUser("family", AppRole.FAMILY_USER),
                givenUser("guest", AppRole.GUEST_USER),
            )

            withApp {
                users.forEach {
                    get("/api/notifications", it).status shouldBe HttpStatusCode.OK
                    get("/api/notifications/unread-count", it).status shouldBe HttpStatusCode.OK
                    post("/api/notifications/mark-all-read", it).status shouldBe HttpStatusCode.OK
                }
            }
        }
    })
