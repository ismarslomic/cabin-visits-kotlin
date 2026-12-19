package no.slomic.smarthytte.notifications

import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationStopping
import io.ktor.server.application.log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import no.slomic.smarthytte.common.runCatchingLogged
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours

private val CLEANUP_INTERVAL = 1.hours

/** Starts the hourly [NotificationCleanup]. It runs around the clock, apart from the sync loop that is daytime only. */
fun Application.startNotificationCleanup(
    repository: NotificationRepository,
    approvalExpiry: Duration,
    interval: Duration = CLEANUP_INTERVAL,
) {
    val cleanup = NotificationCleanup(repository, approvalExpiry)
    val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    monitor.subscribe(ApplicationStopping) {
        log.info("Stopping the notification cleanup task since Application is stopping.")
        scope.cancel()
    }
    scope.launch {
        while (isActive) {
            runCatchingLogged("Notification cleanup") { cleanup.cleanOnce() }
            delay(interval)
        }
    }
}
