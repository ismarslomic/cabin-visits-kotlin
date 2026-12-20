package no.slomic.smarthytte.notifications

import io.ktor.openapi.JsonSchema
import kotlinx.serialization.Serializable

/** The kind of resource a notification points to. The client maps it to its own route. */
enum class NotificationTargetType {
    /** A vehicle trip, found through `GET /api/reservations/vehicle-trips` or inside a reservation. */
    VEHICLE_TRIPS,

    /** A reservation, `GET /api/reservations/{id}`. */
    RESERVATIONS,

    /** The ski ride statistics, `GET /api/stats/ski-rides`. */
    SKI_RIDE_STATS,
}

/**
 * Where a client can take the user from a notification. Never a URL: the client owns its routes. The combinations the
 * backend produces are `VEHICLE_TRIPS` + id, `RESERVATIONS` + id and `SKI_RIDE_STATS` + null id.
 */
@Serializable
data class NotificationTarget(
    @JsonSchema.Description(
        "The kind of resource. The client maps it to its own route. VEHICLE_TRIPS and RESERVATIONS always come " +
            "with an id (a specific trip or reservation). SKI_RIDE_STATS is the ski statistics page and never has " +
            "an id.",
    )
    @JsonSchema.Example("\"VEHICLE_TRIPS\"")
    val type: NotificationTargetType,
    @JsonSchema.Description(
        "Identifier of the trip or reservation. Set for VEHICLE_TRIPS and RESERVATIONS, null for SKI_RIDE_STATS, " +
            "which has no specific resource. The resource may have been deleted since the notification was " +
            "created, so the client must handle a missing one.",
    )
    @JsonSchema.Example("\"1767225600000\"")
    val id: String?,
)

/**
 * The navigation target of a notification, read from its [code] and [key], or null when nothing in particular is
 * affected. Every [NotificationCode] is listed on purpose: a new code must get a target or an explicit null. The
 * key stays the dedupe key and is not changed for navigation.
 */
fun Notification.target(): NotificationTarget? = when (code) {
    NotificationCode.PLACE_MISSING,
    NotificationCode.PLACE_LOOKUP_FAILED,
    -> NotificationTarget(NotificationTargetType.VEHICLE_TRIPS, key.removePrefix("${code.name}:"))

    NotificationCode.CALENDAR_PUSH_FAILED,
    NotificationCode.CALENDAR_EVENT_LOST,
    NotificationCode.CALENDAR_EVENT_NOT_CREATABLE,
    NotificationCode.CHECK_IN_OUT_FAILED,
    -> NotificationTarget(NotificationTargetType.RESERVATIONS, key)

    NotificationCode.SKI_RIDE_STATS_NEW -> NotificationTarget(NotificationTargetType.SKI_RIDE_STATS, null)

    NotificationCode.JLR_APPROVAL_REQUIRED,
    NotificationCode.JLR_AUTH_FAILED,
    NotificationCode.JLR_REQUEST_FAILED,
    NotificationCode.FETCH_FAILED,
    NotificationCode.CALENDAR_OUTBOX_STUCK,
    NotificationCode.SENSOR_FETCH_FAILED,
    NotificationCode.SKI_RIDE_STATS_AUTH_FAILED,
    NotificationCode.SKI_RIDE_STATS_REQUEST_FAILED,
    NotificationCode.SKI_RIDE_STATS_FETCH_FAILED,
    NotificationCode.SKI_RIDE_STATS_SEASONS_FAILED,
    -> null
}
