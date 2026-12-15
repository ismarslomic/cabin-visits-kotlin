package no.slomic.smarthytte.skirides

import io.ktor.openapi.JsonSchema
import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable

/** The response of `GET /api/stats/ski-rides`: the drop height of the family per day, week and season. */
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
    val entries: List<SkiRideStatsWeekEntryResponse>,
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
    val entries: List<SkiRideStatsSeasonEntryResponse>,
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
    val dropHeight: Int,
    @JsonSchema.Description(POSITION_DESCRIPTION)
    @JsonSchema.Example("1")
    val position: Int,
)

@Serializable
data class SkiRideStatsWeekEntryResponse(
    @JsonSchema.Description("Identifier of the guest, the same as guestId in GET /api/guests.")
    @JsonSchema.Example("\"ola.nordmann\"")
    val guestId: String,
    @JsonSchema.Description("First name of the guest.")
    @JsonSchema.Example("\"Ola\"")
    val firstName: String,
    @JsonSchema.Description("Last name of the guest.")
    @JsonSchema.Example("\"Nordmann\"")
    val lastName: String,
    @JsonSchema.Description("Vertical drop in metres of the guest in the whole week.")
    @JsonSchema.Example("21500")
    val dropHeight: Int,
    @JsonSchema.Description(POSITION_DESCRIPTION)
    @JsonSchema.Example("1")
    val position: Int,
    @JsonSchema.Description("Number of days in the week on which the guest skied (a drop height above zero).")
    @JsonSchema.Example("3")
    val skiDays: Int,
    @JsonSchema.Description(
        "Ski days of this week minus the ski days of the guest in the week before. Positive means more ski days than " +
            "the week before. A week before without a stored day counts as zero.",
    )
    @JsonSchema.Example("1")
    val comparedToPreviousWeek: Int,
    @JsonSchema.Description(
        "Average drop height in metres of a ski day in the week, rounded to whole metres. Null if the guest has no " +
            "ski day.",
    )
    @JsonSchema.Example("7167")
    val avgDropHeightPerSkiDay: Int?,
    val maxDropHeightInDay: SkiRideBestDay?,
)

@Serializable
data class SkiRideStatsSeasonEntryResponse(
    @JsonSchema.Description("Identifier of the guest, the same as guestId in GET /api/guests.")
    @JsonSchema.Example("\"ola.nordmann\"")
    val guestId: String,
    @JsonSchema.Description("First name of the guest.")
    @JsonSchema.Example("\"Ola\"")
    val firstName: String,
    @JsonSchema.Description("Last name of the guest.")
    @JsonSchema.Example("\"Nordmann\"")
    val lastName: String,
    val dropHeight: DropHeightSeasonStat,
    val position: PositionSeasonStat,
    val skiDays: SkiDaysSeasonStat,
    @JsonSchema.Description(
        "Average drop height in metres of a ski day in the season, rounded to whole metres. Null if the guest has no " +
            "ski day.",
    )
    @JsonSchema.Example("8958")
    val avgDropHeightPerSkiDay: Int?,
    val maxDropHeightInDay: SkiRideBestDay?,
    @JsonSchema.Description(
        "Average number of ski days per month, over the months in which the guest skied at least once, with one " +
            "decimal. Null if the guest has no ski day.",
    )
    @JsonSchema.Example("6.0")
    val avgSkiDaysPerMonth: Double?,
    val monthMostSkiDays: MonthlySkiDaysCount?,
    val monthFewestSkiDays: MonthlySkiDaysCount?,
)

@JsonSchema.Description(
    "The vertical drop in metres of a guest in a season compared with the previous winter season (the season " +
        "number minus 2). Higher is better: diff is current minus previous, so a positive diff means more vertical " +
        "drop than the previous season. A guest who did not ski in the previous season counts as zero. Previous " +
        "and diff are null when no day of the previous season is stored for the family.",
)
@Serializable
data class DropHeightSeasonStat(
    @JsonSchema.Description("The vertical drop in metres in this season.")
    @JsonSchema.Example("215000")
    val current: Int,
    @JsonSchema.Description(
        "The vertical drop in metres in the previous winter season, zero when the guest did not ski. Null when no " +
            "day of the previous season is stored for the family.",
    )
    @JsonSchema.Example("180000")
    val previous: Int?,
    @JsonSchema.Description("Current minus previous. Positive is better. Null when previous is null.")
    @JsonSchema.Example("35000")
    val diff: Int?,
)

