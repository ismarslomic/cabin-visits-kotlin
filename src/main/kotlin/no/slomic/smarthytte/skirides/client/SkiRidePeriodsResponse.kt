package no.slomic.smarthytte.skirides.client

import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable

/** Every season, week and day that has stats for the user and the friends of the user. */
@Serializable
data class SkiRidePeriodsResponse(val seasons: List<SkiRideSeasonResponse> = emptyList())

/** @property type `Winter` or `Summer` */
@Serializable
data class SkiRideSeasonResponse(
    val id: String,
    val name: String,
    val type: String,
    val weeks: List<SkiRideWeekResponse> = emptyList(),
)

@Serializable
data class SkiRideWeekResponse(val days: List<LocalDate> = emptyList())
