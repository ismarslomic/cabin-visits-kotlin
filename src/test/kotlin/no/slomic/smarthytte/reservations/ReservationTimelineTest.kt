package no.slomic.smarthytte.reservations

import io.kotest.core.spec.style.ShouldSpec
import io.kotest.matchers.shouldBe
import kotlinx.datetime.LocalDate

class ReservationTimelineTest :
    ShouldSpec({
        val today = LocalDate(2026, 4, 11)

        // Sorted on start date: 2025 (first), then 2026-01 (second), 2026-03 (third), 2026-05 a and b (same start)
        val lastYear = createReservation("lastYear", "2025-12-30T16:00:00Z", "2026-01-01T13:00:00Z")
        val january = createReservation("january", "2026-01-10T16:00:00Z", "2026-01-12T13:00:00Z")
        val march = createReservation("march", "2026-03-10T16:00:00Z", "2026-03-12T13:00:00Z")
        val mayB = createReservation("mayB", "2026-05-01T16:00:00Z", "2026-05-03T13:00:00Z")
        val mayA = createReservation("mayA", "2026-05-01T16:00:00Z", "2026-05-03T13:00:00Z")
        val timeline = ReservationTimeline(listOf(mayB, march, lastYear, mayA, january), today)

        context("order") {
            should("number the reservations on start date, then id, from 1") {
                listOf(lastYear, january, march, mayA, mayB).map { timeline.order(it) } shouldBe listOf(1, 2, 3, 4, 5)
            }
        }

        context("orderInYear") {
            should("number the started reservations of the start year, restarting at 1 in a new year") {
                timeline.orderInYear(lastYear) shouldBe 1
                timeline.orderInYear(january) shouldBe 1
                timeline.orderInYear(march) shouldBe 2
            }

            should("number a reservation that has not started after the started ones of its year") {
                timeline.orderInYear(mayA) shouldBe 3
                timeline.orderInYear(mayB) shouldBe 3
            }
        }

        context("currentReservation") {
            should("be the reservation that ends today, as the live statistics") {
                val endsToday = createReservation("endsToday", "2026-04-09T16:00:00Z", "2026-04-11T13:00:00Z")

                ReservationTimeline(listOf(march, endsToday), today).currentReservation shouldBe endsToday
            }

            should("be the arriving reservation when one ends and another starts today") {
                val leaving = createReservation("leaving", "2026-04-09T16:00:00Z", "2026-04-11T13:00:00Z")
                val arriving = createReservation("arriving", "2026-04-11T16:00:00Z", "2026-04-13T13:00:00Z")

                ReservationTimeline(listOf(leaving, arriving), today).currentReservation shouldBe arriving
            }

            should("be null when no reservation has started and not passed its check-out date") {
                timeline.currentReservation shouldBe null
            }
        }
    })
