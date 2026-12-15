package no.slomic.smarthytte.skirides

import kotlinx.datetime.LocalDate
import kotlinx.datetime.Month
import kotlin.math.roundToInt

private const val ONE_DECIMAL = 10.0

/** The day with the highest drop height of a guest in a period. */
data class BestDay(val date: LocalDate, val dropHeight: Int)

/**
 * What one guest did in one ISO week or one season, from the stored rows. A ski day is a stored day with a drop height
 * above zero.
 *
 * @property skiDaysPerMonth the ski days per month, only months with at least one ski day, in the order of the dates.
 * The key is the month alone, which is unique in a winter season and in a week.
 */
data class GuestPeriodTotal(
    val guestId: String,
    val dropHeight: Int,
    val skiDays: Int,
    val bestDay: BestDay?,
    val skiDaysPerMonth: Map<Month, Int>,
)

/** The ski days of one month of a period. */
data class MonthSkiDays(val month: Month, val skiDays: Int)

/** The total of one guest from the rows of the guest in one period. */
fun List<SkiRideDayStat>.toPeriodTotal(guestId: String): GuestPeriodTotal {
    val skiDays = filter { it.dropHeight > 0 }.sortedBy { it.date }
    return GuestPeriodTotal(
        guestId = guestId,
        dropHeight = sumOf { it.dropHeight },
        skiDays = skiDays.size,
        // The first of equal values wins, so the earliest day
        bestDay = skiDays.maxByOrNull { it.dropHeight }?.let { BestDay(it.date, it.dropHeight) },
        skiDaysPerMonth = skiDays.groupingBy { it.date.month }.eachCount(),
    )
}

/** The average drop height of a ski day in whole metres, null when there is no ski day. */
fun GuestPeriodTotal.avgDropHeightPerSkiDay(): Int? =
    if (skiDays == 0) null else (dropHeight.toDouble() / skiDays).roundToInt()

/** The ski days divided by the months with a ski day, with one decimal. Null when there is no ski day. */
fun GuestPeriodTotal.avgSkiDaysPerMonth(): Double? = skiDaysPerMonth.takeIf { it.isNotEmpty() }
    ?.let { (skiDays.toDouble() / it.size * ONE_DECIMAL).roundToInt() / ONE_DECIMAL }

/** The month with the most ski days, the earliest of equal months. Null when there is no ski day. */
fun GuestPeriodTotal.monthMostSkiDays(): MonthSkiDays? = skiDaysPerMonth.maxByOrNull { it.value }?.toMonthSkiDays()

/** The month with the fewest ski days among the months with a ski day, the earliest of equal months. */
fun GuestPeriodTotal.monthFewestSkiDays(): MonthSkiDays? = skiDaysPerMonth.minByOrNull { it.value }?.toMonthSkiDays()

private fun Map.Entry<Month, Int>.toMonthSkiDays() = MonthSkiDays(month = key, skiDays = value)
