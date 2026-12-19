package no.slomic.smarthytte.notifications

enum class NotificationSeverity { WARN, ERROR }

/**
 * Stable codes for operational problems. The code and the dedupe key are the contract, the message is for humans.
 *
 * The names are stored in `issue.code`, so a name can not be changed without a data migration. The severity is not
 * stored, it is always read from here.
 */
enum class NotificationCode(val severity: NotificationSeverity) {
    JLR_APPROVAL_REQUIRED(NotificationSeverity.WARN),
    JLR_AUTH_FAILED(NotificationSeverity.ERROR),
    JLR_REQUEST_FAILED(NotificationSeverity.ERROR),
    PLACE_LOOKUP_FAILED(NotificationSeverity.WARN),
    PLACE_MISSING(NotificationSeverity.WARN),
    FETCH_FAILED(NotificationSeverity.ERROR),
    CALENDAR_PUSH_FAILED(NotificationSeverity.ERROR),
    CALENDAR_EVENT_LOST(NotificationSeverity.ERROR),
    CALENDAR_EVENT_NOT_CREATABLE(NotificationSeverity.WARN),
    CALENDAR_OUTBOX_STUCK(NotificationSeverity.ERROR),
    SENSOR_FETCH_FAILED(NotificationSeverity.ERROR),
    CHECK_IN_OUT_FAILED(NotificationSeverity.WARN),
    SKI_RIDE_STATS_AUTH_FAILED(NotificationSeverity.ERROR),
    SKI_RIDE_STATS_REQUEST_FAILED(NotificationSeverity.ERROR),
    SKI_RIDE_STATS_FETCH_FAILED(NotificationSeverity.ERROR),
    SKI_RIDE_STATS_SEASONS_FAILED(NotificationSeverity.WARN),
}
