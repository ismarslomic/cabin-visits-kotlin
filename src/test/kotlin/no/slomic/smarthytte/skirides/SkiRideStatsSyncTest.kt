package no.slomic.smarthytte.skirides

import com.sksamuel.hoplite.Masked
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.ShouldSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.LocalDate
import no.slomic.smarthytte.auth.testGuest
import no.slomic.smarthytte.guests.GuestQueryService
import no.slomic.smarthytte.guests.SqliteGuestRepository
import no.slomic.smarthytte.notifications.RecordingTechnicalNotifier
import no.slomic.smarthytte.properties.SkiRideApiProperties
import no.slomic.smarthytte.properties.SkiRideAppHeadersProperties
import no.slomic.smarthytte.properties.SkiRideAuthProperties
import no.slomic.smarthytte.properties.SkiRideInitialLoadProperties
import no.slomic.smarthytte.properties.SkiRideStatsProperties
import no.slomic.smarthytte.properties.SkiRideSyncProperties
import no.slomic.smarthytte.properties.SkiRideWindowProperties
import no.slomic.smarthytte.sync.checkpoint.SqliteSyncCheckpointRepository
import no.slomic.smarthytte.sync.checkpoint.SyncCheckpointService
import no.slomic.smarthytte.utils.TestDbSetup
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private val OLA = DayEntry(1001, 3682)

private fun fetchSkiRideStats(
    isEnabled: Boolean = true,
    isDaytime: Boolean = true,
    isWithinReservationWindow: Boolean = true,
    isWithinWinterWindow: Boolean = true,
) = shouldFetchSkiRideStats(
    isEnabled = isEnabled,
    isDaytime = isDaytime,
    isWithinReservationWindow = isWithinReservationWindow,
    isWithinWinterWindow = isWithinWinterWindow,
)

private suspend fun waitUntil(condition: suspend () -> Boolean) = withTimeout(10.seconds) {
    while (!condition()) delay(10)
}

private fun properties(isEnabled: Boolean, profiles: String = "1001:ola") = SkiRideStatsProperties(
    sync = SkiRideSyncProperties(enabled = isEnabled, frequencyMinutes = 15, profiles = profiles),
    api = SkiRideApiProperties("https://api.example.test", "/ski/day/{date}", "/ski/periods"),
    auth = SkiRideAuthProperties("https://auth.example.test", "/oauth/token", "client-1", Masked("")),
    appHeaders = SkiRideAppHeadersProperties(Masked(""), "", ""),
    window = SkiRideWindowProperties("11-01", "05-31"),
    initialLoad = SkiRideInitialLoadProperties(17),
)

