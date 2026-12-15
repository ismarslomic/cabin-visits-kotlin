package no.slomic.smarthytte.skirides

import kotlinx.datetime.DatePeriod
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.datetime.until
import no.slomic.smarthytte.common.DAYS_PER_WEEK
import no.slomic.smarthytte.common.isoWeekId
import no.slomic.smarthytte.common.monthNameOf
import no.slomic.smarthytte.common.startOfIsoWeek
import no.slomic.smarthytte.guests.Guest
import no.slomic.smarthytte.guests.GuestQueryService

/** The longest window a read may ask for. */
const val MAX_RANGE_DAYS = 366

/** Winter seasons are the odd season numbers, so the season to compare with has the number minus 2. */
private const val PREVIOUS_SEASON_OFFSET = 2

sealed interface SkiRideStatsResult {
    data class Listed(val stats: SkiRideStatsResponse) : SkiRideStatsResult

    data class InvalidRange(val message: String) : SkiRideStatsResult
}

/**
 * The read side of the ski ride stats for the route. Thin on purpose: [SkiRideStatsService] is heavy to depend on (HTTP
 * client, token, configuration). Names come from [GuestQueryService], never from the guest repository.
 */
class SkiRideStatsQueryService(
    private val dayStatRepository: SkiRideDayStatRepository,
    private val seasonRepository: SkiRideSeasonRepository,
    private val guestQueryService: GuestQueryService,
) {
    /**
     * The days of the family in the window from [from] (inclusive) to [toExclusive], with the total of every week and
     * season that has a day in the window. The totals count the whole week and season, not only the window.
     */
    suspend fun stats(from: LocalDate, toExclusive: LocalDate): SkiRideStatsResult {
        val rangeError = rangeError(from, toExclusive)
        if (rangeError != null) return SkiRideStatsResult.InvalidRange(rangeError)

        val days = dayStatRepository.findBetween(from, toExclusive)
        // The week before the first week is read too, for the comparison
        val previousWeekStart = from.startOfIsoWeek().minus(DatePeriod(days = DAYS_PER_WEEK))
        val lastDay = toExclusive.minus(DatePeriod(days = 1))
        val lastWeekEnd = lastDay.startOfIsoWeek().plus(DatePeriod(days = DAYS_PER_WEEK))
        val weekTotals = dayStatRepository.findBetween(previousWeekStart, lastWeekEnd).totalsPerWeek()
        val seasonIdsInWindow = days.map { it.seasonId }.toSet()
        val seasonTotals = dayStatRepository
            .findBySeasonIds(seasonIdsInWindow + seasonIdsInWindow.map { it - PREVIOUS_SEASON_OFFSET })
            .totalsPerSeason()
        val seasonsById = seasonRepository.all().associateBy { it.id }
        val guestsById = guestQueryService.allGuests().associateBy { it.id }
        val mondayOfWeek = days.associate { it.date.isoWeekId() to it.date.startOfIsoWeek() }

        return SkiRideStatsResult.Listed(
            SkiRideStatsResponse(
                from = from,
                to = toExclusive,
                days = days.totalsPerDay().toSortedMap().map { (date, totals) ->
                    SkiRideStatsDayResponse(date = date, entries = totals.toEntries(guestsById))
                },
                weeks = weekTotals.filterKeys { it in mondayOfWeek }
                    .toSortedMap(compareBy({ it.first }, { it.second }))
                    .map { (week, totals) ->
                        val previousWeek = mondayOfWeek.getValue(week).minus(DatePeriod(days = DAYS_PER_WEEK))
                        weekResponse(week, totals, weekTotals[previousWeek.isoWeekId()], guestsById)
                    },
                seasons = seasonTotals.filterKeys { it in seasonIdsInWindow }
                    .toSortedMap()
                    .map { (seasonId, totals) ->
                        val previous = seasonTotals[seasonId - PREVIOUS_SEASON_OFFSET]
                        seasonResponse(seasonId, totals, previous, seasonsById[seasonId], guestsById)
                    },
            ),
        )
    }

    private fun weekResponse(
        week: Pair<Int, Int>,
        totals: List<GuestPeriodTotal>,
        previousWeek: List<GuestPeriodTotal>?,
        guestsById: Map<String, Guest>,
    ) = SkiRideStatsWeekResponse(
        weekYear = week.first,
        weekNumber = week.second,
        entries = totals.rankedGuests(guestsById).map { it.toWeekEntry(previousWeek) },
    )

    private fun seasonResponse(
        seasonId: Int,
        totals: List<GuestPeriodTotal>,
        previousSeason: List<GuestPeriodTotal>?,
        season: SkiRideSeason?,
        guestsById: Map<String, Guest>,
    ): SkiRideStatsSeasonResponse {
        val previousPositions = previousSeason.positionsByGuest()
        return SkiRideStatsSeasonResponse(
            seasonId = seasonId,
            name = season?.name ?: seasonId.toString(),
            type = season?.type,
            entries = totals.rankedGuests(guestsById).map { it.toSeasonEntry(previousSeason, previousPositions) },
        )
    }

    private fun rangeError(from: LocalDate, toExclusive: LocalDate): String? = when {
        toExclusive <= from -> "to must be after from"
        from.until(toExclusive, DateTimeUnit.DAY) > MAX_RANGE_DAYS -> "The window is at most $MAX_RANGE_DAYS days"
        else -> null
    }
}

