package no.slomic.smarthytte.skirides

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.ShouldSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.datetime.LocalDate
import no.slomic.smarthytte.auth.testGuest
import no.slomic.smarthytte.common.PersistenceResult
import no.slomic.smarthytte.guests.SqliteGuestRepository
import no.slomic.smarthytte.notifications.NotificationCode
import no.slomic.smarthytte.notifications.RecordingTechnicalNotifier
import no.slomic.smarthytte.sync.checkpoint.SqliteSyncCheckpointRepository
import no.slomic.smarthytte.sync.checkpoint.SyncCheckpointService
import no.slomic.smarthytte.utils.TestDbSetup
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant
import io.kotest.matchers.string.shouldContain as shouldContainText

private fun date(text: String) = LocalDate.parse(text)

private val OLA = DayEntry(1001, 3682)
private val KARI = DayEntry(1002, 2500)
private val FRIEND = DayEntry(9001, 3100)
private val PRIVATE_PER = DayEntry(1003, null, isPrivate = true)
private val ALL_FETCH_CODES = listOf(
    NotificationCode.SKI_RIDE_STATS_AUTH_FAILED,
    NotificationCode.SKI_RIDE_STATS_REQUEST_FAILED,
    NotificationCode.SKI_RIDE_STATS_FETCH_FAILED,
)