class SkiRideStatsSyncTest :
    ShouldSpec({
        val testDbSetup = TestDbSetup()

        beforeEach {
            testDbSetup.setupDb()
            val guests = SqliteGuestRepository()
            listOf("ola", "kari", "per").forEach { guests.addOrUpdate(testGuest(it)) }
        }
        afterEach { testDbSetup.teardownDb() }

        context("launchSkiRideStatsSync") {
            fun withLoop(
                f: ServiceFixture,
                isDaytime: Boolean = true,
                isInReservationWindow: Boolean = true,
                block: suspend () -> Unit,
            ) {
                val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
                try {
                    scope.launchSkiRideStatsSync(
                        service = f.service,
                        frequency = 20.milliseconds,
                        isDaytime = { isDaytime },
                        isWithinReservationWindow = { isInReservationWindow },
                    )
                    runBlocking { block() }
                } finally {
                    scope.cancel()
                }
            }

            should("load the history first and then run the regular passes") {
                val f = ServiceFixture()
                f.server.periodsScript += jsonReply(periodsJson(Triple(31, "Winter", listOf("2026-12-05"))))
                f.day("2026-12-05", OLA)
                f.day("2026-12-13", OLA, isFrozen = false)

                withLoop(f) {
                    waitUntil { f.server.dayCalls.contains("2026-12-13") }
                }

                // The history walked 12-05 first, the regular pass then walked from the day after the checkpoint
                f.server.dayCalls.first() shouldBe "2026-12-05"
                (f.checkpoints.checkpointForSkiRideStats()!! >= LocalDate(2026, 12, 5)) shouldBe true
            }

            should("keep the login alive in the loop even when no pass runs") {
                val f = ServiceFixture()
                f.server.periodsScript += jsonReply(periodsJson(Triple(31, "Winter", listOf("2026-12-05"))))
                f.day("2026-12-05", OLA)

                withLoop(f, isDaytime = false, isInReservationWindow = false) {
                    waitUntil { f.server.tokenCalls.isNotEmpty() }
                    delay(100)
                }

                // The history needed one renewal, the keep-alive added none within 24 hours
                f.server.tokenCalls shouldHaveSize 1
            }

            should("not run the regular pass at night, but still load the history") {
                val f = ServiceFixture()
                f.server.periodsScript += jsonReply(periodsJson(Triple(31, "Winter", listOf("2026-12-05"))))
                f.day("2026-12-05", OLA)

                withLoop(f, isDaytime = false) {
                    waitUntil { f.checkpoints.checkpointForSkiRideStats() == LocalDate(2026, 12, 5) }
                    delay(100)
                }

                f.server.dayCalls shouldContainExactly listOf("2026-12-05")
            }

            should("not run the regular pass outside the reservation window") {
                val f = ServiceFixture()
                f.server.periodsScript += jsonReply(periodsJson(Triple(31, "Winter", listOf("2026-12-05"))))
                f.day("2026-12-05", OLA)

                withLoop(f, isInReservationWindow = false) {
                    waitUntil { f.checkpoints.checkpointForSkiRideStats() == LocalDate(2026, 12, 5) }
                    delay(100)
                }

                f.server.dayCalls shouldContainExactly listOf("2026-12-05")
            }

            should("try the history again until it succeeds and run no regular pass before that") {
                val f = ServiceFixture()
                f.server.periodsScript += SkiReply(HttpStatusCode.Forbidden)
                f.server.periodsScript += jsonReply(periodsJson(Triple(31, "Winter", listOf("2026-12-05"))))
                f.day("2026-12-05", OLA)

                withLoop(f) {
                    waitUntil { f.checkpoints.checkpointForSkiRideStats() != null }
                }

                f.server.periodsCalls shouldBe 2
                f.server.dayCalls.first() shouldBe "2026-12-05"
            }

            should("do nothing when the sync is disabled") {
                val f = ServiceFixture(isEnabled = false)

                withLoop(f) { delay(150) }

                f.server.calls shouldContainExactly emptyList()
            }
        }

        context("createSkiRideStatsService") {
            val dependencies = {
                Triple(
                    FakeSkiRideServer().httpClient,
                    SyncCheckpointService(SqliteSyncCheckpointRepository()),
                    GuestQueryService(SqliteGuestRepository()),
                )
            }

            should("build the service of a disabled sync without checking the guests") {
                val (httpClient, checkpoints, guests) = dependencies()

                val service = createSkiRideStatsService(
                    properties(isEnabled = false, profiles = "1001:nobody"),
                    httpClient,
                    checkpoints,
                    RecordingTechnicalNotifier(),
                    guests,
                )

                service.isEnabled shouldBe false
            }

            should("build the service of an enabled sync with known guests") {
                val (httpClient, checkpoints, guests) = dependencies()

                val service = createSkiRideStatsService(
                    properties(isEnabled = true),
                    httpClient,
                    checkpoints,
                    RecordingTechnicalNotifier(),
                    guests,
                )

                service.isEnabled shouldBe true
            }

            should("fail the start when an enabled sync has a profile of an unknown guest") {
                val (httpClient, checkpoints, guests) = dependencies()

                shouldThrow<IllegalArgumentException> {
                    createSkiRideStatsService(
                        properties(isEnabled = true, profiles = "1001:nobody"),
                        httpClient,
                        checkpoints,
                        RecordingTechnicalNotifier(),
                        guests,
                    )
                }
            }

            should("fail the start for an invalid configuration, also when the sync is disabled") {
                val (httpClient, checkpoints, guests) = dependencies()

                shouldThrow<IllegalArgumentException> {
                    createSkiRideStatsService(
                        properties(isEnabled = false, profiles = "not-a-profile"),
                        httpClient,
                        checkpoints,
                        RecordingTechnicalNotifier(),
                        guests,
                    )
                }
            }
        }

        context("shouldFetchSkiRideStats") {
            should("fetch when the sync is on, in the daytime, inside both windows") {
                fetchSkiRideStats() shouldBe true
            }

            should("not fetch when the sync is off") {
                fetchSkiRideStats(isEnabled = false) shouldBe false
            }

            should("not fetch at night") {
                fetchSkiRideStats(isDaytime = false) shouldBe false
            }

            should("not fetch outside the reservation window") {
                fetchSkiRideStats(isWithinReservationWindow = false) shouldBe false
            }

            should("not fetch outside the winter window") {
                fetchSkiRideStats(isWithinWinterWindow = false) shouldBe false
            }
        }
    })
