package no.slomic.smarthytte.notifications

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.time.Instant

private val NOTIFICATION = RecipientNotification(
    notification = Notification(
        id = 1,
        category = NotificationCategory.TECHNICAL,
        code = NotificationCode.PLACE_MISSING,
        key = "PLACE_MISSING:1",
        status = NotificationStatus.OPEN,
        message = "ingen by",
        causeType = null,
        occurrenceCount = 1,
        firstOccurredTime = Instant.parse("2026-11-16T10:00:00Z"),
        lastOccurredTime = Instant.parse("2026-11-16T10:00:00Z"),
        resolvedTime = null,
    ),
    readTime = null,
    version = 1,
)

private data class ListCall(
    val guestId: String,
    val isRead: Boolean?,
    val status: NotificationStatus?,
    val category: NotificationCategory?,
    val limit: Int,
)

/** Remembers what it was asked for and answers [outcome] and [stored], the rest is not used here. */
private class InboxFakeNotificationRepository(
    var outcome: NotificationReadOutcome,
    var stored: RecipientNotification?,
) : NotificationRepository {
    var listed: ListCall? = null
    var setReadActor: String? = null
    var markAllReadCall: Pair<String, String>? = null

    override suspend fun list(
        guestId: String,
        isRead: Boolean?,
        status: NotificationStatus?,
        category: NotificationCategory?,
        limit: Int,
    ): List<RecipientNotification> {
        listed = ListCall(guestId, isRead, status, category, limit)
        return listOf(NOTIFICATION)
    }

    override suspend fun setRead(
        guestId: String,
        id: Long,
        expectedVersion: Short,
        read: Boolean,
        actor: String,
    ): NotificationReadOutcome {
        setReadActor = actor
        return outcome
    }

    override suspend fun findForRecipient(guestId: String, id: Long): RecipientNotification? = stored

    override suspend fun unreadCount(guestId: String): Int = 7

    override suspend fun markAllRead(guestId: String, actor: String): Int {
        markAllReadCall = guestId to actor
        return 3
    }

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

    override suspend fun findByCodeAndKey(code: NotificationCode, key: String): Notification = error("not used")

    override suspend fun resolveOpenBefore(code: NotificationCode, occurredBefore: Instant, actor: String): Int =
        error("not used")

    override suspend fun deleteExpired(technicalResolvedBefore: Instant, functionalCreatedBefore: Instant): Int =
        error("not used")
}

class NotificationServiceTest :
    StringSpec({
        val repository = InboxFakeNotificationRepository(NotificationReadOutcome.Updated, NOTIFICATION)
        val service = NotificationService(repository)

        suspend fun list(
            read: String? = null,
            status: String? = null,
            category: String? = null,
            limit: String? = null,
        ) = service.list("guest", read, status, category, limit)

        "list should pass the guest and the parsed filters to the repository and default the limit to 100" {
            list("true", "RESOLVED", "FUNCTIONAL", "5").shouldBeInstanceOf<NotificationListResult.Listed>()
            repository.listed shouldBe ListCall(
                "guest",
                true,
                NotificationStatus.RESOLVED,
                NotificationCategory.FUNCTIONAL,
                5,
            )

            list()
            repository.listed shouldBe ListCall("guest", null, null, null, DEFAULT_NOTIFICATION_LIMIT)
        }

        "list should accept the limits 1 and 500 and reject the values outside them" {
            list(limit = "1").shouldBeInstanceOf<NotificationListResult.Listed>()
            list(limit = "500").shouldBeInstanceOf<NotificationListResult.Listed>()
            listOf("0", "501", "-1", "1.5", "").forEach {
                list(limit = it).shouldBeInstanceOf<NotificationListResult.Invalid>()
            }
        }

        "list should reject a read, status or category that is not exactly one of the values" {
            listOf("TRUE", "yes", "").forEach { list(read = it).shouldBeInstanceOf<NotificationListResult.Invalid>() }
            listOf("open", "DONE", "").forEach {
                list(status = it).shouldBeInstanceOf<NotificationListResult.Invalid>()
            }
            listOf("technical", "OTHER", "").forEach {
                list(category = it).shouldBeInstanceOf<NotificationListResult.Invalid>()
            }
        }

        "an invalid filter should name the parameter" {
            list(read = "x").shouldBeInstanceOf<NotificationListResult.Invalid>().message shouldBe
                "read must be true or false"
            list(status = "x").shouldBeInstanceOf<NotificationListResult.Invalid>().message shouldBe
                "status must be OPEN or RESOLVED"
            list(category = "x").shouldBeInstanceOf<NotificationListResult.Invalid>().message shouldBe
                "category must be TECHNICAL or FUNCTIONAL"
            list(limit = "x").shouldBeInstanceOf<NotificationListResult.Invalid>().message shouldBe
                "limit must be a number from 1 to 500"
        }

        "mark read should answer the stored notification after an update or an unchanged request" {
            listOf(NotificationReadOutcome.Updated, NotificationReadOutcome.Unchanged).forEach {
                repository.outcome = it
                service.markRead("guest", 1, NotificationUpdate(1, true)) shouldBe
                    NotificationUpdateResult.Updated(NOTIFICATION)
            }
            repository.setReadActor shouldBe "guest"
        }

        "mark read should answer not found when it is gone after the update, and map the other outcomes" {
            repository.outcome = NotificationReadOutcome.Updated
            repository.stored = null
            service.markRead("guest", 1, NotificationUpdate(1, true)) shouldBe NotificationUpdateResult.NotFound

            repository.outcome = NotificationReadOutcome.NotFound
            service.markRead("guest", 1, NotificationUpdate(1, true)) shouldBe NotificationUpdateResult.NotFound

            repository.outcome = NotificationReadOutcome.VersionMismatch
            service.markRead("guest", 1, NotificationUpdate(1, true)) shouldBe
                NotificationUpdateResult.VersionMismatch
        }

        "find should answer the notification of the repository, or null when there is none" {
            repository.stored = NOTIFICATION
            service.find("guest", 1) shouldBe NOTIFICATION

            repository.stored = null
            service.find("guest", 1) shouldBe null
        }

        "unread count should come from the repository" {
            service.unreadCount("guest") shouldBe 7
        }

        "mark all read should mark the notifications of the guest, with the guest as actor, and answer the count" {
            service.markAllRead("guest") shouldBe 3

            repository.markAllReadCall shouldBe ("guest" to "guest")
        }
    })