@JsonSchema.Description(
    "The number of ski days (a drop height above zero) of a guest in a season compared with the previous winter " +
        "season (the season number minus 2). Higher is better: diff is current minus previous, so a positive diff " +
        "means more ski days than the previous season. A guest who did not ski in the previous season counts as " +
        "zero. Previous and diff are null when no day of the previous season is stored for the family.",
)
@Serializable
data class SkiDaysSeasonStat(
    @JsonSchema.Description("The number of ski days in this season.")
    @JsonSchema.Example("24")
    val current: Int,
    @JsonSchema.Description(
        "The number of ski days in the previous winter season, zero when the guest did not ski. Null when no day " +
            "of the previous season is stored for the family.",
    )
    @JsonSchema.Example("20")
    val previous: Int?,
    @JsonSchema.Description("Current minus previous. Positive is better. Null when previous is null.")
    @JsonSchema.Example("4")
    val diff: Int?,
)

@JsonSchema.Description(
    "The position of a guest in a season compared with the previous winter season (the season number minus 2). " +
        "Lower is better: diff is current minus previous, so a negative diff means the guest moved up the ranking. " +
        "Previous and diff are null when the guest was not among the family members that skied in the previous " +
        "season, and when no day of it is stored for the family. The position is computed from the stored days, " +
        "as described for position.",
)
@Serializable
data class PositionSeasonStat(
    @JsonSchema.Description(POSITION_DESCRIPTION)
    @JsonSchema.Example("1")
    val current: Int,
    @JsonSchema.Description(
        "The position in the previous winter season. Null when the guest did not ski then, or when no day of it " +
            "is stored.",
    )
    @JsonSchema.Example("2")
    val previous: Int?,
    @JsonSchema.Description("Current minus previous. Negative is better. Null when previous is null.")
    @JsonSchema.Example("-1")
    val diff: Int?,
)

@JsonSchema.Description(
    "The ski day with the highest drop height of a guest in a week or a season (the earliest of equal days). The " +
        "property is null when the guest has no ski day.",
)
@Serializable
data class SkiRideBestDay(
    @JsonSchema.Description("The resort date, yyyy-MM-dd, as the ski resort app gives it, with no conversion.")
    @JsonSchema.Example("\"2026-12-05\"")
    val date: LocalDate,
    @JsonSchema.Description("Vertical drop in metres on that day.")
    @JsonSchema.Example("9500")
    val dropHeight: Int,
)

@JsonSchema.Description(
    "The ski days of a guest in one month of a season. It is used for the month with the most ski days and for the " +
        "month with the fewest ski days among the months in which the guest skied at least once (the earliest month " +
        "of equal months). The property is null when the guest has no ski day.",
)
@Serializable
data class MonthlySkiDaysCount(
    @JsonSchema.Description("Month number (1 = January, 12 = December).")
    @JsonSchema.Example("12")
    val monthNumber: Int,
    @JsonSchema.Description("Month name in English, for example \"December\".")
    @JsonSchema.Example("\"December\"")
    val monthName: String,
    @JsonSchema.Description("Number of ski days in this month.")
    @JsonSchema.Example("8")
    val skiDays: Int,
)

internal fun dropHeightStat(current: Int, previous: Int?) =
    DropHeightSeasonStat(current = current, previous = previous, diff = previous?.let { current - it })

internal fun skiDaysStat(current: Int, previous: Int?) =
    SkiDaysSeasonStat(current = current, previous = previous, diff = previous?.let { current - it })

internal fun positionStat(current: Int, previous: Int?) =
    PositionSeasonStat(current = current, previous = previous, diff = previous?.let { current - it })

private const val POSITION_DESCRIPTION =
    "Position of the guest among the family members that skied in the same period, by drop height, highest " +
        "first, starting at 1. Equal values share a position and the next one is skipped (1, 1, 3). It is " +
        "computed from the stored days, not the position in the ski resort app, which also ranks friends."