class SkiRideStatsServiceTest :
    ShouldSpec({
        val testDbSetup = TestDbSetup()

        beforeEach {
            testDbSetup.setupDb()
            val guests = SqliteGuestRepository()
            listOf("ola", "kari", "per").forEach { guests.addOrUpdate(testGuest(it)) }
        }
        afterEach { testDbSetup.teardownDb() }

        context("the regular pass") {
            should("do nothing when the sync is disabled") {
                val f = ServiceFixture(isEnabled = false)

                f.service.fetchSkiRideStats()

                f.server.calls.shouldBeEmpty()
                f.service.isEnabled shouldBe false
            }

            should("start today when there is no checkpoint, and keep the day open until it is 2 days old") {
                val f = ServiceFixture()
                f.knownSeason31()
                f.day("2026-12-13", OLA, isFrozen = false)

                f.service.fetchSkiRideStats()

                f.server.dayCalls shouldContainExactly listOf("2026-12-13")
                f.storedRows().map { it.guestId to it.dropHeight } shouldContainExactly listOf("ola" to 3682)
                f.checkpoints.checkpointForSkiRideStats().shouldBeNull()
            }

            should("walk from the day after the checkpoint in order, with a pause between the calls") {
                val f = ServiceFixture()
                f.knownSeason31()
                f.checkpoints.addOrUpdateCheckpointForSkiRideStats(date("2026-12-10"))
                f.server.dayReplies["2026-12-11"] = noContent()
                f.day("2026-12-12", OLA, KARI, FRIEND)
                f.day("2026-12-13", OLA, isFrozen = false)

                f.service.fetchSkiRideStats()

                f.server.dayCalls shouldContainExactly listOf("2026-12-11", "2026-12-12", "2026-12-13")
                f.pauses shouldContainExactly listOf(500.milliseconds, 500.milliseconds)
                f.checkpoints.checkpointForSkiRideStats() shouldBe date("2026-12-11")
                f.storedRows().map { Triple(it.guestId, it.date, it.dropHeight) } shouldContainExactly listOf(
                    Triple("kari", date("2026-12-12"), 2500),
                    Triple("ola", date("2026-12-12"), 3682),
                    Triple("ola", date("2026-12-13"), 3682),
                )
            }

            should("treat a day without data as open until it is 2 days old") {
                val f = ServiceFixture()
                f.checkpoints.addOrUpdateCheckpointForSkiRideStats(date("2026-12-09"))
                // 12-10 and 12-11 are 3 and 2 days old: final. 12-12 and 12-13 give 204 but are too new.

                f.service.fetchSkiRideStats()

                f.checkpoints.checkpointForSkiRideStats() shouldBe date("2026-12-11")
            }

            should("update a refetched day when the value changed and leave an unchanged day alone") {
                val f = ServiceFixture()
                f.knownSeason31()
                f.checkpoints.addOrUpdateCheckpointForSkiRideStats(date("2026-12-11"))
                f.day("2026-12-12", OLA, KARI, isFrozen = false)
                f.day("2026-12-13", OLA, isFrozen = false)
                f.service.fetchSkiRideStats()

                f.server.dayReplies["2026-12-12"] =
                    jsonReply(dayJson("2026-12-12", listOf(DayEntry(1001, 4000), KARI), isFrozen = true))
                f.service.fetchSkiRideStats()

                val versions = transaction {
                    SkiRideDayStatTable.selectAll().associate {
                        (it[SkiRideDayStatTable.guest].value to it[SkiRideDayStatTable.date]) to
                            it[SkiRideDayStatTable.version]
                    }
                }
                versions[("ola" to date("2026-12-12"))] shouldBe 2
                versions[("kari" to date("2026-12-12"))] shouldBe 1
                f.storedRows().first { it.guestId == "ola" && it.date == date("2026-12-12") }.dropHeight shouldBe 4000
            }

            should("make the days outside the winter window final without a call and a row") {
                val f = ServiceFixture(now = "2026-09-03T10:00:00Z")
                f.checkpoints.addOrUpdateCheckpointForSkiRideStats(date("2026-05-30"))

                f.service.fetchSkiRideStats()

                // 05-31 is the last day of the window, then 96 days of summer without a call
                f.server.dayCalls shouldContainExactly listOf("2026-05-31")
                f.checkpoints.checkpointForSkiRideStats() shouldBe date("2026-09-03")
                f.storedRows().shouldBeEmpty()
            }

            should("step through the summer in memory and fetch the first winter day") {
                val f = ServiceFixture(now = "2026-11-02T10:00:00Z")
                f.knownSeason31()
                f.checkpoints.addOrUpdateCheckpointForSkiRideStats(date("2026-10-30"))
                f.day("2026-11-01", OLA)
                f.day("2026-11-02", OLA)

                f.service.fetchSkiRideStats()

                f.server.dayCalls shouldContainExactly listOf("2026-11-01", "2026-11-02")
                f.checkpoints.checkpointForSkiRideStats() shouldBe date("2026-10-31")
            }

            should("not store a friend, and finish a day where only friends skied") {
                val f = ServiceFixture()
                f.checkpoints.addOrUpdateCheckpointForSkiRideStats(date("2026-12-11"))
                f.day("2026-12-12", FRIEND)
                f.day("2026-12-13", FRIEND, isFrozen = false)

                f.service.fetchSkiRideStats()

                f.storedRows().shouldBeEmpty()
                f.checkpoints.checkpointForSkiRideStats() shouldBe date("2026-12-11")
                // No family row, so no season to look up
                f.server.periodsCalls shouldBe 0
            }
        }

        context("seasons in the regular pass") {
            should("fetch the periods once when a day has an unknown season, and store the seasons") {
                val f = ServiceFixture()
                f.checkpoints.addOrUpdateCheckpointForSkiRideStats(date("2026-12-11"))
                f.server.periodsScript += jsonReply(periodsJson(Triple(31, "Winter", listOf("2026-12-12"))))
                f.day("2026-12-12", OLA)
                f.day("2026-12-13", OLA)

                f.service.fetchSkiRideStats()

                f.server.periodsCalls shouldBe 1
                f.seasonRepository.all() shouldContainExactly listOf(SkiRideSeason(31, "Season 31", "Winter"))
            }

            should("not fetch the periods when the season is known") {
                val f = ServiceFixture()
                f.seasonRepository.upsertAll(listOf(SkiRideSeason(31, "2026/2027", "Winter")), "system")
                f.checkpoints.addOrUpdateCheckpointForSkiRideStats(date("2026-12-12"))
                f.day("2026-12-13", OLA)

                f.service.fetchSkiRideStats()

                f.server.periodsCalls shouldBe 0
            }

            should("write the day rows and move the checkpoint when the periods call fails, then try again next pass") {
                val f = ServiceFixture()
                f.checkpoints.addOrUpdateCheckpointForSkiRideStats(date("2026-12-09"))
                f.server.periodsScript += SkiReply(HttpStatusCode.Forbidden)
                f.day("2026-12-10", OLA)
                f.day("2026-12-11", OLA)
                f.server.dayReplies["2026-12-12"] = noContent()
                f.server.dayReplies["2026-12-13"] = noContent()

                f.service.fetchSkiRideStats()

                f.storedRows() shouldHaveSize 2
                f.checkpoints.checkpointForSkiRideStats() shouldBe date("2026-12-11")
                f.reporter.reports.single().code shouldBe NotificationCode.SKI_RIDE_STATS_SEASONS_FAILED
                f.reporter.resolved.map { it.first }.contains(NotificationCode.SKI_RIDE_STATS_SEASONS_FAILED) shouldBe
                    false
                f.seasonRepository.all().shouldBeEmpty()
                f.server.periodsCalls shouldBe 1

                f.knownSeason31()
                f.day("2026-12-12", OLA)
                f.service.fetchSkiRideStats()

                f.seasonRepository.all() shouldHaveSize 1
                f.reporter.resolved shouldContain
                    (NotificationCode.SKI_RIDE_STATS_SEASONS_FAILED to "SKI_RIDE_STATS_SEASONS_FAILED")
            }

            should("not ask for a season that the list does not have in the next pass") {
                val f = ServiceFixture()
                f.checkpoints.addOrUpdateCheckpointForSkiRideStats(date("2026-12-12"))
                f.server.periodsScript += jsonReply(periodsJson(Triple(29, "Winter", listOf("2025-02-01"))))
                f.day("2026-12-13", OLA, isFrozen = false)

                f.service.fetchSkiRideStats()
                f.service.fetchSkiRideStats()

                f.server.periodsCalls shouldBe 1
            }
        }

        context("failures of a pass") {
            should("report any other exception with its class name only, and not let it escape") {
                val failingRepository = object : SkiRideDayStatRepository {
                    override suspend fun upsertDay(
                        stats: List<SkiRideDayStat>,
                        actor: String,
                    ): List<PersistenceResult> = error("SQL with secret detail")

                    override suspend fun findBetween(from: LocalDate, toExclusive: LocalDate) =
                        emptyList<SkiRideDayStat>()

                    override suspend fun findBySeasonIds(seasonIds: Set<Int>) = emptyList<SkiRideDayStat>()
                }
                val f = ServiceFixture(dayRepository = failingRepository)
                f.checkpoints.addOrUpdateCheckpointForSkiRideStats(date("2026-12-12"))
                f.day("2026-12-13", OLA)

                f.service.fetchSkiRideStats()

                val report = f.reporter.reports.single()
                report.code shouldBe NotificationCode.SKI_RIDE_STATS_FETCH_FAILED
                report.message shouldContainText "IllegalStateException"
                report.message shouldNotContain "secret detail"
                f.checkpoints.checkpointForSkiRideStats() shouldBe date("2026-12-12")
            }

            should("stop at the failing day, keep the checkpoint before it and report a request failure") {
                val f = ServiceFixture()
                f.knownSeason31()
                f.checkpoints.addOrUpdateCheckpointForSkiRideStats(date("2026-12-09"))
                f.day("2026-12-10", OLA)
                f.server.dayReplies["2026-12-11"] = SkiReply(HttpStatusCode.Forbidden)
                f.day("2026-12-12", OLA)

                f.service.fetchSkiRideStats()

                f.server.dayCalls shouldContainExactly listOf("2026-12-10", "2026-12-11")
                f.checkpoints.checkpointForSkiRideStats() shouldBe date("2026-12-10")
                val report = f.reporter.reports.single()
                report.code shouldBe NotificationCode.SKI_RIDE_STATS_REQUEST_FAILED
                report.key shouldBe "SKI_RIDE_STATS_REQUEST_FAILED"
                report.message shouldContainText "status=403"
                // Only the seasons issue, after the periods call of the pass. The fetch issues stay open
                f.reporter.resolved.map { it.first } shouldContainExactly
                    listOf(NotificationCode.SKI_RIDE_STATS_SEASONS_FAILED)
            }

            should("resolve the three fetch issues after a pass that succeeds") {
                val f = ServiceFixture()
                f.checkpoints.addOrUpdateCheckpointForSkiRideStats(date("2026-12-12"))
                f.day("2026-12-13", FRIEND, isFrozen = false)

                f.service.fetchSkiRideStats()

                f.reporter.resolved shouldContainExactly ALL_FETCH_CODES.map { it to it.name }
                f.reporter.reports.shouldBeEmpty()
            }

            should("report an unreadable answer as a failed request, without the body") {
                val f = ServiceFixture()
                f.checkpoints.addOrUpdateCheckpointForSkiRideStats(date("2026-12-12"))
                f.server.dayReplies["2026-12-13"] = jsonReply("""{"secretField":"secret-value"}""")

                f.service.fetchSkiRideStats()

                val report = f.reporter.reports.single()
                report.code shouldBe NotificationCode.SKI_RIDE_STATS_REQUEST_FAILED
                report.message shouldNotContain "secret"
                report.message shouldContainText "could not be read"
                // The parse error holds a piece of the body, so it is not the cause that the reporter logs
                report.cause?.message.orEmpty() shouldNotContain "secret"
            }

            should("report an answer for another day than the one asked for, and store nothing") {
                val f = ServiceFixture()
                f.knownSeason31()
                f.checkpoints.addOrUpdateCheckpointForSkiRideStats(date("2026-12-12"))
                f.server.dayReplies["2026-12-13"] = jsonReply(dayJson("2026-12-05", listOf(OLA), isFrozen = true))

                f.service.fetchSkiRideStats()

                f.reporter.reports.single().code shouldBe NotificationCode.SKI_RIDE_STATS_REQUEST_FAILED
                f.storedRows().shouldBeEmpty()
                f.checkpoints.checkpointForSkiRideStats() shouldBe date("2026-12-12")
            }

            should("report a rejected login, and then do nothing until restart") {
                val f = ServiceFixture()
                f.server.tokenScript += oauthError("invalid_grant")
                f.checkpoints.addOrUpdateCheckpointForSkiRideStats(date("2026-12-12"))

                f.service.fetchSkiRideStats()
                f.service.fetchSkiRideStats()

                f.reporter.reports.single().code shouldBe NotificationCode.SKI_RIDE_STATS_AUTH_FAILED
                f.server.tokenCalls shouldHaveSize 1
                f.server.dayCalls.shouldBeEmpty()
            }

            should("let a cancellation through and report nothing") {
                val f = ServiceFixture()
                f.checkpoints.addOrUpdateCheckpointForSkiRideStats(date("2026-12-12"))
                f.server.dayReplies["2026-12-13"] = failing(CancellationException("stopped"))

                shouldThrow<CancellationException> { f.service.fetchSkiRideStats() }

                f.reporter.reports.shouldBeEmpty()
                f.reporter.resolved.shouldBeEmpty()
            }
        }

        context("days that stay open") {
            should("keep the last two days open whatever the API says, and fetch them again in the next pass") {
                val f = ServiceFixture()
                f.knownSeason31()
                f.checkpoints.addOrUpdateCheckpointForSkiRideStats(date("2026-12-09"))
                f.day("2026-12-10", OLA, isFrozen = false)
                f.day("2026-12-11", OLA, isFrozen = false)
                f.day("2026-12-12", OLA, isFrozen = true)
                f.day("2026-12-13", OLA, isFrozen = true)

                f.service.fetchSkiRideStats()

                f.checkpoints.checkpointForSkiRideStats() shouldBe date("2026-12-11")

                f.service.fetchSkiRideStats()

                f.server.dayCalls shouldContainExactly
                    listOf("2026-12-10", "2026-12-11", "2026-12-12", "2026-12-13", "2026-12-12", "2026-12-13")
            }

            should("fetch the periods only once in a pass when the list does not hold the season") {
                val f = ServiceFixture()
                f.checkpoints.addOrUpdateCheckpointForSkiRideStats(date("2026-12-11"))
                f.server.periodsScript += jsonReply(periodsJson(Triple(29, "Winter", listOf("2025-02-01"))))
                f.day("2026-12-12", OLA)
                f.day("2026-12-13", OLA)

                f.service.fetchSkiRideStats()

                f.server.periodsCalls shouldBe 1
                f.reporter.reports.shouldBeEmpty()
            }
        }

        context("keepLoginAlive") {
            should("not resolve a login issue that the pass of the same loop has just reported") {
                val f = ServiceFixture()
                f.knownSeason31()
                f.server.tokenScript += tokenReply("access-1")
                f.checkpoints.addOrUpdateCheckpointForSkiRideStats(date("2026-12-12"))
                f.server.dayScript["2026-12-13"] = ArrayDeque(listOf(SkiReply(HttpStatusCode.Unauthorized)))
                f.server.tokenScript += tokenReply("access-2")
                f.server.dayReplies["2026-12-13"] = SkiReply(HttpStatusCode.Unauthorized)

                f.service.fetchSkiRideStats()
                f.service.keepLoginAlive()

                f.reporter.reports.single().code shouldBe NotificationCode.SKI_RIDE_STATS_AUTH_FAILED
                f.reporter.resolved.shouldBeEmpty()
            }

            should("use the refresh token in summer and resolve the login issue only") {
                val f = ServiceFixture(now = "2026-07-13T10:00:00Z")
                f.server.tokenScript += tokenReply("access-1", refresh = "refresh-2")

                f.service.keepLoginAlive()

                f.server.tokenCalls shouldHaveSize 1
                f.server.dayCalls.shouldBeEmpty()
                f.reporter.resolved shouldContainExactly
                    listOf(NotificationCode.SKI_RIDE_STATS_AUTH_FAILED to "SKI_RIDE_STATS_AUTH_FAILED")
            }

            should("do nothing when the sync is disabled") {
                val f = ServiceFixture(isEnabled = false)

                f.service.keepLoginAlive()

                f.server.calls.shouldBeEmpty()
            }

            should("report a rejected login, and then do nothing until restart") {
                val f = ServiceFixture()
                f.server.tokenScript += oauthError("invalid_grant")

                f.service.keepLoginAlive()
                f.service.keepLoginAlive()

                f.reporter.reports.single().code shouldBe NotificationCode.SKI_RIDE_STATS_AUTH_FAILED
                f.server.tokenCalls shouldHaveSize 1
            }

            should("report an auth server that fails as a request failure") {
                val f = ServiceFixture()
                f.server.tokenScript += SkiReply(HttpStatusCode.InternalServerError)

                f.service.keepLoginAlive()

                f.reporter.reports.single().code shouldBe NotificationCode.SKI_RIDE_STATS_REQUEST_FAILED
            }
        }

        context("an error that is not an exception") {
            should("not be caught or reported") {
                val f = ServiceFixture()
                f.checkpoints.addOrUpdateCheckpointForSkiRideStats(date("2026-12-12"))
                f.server.dayReplies["2026-12-13"] = failing(AssertionError("out of memory, say"))

                shouldThrow<AssertionError> { f.service.fetchSkiRideStats() }

                f.reporter.reports.shouldBeEmpty()
            }
        }

        context("a private family profile") {
            should(
                "store nothing for the guest and report nothing, and store the day when the profile is public later",
            ) {
                val f = ServiceFixture()
                f.knownSeason31()
                f.checkpoints.addOrUpdateCheckpointForSkiRideStats(date("2026-12-11"))
                f.day("2026-12-12", OLA, PRIVATE_PER)
                f.day("2026-12-13", OLA, PRIVATE_PER)

                f.service.fetchSkiRideStats()

                f.storedRows().map { it.guestId }.distinct() shouldContainExactly listOf("ola")
                f.reporter.reports.shouldBeEmpty()

                f.day("2026-12-12", OLA, DayEntry(1003, 500))
                f.service.fetchSkiRideStats()

                f.storedRows().map { it.guestId } shouldContain "per"
            }
        }

        context("isWithinWinterWindow") {
            should("be true in winter and false in summer, on the Oslo date") {
                ServiceFixture(now = "2026-12-13T10:00:00Z").service.isWithinWinterWindow() shouldBe true
                ServiceFixture(now = "2026-07-13T10:00:00Z").service.isWithinWinterWindow() shouldBe false
                // 05-31 is the last day of the window: the 2 days after it are still open
                ServiceFixture(now = "2026-06-02T10:00:00Z").service.isWithinWinterWindow() shouldBe true
                ServiceFixture(now = "2026-06-03T10:00:00Z").service.isWithinWinterWindow() shouldBe false
                // 23:30 UTC on 31 October is already 1 November in Oslo
                ServiceFixture(now = "2026-10-31T23:30:00Z").service.isWithinWinterWindow() shouldBe true
            }
        }

        context("the initial load") {
            val periods = periodsJson(
                Triple(15, "Winter", listOf("2019-02-01")),
                Triple(30, "Summer", listOf("2026-07-20")),
                Triple(31, "Winter", listOf("2026-12-05", "2026-12-04", "2026-12-13")),
            )

            should("do nothing and be done when the sync is disabled") {
                val f = ServiceFixture(isEnabled = false)

                f.service.fetchHistory() shouldBe true

                f.server.calls.shouldBeEmpty()
            }

            should("store the seasons, walk the winter days in order and set the checkpoint") {
                val f = ServiceFixture()
                f.server.periodsScript += jsonReply(periods)
                f.day("2026-12-04", OLA)
                f.day("2026-12-05", OLA, KARI)
                f.day("2026-12-13", OLA, isFrozen = false)

                f.service.fetchHistory() shouldBe true

                f.server.dayCalls shouldContainExactly listOf("2026-12-04", "2026-12-05", "2026-12-13")
                f.pauses shouldHaveSize 2
                f.seasonRepository.all().map { it.id } shouldContainExactly listOf(15, 30, 31)
                f.storedRows() shouldHaveSize 4
                f.checkpoints.checkpointForSkiRideStats() shouldBe date("2026-12-05")
                // The seasons came with the list, so no second periods call
                f.server.periodsCalls shouldBe 1
                f.reporter.resolved.map { it.second } shouldContainAll ALL_FETCH_CODES.map { it.name }
            }

            should("fetch a listed day outside the winter window, like an early opening") {
                val f = ServiceFixture()
                f.server.periodsScript += jsonReply(periodsJson(Triple(31, "Winter", listOf("2026-10-26"))))
                f.day("2026-10-26", OLA)

                f.service.fetchHistory() shouldBe true

                f.server.dayCalls shouldContainExactly listOf("2026-10-26")
                f.storedRows() shouldHaveSize 1
                f.checkpoints.checkpointForSkiRideStats() shouldBe date("2026-10-26")
            }

            should("resume after the checkpoint, so a restart walks only the days that are left") {
                val f = ServiceFixture()
                f.server.periodsScript += jsonReply(periods)
                f.checkpoints.addOrUpdateCheckpointForSkiRideStats(date("2026-12-04"))
                f.day("2026-12-05", OLA)
                f.day("2026-12-13", OLA, isFrozen = false)

                f.service.fetchHistory() shouldBe true

                f.server.dayCalls shouldContainExactly listOf("2026-12-05", "2026-12-13")
            }

            should("be done when the walk ends with a day that is not final") {
                val f = ServiceFixture()
                f.server.periodsScript += jsonReply(periodsJson(Triple(31, "Winter", listOf("2026-12-13"))))
                f.day("2026-12-13", OLA, isFrozen = false)

                f.service.fetchHistory() shouldBe true

                f.checkpoints.checkpointForSkiRideStats().shouldBeNull()
            }

            should("keep the checkpoint of the finished days when a day fails, and report false") {
                val f = ServiceFixture()
                f.server.periodsScript += jsonReply(periods)
                f.day("2026-12-04", OLA)
                f.server.dayReplies["2026-12-05"] = SkiReply(HttpStatusCode.Forbidden)

                f.service.fetchHistory() shouldBe false

                f.checkpoints.checkpointForSkiRideStats() shouldBe date("2026-12-04")
                f.reporter.reports.single().code shouldBe NotificationCode.SKI_RIDE_STATS_REQUEST_FAILED
            }

            should("report false and an issue when the periods call fails") {
                val f = ServiceFixture()
                f.server.periodsScript += SkiReply(HttpStatusCode.Forbidden)

                f.service.fetchHistory() shouldBe false

                f.reporter.reports.single().code shouldBe NotificationCode.SKI_RIDE_STATS_REQUEST_FAILED
                f.server.dayCalls.shouldBeEmpty()
            }

            should("report false without a call when the login is blocked") {
                val f = ServiceFixture()
                f.server.tokenScript += oauthError("invalid_grant")
                f.checkpoints.addOrUpdateCheckpointForSkiRideStats(date("2026-12-12"))
                f.service.fetchSkiRideStats()
                val callsBefore = f.server.calls.size

                f.service.fetchHistory() shouldBe false

                f.server.calls shouldHaveSize callsBefore
            }
        }
    })
