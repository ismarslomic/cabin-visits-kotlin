package no.slomic.smarthytte

import no.slomic.smarthytte.auth.ApiKeyConfig
import no.slomic.smarthytte.auth.AppUserService
import no.slomic.smarthytte.auth.CloudflareAccessConfig
import no.slomic.smarthytte.guests.GuestAdminService
import no.slomic.smarthytte.guests.GuestAvatarService
import no.slomic.smarthytte.guests.GuestProfileService
import no.slomic.smarthytte.guests.GuestQueryService
import no.slomic.smarthytte.notifications.NotificationService
import no.slomic.smarthytte.notifications.SqliteNotificationRepository
import no.slomic.smarthytte.reservations.ReservationService
import no.slomic.smarthytte.skirides.SkiRideStatsQueryService
import no.slomic.smarthytte.skirides.SqliteSkiRideDayStatRepository
import no.slomic.smarthytte.skirides.SqliteSkiRideSeasonRepository
import no.slomic.smarthytte.statistics.StatsService

/**
 * Everything [configureApiRoutes] needs, used by production code and tests. A route group that needs a new service
 * adds a property here, so the call sites do not change.
 */
class ApiDependencies(
    val guestQueryService: GuestQueryService,
    val guestAvatarService: GuestAvatarService,
    val guestProfileService: GuestProfileService,
    val guestAdminService: GuestAdminService,
    val statsService: StatsService,
    val reservationService: ReservationService,
    val appUserService: AppUserService,
    val cloudflareAccess: CloudflareAccessConfig?,
    val apiKeys: ApiKeyConfig = ApiKeyConfig(emptyMap()),
    val notificationService: NotificationService = NotificationService(SqliteNotificationRepository()),
    val skiRideStatsQueryService: SkiRideStatsQueryService = SkiRideStatsQueryService(
        dayStatRepository = SqliteSkiRideDayStatRepository(),
        seasonRepository = SqliteSkiRideSeasonRepository(),
        guestQueryService = guestQueryService,
    ),
)
