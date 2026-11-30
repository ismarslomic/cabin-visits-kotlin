@file:OptIn(io.ktor.utils.io.ExperimentalKtorApi::class)
@file:Suppress("MaxLineLength")

package no.slomic.smarthytte.statistics

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.openapi.GenericElement
import io.ktor.openapi.JsonSchema
import io.ktor.openapi.JsonType
import io.ktor.openapi.OpenApiDoc
import io.ktor.openapi.OpenApiInfo
import io.ktor.server.application.Application
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.openapi.OpenApiDocSource
import io.ktor.server.routing.openapi.describe
import io.ktor.server.routing.openapi.hide
import io.ktor.server.routing.routing
import no.slomic.smarthytte.auth.authorizedAnyRole
import no.slomic.smarthytte.common.MONTHS_PER_YEAR

private const val EXAMPLE_YEAR = 2026
private const val EXAMPLE_MONTH = 7

fun Application.configureOpenApi() {
    val baseDoc = OpenApiDoc.Builder().apply {
        info = OpenApiInfo(
            title = "Cabin Visits API",
            version = "1.0.0",
            description = "REST API for cabin visit statistics: occupancy, driving, guests and EV metrics.",
        )
        tag(
            "Stats",
            "Cabin visit statistics: live status, yearly and monthly summaries, guest rankings and guest profiles.",
        )
        tag("Guests", "Guest resources, such as avatar images.")
        tag("Reservations", "Cabin reservations: the stays with their guests, check-in and check-out.")
        tag("Auth", "The authenticated user, as identified by Cloudflare Access.")
    }.build()

    routing {
        get("/openapi.json") {
            val spec = OpenApiDocSource.Routing().read(this@configureOpenApi, baseDoc)
            call.respondText(spec.content, ContentType.Application.Json)
        }.hide()
    }
}

fun Application.configureStatsRoutes(statsService: StatsService) {
    routing {
        // The routes that MagicMirror (a service with an API key) needs
        authorizedAnyRole(allowService = true) {
            get("/api/stats") { call.respond(statsService.getLiveStats()) }
                .describeLiveStats()

            get("/api/stats/guests/{guestId}") {
                val guestId = checkNotNull(call.parameters["guestId"]) { "The route has a guestId" }
                val profile = statsService.getGuestProfileStats(guestId)
                    ?: return@get call.respond(HttpStatusCode.NotFound, "Guest not found")
                call.respond(profile)
            }.describeGuestProfileStats()
        }

        // Users only
        authorizedAnyRole {
            get("/api/stats/current-year") { call.respond(statsService.getCurrentYearStats()) }
                .describeCurrentYearStats()

            get("/api/stats/years") { call.respond(statsService.getAvailableYears()) }
                .describeAvailableYears()

            get("/api/stats/years/{year}") {
                val year = call.parameters["year"]?.toIntOrNull()
                    ?: return@get call.respond(HttpStatusCode.BadRequest, "Invalid year")
                call.respond(statsService.getYearStats(year))
            }.describeYearStats()

            get("/api/stats/years/{year}/months/{month}") {
                val year = call.parameters["year"]?.toIntOrNull()
                    ?: return@get call.respond(HttpStatusCode.BadRequest, "Invalid year")
                val month = call.parameters["month"]?.toIntOrNull()?.takeIf { it in 1..MONTHS_PER_YEAR }
                    ?: return@get call.respond(HttpStatusCode.BadRequest, "Invalid month, must be 1-12")
                call.respond(statsService.getMonthStats(year, month))
            }.describeMonthStats()

            get("/api/stats/guests") { call.respond(statsService.getAllGuestsStats()) }
                .describeAllGuestsStats()
        }
    }
}

private fun Route.describeLiveStats() = describe {
    operationId = "getLiveStats"
    tag("Stats")
    summary = "Live occupancy status"
    description = "Returns whether the cabin is currently occupied, details about the ongoing and next " +
        "reservation (dates, guest statistics, remaining/upcoming nights), and all-time totals (visits, nights, " +
        "unique guests) excluding future bookings. The current and next reservation list every linked guest, " +
        "whatever their own stay, each with `stayStartDate` and `stayEndDate` (a guest who has not arrived or has " +
        "left is listed too: compare with today); the numbers per guest count with the guest's own stay and the " +
        "reservation-level " +
        "numbers (dates, nights, totals) with the reservation. Suitable for a smart mirror or real-time dashboard."
    responses {
        HttpStatusCode.OK { description = "Live occupancy status." }
        default { description = "Unexpected server error." }
    }
}

private fun Route.describeCurrentYearStats() = describe {
    operationId = "getCurrentYearStats"
    tag("Stats")
    summary = "Current year summary"
    description = "Returns a quick summary for the current calendar year: number of visits, total nights, " +
        "and total driving distance to/from the cabin. Suitable for a summary card or widget."
    responses {
        HttpStatusCode.OK { description = "Current year summary." }
        default { description = "Unexpected server error." }
    }
}

