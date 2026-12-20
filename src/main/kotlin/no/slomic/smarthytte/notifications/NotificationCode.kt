package no.slomic.smarthytte.notifications

enum class NotificationSeverity { INFO, WARN, ERROR }

/** Who a notification is for, and how long it lives: see [TechnicalNotifier]. */
enum class NotificationCategory {
    /** An operational problem. Goes to the admins and lives until it is resolved and 30 days have passed. */
    TECHNICAL,

    /** A message to people, chosen by the producer. Lives 30 days after it was created, see [FunctionalNotifier]. */
    FUNCTIONAL,
}

/**
 * Stable codes of the notifications. The code and the dedupe key are the contract, the message is for humans. The
 * [category] says which producer interface may use the code.
 *
 * Rules for every producer (the rules of one interface are on [TechnicalNotifier] and [FunctionalNotifier]):
 * - The key identifies the problem or event, never the moment: no timestamps, counters or random ids
 *   (`PLACE_MISSING:<tripId>`). The code and the key are unique together.
 * - The message is Norwegian and safe to store, because it is stored in the database and returned by the API: only
 *   status codes, error codes and class names, never a response body, URL, token or key. The one exception is the JLR
 *   device approval link and code in [JLR_APPROVAL_REQUIRED].
 * - The category of the code must match the interface used: each interface rejects a code of the other category.
 * - A new code needs a navigation target in [Notification.target] (`NotificationTarget.kt`), or an explicit `null`
 *   there: the build fails until it has one. The target of most codes is derived from the key, so changing the key
 *   format of a producer changes (or breaks) the target of its code.
 * - The names are stored in `notification.code`, so a name can not be changed without a data migration. The severity
 *   is not stored, it is always read from here.
 */
enum class NotificationCode(val category: NotificationCategory, val severity: NotificationSeverity) {
    JLR_APPROVAL_REQUIRED(NotificationCategory.TECHNICAL, NotificationSeverity.WARN),
    JLR_AUTH_FAILED(NotificationCategory.TECHNICAL, NotificationSeverity.ERROR),
    JLR_REQUEST_FAILED(NotificationCategory.TECHNICAL, NotificationSeverity.ERROR),

    // PLACE_LOOKUP_FAILED and PLACE_MISSING: key `<CODE>:<tripId>`, `Notification.target()` takes the trip id from it
    PLACE_LOOKUP_FAILED(NotificationCategory.TECHNICAL, NotificationSeverity.WARN),
    PLACE_MISSING(NotificationCategory.TECHNICAL, NotificationSeverity.WARN),
    FETCH_FAILED(NotificationCategory.TECHNICAL, NotificationSeverity.ERROR),

    // CALENDAR_PUSH_FAILED, CALENDAR_EVENT_LOST, CALENDAR_EVENT_NOT_CREATABLE and CHECK_IN_OUT_FAILED: the key is the
    // reservation id, `Notification.target()` links to the reservation with it
    CALENDAR_PUSH_FAILED(NotificationCategory.TECHNICAL, NotificationSeverity.ERROR),
    CALENDAR_EVENT_LOST(NotificationCategory.TECHNICAL, NotificationSeverity.ERROR),
    CALENDAR_EVENT_NOT_CREATABLE(NotificationCategory.TECHNICAL, NotificationSeverity.WARN),
    CALENDAR_OUTBOX_STUCK(NotificationCategory.TECHNICAL, NotificationSeverity.ERROR),
    SENSOR_FETCH_FAILED(NotificationCategory.TECHNICAL, NotificationSeverity.ERROR),
    CHECK_IN_OUT_FAILED(NotificationCategory.TECHNICAL, NotificationSeverity.WARN),
    SKI_RIDE_STATS_AUTH_FAILED(NotificationCategory.TECHNICAL, NotificationSeverity.ERROR),
    SKI_RIDE_STATS_REQUEST_FAILED(NotificationCategory.TECHNICAL, NotificationSeverity.ERROR),
    SKI_RIDE_STATS_FETCH_FAILED(NotificationCategory.TECHNICAL, NotificationSeverity.ERROR),
    SKI_RIDE_STATS_SEASONS_FAILED(NotificationCategory.TECHNICAL, NotificationSeverity.WARN),

    // Functional. The key identifies the event, e.g. `SKI_RIDE_STATS_NEW:2026-12-19`
    SKI_RIDE_STATS_NEW(NotificationCategory.FUNCTIONAL, NotificationSeverity.INFO),
}
