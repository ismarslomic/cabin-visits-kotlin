package no.slomic.smarthytte.notifications

import kotlin.time.Instant

/** What [NotificationRepository.setRead] did. */
sealed interface NotificationReadOutcome {
    data object Updated : NotificationReadOutcome

    /** The recipient already had the wanted read state, so nothing changed and the version stays. */
    data object Unchanged : NotificationReadOutcome

    /** There is no such notification, or the guest is not a recipient of it. */
    data object NotFound : NotificationReadOutcome
    data object VersionMismatch : NotificationReadOutcome
}

interface NotificationRepository {
    /**
     * Stores an occurrence of a technical problem for the guests in [recipientIds]. A new problem is inserted as OPEN
     * with one recipient row for each of them. A repeat of an OPEN notification only updates the message and the count
     * and keeps every read state and recipient. A repeat of a RESOLVED one reopens it and makes it unread for the
     * existing recipients, it adds none.
     */
    suspend fun record(
        code: NotificationCode,
        key: String,
        message: String,
        causeType: String?,
        recipientIds: List<String>,
        actor: String,
    )

    /**
     * Stores a functional notification for the guests in [recipientIds], as OPEN with count 1 and no cause. Does
     * nothing when a notification of [code] and [key] exists, whoever the recipients were, so a repeated publish does
     * not notify twice. Does nothing either when [recipientIds] is empty: a notification nobody can see would only
     * block the key. Returns whether a notification was created.
     */
    suspend fun publish(
        code: NotificationCode,
        key: String,
        message: String,
        recipientIds: List<String>,
        actor: String,
    ): Boolean

    /** Resolves the OPEN notification of [code] and [key]. Returns false when there is none, the normal case. */
    suspend fun resolve(code: NotificationCode, key: String, actor: String): Boolean

    /** The shared part of the notification, whoever the recipients are. */
    suspend fun findByCodeAndKey(code: NotificationCode, key: String): Notification?

    /** The notification as [guestId] sees it, or null when it does not exist or the guest is not a recipient. */
    suspend fun findForRecipient(guestId: String, id: Long): RecipientNotification?

    /**
     * The notifications of [guestId] that match the filters (null means any), the latest occurrence first, at most
     * [limit]. [isRead] is the read state of the guest.
     */
    suspend fun list(
        guestId: String,
        isRead: Boolean?,
        status: NotificationStatus?,
        category: NotificationCategory?,
        limit: Int,
    ): List<RecipientNotification>

    /** The notifications of [guestId] that are unread and not RESOLVED. */
    suspend fun unreadCount(guestId: String): Int

    /**
     * Marks the notification as read or unread for [guestId] if [expectedVersion] is the version of its recipient row.
     * A change of the read state bumps that version, a request for the state it already has does not.
     */
    suspend fun setRead(
        guestId: String,
        id: Long,
        expectedVersion: Short,
        read: Boolean,
        actor: String,
    ): NotificationReadOutcome

    /** Marks every unread notification of [guestId] as read, RESOLVED ones too. Returns how many changed. */
    suspend fun markAllRead(guestId: String, actor: String): Int

    /** Resolves the OPEN notifications of [code] last reported before [occurredBefore]. Returns how many. */
    suspend fun resolveOpenBefore(code: NotificationCode, occurredBefore: Instant, actor: String): Int

    /**
     * Deletes, with their recipient rows, the RESOLVED technical notifications resolved before
     * [technicalResolvedBefore] (a read does not extend it) and the functional ones first created before
     * [functionalCreatedBefore]. An OPEN technical notification is never deleted. Returns how many.
     */
    suspend fun deleteExpired(technicalResolvedBefore: Instant, functionalCreatedBefore: Instant): Int
}