private fun Route.describeAvailableYears() = describe {
    operationId = "getAvailableYears"
    tag("Stats")
    summary = "Available years"
    description = "Returns a sorted list of years for which reservations exist. " +
        "Use this to populate a year picker in a dashboard."
    responses {
        HttpStatusCode.OK { description = "Sorted list of available years." }
        default { description = "Unexpected server error." }
    }
}

private fun Route.describeYearStats() = describe {
    operationId = "getYearStats"
    tag("Stats")
    summary = "Full year statistics"
    parameters {
        path("year") {
            description = "The calendar year, for example 2025."
            example = GenericElement(EXAMPLE_YEAR)
            schema = JsonSchema(type = JsonType.INTEGER)
        }
    }
    description = listOf(
        "Returns full statistics for a given year, including visit counts, nights, occupancy " +
            "percentages (days/weeks/months), guest overview, EV statistics (distance, energy consumption, " +
            "regeneration), driving time stats (avg/min/max to and from cabin), typical departure and arrival " +
            "times, and a monthly breakdown for all 12 months.",
        "A guest is counted as **new** in a given year if that year is the first year in which they " +
            "arrive, with the guest's own arrival date.",
        "**Basis:** the guest lists count with the guest's own stay (own dates, or the reservation period when " +
            "the guest has none). Visit counts, nights, occupancy, group size and driving use the reservation.",
    ).joinToString(PARAGRAPH_SEPARATOR)
    responses {
        HttpStatusCode.OK { description = "Full statistics for the requested year." }
        HttpStatusCode.BadRequest { description = "Invalid year parameter." }
    }
}

private fun Route.describeMonthStats() = describe {
    operationId = "getMonthStats"
    tag("Stats")
    summary = "Monthly statistics"
    parameters {
        path("year") {
            description = "The calendar year, for example 2025."
            example = GenericElement(EXAMPLE_YEAR)
            schema = JsonSchema(type = JsonType.INTEGER)
        }
        path("month") {
            description = "The month number, 1 (January) to 12 (December)."
            example = GenericElement(EXAMPLE_MONTH)
            schema = JsonSchema(type = JsonType.INTEGER, minimum = 1.0, maximum = MONTHS_PER_YEAR.toDouble())
        }
    }
    description = "Returns statistics for a specific month: visit count with comparisons against the " +
        "previous 30 days, the same month last year, and the year-to-date monthly average; nights " +
        "min/avg/max; occupancy percentages; guest list; and driving time and moment stats including " +
        "diff vs. the previous month."
    responses {
        HttpStatusCode.OK { description = "Statistics for the requested month." }
        HttpStatusCode.BadRequest { description = "Invalid year or month parameter (month must be 1–12)." }
    }
}

private fun Route.describeAllGuestsStats() = describe {
    operationId = "getAllGuestsStats"
    tag("Stats")
    summary = "Statistics for all guests"
    description = "Returns statistics for all guests across all years: top 10 guests by number of visits and by " +
        "total nights, gender distribution, and age group breakdown (0–12, 13–17, 18–30, 31–50, 51+). " +
        "Visits and days count with the guest's own stay (own dates, or the reservation period when the guest " +
        "has none). Suitable for a hall-of-fame view or demographic overview."
    responses {
        HttpStatusCode.OK { description = "Guest statistics across all years." }
        default { description = "Unexpected server error." }
    }
}

@Suppress("StringShouldBeRawString") // concatenated markdown with explicit newlines
private fun Route.describeGuestProfileStats() = describe {
    operationId = "getGuestProfileStats"
    tag("Stats")
    summary = "Guest profile"
    parameters {
        path("guestId") {
            description = "Internal unique identifier of the guest."
            example = GenericElement("ola.nordmann")
        }
    }
    description = "Returns the profile of one guest as of today, suitable for a guest page on a smart mirror:\n\n" +
        "* **guest**: the guest's statistics, with total visits, days and nights, ranks among all guests and among " +
        "guests only (family excluded), first and last visit date and an avatar url. If the guest is at the cabin " +
        "right now, the last visit date is the last visit before the current one.\n" +
        "* **visits**: all visits of the guest, historical, ongoing and upcoming, oldest first, each with a status " +
        "(COMPLETED, ONGOING or UPCOMING), days and nights. Suitable for a timeline.\n" +
        "* **funFacts**: ready-to-display Norwegian fun facts about the guest, sorted by priority (highest first). " +
        "The list is not capped, so pick the facts to display. A fact is only included when it is true for the " +
        "guest, so the list can be short or empty for guests with few visits.\n\n" +
        "All numbers about the guest count with the guest's own stay (own dates, or the reservation period when " +
        "the guest has none): a visit is ongoing between the guest's own arrival and departure, also when the " +
        "reservation started earlier. Driving statistics are not included. Upcoming visits are not counted in " +
        "totals or facts."
    responses {
        HttpStatusCode.OK { description = "The profile of the guest." }
        HttpStatusCode.NotFound { description = "There is no guest with the given id." }
    }
}

private const val PARAGRAPH_SEPARATOR = """

"""
