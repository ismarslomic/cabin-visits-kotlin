package no.slomic.smarthytte.skirides

import com.sksamuel.hoplite.Masked
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.ShouldSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import kotlinx.datetime.LocalDate
import no.slomic.smarthytte.auth.testGuest
import no.slomic.smarthytte.guests.GuestQueryService
import no.slomic.smarthytte.guests.SqliteGuestRepository
import no.slomic.smarthytte.properties.SkiRideApiProperties
import no.slomic.smarthytte.properties.SkiRideAppHeadersProperties
import no.slomic.smarthytte.properties.SkiRideAuthProperties
import no.slomic.smarthytte.properties.SkiRideInitialLoadProperties
import no.slomic.smarthytte.properties.SkiRideStatsProperties
import no.slomic.smarthytte.properties.SkiRideSyncProperties
import no.slomic.smarthytte.properties.SkiRideWindowProperties
import no.slomic.smarthytte.utils.TestDbSetup
import java.time.MonthDay
import kotlin.time.Duration.Companion.milliseconds

private const val HOST = "https://host.example.test"

@Suppress("LongParameterList")
private fun properties(
    enabled: Boolean = true,
    frequencyMinutes: Int = 15,
    profiles: String = "1001:ola",
    winterStart: String = "11-01",
    winterEnd: String = "05-31",
    apiBaseUrl: String = HOST,
    dayPath: String = "/day/{date}",
    clientId: String = "client",
) = SkiRideStatsProperties(
    sync = SkiRideSyncProperties(enabled = enabled, frequencyMinutes = frequencyMinutes, profiles = profiles),
    api = SkiRideApiProperties(apiBaseUrl, dayPath, "/periods"),
    auth = SkiRideAuthProperties(HOST, "/token", clientId, Masked("")),
    appHeaders = SkiRideAppHeadersProperties(Masked(""), "", ""),
    window = SkiRideWindowProperties(winterStart, winterEnd),
    initialLoad = SkiRideInitialLoadProperties(fromSeasonId = 17),
)

