package no.slomic.smarthytte.notifications

import io.ktor.util.logging.KtorSimpleLogger
import io.ktor.util.logging.Logger

private val defaultLogger: Logger = KtorSimpleLogger("no.slomic.smarthytte.notifications.LoggingFunctionalNotifier")

/** Writes each message as `[CODE] key=... message` at the severity level of the code. */
class LoggingFunctionalNotifier(private val logger: Logger = defaultLogger) : FunctionalNotifier {
    override suspend fun publish(
        code: NotificationCode,
        key: String,
        message: String,
        recipients: NotificationRecipients,
    ) {
        logger.logNotification(code, key, message, cause = null)
    }
}
