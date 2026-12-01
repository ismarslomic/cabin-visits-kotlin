package no.slomic.smarthytte.reservations

import kotlinx.serialization.Serializable

/**
 * Where a reservation or a guest's visit is in time, see [Reservation.visitStatus]. Used by the reservation API and by
 * the guest profile statistics. A reservation is COMPLETED from its end date, but the live statistics (and
 * `currentReservations` of the reservation list) still treat it as current on that day, see
 * `ReservationTimeline.currentReservation`.
 */
@Serializable
enum class VisitStatus { COMPLETED, ONGOING, UPCOMING }
