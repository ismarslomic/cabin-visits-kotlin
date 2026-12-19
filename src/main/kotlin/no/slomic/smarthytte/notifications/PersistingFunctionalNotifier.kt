package no.slomic.smarthytte.notifications

import io.ktor.util.logging.KtorSimpleLogger
import io.ktor.util.logging.Logger
import no.slomic.smarthytte.common.SYSTEM_ACTOR
import no.slomic.smarthytte.common.runCatchingLogged
import no.slomic.smarthytte.guests.GuestQueryService

private val defaultLogger: Logger = KtorSimpleLogger("no.slomic.smarthytte.notifications.PersistingFunctionalNotifier")

/**
 * Logs every message through [logging] first, then stores it for the resolved recipients. A storage failure is logged
 * and never reaches the caller: publishing a message must not fail the work that found it (a cancellation is still
 * passed on). Rejects a code that is not functional.
 */
class PersistingFunctionalNotifier(
    private val logging: FunctionalNotifier,
    private val repository: NotificationRepository,
    private val guestQueryService: GuestQueryService,
    private val logger: Logger = defaultLogger,
) : FunctionalNotifier {
    override suspend fun publish(
        code: NotificationCode,
        key: String,
        message: String,
        recipients: NotificationRecipients,
    ) {
        require(code.category == NotificationCategory.FUNCTIONAL) { "${code.name} is not a functional code" }
        logging.publish(code = code, key = key, message = message, recipients = recipients)
        runCatchingLogged(label = "Publish notification ${code.name} key=$key", logger = logger) {
            val created = repository.publish(
                code = code,
                key = key,
                message = message,
                recipientIds = recipients.resolve(guestQueryService),
                actor = SYSTEM_ACTOR,
            )
            if (!created) logger.debug("[${code.name}] key=$key is already published")
        }
    }
}
