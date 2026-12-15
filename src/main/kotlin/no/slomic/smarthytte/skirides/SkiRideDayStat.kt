package no.slomic.smarthytte.skirides

import kotlinx.datetime.LocalDate
import kotlin.time.Instant

/**
 * The drop height of one family member on one resort day.
 *
 * @property date the resort date as the API returns it, no time zone conversion
 * @property dropHeight vertical drop in metres
 * @property seasonId the app's own season number, odd is winter
 * @property sourceUpdatedTime when the API last updated the day (UTC)
 */
data class SkiRideDayStat(
    val guestId: String,
    val date: LocalDate,
    val dropHeight: Int,
    val seasonId: Int,
    val sourceUpdatedTime: Instant,
)
