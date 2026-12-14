package no.slomic.smarthytte.skirides

import io.kotest.core.spec.style.ShouldSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.datetime.LocalDate
import no.slomic.smarthytte.auth.testGuest
import no.slomic.smarthytte.guests.GuestQueryService
import no.slomic.smarthytte.guests.SqliteGuestRepository
import no.slomic.smarthytte.utils.TestDbSetup
import kotlin.time.Instant

private fun stat(guestId: String, date: String, dropheight: Int, seasonId: Int = 31) = SkiRideDayStat(
    guestId = guestId,
    date = LocalDate.parse(date),
    dropheight = dropheight,
    seasonId = seasonId,
    sourceUpdatedTime = Instant.parse("2026-12-06T02:16:43Z"),
)

class SkiRideStatsQueryServiceTest :
    ShouldSpec({
        val testDbSetup = TestDbSetup()
        val dayRepository = SqliteSkiRideDayStatRepository()
        val seasonRepository = SqliteSkiRideSeasonRepository()

        beforeEach {
            testDbSetup.setupDb()
            val guests = SqliteGuestRepository()
            guests.addOrUpdate(testGuest("ola", firstName = "Ola"))
            guests.addOrUpdate(testGuest("kari", firstName = "Kari"))
            guests.addOrUpdate(testGuest("per", firstName = "Per"))
        }
        afterEach { testDbSetup.teardownDb() }

        fun service() = SkiRideStatsQueryService(
            dayRepository,
            seasonRepository,
            GuestQueryService(SqliteGuestRepository()),
        )

        suspend fun listed(from: String, to: String) =
            service().stats(LocalDate.parse(from), LocalDate.parse(to)).shouldBeInstanceOf<SkiRideStatsResult.Listed>()
                .stats

        context("stats") {
            should("give the days in the window oldest first, with the members sorted by position") {
                dayRepository.upsertDay(
                    listOf(
                        stat("ola", "2026-12-07", 1000),
                        stat("ola", "2026-12-05", 2500),
                        stat("kari", "2026-12-05", 3682),
                    ),
                    "system",
                )

                val stats = listed("2026-12-01", "2026-12-15")

                stats.from shouldBe LocalDate(2026, 12, 1)
                stats.to shouldBe LocalDate(2026, 12, 15)
                stats.days.map { it.date } shouldContainExactly listOf(LocalDate(2026, 12, 5), LocalDate(2026, 12, 7))
                stats.days.first().entries.map { Triple(it.guestId, it.dropheight, it.position) } shouldContainExactly
                    listOf(Triple("kari", 3682, 1), Triple("ola", 2500, 2))
                stats.days.first().entries.first().firstName shouldBe "Kari"
                stats.days.first().entries.first().lastName shouldBe "kari"
            }

            should("give equal values the same position and sort them by first name") {
                dayRepository.upsertDay(
                    listOf(
                        stat("per", "2026-12-05", 100),
                        stat("ola", "2026-12-05", 100),
                        stat("kari", "2026-12-05", 50),
                    ),
                    "system",
                )

                val entries = listed("2026-12-01", "2026-12-15").days.single().entries

                entries.map { it.guestId to it.position } shouldContainExactly
                    listOf("ola" to 1, "per" to 1, "kari" to 3)
            }

            should("leave out a guest who did not ski in the window, and give nothing for an empty window") {
                dayRepository.upsertDay(
                    listOf(stat("ola", "2026-12-05", 100), stat("kari", "2026-11-01", 50)),
                    "system",
                )

                listed("2026-12-01", "2026-12-15").days.single().entries.map { it.guestId } shouldContainExactly
                    listOf("ola")
                val empty = listed("2026-01-01", "2026-01-15")
                empty.days.shouldBeEmpty()
                empty.weeks.shouldBeEmpty()
                empty.seasons.shouldBeEmpty()
            }

            should("leave out an entry of a guest that the guest service no longer knows") {
                dayRepository.upsertDay(
                    listOf(stat("ola", "2026-12-05", 100), stat("kari", "2026-12-05", 999)),
                    "system",
                )
                val guestService = mockk<GuestQueryService>()
                coEvery { guestService.allGuests() } returns listOf(testGuest("ola", firstName = "Ola"))

                val stats = SkiRideStatsQueryService(dayRepository, seasonRepository, guestService)
                    .stats(LocalDate(2026, 12, 1), LocalDate(2026, 12, 15))
                    .shouldBeInstanceOf<SkiRideStatsResult.Listed>().stats

                stats.days.single().entries.map { it.guestId } shouldContainExactly listOf("ola")
            }

            should("count the whole week in the week total, also the days outside the window") {
                // Window Wednesday 2 to Friday 4 December, in week 49 (Monday 30 November to Sunday 6 December)
                dayRepository.upsertDay(
                    listOf(
                        stat("ola", "2026-11-30", 100),
                        stat("ola", "2026-12-03", 20),
                        stat("ola", "2026-12-06", 3),
                        stat("ola", "2026-12-07", 9000),
                    ),
                    "system",
                )

                val stats = listed("2026-12-02", "2026-12-05")

                stats.days.single().entries.single().dropheight shouldBe 20
                stats.weeks.map {
                    Triple(it.weekYear, it.weekNumber, it.entries.single().dropheight)
                } shouldContainExactly
                    listOf(Triple(2026, 49, 123))
            }

            should("count a week that ends in the last day of the window, and two weeks of a longer window") {
                dayRepository.upsertDay(
                    listOf(
                        stat("ola", "2026-12-06", 1),
                        stat("ola", "2026-12-07", 10),
                        stat("ola", "2026-12-13", 100),
                    ),
                    "system",
                )

                val weeks = listed("2026-12-06", "2026-12-14").weeks

                weeks.map { it.weekNumber to it.entries.single().dropheight } shouldContainExactly
                    listOf(49 to 1, 50 to 110)
            }

            should("rank the members of a week and a season by their totals") {
                dayRepository.upsertDay(
                    listOf(
                        stat("ola", "2026-12-05", 600),
                        stat("kari", "2026-12-04", 400),
                        stat("kari", "2026-12-05", 300),
                    ),
                    "system",
                )

                val stats = listed("2026-12-01", "2026-12-15")

                stats.weeks.single().entries.map { Triple(it.guestId, it.dropheight, it.position) } shouldContainExactly
                    listOf(Triple("kari", 700, 1), Triple("ola", 600, 2))
                stats.seasons.single().entries.map { it.guestId to it.position } shouldContainExactly
                    listOf("kari" to 1, "ola" to 2)
            }

            should("count the whole season in the season total and name it from the season table") {
                seasonRepository.upsertAll(
                    listOf(SkiRideSeason(31, "2026/2027", "Winter"), SkiRideSeason(29, "2024/2025", "Winter")),
                    "system",
                )
                dayRepository.upsertDay(
                    listOf(
                        stat("ola", "2025-02-01", 400, seasonId = 29),
                        stat("ola", "2026-11-20", 500, seasonId = 31),
                        stat("ola", "2026-12-05", 600, seasonId = 31),
                        stat("kari", "2025-02-01", 50, seasonId = 29),
                    ),
                    "system",
                )

                val season = listed("2026-12-01", "2026-12-15").seasons.single()

                listOf(season.seasonId, season.name, season.type) shouldContainExactly
                    listOf(31, "2026/2027", "Winter")
                season.entries.single().dropheight shouldBe 1100
            }

            should("use the season id as the name and no type when the season is not known") {
                dayRepository.upsertDay(listOf(stat("ola", "2026-12-05", 600, seasonId = 31)), "system")

                val season = listed("2026-12-01", "2026-12-15").seasons.single()

                season.name shouldBe "31"
                season.type shouldBe null
                season.entries.single().dropheight shouldBe 600
            }
        }

        context("the window") {
            should("be rejected when to is not after from") {
                val same = service().stats(LocalDate(2026, 12, 5), LocalDate(2026, 12, 5))
                val before = service().stats(LocalDate(2026, 12, 5), LocalDate(2026, 12, 1))

                same.shouldBeInstanceOf<SkiRideStatsResult.InvalidRange>().message shouldContain "after"
                before.shouldBeInstanceOf<SkiRideStatsResult.InvalidRange>()
            }

            should("be rejected when it is longer than the maximum, and accepted at the maximum") {
                val from = LocalDate(2026, 1, 1)

                service().stats(from, LocalDate(2027, 1, 3)).shouldBeInstanceOf<SkiRideStatsResult.InvalidRange>()
                    .message shouldContain "$MAX_RANGE_DAYS"
                service().stats(from, LocalDate(2027, 1, 2)).shouldBeInstanceOf<SkiRideStatsResult.Listed>()
            }
        }
    })
