package no.slomic.smarthytte.reservations

import kotlinx.datetime.LocalDate
import no.slomic.smarthytte.common.daysUntilSafe

/** Reservations sort ascending on start date, then id: the same order everywhere a reservation is numbered. */
val BY_START_DATE_THEN_ID: Comparator<Reservation> = compareBy<Reservation> { it.startDate }.thenBy { it.id }

/**
 * Where each reservation stands among [allReservations] as of [today]. It is the one definition behind
 * `reservationOrder` and `reservationOrderInYear`, shared by the live statistics and the reservation API. Always build
 * it from every reservation, never from a list that is limited to a window or to what a user may see.
 */
class ReservationTimeline(private val allReservations: List<Reservation>, private val today: LocalDate) {
    private val orderById: Map<String, Int> = allReservations
        .sortedWith(BY_START_DATE_THEN_ID)
        .withIndex()
        .associate { (index, r) -> r.id to index + 1 }

    /**
     * The current reservation: started and not past its check-out date, so it is still current on the check-out day.
     * If one reservation ends and another starts today, the arriving one is current. The live statistics and the
     * reservation list both use it, so they agree on the check-out day, unlike [Reservation.visitStatus].
     */
    val currentReservation: Reservation? = allReservations
        .filter {
            val hasStarted = it.startDate <= today
            val isBeforeCheckOutDateEnds = it.endDate >= today
            hasStarted && isBeforeCheckOutDateEnds
        }
        .maxByOrNull { it.startDate }

    /** Order number (from 1) of [reservation] when all reservations are sorted ascending on start date, then id. */
    fun order(reservation: Reservation): Int = orderById.getValue(reservation.id)

    /**
     * Order number (from 1) of [reservation] among the started reservations with the same start year, sorted ascending
     * on start date, then id. For a reservation that has not started, this is the number of started ones in its year
     * plus 1.
     */
    fun orderInYear(reservation: Reservation): Int = allReservations.count {
        val startedInSameYear = it.startDate <= today && it.startDate.year == reservation.startDate.year
        startedInSameYear && BY_START_DATE_THEN_ID.compare(it, reservation) < 0
    } + 1
}

/** Nights from [today] until check-out, 0 on the check-out day and after it. */
fun Reservation.remainingNights(today: LocalDate): Int = today.daysUntilSafe(endDate)

/** Days from [today] until the reservation starts, 0 on the start day and after it. */
fun Reservation.daysUntil(today: LocalDate): Int = today.daysUntilSafe(startDate)
