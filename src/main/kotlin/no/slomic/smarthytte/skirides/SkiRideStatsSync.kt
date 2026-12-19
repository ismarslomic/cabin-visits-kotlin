package no.slomic.smarthytte.skirides

import io.ktor.client.HttpClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import no.slomic.smarthytte.common.runCatchingLogged
import no.slomic.smarthytte.guests.GuestQueryService
import no.slomic.smarthytte.notifications.TechnicalNotifier
import no.slomic.smarthytte.properties.SkiRideStatsProperties
import no.slomic.smarthytte.skirides.client.SkiRideAuthService
import no.slomic.smarthytte.skirides.client.SkiRideStatsClient
import no.slomic.smarthytte.sync.checkpoint.SyncCheckpointService
import kotlin.time.Duration

/**
 * Builds the service from the configuration. The values are checked here, so a wrong winter window or profile list
 * stops the start with a clear message. The guests of the profiles are only checked when the sync is on, because the
 * application must start without any ski ride configuration.
 *
 * @throws IllegalArgumentException when the configuration is not valid or a profile points to an unknown guest
 */
fun createSkiRideStatsService(
    properties: SkiRideStatsProperties,
    httpClient: HttpClient,
    syncCheckpointService: SyncCheckpointService,
    technicalNotifier: TechnicalNotifier,
    guestQueryService: GuestQueryService,
): SkiRideStatsService {
    val settings = properties.toSyncSettings()
    if (settings.isEnabled) {
        runBlocking { requireKnownGuests(settings.familyProfiles, guestQueryService) }
    }

    val authService = SkiRideAuthService(
        httpClient = httpClient,
        tokenRepository = SqliteSkiRideTokenRepository(),
        auth = properties.auth,
    )
    val client = SkiRideStatsClient(
        httpClient = httpClient,
        authService = authService,
        api = properties.api,
        appHeaders = properties.appHeaders,
    )

    return SkiRideStatsService(
        client = client,
        dayStatRepository = SqliteSkiRideDayStatRepository(),
        seasonRepository = SqliteSkiRideSeasonRepository(),
        syncCheckpointService = syncCheckpointService,
        technicalNotifier = technicalNotifier,
        settings = settings,
    )
}

/**
 * The ski ride stats task: one loop in one coroutine. The initial load ([SkiRideStatsService.fetchHistory]) is the
 * first thing it does, before any regular pass, so the two never move the checkpoint at the same time. It is not part
 * of the initial load of the application, which runs before the routes start, because the history takes about 14
 * minutes to load. It is tried again at every pass until the periods list has been walked once.
 *
 * The login is kept alive every loop, which uses the refresh token once a day at most, see
 * [SkiRideStatsService.keepLoginAlive].
 *
 * The regular pass only runs when [shouldFetchSkiRideStats] says so. [isWithinReservationWindow] is a function because
 * the reservation service is not a dependency of this package.
 */
fun CoroutineScope.launchSkiRideStatsSync(
    service: SkiRideStatsService,
    frequency: Duration,
    isDaytime: () -> Boolean,
    isWithinReservationWindow: suspend () -> Boolean,
): Job = launch {
    var isHistoryLoaded = false
    while (isActive) {
        runCatchingLogged("Fetch ski ride stats") {
            if (!isHistoryLoaded) isHistoryLoaded = service.fetchHistory()

            val shouldFetch = shouldFetchSkiRideStats(
                isEnabled = service.isEnabled,
                isDaytime = isDaytime(),
                isWithinReservationWindow = isWithinReservationWindow(),
                isWithinWinterWindow = service.isWithinWinterWindow(),
            )
            if (isHistoryLoaded && shouldFetch) service.fetchSkiRideStats()
            service.keepLoginAlive()
        }
        delay(frequency)
    }
}

/**
 * The regular pass runs when the sync is on, in the daytime, inside the reservation window and inside the winter window
 * (both reach `FINAL_AFTER_DAYS` days past their end, see [SkiRideStatsService]). The initial load does not use this:
 * it runs once at any time.
 */
internal fun shouldFetchSkiRideStats(
    isEnabled: Boolean,
    isDaytime: Boolean,
    isWithinReservationWindow: Boolean,
    isWithinWinterWindow: Boolean,
): Boolean = isEnabled && isDaytime && isWithinReservationWindow && isWithinWinterWindow
