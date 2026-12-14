package no.slomic.smarthytte.skirides

import kotlinx.datetime.LocalDate
import no.slomic.smarthytte.common.isoWeekId

/** The dropheight of one guest in one period (a day, an ISO week or a season). */
data class GuestTotal(val guestId: String, val dropheight: Int)

/** A [GuestTotal] with the [position] of the guest among the family in the same period. */
data class PositionedTotal(val guestId: String, val dropheight: Int, val position: Int)

/** The dropheight of every guest per day, from the stored rows. */
fun List<SkiRideDayStat>.totalsPerDay(): Map<LocalDate, List<GuestTotal>> = groupBy { it.date }
    .mapValues { (_, days) -> days.map { GuestTotal(it.guestId, it.dropheight) } }

/** The summed dropheight of every guest per ISO week, keyed by the week-based year and the week number. */
fun List<SkiRideDayStat>.totalsPerWeek(): Map<Pair<Int, Int>, List<GuestTotal>> = groupBy { it.date.isoWeekId() }
    .mapValues { (_, days) -> days.sumPerGuest() }

/** The summed dropheight of every guest per season. */
fun List<SkiRideDayStat>.totalsPerSeason(): Map<Int, List<GuestTotal>> = groupBy { it.seasonId }
    .mapValues { (_, days) -> days.sumPerGuest() }

private fun List<SkiRideDayStat>.sumPerGuest(): List<GuestTotal> = groupBy { it.guestId }
    .map { (guestId, days) -> GuestTotal(guestId, days.sumOf { it.dropheight }) }

/**
 * Ranks the guests of one period by dropheight, highest first. Equal values share a position and the next position is
 * skipped (1, 1, 3), the same way the ski resort app ranks. Equal values are sorted by guest id, so the order is
 * stable.
 */
fun List<GuestTotal>.withPositions(): List<PositionedTotal> {
    val sorted = sortedWith(compareByDescending<GuestTotal> { it.dropheight }.thenBy { it.guestId })

    return sorted.map { (guestId, dropheight) ->
        PositionedTotal(
            guestId = guestId,
            dropheight = dropheight,
            position = 1 + sorted.count { it.dropheight > dropheight },
        )
    }
}
