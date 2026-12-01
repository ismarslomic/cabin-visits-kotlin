package no.slomic.smarthytte.reservations

import kotlin.time.Instant

/** A reservation with the given guests, who follow the whole stay. */
fun createReservation(id: String, startTime: String, endTime: String, vararg guestIds: String = arrayOf("a")) =
    Reservation(
        id = id,
        startTime = Instant.parse(startTime),
        endTime = Instant.parse(endTime),
        guests = guestIds.map(::ReservationGuest),
    )
