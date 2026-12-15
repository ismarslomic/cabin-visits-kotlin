package no.slomic.smarthytte.skirides

import kotlinx.datetime.LocalDate
import no.slomic.smarthytte.common.isoWeekId

/** The drop height of one guest in one period (a day, an ISO week or a season). */
data class GuestTotal(val guestId: String, val dropHeight: Int)

/** A [GuestTotal] with the [position] of the guest among the family in the same period. */
data class PositionedTotal(val guestId: String, val dropHeight: Int, val position: Int)

/** The drop height of every guest per day, from the stored rows. */
fun List<SkiRideDayStat>.totalsPerDay(): Map<LocalDate, List<GuestTotal>> = groupBy { it.date }
    .mapValues { (_, days) -> days.map { GuestTotal(it.guestId, it.dropHeight) } }

/** The total of every guest per ISO week, keyed by the week-based year and the week number. */
fun List<SkiRideDayStat>.totalsPerWeek(): Map<Pair<Int, Int>, List<GuestPeriodTotal>> =
    groupBy { it.date.isoWeekId() }.mapValues { (_, days) -> days.totalPerGuest() }

/** The total of every guest per season. */
fun List<SkiRideDayStat>.totalsPerSeason(): Map<Int, List<GuestPeriodTotal>> =
    groupBy { it.seasonId }.mapValues { (_, days) -> days.totalPerGuest() }

private fun List<SkiRideDayStat>.totalPerGuest(): List<GuestPeriodTotal> =
    groupBy { it.guestId }.map { (guestId, days) -> days.toPeriodTotal(guestId) }

/**
 * Ranks the guests of one period by drop height, highest first. Equal values share a position and the next position is
 * skipped (1, 1, 3), the same way the ski resort app ranks. Equal values are sorted by guest id, so the order is
 * stable.
 */
fun List<GuestTotal>.withPositions(): List<PositionedTotal> {
    val sorted = sortedWith(compareByDescending<GuestTotal> { it.dropHeight }.thenBy { it.guestId })

    return sorted.map { (guestId, dropHeight) ->
        PositionedTotal(
            guestId = guestId,
            dropHeight = dropHeight,
            position = 1 + sorted.count { it.dropHeight > dropHeight },
        )
    }
}
