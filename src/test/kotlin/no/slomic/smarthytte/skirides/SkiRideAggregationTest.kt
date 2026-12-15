package no.slomic.smarthytte.skirides

import io.kotest.core.spec.style.ShouldSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlinx.datetime.LocalDate
import kotlinx.datetime.Month
import kotlin.time.Instant

private fun stat(guestId: String, date: String, dropHeight: Int, seasonId: Int = 31) = SkiRideDayStat(
    guestId = guestId,
    date = LocalDate.parse(date),
    dropHeight = dropHeight,
    seasonId = seasonId,
    sourceUpdatedTime = Instant.parse("2026-12-06T02:16:43Z"),
)

private fun List<GuestPeriodTotal>.dropHeights() = map { it.guestId to it.dropHeight }

private fun total(vararg rows: SkiRideDayStat) = rows.toList().toPeriodTotal("ola")

class SkiRideAggregationTest :
    ShouldSpec({
        context("totalsPerDay") {
            should("group the rows by date with one total per guest") {
                val totals = listOf(
                    stat("ola", "2026-12-05", 3682),
                    stat("kari", "2026-12-05", 2500),
                    stat("ola", "2026-12-06", 100),
                ).totalsPerDay()

                totals.getValue(LocalDate(2026, 12, 5)) shouldContainExactlyInAnyOrder
                    listOf(GuestTotal("ola", 3682), GuestTotal("kari", 2500))
                totals.getValue(LocalDate(2026, 12, 6)) shouldContainExactly listOf(GuestTotal("ola", 100))
            }

            should("give nothing for no days") {
                emptyList<SkiRideDayStat>().totalsPerDay() shouldBe emptyMap()
            }
        }

        context("totalsPerWeek") {
            should("sum the days of an ISO week per guest, Monday to Sunday") {
                val totals = listOf(
                    stat("ola", "2026-12-07", 1000),
                    stat("ola", "2026-11-30", 100),
                    stat("ola", "2026-12-06", 20),
                    stat("kari", "2026-12-05", 3),
                ).totalsPerWeek()

                totals.getValue(2026 to 49).dropHeights() shouldContainExactlyInAnyOrder
                    listOf("ola" to 120, "kari" to 3)
                totals.getValue(2026 to 50).dropHeights() shouldContainExactly listOf("ola" to 1000)
            }

            should("use the week-based year around New Year") {
                val totals = listOf(
                    stat("ola", "2027-01-01", 5),
                    stat("ola", "2026-12-31", 7),
                    stat("ola", "2027-01-04", 1),
                )
                    .totalsPerWeek()

                totals.getValue(2026 to 53).dropHeights() shouldContainExactly listOf("ola" to 12)
                totals.getValue(2027 to 1).dropHeights() shouldContainExactly listOf("ola" to 1)
            }
        }

        context("totalsPerSeason") {
            should("sum per season and guest") {
                val totals = listOf(
                    stat("ola", "2026-12-07", 1000, seasonId = 31),
                    stat("ola", "2025-12-07", 400, seasonId = 29),
                    stat("ola", "2026-12-08", 10, seasonId = 31),
                    stat("kari", "2026-12-08", 5, seasonId = 31),
                ).totalsPerSeason()

                totals.getValue(31).dropHeights() shouldContainExactlyInAnyOrder listOf("ola" to 1010, "kari" to 5)
                totals.getValue(29).dropHeights() shouldContainExactly listOf("ola" to 400)
            }
        }

        context("toPeriodTotal") {
            should("count a ski day for every day with a drop height above zero, and not a day of zero") {
                val total = total(stat("ola", "2026-12-05", 100), stat("ola", "2026-12-06", 0))

                total.skiDays shouldBe 1
                total.dropHeight shouldBe 100
            }

            should("find the best day, the earliest of equal days") {
                val total = total(
                    stat("ola", "2026-12-07", 900),
                    stat("ola", "2026-12-05", 900),
                    stat("ola", "2026-12-06", 100),
                )

                total.bestDay shouldBe BestDay(LocalDate(2026, 12, 5), 900)
            }

            should("count the ski days per month in the order of the dates") {
                val total = total(
                    stat("ola", "2027-01-10", 1),
                    stat("ola", "2026-12-05", 1),
                    stat("ola", "2026-12-06", 1),
                    stat("ola", "2026-12-07", 0),
                )

                total.skiDaysPerMonth.toList() shouldContainExactly listOf(Month.DECEMBER to 2, Month.JANUARY to 1)
            }

            should("have no best day, no month and no average when there is no ski day") {
                val total = total(stat("ola", "2026-12-05", 0))

                total.skiDays shouldBe 0
                total.bestDay.shouldBeNull()
                total.avgDropHeightPerSkiDay().shouldBeNull()
                total.avgSkiDaysPerMonth().shouldBeNull()
                total.monthMostSkiDays().shouldBeNull()
                total.monthFewestSkiDays().shouldBeNull()
            }
        }

        context("the derived statistics of a period") {
            val total = total(
                stat("ola", "2026-11-20", 3000),
                stat("ola", "2026-12-05", 4000),
                stat("ola", "2026-12-06", 5000),
                stat("ola", "2026-12-07", 4001),
                stat("ola", "2027-01-09", 1000),
            )

            should("give the average drop height per ski day in whole metres") {
                total.avgDropHeightPerSkiDay() shouldBe 3400
            }

            should("give the average ski days per month over the months with a ski day, with one decimal") {
                // 5 ski days in 3 months
                total.avgSkiDaysPerMonth() shouldBe 1.7
            }

            should("give the month with the most ski days") {
                total.monthMostSkiDays() shouldBe MonthSkiDays(month = Month.DECEMBER, skiDays = 3)
            }

            should("give the earliest month of equal months for the most ski days, also across a year change") {
                val tied = total(
                    stat("ola", "2027-01-09", 1),
                    stat("ola", "2027-01-10", 1),
                    stat("ola", "2026-12-05", 1),
                    stat("ola", "2026-12-06", 1),
                )

                tied.monthMostSkiDays() shouldBe MonthSkiDays(month = Month.DECEMBER, skiDays = 2)
            }

            should("give the earliest month of equal months for the fewest ski days") {
                total.monthFewestSkiDays() shouldBe MonthSkiDays(month = Month.NOVEMBER, skiDays = 1)
            }
        }

        context("withPositions") {
            should("rank by drop height, highest first") {
                val ranked = listOf(GuestTotal("a", 10), GuestTotal("b", 30), GuestTotal("c", 20)).withPositions()

                ranked.map { it.guestId to it.position } shouldContainExactly listOf("b" to 1, "c" to 2, "a" to 3)
            }

            should("give equal values the same position and skip the next one, ties sorted by guest id") {
                val ranked = listOf(
                    GuestTotal("d", 50),
                    GuestTotal("b", 100),
                    GuestTotal("a", 100),
                    GuestTotal("c", 100),
                ).withPositions()

                ranked.map { it.guestId to it.position } shouldContainExactly
                    listOf("a" to 1, "b" to 1, "c" to 1, "d" to 4)
            }

            should("give a single guest position 1 and nothing for nobody") {
                listOf(GuestTotal("a", 5)).withPositions().single().position shouldBe 1
                emptyList<GuestTotal>().withPositions().shouldBeEmpty()
            }
        }
    })
