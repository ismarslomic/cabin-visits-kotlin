package no.slomic.smarthytte.reservations

import io.kotest.core.spec.style.ShouldSpec
import io.kotest.matchers.shouldBe
import kotlinx.datetime.LocalDate
import no.slomic.smarthytte.auth.testGuest

private val today = LocalDate(2026, 4, 11)

class ReservationListResponseTest :
    ShouldSpec({
        fun responses(vararg reservations: Reservation): List<ReservationResponse> {
            val all = reservations.toList()
            val context = ReservationResponseContext(
                guestsById = mapOf("a" to testGuest("a")),
                avatarVersionTimes = emptyMap(),
                today = today,
                timeline = ReservationTimeline(all, today),
                guestOrder = compareBy { it },
            )
            return all.map { it.toResponse(context) }
        }

        fun grouped(vararg reservations: Reservation): ReservationListResponse {
            val timeline = ReservationTimeline(reservations.toList(), today)
            return responses(*reservations).groupedLikeLiveStats(timeline.currentReservation?.id)
        }

        context("groupedLikeLiveStats") {
            should("keep the reservation that ends today in current, as the live statistics, not in previous") {
                val result = grouped(createReservation("r1", "2026-04-09T16:00:00Z", "2026-04-11T13:00:00Z"))

                result.currentReservations.map { it.id to it.status } shouldBe listOf("r1" to VisitStatus.COMPLETED)
                result.previousReservations shouldBe emptyList()
                result.nextReservations shouldBe emptyList()
            }

            should("put the arriving reservation in current and the leaving one in previous on a handover day") {
                val result = grouped(
                    createReservation("leaving", "2026-04-08T16:00:00Z", "2026-04-11T13:00:00Z"),
                    createReservation("arriving", "2026-04-11T16:00:00Z", "2026-04-13T13:00:00Z"),
                )

                result.currentReservations.map { it.id } shouldBe listOf("arriving")
                result.previousReservations.map { it.id } shouldBe listOf("leaving")
            }

            should("put ongoing reservations in current, upcoming ones in next and ended ones in previous") {
                val result = grouped(
                    createReservation("done", "2026-04-01T16:00:00Z", "2026-04-03T13:00:00Z"),
                    createReservation("now", "2026-04-10T16:00:00Z", "2026-04-14T13:00:00Z"),
                    createReservation("later", "2026-04-20T16:00:00Z", "2026-04-22T13:00:00Z"),
                )

                result.previousReservations.map { it.id } shouldBe listOf("done")
                result.currentReservations.map { it.id } shouldBe listOf("now")
                result.nextReservations.map { it.id } shouldBe listOf("later")
            }

            should("put an ongoing reservation that is not chosen as current in previous (overlapping old data)") {
                val result = grouped(
                    createReservation("old", "2026-04-08T16:00:00Z", "2026-04-13T13:00:00Z"),
                    createReservation("new", "2026-04-10T16:00:00Z", "2026-04-14T13:00:00Z"),
                )

                result.currentReservations.map { it.id } shouldBe listOf("new")
                result.previousReservations.map { (it.id to it.status) } shouldBe listOf("old" to VisitStatus.ONGOING)
            }

            should("have no current reservation when the current one is not in the list") {
                val all = listOf(
                    createReservation("hidden", "2026-04-10T16:00:00Z", "2026-04-14T13:00:00Z"),
                    createReservation("later", "2026-04-20T16:00:00Z", "2026-04-22T13:00:00Z"),
                )
                val timeline = ReservationTimeline(all, today)

                val result = responses(all.last()).groupedLikeLiveStats(timeline.currentReservation?.id)

                result.currentReservations shouldBe emptyList()
                result.nextReservations.map { it.id } shouldBe listOf("later")
            }
        }

        context("toResponse") {
            should("use the dates of the reservation for a guest without own dates") {
                val guest = responses(createReservation("r", "2026-04-10T16:00:00Z", "2026-04-12T13:00:00Z"))
                    .single().guests.single()

                guest.stayStartDate shouldBe LocalDate(2026, 4, 10)
                guest.stayEndDate shouldBe LocalDate(2026, 4, 12)
            }
        }
    })
