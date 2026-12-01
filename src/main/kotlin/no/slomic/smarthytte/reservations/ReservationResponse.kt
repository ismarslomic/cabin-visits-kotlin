package no.slomic.smarthytte.reservations

import io.ktor.openapi.JsonSchema
import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable
import no.slomic.smarthytte.checkinouts.CheckInOutSource
import no.slomic.smarthytte.guests.Guest
import no.slomic.smarthytte.guests.guestAvatarUrl
import kotlin.time.Instant

/**
 * A reservation as the API returns it, the same for every role. [startTime] and [endTime] are instants: statistics and
 * guest stay dates use their UTC date, so an Oslo time between 00:00 and 02:00 belongs to the previous UTC day.
 */
@JsonSchema.Description(
    "A reservation: its times and dates, the guests with the dates of their own stay, the status, the position " +
        "among all reservations, the check-in/out and the audit fields. The same for every role.",
)
@Serializable
data class ReservationResponse(
    @JsonSchema.Description(
        "Unique identifier of the reservation. It is also the id of the Google Calendar event, so an old " +
            "reservation can have an id that starts with an underscore.",
    )
    @JsonSchema.Example("\"a3f9c2e17b4d4e5f8a1b2c3d4e5f6a7b\"")
    val id: String,
    @JsonSchema.Description("When the stay starts (UTC instant). Its UTC date is the first day of the stay.")
    @JsonSchema.Example("\"2026-07-10T16:00:00Z\"")
    val startTime: Instant,
    @JsonSchema.Description("When the stay ends (UTC instant). Its UTC date is the last day of the stay.")
    @JsonSchema.Example("\"2026-07-12T13:00:00Z\"")
    val endTime: Instant,
    @JsonSchema.Description("First day of the reservation (check-in date, inclusive): the UTC date of startTime.")
    @JsonSchema.Example("\"2026-07-10\"")
    val startDate: LocalDate,
    @JsonSchema.Description(
        "Last day of the reservation (check-out date): the UTC date of endTime. Same semantics as endDate in the " +
            "live statistics.",
    )
    @JsonSchema.Example("\"2026-07-12\"")
    val endDate: LocalDate,
    @JsonSchema.Description(
        "The guests of the reservation, ordered by current year days rank, then all-time days rank (guests without " +
            "a rank last), then last name and first name: the order of the live statistics. Never empty for a " +
            "stored reservation.",
    )
    val guests: List<ReservationGuestResponse>,
    @JsonSchema.Description(
        "Number of nights remaining until check-out, counted from today (UTC date). 0 on the check-out day and for " +
            "a reservation that has ended. For a reservation that has not started it is the nights from today to " +
            "check-out, not the length of the stay.",
    )
    @JsonSchema.Example("1")
    val remainingNights: Int,
    @JsonSchema.Description(
        "Number of days from today (UTC date) until the reservation starts. 0 on the start day and for a " +
            "reservation that has started.",
    )
    @JsonSchema.Example("12")
    val daysUntil: Int,
    @JsonSchema.Description(
        "Order number of the reservation when all reservations are sorted ascending on start date, starting at 1. " +
            "Counts every reservation, also the ones the caller does not see.",
    )
    @JsonSchema.Example("139")
    val reservationOrder: Int,
    @JsonSchema.Description(
        "Order number of the reservation among the reservations that have started in the same year as its start " +
            "date, sorted ascending on start date, starting at 1. For a reservation that has not started it is the " +
            "number of reservations that have started in that year plus 1. Counts every reservation, also the " +
            "ones the caller does not see.",
    )
    @JsonSchema.Example("12")
    val reservationOrderInYear: Int,
    @JsonSchema.Description(
        "UPCOMING before the start date, ONGOING while the end date is after today, COMPLETED from the end date " +
            "itself on (UTC dates). Differs from the live stats, which keep the check-out day as occupied: on the " +
            "check-out day the status is COMPLETED, but the reservation is the current one in the live stats and " +
            "in currentReservations of the reservation list.",
    )
    @JsonSchema.Example("\"UPCOMING\"")
    val status: VisitStatus,
    @JsonSchema.Description("The check-in, or null if the reservation has no check-in yet.")
    val checkIn: ReservationCheckInResponse?,
    @JsonSchema.Description("The check-out, or null if the reservation has no check-out yet.")
    val checkOut: ReservationCheckOutResponse?,
    @JsonSchema.Description(
        "The version of the reservation. It changes only when a user edits the times or the guests, not when " +
            "check-in/out or trips are derived.",
    )
    @JsonSchema.Example("3")
    val version: Short,
    @JsonSchema.Description("When the reservation was created (UTC).")
    @JsonSchema.Example("\"2026-06-01T09:15:00Z\"")
    val createdTime: Instant,
    @JsonSchema.Description("Who created the reservation: a guest id, or the literal system, which is not a guest.")
    @JsonSchema.Example("\"ola.nordmann\"")
    val createdBy: String,
    @JsonSchema.Description("When a user last edited the reservation (UTC), or null if never edited.")
    @JsonSchema.Example("\"2026-06-20T18:30:00Z\"")
    val updatedTime: Instant?,
    @JsonSchema.Description(
        "Who last edited the reservation: a guest id, or the literal system, which is not a guest. Null if never " +
            "edited.",
    )
    @JsonSchema.Example("\"kari.nordmann\"")
    val updatedBy: String?,
)

