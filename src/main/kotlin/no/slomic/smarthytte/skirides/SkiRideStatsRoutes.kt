@file:OptIn(io.ktor.utils.io.ExperimentalKtorApi::class)

package no.slomic.smarthytte.skirides

import io.ktor.http.HttpStatusCode
import io.ktor.openapi.GenericElement
import io.ktor.openapi.JsonSchema
import io.ktor.openapi.JsonType
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.openapi.describe
import io.ktor.server.routing.routing
import kotlinx.datetime.LocalDate
import no.slomic.smarthytte.auth.authorized
import no.slomic.smarthytte.common.ApiError
import no.slomic.smarthytte.guests.AppRole

private const val SKI_RIDE_STATS_PATH = "/api/stats/ski-rides"

/** The drop height of the family. The smart mirror calls it with the API key, so services are allowed. */
fun Application.configureSkiRideStatsRoutes(queryService: SkiRideStatsQueryService) {
    routing {
        authorized(AppRole.ADMIN, AppRole.FAMILY_USER, allowService = true) {
            get(SKI_RIDE_STATS_PATH) {
                val from = call.dateParameter("from") ?: return@get
                val to = call.dateParameter("to") ?: return@get

                when (val result = queryService.stats(from, to)) {
                    is SkiRideStatsResult.Listed -> call.respond(result.stats)

                    is SkiRideStatsResult.InvalidRange ->
                        call.respond(HttpStatusCode.BadRequest, ApiError(ApiError.INVALID_REQUEST, result.message))
                }
            }.describeSkiRideStats()
        }
    }
}

/** The date of a required query parameter. When it is missing or not a date the 400 is sent and null returned. */
private suspend fun ApplicationCall.dateParameter(name: String): LocalDate? {
    val date = request.queryParameters[name]?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

    if (date == null) {
        respond(HttpStatusCode.BadRequest, ApiError(ApiError.INVALID_REQUEST, "$name must be a date (yyyy-MM-dd)"))
    }
    return date
}

private fun Route.describeSkiRideStats() = describe {
    operationId = "getSkiRideStats"
    tag("Ski rides")
    summary = "Drop height of the family per day, week and season"
    parameters {
        query("from") {
            description = "First day of the window (inclusive), a resort date yyyy-MM-dd."
            required = true
            example = GenericElement("2026-12-01")
            schema = JsonSchema(type = JsonType.STRING, format = "date")
        }
        query("to") {
            description = "Day after the last day of the window (exclusive), a resort date yyyy-MM-dd. Must be after " +
                "from, and at most $MAX_RANGE_DAYS days after it."
            required = true
            example = GenericElement("2026-12-15")
            schema = JsonSchema(type = JsonType.STRING, format = "date")
        }
    }
    description = "Admin, family user and the service user (the smart mirror). The vertical drop in metres of the " +
        "family members that skied in the window, per day, with the total of every ISO week and every season that " +
        "has a day in the window (the totals count the whole week or season, also outside the window). Every day, " +
        "week and season lists the members sorted by position among the family (highest drop height first, equal " +
        "values share a position). Every season entry also compares dropHeight, skiDays and position with the " +
        "previous winter season (the season number minus 2) as current, previous and diff (current minus " +
        "previous). The data comes from the ski resort app and is stored per resort date, with no time zone " +
        "conversion. A family member who did not ski in the window is not listed. Errors are JSON with a code and " +
        "a message."
    responses {
        HttpStatusCode.OK {
            description =
                "The days, weeks and seasons of the window, each with the members sorted by position."
        }
        HttpStatusCode.BadRequest {
            description = "from or to is missing or not a date (yyyy-MM-dd), to is not after from, or the window " +
                "is longer than $MAX_RANGE_DAYS days."
        }
        HttpStatusCode.Unauthorized {
            description = "The Cloudflare Access token or the API key is missing or invalid."
        }
        HttpStatusCode.Forbidden { description = "The caller is a guest user, or has no role in the application." }
        HttpStatusCode.ServiceUnavailable { description = "Cloudflare Access is not configured for the application." }
    }
}
