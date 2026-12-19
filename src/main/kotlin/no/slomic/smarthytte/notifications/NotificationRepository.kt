package no.slomic.smarthytte.notifications

import kotlin.time.Instant

/** What [NotificationRepository.setRead] did. */
sealed interface NotificationReadOutcome {
    data object Updated : NotificationReadOutcome

    /** The issue already had the wanted read state, so nothing changed and the version stays. */
    data object Unchanged : NotificationReadOutcome
    data object NotFound : NotificationReadOutcome
    data object VersionMismatch : NotificationReadOutcome
}

interface NotificationRepository {
    /**
     * Stores an occurrence of the problem. A new problem is inserted as OPEN. A repeat of an OPEN issue only updates
     * the message and the count and keeps `readTime`. A repeat of a RESOLVED issue reopens it as unread.
     */
    suspend fun record(code: NotificationCode, key: String, message: String, causeType: String?, actor: String)

    /** Resolves the OPEN issue of [code] and [key]. Returns false when there is none, which is the normal case. */
    suspend fun resolve(code: NotificationCode, key: String, actor: String): Boolean

    suspend fun findByCodeAndKey(code: NotificationCode, key: String): Notification?

    suspend fun findById(id: Long): Notification?

    /** The issues that match the filters (null means any), the latest occurrence first, at most [limit]. */
    suspend fun list(isRead: Boolean?, status: NotificationStatus?, limit: Int): List<Notification>

    /** The OPEN issues that are not read. */
    suspend fun unreadCount(): Int

    /**
     * Marks the issue as read or unread if [expectedVersion] is its version. A change of the read state bumps the
     * version, a request for the state it already has does not.
     */
    suspend fun setRead(id: Long, expectedVersion: Short, read: Boolean, actor: String): NotificationReadOutcome

    /** Resolves the OPEN issues of [code] whose latest occurrence is before [occurredBefore]. Returns how many. */
    suspend fun resolveOpenBefore(code: NotificationCode, occurredBefore: Instant, actor: String): Int

    /**
     * Deletes the RESOLVED issues whose resolve time and read time are both before [cutoff], that is, the later of the
     * two is before it. An OPEN issue is never deleted. Returns how many.
     */
    suspend fun deleteResolvedBefore(cutoff: Instant): Int
}
