package no.slomic.smarthytte.reservations

import kotlinx.datetime.LocalDate
import no.slomic.smarthytte.auth.UserPrincipal
import no.slomic.smarthytte.common.firstDayOfYear
import no.slomic.smarthytte.common.firstDayOfYearAfter
import no.slomic.smarthytte.common.runCatchingLogged
import no.slomic.smarthytte.common.utcDateNow
import no.slomic.smarthytte.guests.AppRole
import no.slomic.smarthytte.guests.Guest
import no.slomic.smarthytte.guests.GuestAvatarService
import no.slomic.smarthytte.guests.GuestQueryService
import kotlin.time.Clock

/** Pending calendar operations at which writes are refused. */
internal const val MAX_PENDING_CALENDAR_OPERATIONS = 200L

/** The result of reading one reservation. */
sealed interface ReservationReadResult {
    data class Found(val reservation: ReservationResponse) : ReservationReadResult

    /** The reservation does not exist, or the caller is a guest user who is not a guest of it (decision 68). */
    data object NotFound : ReservationReadResult
}

/** The result of listing reservations. */
sealed interface ReservationListResult {
    data class Listed(val reservations: ReservationListResponse) : ReservationListResult

    data class InvalidRange(val message: String) : ReservationListResult
}

/** The result of reading the vehicle trips of a year. */
sealed interface ReservationVehicleTripsResult {
    data class Listed(val trips: ReservationVehicleTripsResponse) : ReservationVehicleTripsResult

    /** The year is so large or small that the year bounds are not valid dates. */
    data object InvalidYear : ReservationVehicleTripsResult
}

/**
 * Reads and writes reservations. The writes validate the request, let the repository check the version, the overlap and
 * the guests inside its transaction, and map the outcome to a [ReservationWriteResult].
 *
 * @param pendingCalendarOperations how many calendar operations wait in the outbox; at [maxPendingCalendarOperations]
 * or more, writes are refused (503) so the queue and the Google quota cannot run away.
 * @param guestOrder gives the order of the guests of a reservation (as of a date, with all reservations and the
 * guests by id): the live statistics order. It is a function parameter, filled in by `Application.kt`, so that the
 * reservations package does not depend on the statistics package. The default orders by guest id.
 * @param onTimesChanged runs after the commit of a create or a change of the times, with the reservation id: it
 * derives check-in/out and trip links for that reservation. A failure is logged and never fails the write.
 */
