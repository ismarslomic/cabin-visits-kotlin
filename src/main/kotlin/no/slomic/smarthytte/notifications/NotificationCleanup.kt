package no.slomic.smarthytte.notifications

import io.ktor.util.logging.KtorSimpleLogger
import io.ktor.util.logging.Logger
import no.slomic.smarthytte.common.SYSTEM_ACTOR
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days

/** A RESOLVED technical notification is kept this long after it was resolved. A read does not extend it. */
internal val RESOLVED_RETENTION = 30.days

/** A functional notification is kept this long after it was created, read or not. */
internal val FUNCTIONAL_RETENTION = 30.days

private val defaultLogger: Logger = KtorSimpleLogger("no.slomic.smarthytte.notifications.NotificationCleanup")

/**
 * Housekeeping of the notifications, run once an hour by [startNotificationCleanup]. [approvalExpiry] is how long the
 * owner has to approve a JLR device login:
 * 1. Resolves `JLR_APPROVAL_REQUIRED` when it was last reported more than [approvalExpiry] ago. `JlrAuthService`
 *    resolves it when the login ends, this is the fallback for a login that was cut off (for example by a restart).
 * 2. Deletes RESOLVED technical notifications [RESOLVED_RETENTION] after `resolvedTime`, read or not. An OPEN one is
 *    never deleted.
 * 3. Deletes functional notifications [FUNCTIONAL_RETENTION] after they were created, read or not.
 */
class NotificationCleanup(
    private val repository: NotificationRepository,
    private val approvalExpiry: Duration,
    private val clock: Clock = Clock.System,
    private val logger: Logger = defaultLogger,
) {
    suspend fun cleanOnce() {
        val now = clock.now()
        val expired = repository.resolveOpenBefore(
            code = NotificationCode.JLR_APPROVAL_REQUIRED,
            occurredBefore = now - approvalExpiry,
            actor = SYSTEM_ACTOR,
        )
        val deleted = repository.deleteExpired(
            technicalResolvedBefore = now - RESOLVED_RETENTION,
            functionalCreatedBefore = now - FUNCTIONAL_RETENTION,
        )

        if (expired > 0 || deleted > 0) logger.info("Notification cleanup: resolvedExpired=$expired deleted=$deleted")
    }
}
