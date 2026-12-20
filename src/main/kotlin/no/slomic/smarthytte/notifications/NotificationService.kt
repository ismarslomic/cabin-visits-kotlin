package no.slomic.smarthytte.notifications

const val DEFAULT_NOTIFICATION_LIMIT = 100
const val MAX_NOTIFICATION_LIMIT = 500

sealed interface NotificationListResult {
    data class Listed(val notifications: List<RecipientNotification>) : NotificationListResult
    data class Invalid(val message: String) : NotificationListResult
}

sealed interface NotificationUpdateResult {
    data class Updated(val notification: RecipientNotification) : NotificationUpdateResult
    data object NotFound : NotificationUpdateResult
    data object VersionMismatch : NotificationUpdateResult
}

/**
 * What a user does with the notifications in the inbox: list them, count the unread ones and mark them as read. Every
 * function acts on the notifications of the guest [guestId] only, so a user never sees another user's notifications.
 */
class NotificationService(private val notificationRepository: NotificationRepository) {
    /** The filters are the raw query parameters, so an invalid one gives [NotificationListResult.Invalid]. */
    suspend fun list(
        guestId: String,
        read: String?,
        status: String?,
        category: String?,
        limit: String?,
    ): NotificationListResult {
        val filter = try {
            NotificationFilter.parse(read, status, category, limit)
        } catch (e: IllegalArgumentException) {
            return NotificationListResult.Invalid(e.message.orEmpty())
        }

        return NotificationListResult.Listed(
            notificationRepository.list(guestId, filter.isRead, filter.status, filter.category, filter.limit),
        )
    }

    /** The notification as [guestId] sees it, or null when it does not exist or the guest is not a recipient. */
    suspend fun find(guestId: String, id: Long): RecipientNotification? =
        notificationRepository.findForRecipient(guestId, id)

    suspend fun unreadCount(guestId: String): Int = notificationRepository.unreadCount(guestId)

    suspend fun markRead(guestId: String, id: Long, update: NotificationUpdate): NotificationUpdateResult =
        when (notificationRepository.setRead(guestId, id, update.version, update.read, actor = guestId)) {
            NotificationReadOutcome.NotFound -> NotificationUpdateResult.NotFound

            NotificationReadOutcome.VersionMismatch -> NotificationUpdateResult.VersionMismatch

            NotificationReadOutcome.Updated, NotificationReadOutcome.Unchanged ->
                notificationRepository.findForRecipient(guestId, id)?.let(NotificationUpdateResult::Updated)
                    ?: NotificationUpdateResult.NotFound
        }

    /** Returns how many notifications were unread. */
    suspend fun markAllRead(guestId: String): Int = notificationRepository.markAllRead(guestId, actor = guestId)
}

private class NotificationFilter(
    val isRead: Boolean?,
    val status: NotificationStatus?,
    val category: NotificationCategory?,
    val limit: Int,
) {
    companion object {
        /** @throws IllegalArgumentException with the reason, when a parameter is not valid */
        fun parse(read: String?, status: String?, category: String?, limit: String?) = NotificationFilter(
            isRead = read?.let { requireNotNull(it.toBooleanStrictOrNull()) { "read must be true or false" } },
            status = status?.let { text ->
                requireNotNull(NotificationStatus.entries.firstOrNull { it.name == text }) {
                    "status must be OPEN or RESOLVED"
                }
            },
            category = category?.let { text ->
                requireNotNull(NotificationCategory.entries.firstOrNull { it.name == text }) {
                    "category must be TECHNICAL or FUNCTIONAL"
                }
            },
            limit = limit?.let { text ->
                requireNotNull(text.toIntOrNull()?.takeIf { it in 1..MAX_NOTIFICATION_LIMIT }) {
                    "limit must be a number from 1 to $MAX_NOTIFICATION_LIMIT"
                }
            } ?: DEFAULT_NOTIFICATION_LIMIT,
        )
    }
}
