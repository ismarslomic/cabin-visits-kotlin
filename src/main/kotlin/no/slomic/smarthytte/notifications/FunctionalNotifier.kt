package no.slomic.smarthytte.notifications

/**
 * Publishes functional messages to chosen users, for example "new ski stats has arrived". A message becomes a
 * `FUNCTIONAL` notification for the guests that the recipients stand for at that time. Rules that apply to every
 * producer are on [NotificationCode].
 *
 * - A publish is idempotent per code and key: when the notification exists nothing happens, so a repeated sync does not
 *   notify twice. A key that is not unique per event swallows real events, so it must identify the event, for example
 *   `SKI_RIDE_STATS_NEW:2026-12-19`.
 * - The recipients are fixed when it is published: people who gain access later do not see it.
 * - It is deleted 30 days after it was created, read or not.
 * - [publish] does not throw on a storage error, so a producer must not depend on the write succeeding. It does throw
 *   an [IllegalArgumentException] for a code that is not functional: that is a programming error, not a runtime one.
 *
 * @see NotificationCode
 */
interface FunctionalNotifier {
    /**
     * @param code a code of the category [NotificationCategory.FUNCTIONAL]
     * @param key identifies the event, never the moment (no timestamps, counters or random ids)
     * @param message Norwegian text, safe to store (see [NotificationCode])
     * @param recipients who gets it, resolved once now
     */
    suspend fun publish(code: NotificationCode, key: String, message: String, recipients: NotificationRecipients)
}
