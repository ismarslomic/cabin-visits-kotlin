package no.slomic.smarthytte.skirides

/** Keeps the refresh token of the ski resort app login across restarts. The token is a secret: never log it. */
interface SkiRideTokenRepository {
    suspend fun findRefreshToken(): String?

    suspend fun saveRefreshToken(refreshToken: String)

    suspend fun deleteRefreshToken()
}
