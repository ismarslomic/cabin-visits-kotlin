package no.slomic.smarthytte.notifications

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.kotest.core.spec.style.ShouldSpec
import io.kotest.matchers.shouldBe
import io.ktor.util.logging.KtorSimpleLogger
import org.slf4j.LoggerFactory

private const val LOGGER_NAME = "test.LoggingTechnicalNotifier"

class LoggingTechnicalNotifierTest :
    ShouldSpec({
        suspend fun withCapturedLog(block: suspend (LoggingTechnicalNotifier) -> Unit): List<ILoggingEvent> {
            val appender = ListAppender<ILoggingEvent>().apply { start() }
            val logbackLogger = LoggerFactory.getLogger(LOGGER_NAME) as Logger
            logbackLogger.level = Level.DEBUG
            logbackLogger.addAppender(appender)
            try {
                block(LoggingTechnicalNotifier(KtorSimpleLogger(LOGGER_NAME)))
            } finally {
                logbackLogger.detachAppender(appender)
            }
            return appender.list
        }

        context("level per code") {
            NotificationCode.entries.forEach { code ->
                should("log $code at the severity of the code") {
                    val events = withCapturedLog { it.report(code, key = "k", message = "m") }

                    val expected = when (code.severity) {
                        NotificationSeverity.INFO -> Level.INFO
                        NotificationSeverity.WARN -> Level.WARN
                        NotificationSeverity.ERROR -> Level.ERROR
                    }
                    events.single().level shouldBe expected
                }
            }
        }

        context("format") {
            should("write code, key and message") {
                val events = withCapturedLog {
                    it.report(NotificationCode.PLACE_MISSING, key = "PLACE_MISSING:42", message = "no city")
                }

                events.single().formattedMessage shouldBe "[PLACE_MISSING] key=PLACE_MISSING:42 no city"
            }

            should("attach the cause") {
                val cause = IllegalStateException("boom")

                val events = withCapturedLog {
                    it.report(NotificationCode.FETCH_FAILED, key = "FETCH_FAILED", message = "failed", cause = cause)
                }

                events.single().throwableProxy.message shouldBe "boom"
            }

            should("log without a cause") {
                val events = withCapturedLog {
                    it.report(
                        NotificationCode.JLR_APPROVAL_REQUIRED,
                        key = "JLR_APPROVAL_REQUIRED",
                        message = "approve",
                    )
                }

                events.single().throwableProxy shouldBe null
            }
        }

        context("resolve") {
            should("log at debug, because a healthy run resolves codes that never failed") {
                val events = withCapturedLog { it.resolve(NotificationCode.JLR_AUTH_FAILED, key = "JLR_AUTH_FAILED") }

                events.single().level shouldBe Level.DEBUG
                events.single().formattedMessage shouldBe "[JLR_AUTH_FAILED] key=JLR_AUTH_FAILED resolved"
            }
        }
    })