/**
 * The reservations of a list in the same three groups as the live statistics, each sorted by start time, then id.
 * [currentReservations] follows the live statistics, not [ReservationResponse.status]: it is the reservation that has
 * started and not passed its check-out date, so on the check-out day it is current here although its status is
 * COMPLETED. [previousReservations] and [nextReservations] follow the status. [currentReservations] is a list and not a
 * nullable single value: the generator emits a second schema (`ReservationResponse2`) for a class that is used both
 * nullable and non-null.
 */
@JsonSchema.Description(
    "The reservations of the window in the same groups as GET /api/stats: currentReservations is the reservation " +
        "that has started and whose check-out date has not passed, so it is still current on the check-out day " +
        "(same rule as currentReservation in the live statistics, and the status of that reservation is then " +
        "COMPLETED), unless another reservation starts that day: the arriving one is current then and the leaving " +
        "one is in previousReservations. nextReservations are the UPCOMING ones and previousReservations the " +
        "other started ones (COMPLETED, and an ONGOING one that is not chosen as current, which is only " +
        "possible with overlapping old data). Only reservations in the window and visible to the caller are " +
        "listed, so a group can be empty " +
        "also when the cabin is occupied.",
)
@Serializable
data class ReservationListResponse(
    @JsonSchema.Description(
        "The reservations that have started and are not the current reservation, oldest first: COMPLETED, and an " +
            "ONGOING one that is not chosen as current (only possible with overlapping old data). A reservation " +
            "whose check-out date is today is in currentReservations instead, unless another reservation starts " +
            "today: then the arriving one is current and the leaving one is here.",
    )
    val previousReservations: List<ReservationResponse>,
    @JsonSchema.Description(
        "The current reservation, chosen like currentReservation in GET /api/stats: started and check-out date " +
            "today or later; if two qualify, the one that started last. Not chosen by status: on the check-out " +
            "day the status is COMPLETED. Empty, or one reservation. A list so that the schema of the reservation is " +
            "shared with the other reservation endpoints.",
    )
    val currentReservations: List<ReservationResponse>,
    @JsonSchema.Description(
        "The reservations with status UPCOMING (not started), the first to start first. GET /api/stats only gives " +
            "the first of them.",
    )
    val nextReservations: List<ReservationResponse>,
)

/** A guest of a reservation. Names and avatar are read from the guest and cannot be changed through the reservation. */
@Serializable
data class ReservationGuestResponse(
    @JsonSchema.Description("Internal unique identifier of the guest.")
    @JsonSchema.Example("\"ola.nordmann\"")
    val guestId: String,
    @JsonSchema.Description("The first name of the guest.")
    @JsonSchema.Example("\"Ola\"")
    val firstName: String,
    @JsonSchema.Description("The last name of the guest.")
    @JsonSchema.Example("\"Nordmann\"")
    val lastName: String,
    @JsonSchema.Description(
        "Relative URL of the avatar image, or null if the guest has no avatar. The v parameter changes when the " +
            "image does, so the URL can be cached safely.",
    )
    @JsonSchema.Example("\"/api/guests/ola.nordmann/avatar?v=1767225600000\"")
    val avatarUrl: String?,
    @JsonSchema.Description(
        "First day of the guest's own stay (inclusive, UTC date): the guest's own arrival date, or startDate of the " +
            "reservation when the guest follows the start of the reservation.",
    )
    @JsonSchema.Example("\"2026-07-11\"")
    val stayStartDate: LocalDate,
    @JsonSchema.Description(
        "Last day of the guest's own stay (UTC date): the guest's own departure date, or endDate of the reservation " +
            "when the guest follows the end of the reservation.",
    )
    @JsonSchema.Example("\"2026-07-12\"")
    val stayEndDate: LocalDate,
)

