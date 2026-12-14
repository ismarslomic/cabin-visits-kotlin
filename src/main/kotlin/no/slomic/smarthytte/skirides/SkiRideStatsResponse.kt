package no.slomic.smarthytte.skirides

import io.ktor.openapi.JsonSchema
import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable

/** The response of `GET /api/stats/ski-rides`: the dropheight of the family per day, week and season. */
@Serializable
data class SkiRideStatsResponse(
    @JsonSchema.Description("First day of the window (inclusive), a resort date yyyy-MM-dd.")
    @JsonSchema.Example("\"2026-12-01\"")
    val from: LocalDate,
    @JsonSchema.Description("Day after the last day of the window (exclusive), a resort date yyyy-MM-dd.")
    @JsonSchema.Example("\"2026-12-15\"")
    val to: LocalDate,
    @JsonSchema.Description(
        "The days in the window on which at least one family member skied, oldest first. Each day lists the members " +
            "that skied, sorted by position.",
    )
    val days: List<SkiRideStatsDayResponse>,
    @JsonSchema.Description(
        "The ISO weeks that have a day in the window, oldest first, each with the total of the whole week (also the " +
            "days outside the window) per member, sorted by position.",
    )
    val weeks: List<SkiRideStatsWeekResponse>,
    @JsonSchema.Description(
        "The seasons that have a day in the window, lowest id first, each with the total of the whole season (also " +
            "the days outside the window) per member, sorted by position.",
    )
    val seasons: List<SkiRideStatsSeasonResponse>,
)

@Serializable
data class SkiRideStatsDayResponse(
    @JsonSchema.Description("The resort date, yyyy-MM-dd, as the ski resort app gives it, with no conversion.")
    @JsonSchema.Example("\"2026-12-05\"")
    val date: LocalDate,
    @JsonSchema.Description("The members that skied that day, sorted by position, then first name.")
    val entries: List<SkiRideStatsEntryResponse>,
)

@Serializable
data class SkiRideStatsWeekResponse(
    @JsonSchema.Description(
        "The ISO week-based year of the week. It can differ from the year of the dates around New Year.",
    )
    @JsonSchema.Example("2026")
    val weekYear: Int,
    @JsonSchema.Description("The ISO week number, from 1 to 53. A week starts on Monday.")
    @JsonSchema.Example("49")
    val weekNumber: Int,
    @JsonSchema.Description("The members that skied in the week, sorted by position, then first name.")
    val entries: List<SkiRideStatsEntryResponse>,
)

@Serializable
data class SkiRideStatsSeasonResponse(
    @JsonSchema.Description("The season number of the ski resort app. Odd is winter.")
    @JsonSchema.Example("31")
    val seasonId: Int,
    @JsonSchema.Description("Name of the season, for example 2026/2027. The season number as text when not known.")
    @JsonSchema.Example("\"2026/2027\"")
    val name: String,
    @JsonSchema.Description("Winter or Summer, or null when the season is not known.")
    @JsonSchema.Example("\"Winter\"")
    val type: String?,
    @JsonSchema.Description("The members that skied in the season, sorted by position, then first name.")
    val entries: List<SkiRideStatsEntryResponse>,
)

@Serializable
data class SkiRideStatsEntryResponse(
    @JsonSchema.Description("Identifier of the guest, the same as guestId in GET /api/guests.")
    @JsonSchema.Example("\"ola.nordmann\"")
    val guestId: String,
    @JsonSchema.Description("First name of the guest.")
    @JsonSchema.Example("\"Ola\"")
    val firstName: String,
    @JsonSchema.Description("Last name of the guest.")
    @JsonSchema.Example("\"Nordmann\"")
    val lastName: String,
    @JsonSchema.Description("Vertical drop in metres of the guest in the period (a day, a week or a season).")
    @JsonSchema.Example("3682")
    val dropheight: Int,
    @JsonSchema.Description(
        "Position of the guest among the family members that skied in the same period, by dropheight, highest " +
            "first, starting at 1. Equal values share a position and the next one is skipped (1, 1, 3). It is " +
            "computed from the stored days, not the position in the ski resort app, which also ranks friends.",
    )
    @JsonSchema.Example("1")
    val position: Int,
)
