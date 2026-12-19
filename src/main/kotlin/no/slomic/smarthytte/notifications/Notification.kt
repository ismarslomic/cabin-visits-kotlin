package no.slomic.smarthytte.notifications

import kotlin.time.Instant

enum class NotificationStatus {
    /** The problem is still there, or was reported again after it had been resolved. */
    OPEN,

    /** The code that reported the problem has seen that it is gone. */
    RESOLVED,
}

/** A stored operational problem, one per [code] and [key]. */
data class Notification(
    val id: Long,
    val code: NotificationCode,
    val key: String,
    val status: NotificationStatus,
    val message: String,
    val causeType: String?,
    val occurrenceCount: Int,
    val firstOccurredTime: Instant,
    val lastOccurredTime: Instant,
    val resolvedTime: Instant?,
    val readTime: Instant?,
    val version: Short,
) {
    val severity: NotificationSeverity get() = code.severity
}
