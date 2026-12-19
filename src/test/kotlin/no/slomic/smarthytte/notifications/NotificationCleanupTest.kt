package no.slomic.smarthytte.notifications

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import no.slomic.smarthytte.auth.testGuest
import no.slomic.smarthytte.guests.AppRole
import no.slomic.smarthytte.guests.SqliteGuestRepository
import no.slomic.smarthytte.utils.TestDbSetup
import no.slomic.smarthytte.vehicletrips.jlr.MutableClock
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private val START = Instant.parse("2026-11-16T10:00:00Z")
private const val ACTOR = "system"
private val APPROVAL_EXPIRY = 15.minutes
private const val ADMIN = "admin.a"

class NotificationCleanupTest :
    StringSpec({
        val testDbSetup = TestDbSetup()
        val clock = MutableClock(START)
        val repository = SqliteNotificationRepository(clock)
        val cleanup = NotificationCleanup(repository, APPROVAL_EXPIRY, clock)

        beforeTest {
            testDbSetup.setupDb()
            clock.current = START
            SqliteGuestRepository().addOrUpdate(testGuest(ADMIN, role = AppRole.ADMIN))
        }

        afterTest { testDbSetup.teardownDb() }

        suspend fun record(code: NotificationCode, key: String) =
            repository.record(code, key, message = "m", causeType = null, recipientIds = listOf(ADMIN), actor = ACTOR)

        suspend fun resolve(code: NotificationCode, key: String) = repository.resolve(code, key, ACTOR)

        suspend fun find(code: NotificationCode, key: String): Notification? = repository.findByCodeAndKey(code, key)

        // The clock decides the read time, so it is set for the moment of the read and put back
        suspend fun markRead(code: NotificationCode, key: String, at: Instant) {
            val before = clock.current
            clock.current = at
            val id = checkNotNull(find(code, key)).id
            repository.setRead(ADMIN, id, 1, true, ADMIN)
            clock.current = before
        }

        fun rows(): Int = transaction { NotificationTable.selectAll().count().toInt() }

        val approval = NotificationCode.JLR_APPROVAL_REQUIRED

        "the approval notification is resolved when it was last reported more than 15 minutes ago" {
            record(approval, "JLR_APPROVAL_REQUIRED")
            clock.current = START + APPROVAL_EXPIRY + 1.seconds

            cleanup.cleanOnce()

            val notification = checkNotNull(find(approval, "JLR_APPROVAL_REQUIRED"))
            notification.status shouldBe NotificationStatus.RESOLVED
            notification.resolvedTime shouldBe START + APPROVAL_EXPIRY + 1.seconds
        }

        "the approval notification is kept while the owner can still approve" {
            record(approval, "JLR_APPROVAL_REQUIRED")
            clock.current = START + APPROVAL_EXPIRY

            cleanup.cleanOnce()

            checkNotNull(find(approval, "JLR_APPROVAL_REQUIRED")).status shouldBe NotificationStatus.OPEN
        }

        "a new report of the approval notification restarts the 15 minutes" {
            record(approval, "JLR_APPROVAL_REQUIRED")
            clock.current = START + 10.minutes
            record(approval, "JLR_APPROVAL_REQUIRED")
            clock.current = START + 20.minutes

            cleanup.cleanOnce()

            checkNotNull(find(approval, "JLR_APPROVAL_REQUIRED")).status shouldBe NotificationStatus.OPEN
        }

        "only the approval notification expires, other open notifications stay open however old they are" {
            record(NotificationCode.JLR_AUTH_FAILED, "JLR_AUTH_FAILED")
            record(NotificationCode.PLACE_MISSING, "PLACE_MISSING:1")
            clock.current = START + 90.days

            cleanup.cleanOnce()

            find(NotificationCode.JLR_AUTH_FAILED, "JLR_AUTH_FAILED")?.status shouldBe NotificationStatus.OPEN
            find(NotificationCode.PLACE_MISSING, "PLACE_MISSING:1")?.status shouldBe NotificationStatus.OPEN
            rows() shouldBe 2
        }

        "a resolved notification is deleted 30 days after it was resolved, read or not" {
            val code = NotificationCode.PLACE_MISSING
            record(code, "unread")
            record(code, "read")
            resolve(code, "unread")
            resolve(code, "read")
            markRead(code, "read", START - 1.days)

            clock.current = START + RESOLVED_RETENTION - 1.seconds
            cleanup.cleanOnce()
            rows() shouldBe 2

            clock.current = START + RESOLVED_RETENTION + 1.seconds
            cleanup.cleanOnce()
            rows() shouldBe 0
        }

        "a read after the resolve does not extend the 30 days" {
            val code = NotificationCode.PLACE_MISSING
            record(code, "a")
            resolve(code, "a")
            markRead(code, "a", START + 10.days)

            clock.current = START + RESOLVED_RETENTION + 1.seconds
            cleanup.cleanOnce()

            rows() shouldBe 0
        }

        "the recipient rows are deleted with the notification" {
            val code = NotificationCode.PLACE_MISSING
            record(code, "a")
            resolve(code, "a")

            clock.current = START + RESOLVED_RETENTION + 1.seconds
            cleanup.cleanOnce()

            transaction { NotificationRecipientTable.selectAll().count() } shouldBe 0
        }

        "an open notification is never deleted, read or not" {
            val code = NotificationCode.PLACE_MISSING
            record(code, "unread")
            record(code, "read")
            markRead(code, "read", START)
            clock.current = START + 365.days

            cleanup.cleanOnce()

            rows() shouldBe 2
        }

        "a resolved notification that came back is open and is kept" {
            val code = NotificationCode.PLACE_MISSING
            record(code, "a")
            resolve(code, "a")
            clock.current = START + 29.days
            record(code, "a")
            clock.current = START + 60.days

            cleanup.cleanOnce()

            checkNotNull(find(code, "a")).status shouldBe NotificationStatus.OPEN
            find(code, "a")?.resolvedTime.shouldBeNull()
        }

        "a functional notification is deleted 30 days after it was created, read or not" {
            val code = NotificationCode.SKI_RIDE_STATS_NEW
            repository.publish(code, "unread", "m", listOf(ADMIN), ACTOR)
            repository.publish(code, "read", "m", listOf(ADMIN), ACTOR)
            markRead(code, "read", START + 1.days)

            clock.current = START + FUNCTIONAL_RETENTION - 1.seconds
            cleanup.cleanOnce()
            rows() shouldBe 2

            clock.current = START + FUNCTIONAL_RETENTION + 1.seconds
            cleanup.cleanOnce()
            rows() shouldBe 0
            transaction { NotificationRecipientTable.selectAll().count() } shouldBe 0
        }

        "the cleanup does nothing when there is nothing to do" {
            cleanup.cleanOnce()

            rows() shouldBe 0
        }
    })
