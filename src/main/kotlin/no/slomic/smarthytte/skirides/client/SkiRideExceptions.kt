package no.slomic.smarthytte.skirides.client

/**
 * The login to the ski resort app API does not work and retrying will not fix it: a rejected or revoked refresh token,
 * a rejected client, an access token that is refused right after it was renewed. The owner has to act. The message
 * never contains tokens.
 */
class SkiRideAuthException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/** A request to the ski resort app API failed (server error, network, unexpected status). Retrying later may work. */
class SkiRideRequestException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)
