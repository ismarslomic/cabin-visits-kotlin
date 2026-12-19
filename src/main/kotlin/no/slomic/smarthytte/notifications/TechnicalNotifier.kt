package no.slomic.smarthytte.notifications

/**
 * Reports operational problems that need attention, at the boundary that decides what happens (code style 5). A
 * problem becomes a `TECHNICAL` notification for every admin at that time. Rules that apply to every producer are on
 * [NotificationCode].
 *
 * - A repeat of an open problem updates the row and does not notify again. Call [resolve] where the problem is known
 *   to be gone, or the row stays OPEN for ever. A problem that comes back after a resolve is unread again.
 * - The recipients are fixed when the notification is created: an admin added later does not see the older ones.
 * - Neither function throws on a storage error, so a producer must not depend on the write succeeding. They do throw
 *   an [IllegalArgumentException] for a code that is not technical: that is a programming error, not a runtime one.
 * - Only the class name of the cause is stored, never its message.
 *
 * @see NotificationCode
 */
interface TechnicalNotifier {
    /**
     * @param code a code of the category [NotificationCategory.TECHNICAL]
     * @param key dedupe key, e.g. `PLACE_MISSING:<tripId>` or `JLR_APPROVAL_REQUIRED`
     * @param message Norwegian text about the latest occurrence, safe to store (see [NotificationCode])
     * @param cause only its class name is stored
     */
    suspend fun report(code: NotificationCode, key: String, message: String, cause: Throwable? = null)

    /** Tells that the problem of [code] and [key] is gone. Nothing happens when no such notification is open. */
    suspend fun resolve(code: NotificationCode, key: String)
}
