package no.slomic.smarthytte.skirides

import kotlinx.coroutines.delay
import kotlinx.datetime.LocalDate
import no.slomic.smarthytte.guests.GuestQueryService
import no.slomic.smarthytte.properties.SkiRideStatsProperties
import no.slomic.smarthytte.skirides.client.DATE_PLACEHOLDER
import java.time.DateTimeException
import java.time.MonthDay
import kotlin.time.Clock
import kotlin.time.Duration

/**
 * The winter days of a year as month-day, so only the days of the winter are fetched. [start] after [end] means the
 * window wraps over New Year (`11-01` to `05-31`). Both ends are inside the window.
 */
class WinterWindow(val start: MonthDay, val end: MonthDay) {
    init {
        require(start != end) { "The winter window starts and ends on the same day: $start" }
    }

    operator fun contains(date: LocalDate): Boolean {
        val monthDay = MonthDay.of(date.month.ordinal + 1, date.day)
        val wrapsNewYear = start > end
        return if (wrapsNewYear) monthDay >= start || monthDay <= end else monthDay >= start && monthDay <= end
    }
}

/**
 * What the sync needs from the configuration, parsed and checked. Time and pacing are in here so a test controls them:
 * [clock] gives the date of today and [pause] waits between two calls to the API.
 *
 * @property familyProfiles profile id of the API to the id of the guest, only these profiles are stored
 */
class SkiRideSyncSettings(
    val isEnabled: Boolean,
    val familyProfiles: Map<Long, String>,
    val winterWindow: WinterWindow,
    val initialLoadFromSeasonId: Int,
    val clock: Clock = Clock.System,
    val pause: suspend (Duration) -> Unit = { delay(it) },
)

/**
 * Reads and checks the configuration.
 *
 * @throws IllegalArgumentException with a message that names the variable, when a value is not valid
 */
fun SkiRideStatsProperties.toSyncSettings(
    clock: Clock = Clock.System,
    pause: suspend (Duration) -> Unit = { delay(it) },
): SkiRideSyncSettings {
    require(sync.frequencyMinutes >= 1) { "SKI_RIDE_STATS_SYNC_FREQ_MINUTES must be at least 1" }
    if (sync.enabled) requireComplete()
    return SkiRideSyncSettings(
        isEnabled = sync.enabled,
        familyProfiles = parseProfiles(sync.profiles),
        winterWindow = parseWinterWindow(window.winterStart, window.winterEnd),
        initialLoadFromSeasonId = initialLoad.fromSeasonId,
        clock = clock,
        pause = pause,
    )
}

/** Fails when the sync is on and a host, a path, the client id or the profiles are missing, not on every call. */
private fun SkiRideStatsProperties.requireComplete() {
    val missing = mapOf(
        "SKI_RIDE_STATS_API_BASE_URL" to api.baseUrl,
        "SKI_RIDE_STATS_AUTH_BASE_URL" to auth.baseUrl,
        "SKI_RIDE_STATS_TOKEN_PATH" to auth.tokenPath,
        "SKI_RIDE_STATS_DAY_PATH" to api.dayPath,
        "SKI_RIDE_STATS_PERIODS_PATH" to api.periodsPath,
        "SKI_RIDE_STATS_CLIENT_ID" to auth.clientId,
        "SKI_RIDE_STATS_PROFILES" to sync.profiles,
    ).filterValues { it.isBlank() }.keys

    require(missing.isEmpty()) { "The ski ride stats sync is on, but these are empty: ${missing.joinToString()}" }
    require(DATE_PLACEHOLDER in api.dayPath) { "SKI_RIDE_STATS_DAY_PATH must contain $DATE_PLACEHOLDER" }
}

/**
 * Parses `profileId:guestId,profileId:guestId`. Blank means no profile. A profile or a guest may appear once.
 *
 * @throws IllegalArgumentException when an entry is not `profileId:guestId` or an id is used twice
 */
fun parseProfiles(text: String): Map<Long, String> {
    val entries = text.split(',').map { it.trim() }.filter { it.isNotEmpty() }.map(::parseProfile)

    require(entries.map { it.first }.toSet().size == entries.size) {
        "SKI_RIDE_STATS_PROFILES has a profile id more than once"
    }
    require(entries.map { it.second }.toSet().size == entries.size) {
        "SKI_RIDE_STATS_PROFILES has a guest id more than once"
    }
    return entries.toMap()
}

private fun parseProfile(entry: String): Pair<Long, String> {
    val profileId = entry.substringBefore(':').toLongOrNull()
    val guestId = entry.substringAfter(':', missingDelimiterValue = "").trim()

    require(profileId != null && guestId.isNotEmpty()) {
        "SKI_RIDE_STATS_PROFILES must be profileId:guestId entries separated by commas"
    }
    return profileId to guestId
}

/**
 * @throws IllegalArgumentException when [start] or [end] is not `MM-dd`, or they are the same day
 */
fun parseWinterWindow(start: String, end: String): WinterWindow =
    WinterWindow(parseMonthDay(start, "SKI_RIDE_STATS_WINTER_START"), parseMonthDay(end, "SKI_RIDE_STATS_WINTER_END"))

private fun parseMonthDay(text: String, variable: String): MonthDay = try {
    MonthDay.parse("--${text.trim()}")
} catch (_: DateTimeException) {
    throw IllegalArgumentException("$variable must be a month and day as MM-dd, for example 11-01")
}

/**
 * Fails when a configured profile points to a guest that does not exist, instead of a foreign key failure on every
 * write later.
 *
 * @throws IllegalArgumentException with the unknown guest ids
 */
suspend fun requireKnownGuests(profiles: Map<Long, String>, guestQueryService: GuestQueryService) {
    val knownIds = guestQueryService.allGuests().map { it.id }.toSet()
    val unknown = profiles.values.filterNot { it in knownIds }

    require(unknown.isEmpty()) { "SKI_RIDE_STATS_PROFILES refers to unknown guests: ${unknown.joinToString()}" }
}
