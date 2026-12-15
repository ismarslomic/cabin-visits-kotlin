package no.slomic.smarthytte.properties

import com.sksamuel.hoplite.Masked

data class SkiRideStatsPropertiesHolder(val skiRideStats: SkiRideStatsProperties)

/**
 * The ski resort app API (drop height per day of the family). Hosts, paths and the secrets are configuration and have
 * no default value that points to a real service, so the application starts without them and the sync is off.
 */
data class SkiRideStatsProperties(
    val sync: SkiRideSyncProperties,
    val api: SkiRideApiProperties,
    val auth: SkiRideAuthProperties,
    val appHeaders: SkiRideAppHeadersProperties,
    val window: SkiRideWindowProperties,
    val initialLoad: SkiRideInitialLoadProperties,
)

/**
 * @property enabled switch for the regular sync and the initial load
 * @property frequencyMinutes time between two passes of the regular sync
 * @property profiles comma separated `profileId:guestId` entries: the profiles of the family and the guest of each
 */
data class SkiRideSyncProperties(val enabled: Boolean, val frequencyMinutes: Int, val profiles: String)

/**
 * @property baseUrl host and base path of the API
 * @property dayPath path of the leaderboard of one day, with `{date}` for the date
 * @property periodsPath path of the list of seasons, weeks and days
 */
data class SkiRideApiProperties(val baseUrl: String, val dayPath: String, val periodsPath: String)

/**
 * The login is a refresh token grant of a public client, so there is no client secret.
 *
 * @property baseUrl host of the auth server
 * @property tokenPath path of the token endpoint
 * @property refreshToken the first refresh token, used only while the token table is empty. A secret
 * @property scope the scope the app sends with a refresh, space separated. Left out of the request when blank
 */
data class SkiRideAuthProperties(
    val baseUrl: String,
    val tokenPath: String,
    val clientId: String,
    val refreshToken: Masked,
    val scope: String = "",
) {
    override fun toString(): String = "SkiRideAuthProperties(baseUrl=$baseUrl, tokenPath=$tokenPath)"
}

/** @property instanceId the app instance id header, a secret */
data class SkiRideAppHeadersProperties(val instanceId: Masked, val userAgent: String, val appVersion: String) {
    override fun toString(): String = "SkiRideAppHeadersProperties(appVersion=$appVersion)"
}

/** The winter window as month-day, `MM-dd`. Start after end means it wraps over New Year. */
data class SkiRideWindowProperties(val winterStart: String, val winterEnd: String)

/** @property fromSeasonId first season of the initial load */
data class SkiRideInitialLoadProperties(val fromSeasonId: Int)
