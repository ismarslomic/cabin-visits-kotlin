package no.slomic.smarthytte.notifications

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** Counts the cleanups, one per `resolveOpenBefore`, and throws on the first one. The rest is not used here. */
private class CountingNotificationRepository : NotificationRepository {
    val cleanups = Channel<Int>(Channel.UNLIMITED)
    private val count = AtomicInteger()

    val total: Int get() = count.get()

    override suspend fun resolveOpenBefore(code: NotificationCode, occurredBefore: Instant, actor: String): Int {
        val number = count.incrementAndGet()
        cleanups.send(number)
        check(number > 1) { "the first cleanup fails" }
        return 0
    }

    override suspend fun deleteExpired(technicalResolvedBefore: Instant, functionalCreatedBefore: Instant): Int = 0

    override suspend fun record(
        code: NotificationCode,
        key: String,
        message: String,
        causeType: String?,
        recipientIds: List<String>,
        actor: String,
    ) = error("not used")

    override suspend fun publish(
        code: NotificationCode,
        key: String,
        message: String,
        recipientIds: List<String>,
        actor: String,
    ): Boolean = error("not used")

    override suspend fun resolve(code: NotificationCode, key: String, actor: String): Boolean = error("not used")

    override suspend fun findByCodeAndKey(code: NotificationCode, key: String): Notification? = error("not used")

    override suspend fun findForRecipient(guestId: String, id: Long): RecipientNotification? = error("not used")

    override suspend fun list(
        guestId: String,
        isRead: Boolean?,
        status: NotificationStatus?,
        category: NotificationCategory?,
        limit: Int,
    ): List<RecipientNotification> = error("not used")

    override suspend fun unreadCount(guestId: String): Int = error("not used")

    override suspend fun setRead(
        guestId: String,
        id: Long,
        expectedVersion: Short,
        read: Boolean,
        actor: String,
    ): NotificationReadOutcome = error("not used")

    override suspend fun markAllRead(guestId: String, actor: String): Int = error("not used")
}

class NotificationCleanupTaskTest :
    StringSpec({
        "the task cleans up at once, goes on after a failing run and stops with the application" {
            val repository = CountingNotificationRepository()

            testApplication {
                application { startNotificationCleanup(repository, 15.minutes, interval = 10.milliseconds) }
                startApplication()

                // run 1 throws and the loop survives it, run 2 and 3 show that it goes on
                withTimeout(5.seconds) {
                    repository.cleanups.receive() shouldBe 1
                    repository.cleanups.receive() shouldBe 2
                    repository.cleanups.receive() shouldBe 3
                }
            }

            delay(100.milliseconds)
            val afterStop = repository.total
            delay(100.milliseconds)
            repository.total shouldBe afterStop
        }
    })