class ReservationService(
    private val reservationRepository: ReservationRepository,
    private val guestQueryService: GuestQueryService,
    private val guestAvatarService: GuestAvatarService,
    private val clock: Clock = Clock.System,
    private val pendingCalendarOperations: suspend () -> Long = { 0L },
    private val maxPendingCalendarOperations: Long = MAX_PENDING_CALENDAR_OPERATIONS,
    private val guestOrder: (LocalDate, List<Reservation>, Map<String, Guest>) -> Comparator<String> =
        { _, _, _ -> naturalOrder() },
    private val onTimesChanged: suspend (String) -> Unit = {},
) {
    /**
     * The reservations that overlap the UTC dates [from] (inclusive) and [toExclusive] (exclusive). A [caller] with the
     * `GUEST_USER` role only gets the reservations that link their guest; everyone else, and the service user
     * (a null [caller]), gets all of them. The answer groups them like the live statistics (current, next, previous),
     * see [ReservationListResponse]; the current reservation is found among all reservations, so it is missing from
     * the answer when it is outside the window or hidden from the caller.
     */
    suspend fun list(caller: UserPrincipal?, from: LocalDate?, toExclusive: LocalDate?): ReservationListResult {
        if (from != null && toExclusive != null && toExclusive <= from) {
            return ReservationListResult.InvalidRange("to must be after from")
        }

        val reservations = reservationRepository.reservations(caller.visibleGuestId(), from, toExclusive)
        val context = responseContext(reservations)
        val responses = reservations.map { it.toResponse(context) }

        return ReservationListResult.Listed(
            responses.groupedLikeLiveStats(currentId = context.timeline.currentReservation?.id),
        )
    }

    /**
     * The trips of the reservations that start in the UTC [year], for every caller: the route lets only roles that see
     * all reservations in. The repository window is an overlap, so [toVehicleTripsResponse] drops the reservations that
     * start before the year. The order numbers come from a timeline over every reservation, as in [list].
     */
    @Suppress("ForbiddenComment")
    suspend fun vehicleTripsByYear(year: Int): ReservationVehicleTripsResult {
        val bounds = runCatching { firstDayOfYear(year) to firstDayOfYearAfter(year) }.getOrNull()

        return bounds?.let { (from, toExclusive) ->
            val reservations = reservationRepository.reservations(
                guestId = null,
                from = from,
                toExclusive = toExclusive,
            )
            val today = currentDate

            // TODO: reservations are read twice (the year window, then all of them in allWith) only to number the
            //  visits with reservationOrderInYear. Read the order numbers once, e.g. from a lightweight query.
            ReservationVehicleTripsResult.Listed(
                toVehicleTripsResponse(
                    year = year,
                    reservations = reservations,
                    today = today,
                    timeline = ReservationTimeline(reservationRepository.allWith(reservations), today),
                ),
            )
        } ?: ReservationVehicleTripsResult.InvalidYear
    }

    suspend fun byId(caller: UserPrincipal?, id: String): ReservationReadResult {
        val reservation = reservationRepository.reservationById(id)
            ?.takeIf { r -> caller.visibleGuestId()?.let { it in r.guestIds } ?: true }
            ?: return ReservationReadResult.NotFound

        return ReservationReadResult.Found(toResponses(listOf(reservation)).single())
    }

    suspend fun create(actor: UserPrincipal, request: ReservationCreate): ReservationWriteResult =
        invalidReservation(request.startTime, request.endTime, request.guests, currentDate, checkTimes = true)
            ?: queueFull()
            ?: guardedWrite {
                when (
                    val outcome = reservationRepository.createReservation(
                        request.startTime,
                        request.endTime,
                        request.guests.toGuests(request.startTime, request.endTime),
                        actor.id,
                    )
                ) {
                    is ReservationCreateOutcome.Created -> {
                        derive(outcome.reservation.id)
                        ReservationWriteResult.Created(toResponses(listOf(outcome.reservation)).single())
                    }

                    ReservationCreateOutcome.Overlap -> ReservationWriteResult.Conflict

                    is ReservationCreateOutcome.UnknownGuests -> unknownGuests(outcome.guestIds)
                }
            }

    /** Order: exists (404), version (412), validation (400), then the transaction checks overlap (409) and guests. */
    suspend fun update(actor: UserPrincipal, id: String, request: ReservationUpdate): ReservationWriteResult {
        val stored = reservationRepository.reservationById(id)

        return when {
            stored == null -> ReservationWriteResult.NotFound

            stored.version != request.version -> ReservationWriteResult.VersionMismatch

            else -> invalidReservation(
                request.startTime,
                request.endTime,
                request.guests,
                currentDate,
                // The range rules apply when the times change, so an old reservation can still get other guests
                checkTimes = !stored.hasTimes(request.startTime, request.endTime),
            ) ?: queueFull() ?: guardedWrite { persistUpdate(actor, id, request) }
        }
    }

    suspend fun delete(actor: UserPrincipal, id: String, version: Short): ReservationWriteResult =
        queueFull() ?: guardedWrite {
            when (reservationRepository.deleteReservation(id, version, actor.id)) {
                ReservationDeleteOutcome.Deleted -> ReservationWriteResult.Deleted
                ReservationDeleteOutcome.NotFound -> ReservationWriteResult.NotFound
                ReservationDeleteOutcome.VersionMismatch -> ReservationWriteResult.VersionMismatch
            }
        }

    private suspend fun persistUpdate(
        actor: UserPrincipal,
        id: String,
        request: ReservationUpdate,
    ): ReservationWriteResult = when (
        val outcome = reservationRepository.updateReservation(
            id,
            request.version,
            request.startTime,
            request.endTime,
            request.guests.toGuests(request.startTime, request.endTime),
            actor.id,
        )
    ) {
        is ReservationUpdateOutcome.Updated -> {
            if (outcome.timesChanged) derive(id)
            ReservationWriteResult.Updated(toResponses(listOf(outcome.reservation)).single())
        }

        is ReservationUpdateOutcome.Unchanged -> ReservationWriteResult.Updated(
            toResponses(listOf(outcome.reservation)).single(),
        )

        ReservationUpdateOutcome.NotFound -> ReservationWriteResult.NotFound

        ReservationUpdateOutcome.VersionMismatch -> ReservationWriteResult.VersionMismatch

        ReservationUpdateOutcome.Overlap -> ReservationWriteResult.Conflict

        is ReservationUpdateOutcome.UnknownGuests -> unknownGuests(outcome.guestIds)
    }

    private suspend fun queueFull(): ReservationWriteResult.Unavailable? =
        if (pendingCalendarOperations() >= maxPendingCalendarOperations) {
            ReservationWriteResult.Unavailable("Too many calendar updates are waiting, try again later")
        } else {
            null
        }

    private suspend fun derive(id: String) {
        runCatchingLogged("Deriving check-in/out for reservation $id") { onTimesChanged(id) }
    }

    private val currentDate: LocalDate
        get() = utcDateNow(clock)

    private suspend fun toResponses(reservations: List<Reservation>): List<ReservationResponse> {
        val context = responseContext(reservations)

        return reservations.map { it.toResponse(context) }
    }

    // One guest, one avatar and one all-reservations query per request, not per reservation. The position among the
    // reservations and the order of the guests count every reservation, also those the caller does not see, so the
    // numbers are the same as in the live statistics.
    // [reservations] are read before the all-reservations query. The version we answer with replaces the stored one, so
    // the position agrees with the dates in the response, and a reservation deleted in between is still numbered (a
    // 500 for a missing key would be wrong, the delete happened after our read).
    @Suppress("ForbiddenComment")
    private suspend fun responseContext(reservations: List<Reservation>): ReservationResponseContext {
        val guestsById = guestQueryService.allGuests().associateBy { it.id }
        // TODO: reservations are read twice (the window in the caller, then all of them in allWith) only to number
        //  them with reservationOrder and reservationOrderInYear. Read the order numbers once, e.g. from a lightweight
        //  query.
        val allReservations = reservationRepository.allWith(reservations)
        val today = currentDate

        return ReservationResponseContext(
            guestsById = guestsById,
            avatarVersionTimes = guestAvatarService.allAvatarVersionTimes(),
            today = today,
            timeline = ReservationTimeline(allReservations, today),
            guestOrder = guestOrder(today, allReservations, guestsById),
        )
    }
}

// Every stored reservation, with [reservations] (read earlier) in place of their stored copy.
private suspend fun ReservationRepository.allWith(reservations: List<Reservation>): List<Reservation> {
    val stored = reservations(guestId = null, from = null, toExclusive = null)
    val answeredIds = reservations.mapTo(mutableSetOf()) { it.id }

    return stored.filter { it.id !in answeredIds } + reservations
}

/** The guest id a read is limited to: only a guest user is limited, to the reservations of their own guest. */
private fun UserPrincipal?.visibleGuestId(): String? = this?.takeIf { it.role == AppRole.GUEST_USER }?.id
