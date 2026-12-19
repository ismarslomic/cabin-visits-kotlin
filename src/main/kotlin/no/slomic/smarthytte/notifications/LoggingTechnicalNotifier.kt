package no.slomic.smarthytte.notifications

import io.ktor.util.logging.KtorSimpleLogger
import io.ktor.util.logging.Logger

private val defaultLogger: Logger = KtorSimpleLogger("no.slomic.smarthytte.notifications.LoggingTechnicalNotifier")

/** Writes each problem as `[CODE] key=... message` at the severity level of the code. */
class LoggingTechnicalNotifier(private val logger: Logger = defaultLogger) : TechnicalNotifier {
    override suspend fun report(code: NotificationCode, key: String, message: String, cause: Throwable?) {
        val line = "[${code.name}] key=$key $message"
        when (code.severity) {
            NotificationSeverity.WARN -> logger.warn(line, cause)
            NotificationSeverity.ERROR -> logger.error(line, cause)
        }
    }

    // DEBUG: a healthy trip fetch resolves codes that never failed, so this is the normal path
    override suspend fun resolve(code: NotificationCode, key: String) {
        logger.debug("[${code.name}] key=$key resolved")
    }
}