/** The entries of one period sorted by position, then first name, then guest id. An unknown guest is left out. */
private fun List<GuestTotal>.toEntries(guestsById: Map<String, Guest>): List<SkiRideStatsEntryResponse> =
    rankedGuests(guestsById, GuestTotal::guestId, GuestTotal::dropHeight).map {
        SkiRideStatsEntryResponse(
            guestId = it.guest.id,
            firstName = it.guest.firstName,
            lastName = it.guest.lastName,
            dropHeight = it.total.dropHeight,
            position = it.position,
        )
    }

/** A guest of a day, a week or a season with the total of the guest and the position among the family. */
private data class RankedGuest<T>(val guest: Guest, val total: T, val position: Int)

/**
 * The guests of one period sorted by position, then first name, then guest id. A guest that is not known (deleted
 * between the two reads) is left out, after the positions are given.
 */
private fun <T> List<T>.rankedGuests(
    guestsById: Map<String, Guest>,
    guestIdOf: (T) -> String,
    dropHeightOf: (T) -> Int,
): List<RankedGuest<T>> {
    val positions = map { GuestTotal(guestIdOf(it), dropHeightOf(it)) }
        .withPositions()
        .associate { it.guestId to it.position }
    return mapNotNull { total ->
        val guestId = guestIdOf(total)
        guestsById[guestId]?.let { RankedGuest(guest = it, total = total, position = positions.getValue(guestId)) }
    }.sortedWith(compareBy({ it.position }, { it.guest.firstName }, { it.guest.id }))
}

private fun List<GuestPeriodTotal>.rankedGuests(guestsById: Map<String, Guest>) =
    rankedGuests(guestsById, GuestPeriodTotal::guestId, GuestPeriodTotal::dropHeight)

private fun List<GuestPeriodTotal>?.skiDaysOf(guestId: String): Int? =
    this?.firstOrNull { it.guestId == guestId }?.skiDays ?: this?.let { 0 }

private fun RankedGuest<GuestPeriodTotal>.toWeekEntry(previousWeek: List<GuestPeriodTotal>?) =
    SkiRideStatsWeekEntryResponse(
        guestId = guest.id,
        firstName = guest.firstName,
        lastName = guest.lastName,
        dropHeight = total.dropHeight,
        position = position,
        skiDays = total.skiDays,
        comparedToPreviousWeek = total.skiDays - (previousWeek.skiDaysOf(guest.id) ?: 0),
        avgDropHeightPerSkiDay = total.avgDropHeightPerSkiDay(),
        maxDropHeightInDay = total.bestDay?.toResponse(),
    )

private fun List<GuestPeriodTotal>?.positionsByGuest(): Map<String, Int> =
    this?.map { GuestTotal(it.guestId, it.dropHeight) }?.withPositions()?.associate { it.guestId to it.position }
        ?: emptyMap()

private fun RankedGuest<GuestPeriodTotal>.toSeasonEntry(
    previousSeason: List<GuestPeriodTotal>?,
    previousPositions: Map<String, Int>,
): SkiRideStatsSeasonEntryResponse {
    val previous = previousSeason?.firstOrNull { it.guestId == guest.id }
    // A season that is not stored gives no comparison, a guest that did not ski then counts as zero
    val previousDropHeight = previousSeason?.let { previous?.dropHeight ?: 0 }
    val previousSkiDays = previousSeason?.let { previous?.skiDays ?: 0 }
    return SkiRideStatsSeasonEntryResponse(
        guestId = guest.id,
        firstName = guest.firstName,
        lastName = guest.lastName,
        dropHeight = dropHeightStat(total.dropHeight, previousDropHeight),
        position = positionStat(position, previousPositions[guest.id]),
        skiDays = skiDaysStat(total.skiDays, previousSkiDays),
        avgDropHeightPerSkiDay = total.avgDropHeightPerSkiDay(),
        maxDropHeightInDay = total.bestDay?.toResponse(),
        avgSkiDaysPerMonth = total.avgSkiDaysPerMonth(),
        monthMostSkiDays = total.monthMostSkiDays()?.toResponse(),
        monthFewestSkiDays = total.monthFewestSkiDays()?.toResponse(),
    )
}

private fun BestDay.toResponse() = SkiRideBestDay(date = date, dropHeight = dropHeight)

private fun MonthSkiDays.toResponse() =
    MonthlySkiDaysCount(monthNumber = month.ordinal + 1, monthName = monthNameOf(month), skiDays = skiDays)
