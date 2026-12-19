package no.slomic.smarthytte.notifications

import kotlin.time.Instant

enum class NotificationStatus {
    /** The problem is still there, or was reported again after it had been resolved. */
    OPEN,

    /** The code that reported the problem has seen that it is gone. */
    RESOLVED,
}

/** A stored notification, one per [code] and [key]: the content and lifecycle that all recipients share. */
data class Notification(
    val id: Long,
    val category: NotificationCategory,
    val code: NotificationCode,
    val key: String,
    val status: NotificationStatus,
    val message: String,
    val causeType: String?,
    val occurrenceCount: Int,
    val firstOccurredTime: Instant,
    val lastOccurredTime: Instant,
    val resolvedTime: Instant?,
) {
    val severity: NotificationSeverity get() = code.severity
}

/**
 * A [notification] as one recipient sees it. [readTime] is null while it is unread. [version] is the version of the
 * recipient row: what `PUT /api/notifications/{id}` must send back.
 */
data class RecipientNotification(val notification: Notification, val readTime: Instant?, val version: Short)
