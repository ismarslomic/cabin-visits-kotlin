package no.slomic.smarthytte.notifications

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.time.Instant

private val NOTIFICATION = Notification(
    id = 1,
    code = NotificationCode.PLACE_MISSING,
    key = "PLACE_MISSING:1",
    status = NotificationStatus.OPEN,
    message = "no city",
    causeType = null,
    occurrenceCount = 1,
    firstOccurredTime = Instant.parse("2026-11-16T10:00:00Z"),
    lastOccurredTime = Instant.parse("2026-11-16T10:00:00Z"),
    resolvedTime = null,
    readTime = null,
    version = 1,
)

/** Remembers the filters it was asked for and answers [outcome] and [stored], the rest is not used here. */
private class AdminFakeNotificationRepository(var outcome: NotificationReadOutcome, var stored: Notification?) :
    NotificationRepository {
    var listed: Triple<Boolean?, NotificationStatus?, Int>? = null

    override suspend fun list(isRead: Boolean?, status: NotificationStatus?, limit: Int): List<Notification> {
        listed = Triple(isRead, status, limit)
        return listOf(NOTIFICATION)
    }

    override suspend fun setRead(id: Long, expectedVersion: Short, read: Boolean, actor: String) = outcome

    override suspend fun findById(id: Long): Notification? = stored

    override suspend fun record(
        code: NotificationCode,
        key: String,
        message: String,
        causeType: String?,
        actor: String,
    ) = error("not used")

    override suspend fun resolve(code: NotificationCode, key: String, actor: String): Boolean = error("not used")

    override suspend fun findByCodeAndKey(code: NotificationCode, key: String): Notification = error("not used")

    override suspend fun unreadCount(): Int = 7

    override suspend fun resolveOpenBefore(code: NotificationCode, occurredBefore: Instant, actor: String): Int =
        error("not used")

    override suspend fun deleteResolvedBefore(cutoff: Instant): Int = error("not used")
}

class NotificationServiceTest :
    StringSpec({
        val repository = AdminFakeNotificationRepository(NotificationReadOutcome.Updated, NOTIFICATION)
        val service = NotificationService(repository)

        "list should pass the parsed filters to the repository and default the limit to 100" {
            service.list("true", "RESOLVED", "5").shouldBeInstanceOf<NotificationListResult.Listed>()
            repository.listed shouldBe Triple(true, NotificationStatus.RESOLVED, 5)

            service.list(null, null, null)
            repository.listed shouldBe Triple(null, null, DEFAULT_NOTIFICATION_LIMIT)
        }

        "list should accept the limits 1 and 500 and reject the values outside them" {
            service.list(null, null, "1").shouldBeInstanceOf<NotificationListResult.Listed>()
            service.list(null, null, "500").shouldBeInstanceOf<NotificationListResult.Listed>()
            listOf("0", "501", "-1", "1.5", "").forEach {
                service.list(null, null, it).shouldBeInstanceOf<NotificationListResult.Invalid>()
            }
        }

        "list should reject a read or status that is not exactly true, false, OPEN or RESOLVED" {
            listOf("TRUE", "yes", "").forEach {
                service.list(it, null, null).shouldBeInstanceOf<NotificationListResult.Invalid>()
            }
            listOf("open", "DONE", "").forEach {
                service.list(null, it, null).shouldBeInstanceOf<NotificationListResult.Invalid>()
            }
        }

        "an invalid filter should name the parameter" {
            service.list("x", null, null).shouldBeInstanceOf<NotificationListResult.Invalid>().message shouldBe
                "read must be true or false"
            service.list(null, "x", null).shouldBeInstanceOf<NotificationListResult.Invalid>().message shouldBe
                "status must be OPEN or RESOLVED"
            service.list(null, null, "x").shouldBeInstanceOf<NotificationListResult.Invalid>().message shouldBe
                "limit must be a number from 1 to 500"
        }

        "mark read should answer the stored issue after an update or an unchanged request" {
            listOf(NotificationReadOutcome.Updated, NotificationReadOutcome.Unchanged).forEach {
                repository.outcome = it
                service.markRead("admin", 1, NotificationUpdate(1, true)) shouldBe
                    NotificationUpdateResult.Updated(NOTIFICATION)
            }
        }

        "mark read should answer not found when the issue is gone after the update, and map the other outcomes" {
            repository.outcome = NotificationReadOutcome.Updated
            repository.stored = null
            service.markRead("admin", 1, NotificationUpdate(1, true)) shouldBe NotificationUpdateResult.NotFound

            repository.outcome = NotificationReadOutcome.NotFound
            service.markRead("admin", 1, NotificationUpdate(1, true)) shouldBe NotificationUpdateResult.NotFound

            repository.outcome = NotificationReadOutcome.VersionMismatch
            service.markRead("admin", 1, NotificationUpdate(1, true)) shouldBe NotificationUpdateResult.VersionMismatch
        }

        "unread count should come from the repository" {
            service.unreadCount() shouldBe 7
        }
    })
