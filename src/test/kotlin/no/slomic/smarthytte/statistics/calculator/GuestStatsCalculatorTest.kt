package no.slomic.smarthytte.statistics.calculator

import io.kotest.core.spec.style.ShouldSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.Month
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.atTime
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import no.slomic.smarthytte.guests.Gender
import no.slomic.smarthytte.guests.Guest
import no.slomic.smarthytte.reservations.Reservation
import no.slomic.smarthytte.reservations.ReservationGuest
import no.slomic.smarthytte.statistics.model.GuestPeriodStats

class GuestStatsCalculatorTest :
    ShouldSpec({
        val guest1 = Guest("g1", "John", "Doe", 1990, "john@example.com", Gender.MALE)
        val guest2 = Guest("g2", "Jane", "Smith", 1995, "jane@example.com", Gender.FEMALE)
        val guestsById = mapOf("g1" to guest1, "g2" to guest2)

        fun createReservation(id: String, start: LocalDate, end: LocalDate, guestIds: List<String>): Reservation =
            Reservation(
                id = id,
                startTime = start.atTime(0, 0).toInstant(TimeZone.UTC),
                endTime = end.atTime(0, 0).toInstant(TimeZone.UTC),
                guests = guestIds.map(::ReservationGuest),
            )

        context("aggregateGuestVisitStats") {
            should("aggregate visits and stay days for guests") {
                val periodStart = LocalDate(2024, Month.JANUARY, 1)
                val periodEnd = LocalDate(2024, Month.JANUARY, 31)
                val reservations = listOf(
                    createReservation("1", LocalDate(2024, 1, 1), LocalDate(2024, 1, 6), listOf("g1", "g2")),
                    createReservation("2", LocalDate(2024, 1, 10), LocalDate(2024, 1, 15), listOf("g1")),
                )

                val result = aggregateGuestVisitStats(
                    periodStart = periodStart,
                    periodEndExclusive = periodEnd,
                    reservations = reservations,
                    guestsById = guestsById,
                    ageYear = 2024,
                )

                result shouldHaveSize 2
                val g1Stats = result.find { it.guestId == "g1" }!!
                g1Stats.totalVisits shouldBe 2
                g1Stats.totalDays shouldBe 12 // reservation 1: days 1-6 (6), reservation 2: days 10-15 (6)
                g1Stats.age shouldBe 34

                val g2Stats = result.find { it.guestId == "g2" }!!
                g2Stats.totalVisits shouldBe 1
                g2Stats.totalDays shouldBe 6 // reservation 1: days 1-6 (6)
                g2Stats.age shouldBe 29
            }

            should("count visits by arrival date and days within the period for cross-period stays") {
                val reservations = listOf(
                    // Started in June, continues into July: July days but no July visit
                    createReservation("1", LocalDate(2025, 6, 27), LocalDate(2025, 7, 14), listOf("g1", "g2")),
                    // Started in July
                    createReservation("2", LocalDate(2025, 7, 20), LocalDate(2025, 7, 23), listOf("g1")),
                    // Started and ended in June: not present in July
                    createReservation("3", LocalDate(2025, 6, 1), LocalDate(2025, 6, 3), listOf("g2")),
                )

                val result = aggregateGuestVisitStats(
                    periodStart = LocalDate(2025, 7, 1),
                    periodEndExclusive = LocalDate(2025, 8, 1),
                    reservations = reservations,
                    guestsById = guestsById,
                    ageYear = 2025,
                )

                result shouldHaveSize 2
                val g1 = result.single { it.guestId == "g1" }
                g1.totalVisits shouldBe 1
                g1.totalDays shouldBe 18 // 1-14 July (14) + 20-23 July (4)
                val g2 = result.single { it.guestId == "g2" }
                g2.totalVisits shouldBe 0
                g2.totalDays shouldBe 14
            }

            should("return empty list when no reservations are provided") {
                val result = aggregateGuestVisitStats(
                    periodStart = LocalDate(2024, 1, 1),
                    periodEndExclusive = LocalDate(2024, 1, 31),
                    reservations = emptyList(),
                    guestsById = guestsById,
                    ageYear = 2024,
                )
                result shouldBe emptyList()
            }

            should("ignore guests not found in guestsById") {
                val reservations = listOf(
                    createReservation("1", LocalDate(2024, 1, 1), LocalDate(2024, 1, 2), listOf("unknown")),
                )
                val result = aggregateGuestVisitStats(
                    periodStart = LocalDate(2024, 1, 1),
                    periodEndExclusive = LocalDate(2024, 1, 31),
                    reservations = reservations,
                    guestsById = guestsById,
                    ageYear = 2024,
                )
                result shouldBe emptyList()
            }
        }

        context("guestDaysRankComparator") {
            should("order the guests of a reservation like calculateGuestStats, with ties and missing ranks") {
                val today = LocalDate(2026, 6, 15)
                val people = listOf(
                    Guest("x", "Xavier", "Berg", 1990, null, Gender.MALE),
                    Guest("y", "Yngve", "Berg", 1990, null, Gender.MALE),
                    Guest("z", "Zed", "Aas", 1990, null, Gender.MALE),
                    Guest("n", "Nina", "Zulu", 1990, null, Gender.FEMALE),
                ).associateBy { it.id }
                val all = listOf(
                    createReservation("r1", LocalDate(2026, 6, 1), LocalDate(2026, 6, 3), listOf("x", "y", "z")),
                    createReservation("r2", LocalDate(2026, 6, 10), LocalDate(2026, 6, 12), listOf("z")),
                    createReservation("r3", LocalDate(2026, 7, 1), LocalDate(2026, 7, 3), listOf("n", "y", "x", "z")),
                )

                val fromStats = calculateGuestStats(all.last(), today, all, people).map { it.guestId }
                val fromComparator = people.keys.shuffled().sortedWith(guestDaysRankComparator(today, all, people))

                // z has the most days, x and y tie on days and are told apart by first name, n has no rank
                fromStats shouldBe listOf("z", "x", "y", "n")
                fromComparator shouldBe fromStats
            }
        }

        context("calculateMonthlyGuestStats") {
            should("calculate and sort monthly guest stats") {
                val dates = MonthDates(2024, Month.JANUARY)
                val reservations = listOf(
                    createReservation("1", LocalDate(2024, 1, 1), LocalDate(2024, 1, 6), listOf("g1")),
                    createReservation("2", LocalDate(2024, 1, 10), LocalDate(2024, 1, 20), listOf("g2")),
                )
                val result = calculateMonthlyGuestStats(
                    year = 2024,
                    guestsById = guestsById,
                    dates = dates,
                    allReservations = reservations,
                )

                result shouldHaveSize 2
                result[0].guestId shouldBe "g2"
                result[1].guestId shouldBe "g1"
            }
        }

        context("calculateGuestStats") {
            val guest3 = Guest("g3", "Ola", "Nordmann", 2000, null, Gender.MALE)
            val allGuestsById = guestsById + ("g3" to guest3)
            val today = LocalDate(2026, 9, 29)

            val pastLastYear = createReservation("1", LocalDate(2025, 6, 1), LocalDate(2025, 6, 5), listOf("g1", "g2"))
            val pastThisYear = createReservation("2", LocalDate(2026, 3, 10), LocalDate(2026, 3, 12), listOf("g1"))
            val current = createReservation("3", LocalDate(2026, 9, 27), LocalDate(2026, 10, 2), listOf("g2", "g1"))
            val next = createReservation("4", LocalDate(2026, 10, 10), LocalDate(2026, 10, 12), listOf("g3", "g2"))
            val allReservations = listOf(pastLastYear, pastThisYear, current, next)

            should("count started reservations and days up to today for guests in current reservation") {
                val result = calculateGuestStats(current, today, allReservations, allGuestsById)

                result.map { it.guestId } shouldBe listOf("g1", "g2")

                val g1 = result[0]
                g1.firstName shouldBe "John"
                g1.lastName shouldBe "Doe"
                g1.age shouldBe 36
                g1.isFirstVisit shouldBe false
                g1.firstVisitDate shouldBe LocalDate(2025, 6, 1)
                g1.lastVisitDate shouldBe LocalDate(2026, 3, 12)
                g1.yearsVisited shouldBe listOf(2026, 2025)
                g1.currentYear shouldBe periodStats(visits = 2, days = 6, nights = 7, visitsRank = 1, daysRank = 1)
                g1.allTime shouldBe periodStats(visits = 3, days = 11, nights = 11, visitsRank = 1, daysRank = 1)

                val g2 = result[1]
                g2.isFirstVisit shouldBe false
                g2.lastVisitDate shouldBe LocalDate(2025, 6, 5)
                g2.currentYear shouldBe periodStats(visits = 1, days = 3, nights = 5, visitsRank = 2, daysRank = 2)
                g2.allTime shouldBe periodStats(visits = 2, days = 8, nights = 9, visitsRank = 2, daysRank = 2)
            }

            should("set avatar url only for guests with an avatar") {
                val avatarUrls = mapOf("g1" to "/api/guests/g1/avatar?v=1")

                val result = calculateGuestStats(current, today, allReservations, allGuestsById, avatarUrls)

                result.single { it.guestId == "g1" }.avatarUrl shouldBe "/api/guests/g1/avatar?v=1"
                result.single { it.guestId == "g2" }.avatarUrl shouldBe null
            }

            should("use last completed visit and exclude future visits for guests in next reservation") {
                val result = calculateGuestStats(next, today, allReservations, allGuestsById)

                result.map { it.guestId } shouldBe listOf("g2", "g3")

                val g2 = result[0]
                g2.isFirstVisit shouldBe false
                g2.lastVisitDate shouldBe LocalDate(2025, 6, 5) // current reservation has not ended yet

                val g3 = result[1]
                g3.isFirstVisit shouldBe true
                g3.firstVisitDate shouldBe null
                g3.lastVisitDate shouldBe null
                g3.yearsVisited shouldBe emptyList()
                g3.currentYear shouldBe
                    periodStats(visits = 0, days = 0, nights = 0, visitsRank = null, daysRank = null)
                g3.allTime shouldBe periodStats(visits = 0, days = 0, nights = 0, visitsRank = null, daysRank = null)
            }

            should("use current reservation as first visit for first-time guests in current reservation") {
                val firstTimer = createReservation("1", LocalDate(2026, 9, 28), LocalDate(2026, 9, 30), listOf("g3"))

                val g3 = calculateGuestStats(firstTimer, today, listOf(firstTimer), allGuestsById).single()

                g3.isFirstVisit shouldBe true
                g3.firstVisitDate shouldBe LocalDate(2026, 9, 28)
                g3.lastVisitDate shouldBe null
                g3.yearsVisited shouldBe listOf(2026)
            }

            should("give tied guests the same rank and skip the next rank") {
                val shared = createReservation("1", LocalDate(2026, 1, 1), LocalDate(2026, 1, 3), listOf("g1", "g2"))
                val single = createReservation("2", LocalDate(2026, 2, 1), LocalDate(2026, 2, 1), listOf("g3"))

                val result = calculateGuestStats(single, today, listOf(shared, single), allGuestsById)

                result.single().currentYear shouldBe
                    periodStats(visits = 1, days = 1, nights = 0, visitsRank = 1, daysRank = 3)
            }

            should("rank family and guests together, and guests only without the family") {
                val dina = Guest("dina", "Dina", "T", 1990, gender = Gender.FEMALE, isFamily = true)
                val guestsWithFamily = allGuestsById + ("dina" to dina)
                val familyTrip1 =
                    createReservation("1", LocalDate(2026, 1, 1), LocalDate(2026, 1, 3), listOf("dina", "g1"))
                val familyTrip2 =
                    createReservation("2", LocalDate(2026, 2, 1), LocalDate(2026, 2, 4), listOf("dina", "g2"))
                val familyTrip3 = createReservation("3", LocalDate(2026, 3, 1), LocalDate(2026, 3, 2), listOf("dina"))
                val reservations = listOf(familyTrip1, familyTrip2, familyTrip3)

                val result = calculateGuestStats(familyTrip1, today, reservations, guestsWithFamily)

                val dinaStats = result.single { it.guestId == "dina" }.allTime
                dinaStats.visitsRank shouldBe 1
                dinaStats.visitsRankAmongGuests shouldBe null
                dinaStats.daysRankAmongGuests shouldBe null
                dinaStats.totalNights shouldBe 6

                val g1Stats = result.single { it.guestId == "g1" }.allTime
                g1Stats.visitsRank shouldBe 2 // behind Dina
                g1Stats.visitsRankAmongGuests shouldBe 1 // tied with g2, family excluded
                g1Stats.daysRank shouldBe 3
                g1Stats.daysRankAmongGuests shouldBe 2 // g2 has more days
            }

            should("count the nights of an ongoing visit in full") {
                val ongoing = createReservation("1", LocalDate(2026, 9, 28), LocalDate(2026, 10, 3), listOf("g1"))

                val g1 = calculateGuestStats(ongoing, today, listOf(ongoing), allGuestsById).single()

                g1.allTime.totalDays shouldBe 2 // up to and including today
                g1.allTime.totalNights shouldBe 5
            }

            should("ignore guests not found in guestsById") {
                val reservation =
                    createReservation("1", LocalDate(2026, 1, 1), LocalDate(2026, 1, 2), listOf("unknown"))

                calculateGuestStats(reservation, today, listOf(reservation), allGuestsById) shouldBe emptyList()
            }
        }

        context("calculateGuestStandings") {
            should("count visits this year and all time and mark family") {
                val dina = Guest("dina", "Dina", "T", 1990, gender = Gender.FEMALE, isFamily = true)
                val anders = Guest("anders", "Anders", "T", 2010, gender = Gender.MALE)
                val now = LocalDate(2026, 6, 15)

                fun reservation(id: String, start: LocalDate, vararg guestIds: String) = Reservation(
                    id = id,
                    startTime = start.atStartOfDayIn(TimeZone.UTC),
                    endTime = start.plus(DatePeriod(days = 2)).atStartOfDayIn(TimeZone.UTC),
                    guests = guestIds.toList().map(::ReservationGuest),
                )

                val standings = calculateGuestStandings(
                    today = now,
                    allReservations = listOf(
                        reservation("r1", LocalDate(2025, 5, 1), "dina", "anders"),
                        reservation("r2", LocalDate(2026, 3, 1), "dina"),
                        reservation("r3", LocalDate(2026, 9, 1), "dina", "anders"),
                    ),
                    guestsById = mapOf("dina" to dina, "anders" to anders),
                ).sortedBy { it.guestId }

                standings shouldBe listOf(
                    GuestStanding("anders", "Anders", false, yearVisits = 0, allTimeVisits = 1),
                    GuestStanding("dina", "Dina", true, yearVisits = 1, allTimeVisits = 2),
                )
            }
        }
    })

private fun periodStats(visits: Int, days: Int, nights: Int, visitsRank: Int?, daysRank: Int?) = GuestPeriodStats(
    totalVisits = visits,
    totalDays = days,
    totalNights = nights,
    visitsRank = visitsRank,
    daysRank = daysRank,
    // No family members among the test guests, so the ranks among guests are the same
    visitsRankAmongGuests = visitsRank,
    daysRankAmongGuests = daysRank,
)
