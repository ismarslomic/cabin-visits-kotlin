package no.slomic.smarthytte.notifications

import io.ktor.openapi.JsonSchema
import kotlinx.serialization.Serializable
import kotlin.time.Instant

/**
 * A notification as the API returns it to one user. [severity] is derived from the [code]. [readTime] and [version] are
 * the ones of the caller: [version] is what `PUT /api/notifications/{id}` must send back, and it changes when the
 * caller's read state changes, not when a problem repeats.
 */
@Serializable
data class NotificationResponse(
    @JsonSchema.Description("Identifier of the notification. Use it in PUT /api/notifications/{id}.")
    @JsonSchema.Example("42")
    val id: Long,
    @JsonSchema.Description(
        "TECHNICAL for an operational problem, which only admins get, or FUNCTIONAL for a message to people.",
    )
    @JsonSchema.Example("\"TECHNICAL\"")
    val category: NotificationCategory,
    @JsonSchema.Description(
        "Stable code of the notification, for example JLR_APPROVAL_REQUIRED, JLR_AUTH_FAILED, JLR_REQUEST_FAILED, " +
            "PLACE_LOOKUP_FAILED, PLACE_MISSING, FETCH_FAILED, CALENDAR_PUSH_FAILED, CALENDAR_EVENT_LOST, " +
            "CALENDAR_EVENT_NOT_CREATABLE, CALENDAR_OUTBOX_STUCK, SENSOR_FETCH_FAILED, CHECK_IN_OUT_FAILED, " +
            "SKI_RIDE_STATS_AUTH_FAILED, SKI_RIDE_STATS_REQUEST_FAILED, SKI_RIDE_STATS_FETCH_FAILED, " +
            "SKI_RIDE_STATS_SEASONS_FAILED or, for a FUNCTIONAL notification, SKI_RIDE_STATS_NEW. Clients map it " +
            "to their own texts.",
    )
    @JsonSchema.Example("\"PLACE_MISSING\"")
    val code: NotificationCode,
    @JsonSchema.Description(
        "Identifies what the notification is about. Together with code it uniquely identifies a notification, " +
            "which is how repeats are deduplicated. Clients should use the target property for navigation and must " +
            "not rely on the internal format of the key.",
    )
    @JsonSchema.Example("\"PLACE_MISSING:1767225600000\"")
    val key: String,
    @JsonSchema.Description("The severity of the code: INFO (a functional message), WARN or ERROR.")
    @JsonSchema.Example("\"WARN\"")
    val severity: NotificationSeverity,
    @JsonSchema.Description(
        "OPEN while the problem is there (or came back), RESOLVED when the code that reported it saw it was gone. " +
            "Always OPEN for a FUNCTIONAL notification.",
    )
    @JsonSchema.Example("\"OPEN\"")
    val status: NotificationStatus,
    @JsonSchema.Description(
        "Norwegian description of the latest occurrence. Never holds a response body, a URL, a token or a key. The " +
            "one exception is the JLR device login, which holds the approval link and code.",
    )
    @JsonSchema.Example("\"Turen 1767225600000 mangler startby\"")
    val message: String,
    @JsonSchema.Description(
        "The type of the exception behind the latest occurrence, or null if there was none. Always null for a " +
            "FUNCTIONAL notification.",
    )
    @JsonSchema.Example("\"JlrRequestException\"")
    val causeType: String?,
    @JsonSchema.Description(
        "How many times the problem has been reported, since it was first reported. Always 1 for a FUNCTIONAL " +
            "notification.",
    )
    @JsonSchema.Example("3")
    val occurrenceCount: Int,
    @JsonSchema.Description("When the notification was first created (UTC).")
    @JsonSchema.Example("\"2026-07-10T16:00:00Z\"")
    val firstOccurredTime: Instant,
    @JsonSchema.Description("When the problem was last reported (UTC).")
    @JsonSchema.Example("\"2026-07-10T18:30:00Z\"")
    val lastOccurredTime: Instant,
    @JsonSchema.Description("When the problem was resolved (UTC), or null while it is OPEN.")
    @JsonSchema.Example("\"2026-07-11T08:00:00Z\"")
    val resolvedTime: Instant?,
    @JsonSchema.Description(
        "When the caller marked the notification as read (UTC), or null if it is unread. It is independent of " +
            "status: a RESOLVED notification can be unread, but only OPEN unread ones are counted by " +
            "GET /api/notifications/unread-count.",
    )
    @JsonSchema.Example("\"2026-07-10T19:00:00Z\"")
    val readTime: Instant?,
    @JsonSchema.Description(
        "Where the client can take the user, or null when no navigation target is available, for example when the " +
            "notification is about the system as a whole (a failed login). Derived from the code and the key, so " +
            "the client need not parse the key. The resource may be deleted by now.",
    )
    @JsonSchema.Example("""{"type": "VEHICLE_TRIPS", "id": "1767225600000"}""")
    val target: NotificationTarget?,
    @JsonSchema.Description(
        "The version of the caller's read state. Send it back unchanged in PUT /api/notifications/{id}, an outdated " +
            "version gives 412.",
    )
    @JsonSchema.Example("2")
    val version: Short,
)

/** The request body of `PUT /api/notifications/{id}`: a full replace of the only writable property, [read]. */
@Serializable
data class NotificationUpdate(
    @JsonSchema.Description(
        "The version of the caller's read state that the client read, from GET /api/notifications. An outdated " +
            "version gives 412.",
    )
    @JsonSchema.Example("2")
    val version: Short,
    @JsonSchema.Description("True marks the notification as read, false marks it as unread.")
    @JsonSchema.Example("true")
    val read: Boolean,
)

/** The response of `GET /api/notifications/unread-count`. */
@Serializable
data class UnreadCountResponse(
    @JsonSchema.Description("The number of notifications of the caller that are not resolved and not read.")
    @JsonSchema.Example("2")
    val count: Int,
)

/** The response of `POST /api/notifications/mark-all-read`. */
@Serializable
data class MarkAllReadResponse(
    @JsonSchema.Description(
        "The number of notifications that were unread and are now marked as read, resolved ones included. It is " +
            "not the unread count of the badge, which leaves resolved notifications out: after the call that count " +
            "is 0.",
    )
    @JsonSchema.Example("3")
    val count: Int,
)

fun RecipientNotification.toResponse() = NotificationResponse(
    id = notification.id,
    category = notification.category,
    code = notification.code,
    key = notification.key,
    severity = notification.severity,
    status = notification.status,
    message = notification.message,
    causeType = notification.causeType,
    occurrenceCount = notification.occurrenceCount,
    firstOccurredTime = notification.firstOccurredTime,
    lastOccurredTime = notification.lastOccurredTime,
    resolvedTime = notification.resolvedTime,
    readTime = readTime,
    target = notification.target(),
    version = version,
)
