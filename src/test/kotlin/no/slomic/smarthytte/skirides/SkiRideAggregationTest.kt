package no.slomic.smarthytte.skirides

import io.kotest.core.spec.style.ShouldSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import kotlinx.datetime.LocalDate
import kotlin.time.Instant

private fun stat(guestId: String, date: String, dropheight: Int, seasonId: Int = 31) = SkiRideDayStat(
    guestId = guestId,
    date = LocalDate.parse(date),
    dropheight = dropheight,
    seasonId = seasonId,
    sourceUpdatedTime = Instant.parse("2026-12-06T02:16:43Z"),
)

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

                totals.getValue(2026 to 49) shouldContainExactlyInAnyOrder
                    listOf(GuestTotal("ola", 120), GuestTotal("kari", 3))
                totals.getValue(2026 to 50) shouldContainExactly listOf(GuestTotal("ola", 1000))
            }

            should("use the week-based year around New Year") {
                val totals = listOf(
                    stat("ola", "2027-01-01", 5),
                    stat("ola", "2026-12-31", 7),
                    stat("ola", "2027-01-04", 1),
                )
                    .totalsPerWeek()

                totals.getValue(2026 to 53) shouldContainExactly listOf(GuestTotal("ola", 12))
                totals.getValue(2027 to 1) shouldContainExactly listOf(GuestTotal("ola", 1))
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

                totals.getValue(31) shouldContainExactlyInAnyOrder
                    listOf(GuestTotal("ola", 1010), GuestTotal("kari", 5))
                totals.getValue(29) shouldContainExactly listOf(GuestTotal("ola", 400))
            }
        }

        context("withPositions") {
            should("rank by dropheight, highest first") {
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
