package no.slomic.smarthytte.skirides

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import no.slomic.smarthytte.common.PersistenceResult
import no.slomic.smarthytte.utils.TestDbSetup
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction

class SqliteSkiRideSeasonRepositoryTest :
    StringSpec({
        val testDbSetup = TestDbSetup()

        beforeTest { testDbSetup.setupDb() }

        afterTest { testDbSetup.teardownDb() }

        val repository: SkiRideSeasonRepository = SqliteSkiRideSeasonRepository()
        val winter = SkiRideSeason(31, "2026/2027", "Winter")
        val summer = SkiRideSeason(30, "2026", "Summer")

        fun versionOf(id: Int) = transaction {
            SkiRideSeasonTable.selectAll().where(SkiRideSeasonTable.id eq id).single()[SkiRideSeasonTable.version]
        }

        "all returns nothing when no season is stored" {
            repository.all().shouldBeEmpty()
        }

        "upsertAll adds the seasons and all returns them by id" {
            val results = repository.upsertAll(listOf(winter, summer), "system")

            results shouldContainExactly listOf(PersistenceResult.ADDED, PersistenceResult.ADDED)
            repository.all() shouldContainExactly listOf(summer, winter)
            versionOf(31) shouldBe 1
        }

        "upsertAll of an unchanged season is no action and keeps the version" {
            repository.upsertAll(listOf(winter), "system")

            val results = repository.upsertAll(listOf(winter), "system")

            results shouldContainExactly listOf(PersistenceResult.NO_ACTION)
            versionOf(31) shouldBe 1
        }

        "upsertAll of a changed season updates it and bumps the version" {
            repository.upsertAll(listOf(winter), "system")

            val results = repository.upsertAll(listOf(winter.copy(name = "2026-2027")), "other")

            results shouldContainExactly listOf(PersistenceResult.UPDATED)
            repository.all() shouldContainExactly listOf(winter.copy(name = "2026-2027"))
            versionOf(31) shouldBe 2
            transaction {
                SkiRideSeasonTable.selectAll().single()[SkiRideSeasonTable.updatedBy]
            } shouldBe "other"
        }

        "upsertAll handles a new and an existing season in one call" {
            repository.upsertAll(listOf(winter), "system")

            val results = repository.upsertAll(listOf(winter, summer), "system")

            results shouldContainExactly listOf(PersistenceResult.NO_ACTION, PersistenceResult.ADDED)
        }
    })
