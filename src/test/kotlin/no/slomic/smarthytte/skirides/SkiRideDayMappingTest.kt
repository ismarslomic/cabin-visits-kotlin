package no.slomic.smarthytte.skirides

import io.kotest.core.spec.style.ShouldSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json
import no.slomic.smarthytte.skirides.client.SkiRideDayResponse
import no.slomic.smarthytte.skirides.client.SkiRidePeriodsResponse
import no.slomic.smarthytte.skirides.client.SkiRideSeasonResponse
import kotlin.time.Instant

private val json = Json { ignoreUnknownKeys = true }
private val family = mapOf(1001L to "ola", 1002L to "kari", 1003L to "per")
private val TODAY = LocalDate(2026, 12, 13)

private fun day(entries: List<DayEntry>, isFrozen: Boolean = true, seasonId: String = "31"): SkiRideDayResponse =
    json.decodeFromString(dayJson("2026-12-05", entries, isFrozen, seasonId))

private fun periods(vararg seasons: Triple<Int, String, List<String>>): SkiRidePeriodsResponse =
    json.decodeFromString(periodsJson(*seasons))

class SkiRideDayMappingTest :
    ShouldSpec({
        context("toFamilyStats, the family filter") {
            should("keep the family, drop the friends and take the date, season and time of the response") {
                val stats = day(listOf(DayEntry(1001, 3682), DayEntry(9001, 3100), DayEntry(1002, 2500)))
                    .toFamilyStats(family)

                stats shouldContainExactly listOf(
                    SkiRideDayStat("ola", LocalDate(2026, 12, 5), 3682, 31, Instant.parse("2026-12-06T02:16:43Z")),
                    SkiRideDayStat("kari", LocalDate(2026, 12, 5), 2500, 31, Instant.parse("2026-12-06T02:16:43Z")),
                )
            }

            should("give no row for an entry without a value, such as a private profile") {
                val stats = day(
                    listOf(DayEntry(1001, 100), DayEntry(1003, null, isPrivate = true), DayEntry(1002, null)),
                ).toFamilyStats(family)

                stats.map { it.guestId } shouldContainExactly listOf("ola")
            }

            should("not look at isPrivate and frozen, only at the value") {
                val stats = day(listOf(DayEntry(1003, 700, isPrivate = true)), isFrozen = false).toFamilyStats(family)

                stats.map { it.guestId to it.dropHeight } shouldContainExactly listOf("per" to 700)
            }

            should("give nothing when only friends skied") {
                day(listOf(DayEntry(9001, 100))).toFamilyStats(family).shouldBeEmpty()
            }

            should("keep a value of zero") {
                day(listOf(DayEntry(1001, 0))).toFamilyStats(family).single().dropHeight shouldBe 0
            }
        }

        context("seasonNumber and toSeason") {
            should("read the season id as a number") {
                day(emptyList(), seasonId = "31").seasonNumber() shouldBe 31
            }

            should("map a season of the periods list") {
                SkiRideSeasonResponse("31", "2026/2027", "Winter").toSeason() shouldBe
                    SkiRideSeason(31, "2026/2027", "Winter")
            }

            should("know a winter season, in any case") {
                SkiRideSeason(1, "a", "Winter").isWinter shouldBe true
                SkiRideSeason(1, "a", "winter").isWinter shouldBe true
                SkiRideSeason(2, "b", "Summer").isWinter shouldBe false
            }
        }
    })
