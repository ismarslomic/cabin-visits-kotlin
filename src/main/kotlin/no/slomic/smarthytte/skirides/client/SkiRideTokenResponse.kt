package no.slomic.smarthytte.skirides.client

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Answer of the token endpoint to a refresh token grant. Both tokens are secrets. */
@Serializable
data class SkiRideTokenResponse(
    @SerialName("access_token") val accessToken: String,
    @SerialName("refresh_token") val refreshToken: String? = null,
    @SerialName("expires_in") val expiresIn: Long,
) {
    // A data class would print the tokens in toString
    override fun toString(): String = "SkiRideTokenResponse(expiresIn=$expiresIn)"
}

/** Error body of the token endpoint, for example `invalid_grant`. */
@Serializable
data class SkiRideErrorResponse(val error: String? = null)
