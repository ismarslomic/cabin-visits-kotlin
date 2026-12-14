package no.slomic.smarthytte.skirides.client

import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable
import kotlin.time.Instant

/**
 * The leaderboard of one day: the profiles of the user, the friends and the family that skied. Names are not read on
 * purpose, so a friend's name never reaches memory, the log or the database.
 */
@Serializable
data class SkiRideDayResponse(
    val periodData: SkiRidePeriodDataResponse,
    val entries: List<SkiRideEntryResponse> = emptyList(),
    val updatedAtUtc: Instant,
)

/** @property seasonId the app's own season number, odd is winter and even is summer */
@Serializable
data class SkiRidePeriodDataResponse(val startDate: LocalDate, val seasonId: String)

/** @property value the vertical drop in metres, null when the entry has no value */
@Serializable
data class SkiRideEntryResponse(val profileId: Long, val value: Int? = null)