@Serializable
data class ReservationCheckInResponse(
    @JsonSchema.Description("When the guests checked in (UTC).")
    @JsonSchema.Example("\"2026-07-10T17:42:00Z\"")
    val time: Instant,
    @JsonSchema.Description("What registered the check-in: CHECK_IN_SENSOR, VEHICLE_TRIP or CALENDAR_EVENT.")
    @JsonSchema.Example("\"CHECK_IN_SENSOR\"")
    val sourceName: CheckInOutSource,
)

@Serializable
data class ReservationCheckOutResponse(
    @JsonSchema.Description("When the guests checked out (UTC).")
    @JsonSchema.Example("\"2026-07-12T12:10:00Z\"")
    val time: Instant,
    @JsonSchema.Description("What registered the check-out: CHECK_IN_SENSOR, VEHICLE_TRIP or CALENDAR_EVENT.")
    @JsonSchema.Example("\"VEHICLE_TRIP\"")
    val sourceName: CheckInOutSource,
)

/**
 * What a [Reservation] needs to become a response. It is loaded once per request: the guests, the avatars, the position
 * among all reservations and the order of the guests all depend on more than the reservation itself.
 */
class ReservationResponseContext(
    val guestsById: Map<String, Guest>,
    val avatarVersionTimes: Map<String, Instant>,
    val today: LocalDate,
    val timeline: ReservationTimeline,
    val guestOrder: Comparator<String>,
)

/** Maps a [Reservation] to its response. A guest id that is not in the context cannot happen and is left out. */
fun Reservation.toResponse(context: ReservationResponseContext): ReservationResponse = ReservationResponse(
    id = id,
    startTime = startTime,
    endTime = endTime,
    startDate = startDate,
    endDate = endDate,
    guests = stays
        .filter { it.guestId in context.guestsById }
        .sortedWith(compareBy(context.guestOrder) { it.guestId })
        .map { it.toResponse(context) },
    remainingNights = remainingNights(context.today),
    daysUntil = daysUntil(context.today),
    reservationOrder = context.timeline.order(this),
    reservationOrderInYear = context.timeline.orderInYear(this),
    status = visitStatus(context.today),
    checkIn = checkIn?.let { ReservationCheckInResponse(it.time, it.sourceName) },
    checkOut = checkOut?.let { ReservationCheckOutResponse(it.time, it.sourceName) },
    version = version,
    createdTime = createdTime,
    createdBy = createdBy,
    updatedTime = updatedTime,
    updatedBy = updatedBy,
)

private fun GuestStay.toResponse(context: ReservationResponseContext): ReservationGuestResponse {
    val guest = context.guestsById.getValue(guestId)

    return ReservationGuestResponse(
        guestId = guest.id,
        firstName = guest.firstName,
        lastName = guest.lastName,
        avatarUrl = context.avatarVersionTimes[guest.id]?.let { time -> guestAvatarUrl(guest.id, time) },
        stayStartDate = startDate,
        stayEndDate = endDate,
    )
}

/**
 * Groups the reservations like the live statistics: the one with id [currentId] is current, UPCOMING ones are next and
 * the rest are previous (COMPLETED, or ONGOING when overlapping old data has two ongoing). [currentId] is the current
 * reservation among all reservations, so it may not be in the list (a window or a guest user's visibility), and then
 * there is no current reservation.
 */
fun List<ReservationResponse>.groupedLikeLiveStats(currentId: String?): ReservationListResponse {
    val (current, others) = partition { it.id == currentId }

    return ReservationListResponse(
        previousReservations = others.filter { it.status != VisitStatus.UPCOMING },
        currentReservations = current,
        nextReservations = others.filter { it.status == VisitStatus.UPCOMING },
    )
}
