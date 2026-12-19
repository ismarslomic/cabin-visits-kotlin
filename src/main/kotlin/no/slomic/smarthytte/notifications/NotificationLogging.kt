package no.slomic.smarthytte.notifications

import io.ktor.util.logging.Logger

/** Writes `[CODE] key=... message` at the level of the severity of the code. */
internal fun Logger.logNotification(code: NotificationCode, key: String, message: String, cause: Throwable?) {
    val line = "[${code.name}] key=$key $message"
    when (code.severity) {
        NotificationSeverity.INFO -> info(line, cause)
        NotificationSeverity.WARN -> warn(line, cause)
        NotificationSeverity.ERROR -> error(line, cause)
    }
}
