package no.slomic.smarthytte.notifications

const val DEFAULT_NOTIFICATION_LIMIT = 100
const val MAX_NOTIFICATION_LIMIT = 500

sealed interface NotificationListResult {
    data class Listed(val issues: List<Notification>) : NotificationListResult
    data class Invalid(val message: String) : NotificationListResult
}

sealed interface NotificationUpdateResult {
    data class Updated(val notification: Notification) : NotificationUpdateResult
    data object NotFound : NotificationUpdateResult
    data object VersionMismatch : NotificationUpdateResult
}

/** What the admin does with issues: list them, count the unread ones and mark them as read. */
class NotificationService(private val notificationRepository: NotificationRepository) {
    /** The filters are the raw query parameters, so an invalid one gives [NotificationListResult.Invalid]. */
    suspend fun list(read: String?, status: String?, limit: String?): NotificationListResult {
        val filter = try {
            NotificationFilter.parse(read, status, limit)
        } catch (e: IllegalArgumentException) {
            return NotificationListResult.Invalid(e.message.orEmpty())
        }

        return NotificationListResult.Listed(notificationRepository.list(filter.isRead, filter.status, filter.limit))
    }

    suspend fun unreadCount(): Int = notificationRepository.unreadCount()

    suspend fun markRead(actorId: String, id: Long, update: NotificationUpdate): NotificationUpdateResult =
        when (notificationRepository.setRead(id, update.version, update.read, actorId)) {
            NotificationReadOutcome.NotFound -> NotificationUpdateResult.NotFound

            NotificationReadOutcome.VersionMismatch -> NotificationUpdateResult.VersionMismatch

            NotificationReadOutcome.Updated, NotificationReadOutcome.Unchanged ->
                notificationRepository.findById(id)?.let(NotificationUpdateResult::Updated)
                    ?: NotificationUpdateResult.NotFound
        }
}

private class NotificationFilter(val isRead: Boolean?, val status: NotificationStatus?, val limit: Int) {
    companion object {
        /** @throws IllegalArgumentException with the reason, when a parameter is not valid */
        fun parse(read: String?, status: String?, limit: String?) = NotificationFilter(
            isRead = read?.let { requireNotNull(it.toBooleanStrictOrNull()) { "read must be true or false" } },
            status = status?.let { text ->
                requireNotNull(
                    NotificationStatus.entries.firstOrNull {
                        it.name == text
                    },
                ) { "status must be OPEN or RESOLVED" }
            },
            limit = limit?.let { text ->
                requireNotNull(text.toIntOrNull()?.takeIf { it in 1..MAX_NOTIFICATION_LIMIT }) {
                    "limit must be a number from 1 to $MAX_NOTIFICATION_LIMIT"
                }
            } ?: DEFAULT_NOTIFICATION_LIMIT,
        )
    }
}
