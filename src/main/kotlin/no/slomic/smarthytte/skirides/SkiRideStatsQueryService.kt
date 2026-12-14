package no.slomic.smarthytte.skirides

import kotlinx.datetime.DatePeriod
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.datetime.until
import no.slomic.smarthytte.common.DAYS_PER_WEEK
import no.slomic.smarthytte.common.isoWeekId
import no.slomic.smarthytte.common.startOfIsoWeek
import no.slomic.smarthytte.guests.Guest
import no.slomic.smarthytte.guests.GuestQueryService

/** The longest window a read may ask for. */
const val MAX_RANGE_DAYS = 366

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
        val weekRows = dayStatRepository.findBetween(
            from = from.startOfIsoWeek(),
            toExclusive = toExclusive.minus(
                DatePeriod(days = 1),
            ).startOfIsoWeek().plus(DatePeriod(days = DAYS_PER_WEEK)),
        )
        val seasonRows = dayStatRepository.findBySeasonIds(days.map { it.seasonId }.toSet())
        val seasonsById = seasonRepository.all().associateBy { it.id }
        val guestsById = guestQueryService.allGuests().associateBy { it.id }
        val weeksInWindow = days.map { it.date.isoWeekId() }.toSet()

        return SkiRideStatsResult.Listed(
            SkiRideStatsResponse(
                from = from,
                to = toExclusive,
                days = days.totalsPerDay().toSortedMap().map { (date, totals) ->
                    SkiRideStatsDayResponse(date = date, entries = totals.toEntries(guestsById))
                },
                weeks = weekRows.totalsPerWeek().filterKeys { it in weeksInWindow }
                    .toSortedMap(compareBy({ it.first }, { it.second }))
                    .map { (week, totals) -> weekResponse(week, totals, guestsById) },
                seasons = seasonRows.totalsPerSeason().toSortedMap()
                    .map { (seasonId, totals) -> seasonResponse(seasonId, totals, seasonsById[seasonId], guestsById) },
            ),
        )
    }

    private fun weekResponse(week: Pair<Int, Int>, totals: List<GuestTotal>, guestsById: Map<String, Guest>) =
        SkiRideStatsWeekResponse(
            weekYear = week.first,
            weekNumber = week.second,
            entries = totals.toEntries(guestsById),
        )

    private fun seasonResponse(
        seasonId: Int,
        totals: List<GuestTotal>,
        season: SkiRideSeason?,
        guestsById: Map<String, Guest>,
    ) = SkiRideStatsSeasonResponse(
        seasonId = seasonId,
        name = season?.name ?: seasonId.toString(),
        type = season?.type,
        entries = totals.toEntries(guestsById),
    )

    private fun rangeError(from: LocalDate, toExclusive: LocalDate): String? = when {
        toExclusive <= from -> "to must be after from"
        from.until(toExclusive, DateTimeUnit.DAY) > MAX_RANGE_DAYS -> "The window is at most $MAX_RANGE_DAYS days"
        else -> null
    }
}

/**
 * The entries of one period sorted by position, then first name, then guest id. A guest that is not known (deleted
 * between the two reads) is left out.
 */
private fun List<GuestTotal>.toEntries(guestsById: Map<String, Guest>): List<SkiRideStatsEntryResponse> =
    withPositions()
        .mapNotNull { (guestId, dropheight, position) ->
            guestsById[guestId]?.let {
                SkiRideStatsEntryResponse(
                    guestId = guestId,
                    firstName = it.firstName,
                    lastName = it.lastName,
                    dropheight = dropheight,
                    position = position,
                )
            }
        }
        .sortedWith(compareBy({ it.position }, { it.firstName }, { it.guestId }))