class SkiRideStatsConfigTest :
    ShouldSpec({
        context("WinterWindow") {
            val wrapping = parseWinterWindow("11-01", "05-31")
            val withinYear = parseWinterWindow("03-01", "03-31")

            should("contain the days from the start over New Year to the end, both ends included") {
                (LocalDate(2026, 11, 1) in wrapping) shouldBe true
                (LocalDate(2026, 12, 31) in wrapping) shouldBe true
                (LocalDate(2027, 1, 1) in wrapping) shouldBe true
                (LocalDate(2027, 5, 31) in wrapping) shouldBe true
            }

            should("not contain the summer days when it wraps over New Year") {
                (LocalDate(2026, 10, 31) in wrapping) shouldBe false
                (LocalDate(2027, 6, 1) in wrapping) shouldBe false
                (LocalDate(2026, 8, 15) in wrapping) shouldBe false
            }

            should("work for a window inside one year, both ends included") {
                (LocalDate(2026, 3, 1) in withinYear) shouldBe true
                (LocalDate(2026, 3, 15) in withinYear) shouldBe true
                (LocalDate(2026, 3, 31) in withinYear) shouldBe true
                (LocalDate(2026, 2, 28) in withinYear) shouldBe false
                (LocalDate(2026, 4, 1) in withinYear) shouldBe false
                (LocalDate(2026, 12, 15) in withinYear) shouldBe false
            }

            should("handle a leap day") {
                (LocalDate(2028, 2, 29) in wrapping) shouldBe true
            }

            should("reject a start that equals the end") {
                shouldThrow<IllegalArgumentException> { parseWinterWindow("11-01", "11-01") }
            }

            should("parse the ends as month and day") {
                wrapping.start shouldBe MonthDay.of(11, 1)
                wrapping.end shouldBe MonthDay.of(5, 31)
            }

            should("reject a value that is not a month and day, and name the variable") {
                shouldThrow<IllegalArgumentException> { parseWinterWindow("november", "05-31") }
                    .message shouldContain "SKI_RIDE_STATS_WINTER_START"
                shouldThrow<IllegalArgumentException> { parseWinterWindow("11-01", "13-01") }
                    .message shouldContain "SKI_RIDE_STATS_WINTER_END"
            }
        }

        context("parseProfiles") {
            should("read profileId:guestId entries, ignoring spaces and empty entries") {
                parseProfiles(" 1001:ola.nordmann , 1002:kari.nordmann,, ") shouldBe
                    mapOf(1001L to "ola.nordmann", 1002L to "kari.nordmann")
            }

            should("give no profile for a blank value") {
                parseProfiles("") shouldBe emptyMap()
                parseProfiles("  ") shouldBe emptyMap()
            }

            should("reject an entry without a number, without a guest id or without a colon") {
                shouldThrow<IllegalArgumentException> { parseProfiles("abc:ola") }
                shouldThrow<IllegalArgumentException> { parseProfiles("1001:") }
                shouldThrow<IllegalArgumentException> { parseProfiles("1001") }
            }

            should("reject a profile or a guest that appears twice") {
                shouldThrow<IllegalArgumentException> { parseProfiles("1001:ola,1001:kari") }
                    .message shouldContain "profile id"
                shouldThrow<IllegalArgumentException> { parseProfiles("1001:ola,1002:ola") }
                    .message shouldContain "guest id"
            }
        }

        context("toSyncSettings") {
            should("parse the profiles and the window and keep the other values") {
                val settings = properties(profiles = "1001:ola").toSyncSettings()

                settings.isEnabled shouldBe true
                settings.familyProfiles shouldBe mapOf(1001L to "ola")
                settings.winterWindow.start shouldBe MonthDay.of(11, 1)
                settings.initialLoadFromSeasonId shouldBe 17
            }

            should("use the system clock and a real pause by default") {
                val settings = properties().toSyncSettings()

                settings.pause(1.milliseconds)
                settings.clock.now().toEpochMilliseconds() shouldNotBe 0
            }

            should("accept empty hosts, paths and profiles while the sync is off") {
                val settings = properties(
                    enabled = false,
                    profiles = "",
                    apiBaseUrl = "",
                    dayPath = "",
                    clientId = "",
                ).toSyncSettings()

                settings.isEnabled shouldBe false
            }

            should("reject a sync that is on with an empty host, client id or profile list, and name each") {
                shouldThrow<IllegalArgumentException> {
                    properties(apiBaseUrl = " ", clientId = "", profiles = "").toSyncSettings()
                }.message.let {
                    it shouldContain "SKI_RIDE_STATS_API_BASE_URL"
                    it shouldContain "SKI_RIDE_STATS_CLIENT_ID"
                    it shouldContain "SKI_RIDE_STATS_PROFILES"
                }
            }

            should("reject a day path without the date placeholder") {
                shouldThrow<IllegalArgumentException> { properties(dayPath = "/day").toSyncSettings() }
                    .message shouldContain "{date}"
            }

            should("reject a frequency below one minute, which would make the loop spin") {
                shouldThrow<IllegalArgumentException> { properties(frequencyMinutes = 0).toSyncSettings() }
                    .message shouldContain "SKI_RIDE_STATS_SYNC_FREQ_MINUTES"
            }

            should("reject an invalid winter window") {
                shouldThrow<IllegalArgumentException> {
                    properties(winterStart = "05-31", winterEnd = "05-31").toSyncSettings()
                }
            }
        }

        context("requireKnownGuests") {
            val testDbSetup = TestDbSetup()

            beforeEach { testDbSetup.setupDb() }
            afterEach { testDbSetup.teardownDb() }

            should("accept profiles of existing guests") {
                val guestRepository = SqliteGuestRepository()
                guestRepository.addOrUpdate(testGuest("ola"))

                requireKnownGuests(mapOf(1001L to "ola"), GuestQueryService(guestRepository))
            }

            should("accept no profiles") {
                requireKnownGuests(emptyMap(), GuestQueryService(SqliteGuestRepository()))
            }

            should("fail with the unknown guest ids") {
                val guestRepository = SqliteGuestRepository()
                guestRepository.addOrUpdate(testGuest("ola"))

                shouldThrow<IllegalArgumentException> {
                    requireKnownGuests(mapOf(1001L to "ola", 1002L to "nobody"), GuestQueryService(guestRepository))
                }.message shouldContain "nobody"
            }
        }
    })
