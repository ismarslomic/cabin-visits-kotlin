package no.slomic.smarthytte.skirides

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlinx.datetime.LocalDate
import no.slomic.smarthytte.auth.testGuest
import no.slomic.smarthytte.common.PersistenceResult
import no.slomic.smarthytte.guests.SqliteGuestRepository
import no.slomic.smarthytte.utils.TestDbSetup
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import kotlin.time.Instant

private val SOURCE_TIME = Instant.parse("2026-12-06T02:16:43Z")

private fun stat(guestId: String, date: String, dropHeight: Int, seasonId: Int = 31, source: Instant = SOURCE_TIME) =
    SkiRideDayStat(guestId, LocalDate.parse(date), dropHeight, seasonId, source)

class SqliteSkiRideDayStatRepositoryTest :
    StringSpec({
        val testDbSetup = TestDbSetup()

        beforeTest {
            testDbSetup.setupDb()
            val guestRepository = SqliteGuestRepository()
            guestRepository.addOrUpdate(testGuest("ola"))
            guestRepository.addOrUpdate(testGuest("kari"))
        }

        afterTest { testDbSetup.teardownDb() }

        val repository: SkiRideDayStatRepository = SqliteSkiRideDayStatRepository()

        fun versionOf(guestId: String, date: String) = transaction {
            SkiRideDayStatTable.selectAll().single {
                it[SkiRideDayStatTable.guest].value == guestId && it[SkiRideDayStatTable.date] == LocalDate.parse(date)
            }[SkiRideDayStatTable.version]
        }

        "upsertDay adds the rows of a day and returns a result per row, in order" {
            val results = repository.upsertDay(
                listOf(stat("ola", "2026-12-05", 3682), stat("kari", "2026-12-05", 2500)),
                "system",
            )

            results shouldContainExactly listOf(PersistenceResult.ADDED, PersistenceResult.ADDED)
            repository.findBetween(LocalDate(2026, 12, 5), LocalDate(2026, 12, 6)) shouldContainExactly
                listOf(stat("kari", "2026-12-05", 2500), stat("ola", "2026-12-05", 3682))
        }

        "upsertDay of an unchanged day is no action and keeps the version" {
            repository.upsertDay(listOf(stat("ola", "2026-12-05", 3682)), "system")

            val results = repository.upsertDay(listOf(stat("ola", "2026-12-05", 3682)), "system")

            results shouldContainExactly listOf(PersistenceResult.NO_ACTION)
            versionOf("ola", "2026-12-05") shouldBe 1
        }

        "upsertDay of a day with a time finer than milliseconds is no action when nothing else changed" {
            val fine = Instant.parse("2026-12-06T02:16:43.123456789Z")
            repository.upsertDay(listOf(stat("ola", "2026-12-05", 3682, source = fine)), "system")

            val results = repository.upsertDay(listOf(stat("ola", "2026-12-05", 3682, source = fine)), "system")

            results shouldContainExactly listOf(PersistenceResult.NO_ACTION)
            versionOf("ola", "2026-12-05") shouldBe 1
        }

        "upsertDay of a changed day updates it, bumps the version and sets the updater" {
            repository.upsertDay(listOf(stat("ola", "2026-12-05", 3682)), "system")
            val later = Instant.parse("2026-12-07T02:00:00Z")

            val results = repository.upsertDay(listOf(stat("ola", "2026-12-05", 4000, source = later)), "other")

            results shouldContainExactly listOf(PersistenceResult.UPDATED)
            versionOf("ola", "2026-12-05") shouldBe 2
            repository.findBetween(LocalDate(2026, 12, 5), LocalDate(2026, 12, 6)).single().let {
                it.dropHeight shouldBe 4000
                it.sourceUpdatedTime shouldBe later
            }
            transaction { SkiRideDayStatTable.selectAll().single()[SkiRideDayStatTable.updatedBy] } shouldBe "other"
        }

        "upsertDay of no rows does nothing" {
            repository.upsertDay(emptyList(), "system").shouldBeEmpty()
        }

        "upsertDay for an unknown guest fails and stores nothing of the day" {
            shouldThrow<Exception> {
                repository.upsertDay(
                    listOf(stat("ola", "2026-12-05", 100), stat("nobody", "2026-12-05", 100)),
                    "system",
                )
            }

            repository.findBetween(LocalDate(2026, 12, 1), LocalDate(2026, 12, 31)).shouldBeEmpty()
        }

        "findBetween includes the first day, excludes the end day and sorts by date and guest" {
            repository.upsertDay(
                listOf(
                    stat("ola", "2026-12-07", 3),
                    stat("kari", "2026-12-05", 1),
                    stat("ola", "2026-12-05", 2),
                    stat("ola", "2026-12-04", 9),
                    stat("ola", "2026-12-08", 9),
                ),
                "system",
            )

            repository.findBetween(LocalDate(2026, 12, 5), LocalDate(2026, 12, 8)).map {
                it.guestId to it.dropHeight
            } shouldContainExactly
                listOf("kari" to 1, "ola" to 2, "ola" to 3)
        }

        "findBySeasonIds returns the rows of those seasons only" {
            repository.upsertDay(
                listOf(
                    stat("ola", "2025-12-05", 5, seasonId = 29),
                    stat("ola", "2026-12-05", 6, seasonId = 31),
                    stat("kari", "2026-12-06", 7, seasonId = 31),
                ),
                "system",
            )

            repository.findBySeasonIds(setOf(31)).map { it.dropHeight } shouldContainExactly listOf(6, 7)
            repository.findBySeasonIds(emptySet()).shouldBeEmpty()
        }

        "deleting a guest deletes the rows of the guest" {
            repository.upsertDay(listOf(stat("ola", "2026-12-05", 1), stat("kari", "2026-12-05", 2)), "system")

            transaction { exec("delete from guest where id = 'ola'") }

            repository.findBetween(LocalDate(2026, 12, 1), LocalDate(2026, 12, 31)).map {
                it.guestId
            } shouldContainExactly
                listOf("kari")
        }
    })
