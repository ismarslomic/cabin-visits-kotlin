package no.slomic.smarthytte.notifications

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.ShouldSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import no.slomic.smarthytte.common.SYSTEM_ACTOR
import no.slomic.smarthytte.guests.AppRole
import no.slomic.smarthytte.guests.GuestQueryService
import kotlin.time.Instant

private class FakeNotificationRepository : NotificationRepository {
    data class Recorded(
        val code: NotificationCode,
        val key: String,
        val message: String,
        val causeType: String?,
        val recipientIds: List<String>,
        val actor: String,
    )

    val recorded = mutableListOf<Recorded>()
    val resolveCalls = mutableListOf<Pair<NotificationCode, String>>()
    var open = true
    var failure: Exception? = null

    override suspend fun record(
        code: NotificationCode,
        key: String,
        message: String,
        causeType: String?,
        recipientIds: List<String>,
        actor: String,
    ) {
        failure?.let { throw it }
        recorded += Recorded(code, key, message, causeType, recipientIds, actor)
    }

    override suspend fun publish(
        code: NotificationCode,
        key: String,
        message: String,
        recipientIds: List<String>,
        actor: String,
    ): Boolean = error("not used")

    override suspend fun resolve(code: NotificationCode, key: String, actor: String): Boolean {
        failure?.let { throw it }
        resolveCalls += code to key
        return open
    }

    // The notifier does not use the inbox side of the repository
    override suspend fun findByCodeAndKey(code: NotificationCode, key: String): Notification? = null

    override suspend fun findForRecipient(guestId: String, id: Long): RecipientNotification = error("not used")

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

    override suspend fun resolveOpenBefore(code: NotificationCode, occurredBefore: Instant, actor: String): Int =
        error("not used")

    override suspend fun deleteExpired(technicalResolvedBefore: Instant, functionalCreatedBefore: Instant): Int =
        error("not used")
}

class PersistingTechnicalNotifierTest :
    ShouldSpec({
        val logging = RecordingTechnicalNotifier()
        val repository = FakeNotificationRepository()
        val guests = mockk<GuestQueryService>()
        val reporter =
            PersistingTechnicalNotifier(logging = logging, repository = repository, guestQueryService = guests)

        beforeTest {
            logging.reports.clear()
            logging.resolved.clear()
            repository.recorded.clear()
            repository.resolveCalls.clear()
            repository.open = true
            repository.failure = null
            coEvery { guests.guestIdsWithRole(AppRole.ADMIN) } returns listOf("admin.a", "admin.b")
        }

        context("report") {
            should("log first and store the code, key, message and the class name of the cause") {
                val cause = IllegalStateException("boom")

                reporter.report(NotificationCode.FETCH_FAILED, key = "FETCH_FAILED", message = "failed", cause = cause)

                logging.reports.single().cause shouldBe cause
                // Only the class name is stored, the message of the cause must not reach the repository
                repository.recorded.single().toString() shouldNotContain "boom"
                repository.recorded.single() shouldBe FakeNotificationRepository.Recorded(
                    code = NotificationCode.FETCH_FAILED,
                    key = "FETCH_FAILED",
                    message = "failed",
                    causeType = "IllegalStateException",
                    recipientIds = listOf("admin.a", "admin.b"),
                    actor = SYSTEM_ACTOR,
                )
            }

            should("store no cause type without a cause") {
                reporter.report(NotificationCode.PLACE_MISSING, key = "PLACE_MISSING:1", message = "no city")

                repository.recorded.single().causeType shouldBe null
            }

            should("store the notification for the admins at that time") {
                coEvery { guests.guestIdsWithRole(AppRole.ADMIN) } returns listOf("admin.c")

                reporter.report(NotificationCode.PLACE_MISSING, key = "PLACE_MISSING:1", message = "ingen by")

                repository.recorded.single().recipientIds shouldBe listOf("admin.c")
            }

            should("reject a functional code, without logging or storing it") {
                shouldThrow<IllegalArgumentException> {
                    reporter.report(NotificationCode.SKI_RIDE_STATS_NEW, key = "k", message = "m")
                }

                logging.reports.size shouldBe 0
                repository.recorded.size shouldBe 0
            }

            should("not throw when looking up the admins fails, and still have logged the problem") {
                coEvery { guests.guestIdsWithRole(AppRole.ADMIN) } throws IllegalStateException("database is locked")

                reporter.report(NotificationCode.JLR_AUTH_FAILED, key = "JLR_AUTH_FAILED", message = "avvist")

                logging.reports.size shouldBe 1
                repository.recorded shouldBe emptyList()
            }

            should("not throw when storing fails, and still have logged the problem") {
                repository.failure = IllegalStateException("database is locked")

                reporter.report(NotificationCode.JLR_AUTH_FAILED, key = "JLR_AUTH_FAILED", message = "rejected")

                logging.reports.map { it.code } shouldContainExactly listOf(NotificationCode.JLR_AUTH_FAILED)
            }

            should("pass on a cancellation") {
                repository.failure = CancellationException("stopping")

                shouldThrow<CancellationException> {
                    reporter.report(NotificationCode.JLR_AUTH_FAILED, key = "JLR_AUTH_FAILED", message = "rejected")
                }
            }
        }

        context("resolve") {
            should("log and resolve in the repository") {
                reporter.resolve(NotificationCode.PLACE_MISSING, key = "PLACE_MISSING:1")

                logging.resolved shouldContainExactly listOf(NotificationCode.PLACE_MISSING to "PLACE_MISSING:1")
                repository.resolveCalls shouldContainExactly listOf(NotificationCode.PLACE_MISSING to "PLACE_MISSING:1")
            }

            should("reject a functional code, without logging or resolving it") {
                shouldThrow<IllegalArgumentException> {
                    reporter.resolve(NotificationCode.SKI_RIDE_STATS_NEW, key = "k")
                }

                logging.resolved.size shouldBe 0
                repository.resolveCalls.size shouldBe 0
            }

            should("not fail when there is no open notification") {
                repository.open = false

                reporter.resolve(NotificationCode.FETCH_FAILED, key = "FETCH_FAILED")

                repository.resolveCalls.size shouldBe 1
            }

            should("not throw when storing fails") {
                repository.failure = IllegalStateException("database is locked")

                reporter.resolve(NotificationCode.FETCH_FAILED, key = "FETCH_FAILED")
            }

            should("pass on a cancellation") {
                repository.failure = CancellationException("stopping")

                shouldThrow<CancellationException> {
                    reporter.resolve(NotificationCode.FETCH_FAILED, key = "FETCH_FAILED")
                }
            }
        }
    })
