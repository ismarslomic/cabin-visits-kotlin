package no.slomic.smarthytte.notifications

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.kotest.core.spec.style.ShouldSpec
import io.kotest.matchers.shouldBe
import io.ktor.util.logging.KtorSimpleLogger
import org.slf4j.LoggerFactory

private const val LOGGER_NAME = "test.LoggingFunctionalNotifier"

class LoggingFunctionalNotifierTest :
    ShouldSpec({
        should("write code, key and message at the severity level of the code") {
            val appender = ListAppender<ILoggingEvent>().apply { start() }
            val logbackLogger = LoggerFactory.getLogger(LOGGER_NAME) as Logger
            logbackLogger.level = Level.DEBUG
            logbackLogger.addAppender(appender)

            try {
                LoggingFunctionalNotifier(KtorSimpleLogger(LOGGER_NAME)).publish(
                    NotificationCode.SKI_RIDE_STATS_NEW,
                    "SKI_RIDE_STATS_NEW:2026-12-19",
                    "Nye skitall",
                    NotificationRecipients.Family,
                )
            } finally {
                logbackLogger.detachAppender(appender)
            }

            appender.list.single().level shouldBe Level.INFO
            appender.list.single().formattedMessage shouldBe
                "[SKI_RIDE_STATS_NEW] key=SKI_RIDE_STATS_NEW:2026-12-19 Nye skitall"
        }
    })
