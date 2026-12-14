package no.slomic.smarthytte.skirides

import io.kotest.core.spec.style.ShouldSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json
import no.slomic.smarthytte.skirides.client.SkiRidePeriodsResponse

private val json = Json { ignoreUnknownKeys = true }
private val TODAY = LocalDate(2026, 12, 13)

private fun periods(vararg seasons: Triple<Int, String, List<String>>): SkiRidePeriodsResponse =
    json.decodeFromString(periodsJson(*seasons))

class SkiRideFinalDaysTest :
    ShouldSpec({
        context("isFinalDay") {
            should("not be final when the day is today, yesterday or the day before yesterday") {
                isFinalDay(TODAY, TODAY) shouldBe false
                isFinalDay(LocalDate(2026, 12, 12), TODAY) shouldBe false
            }

            should("be final when the day is at least 2 days old") {
                isFinalDay(LocalDate(2026, 12, 11), TODAY) shouldBe true
                isFinalDay(LocalDate(2026, 12, 10), TODAY) shouldBe true
            }
        }

        context("initialLoadDays") {
            val list = periods(
                Triple(30, "Summer", listOf("2026-07-20")),
                Triple(31, "Winter", listOf("2026-12-05", "2026-12-04", "2026-12-14")),
                Triple(33, "Winter", listOf("2026-12-13")),
                Triple(15, "Winter", listOf("2019-01-01")),
            )

            should("keep the days of winter seasons from the season on, up to today, oldest first") {
                list.initialLoadDays(fromSeasonId = 17, checkpoint = null, today = TODAY) shouldContainExactly
                    listOf(LocalDate(2026, 12, 4), LocalDate(2026, 12, 5), LocalDate(2026, 12, 13))
            }

            should("keep only the days after the checkpoint") {
                list.initialLoadDays(17, LocalDate(2026, 12, 4), TODAY) shouldContainExactly
                    listOf(LocalDate(2026, 12, 5), LocalDate(2026, 12, 13))
                list.initialLoadDays(17, LocalDate(2026, 12, 13), TODAY).shouldBeEmpty()
            }

            should("start at the season of the configuration") {
                list.initialLoadDays(fromSeasonId = 33, checkpoint = null, today = TODAY) shouldContainExactly
                    listOf(LocalDate(2026, 12, 13))
            }

            should("list a day that is in two weeks once") {
                val twice = periods(Triple(31, "Winter", listOf("2026-12-05", "2026-12-05")))

                twice.initialLoadDays(17, null, TODAY) shouldContainExactly listOf(LocalDate(2026, 12, 5))
            }
        }
    })
