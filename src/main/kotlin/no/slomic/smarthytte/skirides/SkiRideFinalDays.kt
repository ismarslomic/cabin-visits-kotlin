package no.slomic.smarthytte.skirides

import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus
import no.slomic.smarthytte.skirides.client.SkiRidePeriodsResponse

/**
 * A day can still change for a while: rides are synced late. It is final when it is at least this many days old. The
 * API's own `frozen` flag is not used. Days are Oslo dates.
 */
const val FINAL_AFTER_DAYS = 2

/** Whether the day will not change any more: it is at least [FINAL_AFTER_DAYS] days before [today]. */
fun isFinalDay(date: LocalDate, today: LocalDate): Boolean = date <= today.minus(DatePeriod(days = FINAL_AFTER_DAYS))

/**
 * The days of the initial load, oldest first: the days of the winter seasons from [fromSeasonId] on, after
 * [checkpoint] (all of them when it is null) and up to [today].
 */
fun SkiRidePeriodsResponse.initialLoadDays(
    fromSeasonId: Int,
    checkpoint: LocalDate?,
    today: LocalDate,
): List<LocalDate> = seasons
    .filter { it.toSeason().isWinter && it.id.toInt() >= fromSeasonId }
    .flatMap { season -> season.weeks.flatMap { it.days } }
    .filter { (checkpoint == null || it > checkpoint) && it <= today }
    .distinct()
    .sorted()
