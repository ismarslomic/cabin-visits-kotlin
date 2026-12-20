package no.slomic.smarthytte.notifications

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import no.slomic.smarthytte.auth.testGuest
import no.slomic.smarthytte.guests.AppRole
import no.slomic.smarthytte.guests.SqliteGuestRepository
import no.slomic.smarthytte.utils.TestDbSetup
import no.slomic.smarthytte.vehicletrips.jlr.MutableClock
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private val START = Instant.parse("2026-11-16T10:00:00Z")
private const val ACTOR = "system"
private val CODE = NotificationCode.PLACE_MISSING
private val FUNCTIONAL = NotificationCode.SKI_RIDE_STATS_NEW
private const val KEY = "PLACE_MISSING:1"
private const val ADMIN_A = "admin.a"
private const val ADMIN_B = "admin.b"
private const val FAMILY = "family.f"

// A functional cutoff that matches nothing
private val NEVER = Instant.parse("2000-01-01T00:00:00Z")

class SqliteNotificationRepositoryTest :
    StringSpec({
        val testDbSetup = TestDbSetup()
        val clock = MutableClock(START)
        val repository = SqliteNotificationRepository(clock)

        beforeTest {
            testDbSetup.setupDb()
            clock.current = START
            val guests = SqliteGuestRepository()
            guests.addOrUpdate(testGuest(ADMIN_A, role = AppRole.ADMIN))
            guests.addOrUpdate(testGuest(ADMIN_B, role = AppRole.ADMIN))
            guests.addOrUpdate(testGuest(FAMILY, role = AppRole.FAMILY_USER))
        }

        afterTest { testDbSetup.teardownDb() }

        suspend fun record(
            message: String = "ingen by",
            causeType: String? = null,
            key: String = KEY,
            code: NotificationCode = CODE,
            recipients: List<String> = listOf(ADMIN_A, ADMIN_B),
        ) = repository.record(code, key, message, causeType, recipients, ACTOR)

        suspend fun find(key: String = KEY): Notification? = repository.findByCodeAndKey(CODE, key)

        suspend fun idOf(key: String = KEY): Long = checkNotNull(find(key)).id

        suspend fun view(guestId: String = ADMIN_A, key: String = KEY): RecipientNotification =
            checkNotNull(repository.findForRecipient(guestId, idOf(key)))

        suspend fun list(
            guestId: String = ADMIN_A,
            isRead: Boolean? = null,
            status: NotificationStatus? = null,
            category: NotificationCategory? = null,
            limit: Int = 10,
        ) = repository.list(guestId, isRead, status, category, limit)

        fun recipientRows() = transaction { NotificationRecipientTable.selectAll().count() }

        "record a new problem: insert it as an open technical notification with count 1" {
            record(message = "mangler startby", causeType = "PlaceLookupException")

            val notification = checkNotNull(find())
            notification.category shouldBe NotificationCategory.TECHNICAL
            notification.code shouldBe CODE
            notification.key shouldBe KEY
            notification.status shouldBe NotificationStatus.OPEN
            notification.message shouldBe "mangler startby"
            notification.causeType shouldBe "PlaceLookupException"
            notification.occurrenceCount shouldBe 1
            notification.firstOccurredTime shouldBe START
            notification.lastOccurredTime shouldBe START
            notification.resolvedTime.shouldBeNull()
            notification.severity shouldBe NotificationSeverity.WARN
        }

        "record a new problem: give every recipient an unread row with version 1" {
            record()

            view(ADMIN_A).readTime.shouldBeNull()
            view(ADMIN_A).version shouldBe 1
            view(ADMIN_B).readTime.shouldBeNull()
            recipientRows() shouldBe 2
            repository.findForRecipient(FAMILY, idOf()).shouldBeNull()
        }

        "record a new problem: a guest listed twice gets one row, and no recipients gives none" {
            record(recipients = listOf(ADMIN_A, ADMIN_A))
            record(key = "PLACE_MISSING:2", recipients = emptyList())

            recipientRows() shouldBe 1
            find("PLACE_MISSING:2")?.status shouldBe NotificationStatus.OPEN
        }

        "record a new problem: keep notifications with the same code and different keys apart" {
            record(key = "PLACE_MISSING:1")
            record(key = "PLACE_MISSING:2")

            transaction { NotificationTable.selectAll().count() } shouldBe 2
        }

        "record a new problem: write the actor as created_by and leave updated_by empty" {
            record()

            transaction {
                val row = NotificationTable.selectAll().single()
                row[NotificationTable.createdBy] shouldBe ACTOR
                row[NotificationTable.updatedBy].shouldBeNull()
                row[NotificationTable.updatedTime].shouldBeNull()
                val recipient = NotificationRecipientTable.selectAll().first()
                recipient[NotificationRecipientTable.createdBy] shouldBe ACTOR
                recipient[NotificationRecipientTable.updatedBy].shouldBeNull()
            }
        }

        "record a repeat of an open problem: count it, update message and last time, and keep one row" {
            record(message = "første")
            clock.current = START + 10.minutes

            record(message = "andre", causeType = "IllegalStateException")

            val notification = checkNotNull(find())
            notification.occurrenceCount shouldBe 2
            notification.message shouldBe "andre"
            notification.causeType shouldBe "IllegalStateException"
            notification.firstOccurredTime shouldBe START
            notification.lastOccurredTime shouldBe START + 10.minutes
            transaction { NotificationTable.selectAll().count() } shouldBe 1
        }

        "record a repeat of an open problem: keep every read time and version, and add no recipient" {
            record()
            val id = idOf()
            repository.setRead(ADMIN_A, id, 1, true, ADMIN_A)
            clock.current = START + 10.minutes

            record(recipients = listOf(ADMIN_A, ADMIN_B, FAMILY))

            view(ADMIN_A).readTime shouldBe START
            view(ADMIN_A).version shouldBe 2
            view(ADMIN_B).readTime.shouldBeNull()
            view(ADMIN_B).version shouldBe 1
            repository.findForRecipient(FAMILY, id).shouldBeNull()
            recipientRows() shouldBe 2
        }

        "resolve: set the notification to resolved with the time and bump the version" {
            record()
            clock.current = START + 5.minutes

            repository.resolve(CODE, KEY, ACTOR) shouldBe true

            val notification = checkNotNull(find())
            notification.status shouldBe NotificationStatus.RESOLVED
            notification.resolvedTime shouldBe START + 5.minutes
            transaction { NotificationTable.selectAll().single()[NotificationTable.version] } shouldBe 2
        }

        "resolve: keep the read time and the version of the recipients" {
            record()
            repository.setRead(ADMIN_A, idOf(), 1, true, ADMIN_A)

            repository.resolve(CODE, KEY, ACTOR)

            view(ADMIN_A).readTime shouldBe START
            view(ADMIN_A).version shouldBe 2
            view(ADMIN_B).version shouldBe 1
        }

        "resolve: a stale mark read after a resolve still succeeds" {
            record()
            val id = idOf()
            repository.resolve(CODE, KEY, ACTOR)

            repository.setRead(ADMIN_A, id, 1, true, ADMIN_A) shouldBe NotificationReadOutcome.Updated
        }

        "resolve: answer false and create no row when there is no notification" {
            repository.resolve(CODE, KEY, ACTOR) shouldBe false

            transaction { NotificationTable.selectAll().count() } shouldBe 0
        }

        "resolve: answer false for a notification that is already resolved and leave it alone" {
            record()
            repository.resolve(CODE, KEY, ACTOR)
            val resolved = find()

            repository.resolve(CODE, KEY, ACTOR) shouldBe false

            find() shouldBe resolved
        }

        "resolve: only resolve the notification with the given key" {
            record(key = "PLACE_MISSING:1")
            record(key = "PLACE_MISSING:2")

            repository.resolve(CODE, "PLACE_MISSING:1", ACTOR)

            find("PLACE_MISSING:1")?.status shouldBe NotificationStatus.RESOLVED
            find("PLACE_MISSING:2")?.status shouldBe NotificationStatus.OPEN
        }

        "record a repeat of a resolved problem: reopen it, clear every read state and bump the changed versions" {
            record()
            val id = idOf()
            repository.setRead(ADMIN_A, id, 1, true, ADMIN_A)
            repository.resolve(CODE, KEY, ACTOR)
            clock.current = START + 20.minutes

            record(message = "igjen", recipients = listOf(ADMIN_A, ADMIN_B, FAMILY))

            val notification = checkNotNull(find())
            notification.status shouldBe NotificationStatus.OPEN
            notification.resolvedTime.shouldBeNull()
            notification.occurrenceCount shouldBe 2
            notification.message shouldBe "igjen"
            notification.lastOccurredTime shouldBe START + 20.minutes
            view(ADMIN_A).readTime.shouldBeNull()
            view(ADMIN_A).version shouldBe 3
            // This recipient had not read it, so its read state did not change
            view(ADMIN_B).version shouldBe 1
            repository.findForRecipient(FAMILY, id).shouldBeNull()
            transaction { NotificationTable.selectAll().count() } shouldBe 1
        }

        "find: return null when the notification does not exist" {
            find().shouldBeNull()
            repository.findForRecipient(ADMIN_A, 1).shouldBeNull()
        }

        "list: sort by last occurrence and then id, both descending, and apply the limit" {
            record(key = "a")
            record(key = "b")
            clock.current = START + 5.minutes
            record(key = "c")
            record(key = "a")

            // c and a occurred at the same time, so the higher id comes first
            list().map { it.notification.key } shouldBe listOf("c", "a", "b")
            list(limit = 2).map { it.notification.key } shouldBe listOf("c", "a")
        }

        "list: sort occurrences that differ by milliseconds within the same second" {
            record(key = "first")
            clock.current = START + 500.milliseconds
            record(key = "second")
            clock.current = START + 1.seconds
            record(key = "third")
            clock.current = START + 1500.milliseconds
            record(key = "fourth")

            list().map { it.notification.key } shouldBe listOf("fourth", "third", "second", "first")
        }

        "list: filter on read state and status, and combine the filters" {
            record(key = "unread")
            record(key = "read")
            record(key = "resolved")
            repository.setRead(ADMIN_A, idOf("read"), 1, true, ADMIN_A)
            repository.resolve(CODE, "resolved", ACTOR)

            list(isRead = true).map { it.notification.key } shouldBe listOf("read")
            list(isRead = false).map { it.notification.key }.toSet() shouldBe setOf("unread", "resolved")
            list(status = NotificationStatus.RESOLVED).map { it.notification.key } shouldBe listOf("resolved")
            list(isRead = false, status = NotificationStatus.OPEN).map { it.notification.key } shouldBe
                listOf("unread")
            list(isRead = true, status = NotificationStatus.RESOLVED) shouldBe emptyList()
        }

        "list: filter on category" {
            record()

            list(category = NotificationCategory.TECHNICAL).size shouldBe 1
            list(category = NotificationCategory.FUNCTIONAL) shouldBe emptyList()
        }

        "list: show a guest only its own notifications and its own read state" {
            record(key = "both")
            record(key = "only a", recipients = listOf(ADMIN_A))
            repository.setRead(ADMIN_A, idOf("both"), 1, true, ADMIN_A)

            list(ADMIN_A).map { it.notification.key } shouldContainExactlyInAnyOrder listOf("both", "only a")
            list(ADMIN_B).map { it.notification.key } shouldBe listOf("both")
            list(ADMIN_B).single().readTime.shouldBeNull()
            list(FAMILY) shouldBe emptyList()
        }

        "unread count: count only the unread notifications of the guest that are not resolved" {
            record(key = "unread")
            record(key = "read")
            record(key = "resolved")
            record(key = "only b", recipients = listOf(ADMIN_B))
            repository.setRead(ADMIN_A, idOf("read"), 1, true, ADMIN_A)
            repository.resolve(CODE, "resolved", ACTOR)

            repository.unreadCount(ADMIN_A) shouldBe 1
            repository.unreadCount(ADMIN_B) shouldBe 3
            repository.unreadCount(FAMILY) shouldBe 0
        }

        "set read: mark read, bump the version of the recipient only and write the actor" {
            record()
            val id = idOf()
            clock.current = START + 1.minutes

            repository.setRead(ADMIN_A, id, 1, true, ADMIN_A) shouldBe NotificationReadOutcome.Updated

            view(ADMIN_A).readTime shouldBe START + 1.minutes
            view(ADMIN_A).version shouldBe 2
            view(ADMIN_B).readTime.shouldBeNull()
            view(ADMIN_B).version shouldBe 1
            transaction {
                NotificationRecipientTable.selectAll()
                    .where(NotificationRecipientTable.guestId eq ADMIN_A)
                    .single()[NotificationRecipientTable.updatedBy]
            } shouldBe ADMIN_A
        }

        "set read: mark unread again" {
            record()
            val id = idOf()
            repository.setRead(ADMIN_A, id, 1, true, ADMIN_A)

            repository.setRead(ADMIN_A, id, 2, false, ADMIN_A) shouldBe NotificationReadOutcome.Updated

            view(ADMIN_A).readTime.shouldBeNull()
            view(ADMIN_A).version shouldBe 3
        }

        "set read: a request for the state the recipient has changes nothing and keeps the version" {
            record()
            val id = idOf()

            repository.setRead(ADMIN_A, id, 1, false, ADMIN_A) shouldBe NotificationReadOutcome.Unchanged
            repository.setRead(ADMIN_A, id, 1, true, ADMIN_A) shouldBe NotificationReadOutcome.Updated
            repository.setRead(ADMIN_A, id, 2, true, ADMIN_A) shouldBe NotificationReadOutcome.Unchanged

            view(ADMIN_A).version shouldBe 2
        }

        "set read: reject an outdated version, an unknown notification and a guest that is not a recipient" {
            record()
            val id = idOf()

            repository.setRead(ADMIN_A, id, 7, true, ADMIN_A) shouldBe NotificationReadOutcome.VersionMismatch
            repository.setRead(ADMIN_A, id + 1, 1, true, ADMIN_A) shouldBe NotificationReadOutcome.NotFound
            repository.setRead(FAMILY, id, 1, true, FAMILY) shouldBe NotificationReadOutcome.NotFound

            view(ADMIN_A).readTime.shouldBeNull()
        }

        "set read: a resolved notification can be marked read" {
            record()
            repository.resolve(CODE, KEY, ACTOR)

            repository.setRead(ADMIN_A, idOf(), 1, true, ADMIN_A) shouldBe NotificationReadOutcome.Updated

            view(ADMIN_A).notification.status shouldBe NotificationStatus.RESOLVED
        }

        "mark all read: mark only the unread notifications of the guest, resolved ones too, and bump their version" {
            record(key = "unread")
            record(key = "read")
            record(key = "resolved")
            repository.setRead(ADMIN_A, idOf("read"), 1, true, ADMIN_A)
            repository.resolve(CODE, "resolved", ACTOR)
            clock.current = START + 1.minutes

            repository.markAllRead(ADMIN_A, ADMIN_A) shouldBe 2

            view(ADMIN_A, "unread").readTime shouldBe START + 1.minutes
            view(ADMIN_A, "unread").version shouldBe 2
            view(ADMIN_A, "resolved").readTime shouldBe START + 1.minutes
            // Already read: untouched
            view(ADMIN_A, "read").readTime shouldBe START
            view(ADMIN_A, "read").version shouldBe 2
            // Somebody else's rows are untouched
            view(ADMIN_B, "unread").readTime.shouldBeNull()
            view(ADMIN_B, "unread").version shouldBe 1
        }

        "mark all read: change nothing the second time" {
            record()
            repository.markAllRead(ADMIN_A, ADMIN_A) shouldBe 1

            repository.markAllRead(ADMIN_A, ADMIN_A) shouldBe 0

            view(ADMIN_A).version shouldBe 2
            repository.markAllRead(FAMILY, FAMILY) shouldBe 0
        }

        "resolve open before: resolve only open notifications of the code last reported before the time" {
            val approval = NotificationCode.JLR_APPROVAL_REQUIRED
            record(code = approval, key = "old")
            record(code = approval, key = "done")
            repository.resolve(approval, "done", ACTOR)
            record(code = NotificationCode.JLR_AUTH_FAILED, key = "other")
            clock.current = START + 10.minutes
            record(code = approval, key = "recent")
            val cutoff = START + 5.minutes

            repository.resolveOpenBefore(approval, cutoff, ACTOR) shouldBe 1

            repository.findByCodeAndKey(approval, "old")?.status shouldBe NotificationStatus.RESOLVED
            repository.findByCodeAndKey(approval, "recent")?.status shouldBe NotificationStatus.OPEN
            repository.findByCodeAndKey(NotificationCode.JLR_AUTH_FAILED, "other")?.status shouldBe
                NotificationStatus.OPEN
            repository.resolveOpenBefore(approval, cutoff, ACTOR) shouldBe 0
        }

        "resolve open before: keep a notification that was last reported exactly at the time" {
            record()

            repository.resolveOpenBefore(CODE, START, ACTOR) shouldBe 0
            repository.resolveOpenBefore(CODE, START + 1.milliseconds, ACTOR) shouldBe 1
        }

        "delete expired: delete a technical notification 30 days after it was resolved, read or not" {
            record(key = "open")
            record(key = "resolved")
            record(key = "read later")
            repository.resolve(CODE, "resolved", ACTOR)
            repository.resolve(CODE, "read later", ACTOR)
            clock.current = START + 1.hours
            repository.setRead(ADMIN_A, idOf("read later"), 1, true, ADMIN_A)
            val cutoff = START + 30.days

            // Both were resolved at START: the later read does not extend the retention
            repository.deleteExpired(START, NEVER) shouldBe 0
            repository.deleteExpired(cutoff, NEVER) shouldBe 2

            find("open")?.status shouldBe NotificationStatus.OPEN
            find("resolved").shouldBeNull()
            find("read later").shouldBeNull()
        }

        "delete expired: a notification resolved exactly at the time is kept" {
            record()
            repository.resolve(CODE, KEY, ACTOR)

            repository.deleteExpired(START, NEVER) shouldBe 0
            repository.deleteExpired(START + 1.milliseconds, NEVER) shouldBe 1
        }

        "delete expired: delete the recipient rows with the notification, and only those" {
            record(key = "gone")
            record(key = "kept")
            repository.resolve(CODE, "gone", ACTOR)

            repository.deleteExpired(START + 1.days, NEVER) shouldBe 1

            // The repository deletes the recipient rows itself, it does not rely on the cascade of the foreign key
            recipientRows() shouldBe 2
            transaction {
                NotificationRecipientTable.selectAll().map { it[NotificationRecipientTable.notificationId].value }
                    .toSet()
            } shouldBe setOf(idOf("kept"))
        }

        "delete expired: delete more notifications than one chunk" {
            repeat(600) { record(key = "k$it", recipients = listOf(ADMIN_A)) }
            repeat(600) { repository.resolve(CODE, "k$it", ACTOR) }

            repository.deleteExpired(START + 1.days, NEVER) shouldBe 600

            recipientRows() shouldBe 0
            transaction { NotificationTable.selectAll().count() } shouldBe 0
        }

        "publish: insert an open functional notification with count 1, no cause and one unread row per recipient" {
            repository.publish(
                FUNCTIONAL,
                "SKI_RIDE_STATS_NEW:2026-12-19",
                "Nye skitall",
                listOf(FAMILY, ADMIN_A),
                ACTOR,
            ) shouldBe
                true

            val notification = checkNotNull(repository.findByCodeAndKey(FUNCTIONAL, "SKI_RIDE_STATS_NEW:2026-12-19"))
            notification.category shouldBe NotificationCategory.FUNCTIONAL
            notification.status shouldBe NotificationStatus.OPEN
            notification.message shouldBe "Nye skitall"
            notification.causeType.shouldBeNull()
            notification.occurrenceCount shouldBe 1
            notification.severity shouldBe NotificationSeverity.INFO
            repository.findForRecipient(FAMILY, notification.id)?.readTime.shouldBeNull()
            repository.findForRecipient(ADMIN_A, notification.id)?.version shouldBe 1
            repository.findForRecipient(ADMIN_B, notification.id).shouldBeNull()
            recipientRows() shouldBe 2
        }

        "publish: do nothing when the code and key exist, whoever the recipients are" {
            repository.publish(FUNCTIONAL, "k", "første", listOf(FAMILY), ACTOR) shouldBe true
            repository.setRead(FAMILY, checkNotNull(repository.findByCodeAndKey(FUNCTIONAL, "k")).id, 1, true, FAMILY)
            clock.current = START + 1.hours

            repository.publish(FUNCTIONAL, "k", "andre", listOf(FAMILY, ADMIN_A), ACTOR) shouldBe false

            val notification = checkNotNull(repository.findByCodeAndKey(FUNCTIONAL, "k"))
            notification.message shouldBe "første"
            notification.occurrenceCount shouldBe 1
            notification.lastOccurredTime shouldBe START
            repository.findForRecipient(ADMIN_A, notification.id).shouldBeNull()
            // The read state of the first recipient is kept
            repository.findForRecipient(FAMILY, notification.id)?.readTime shouldBe START
            recipientRows() shouldBe 1
        }

        "publish: create nothing when there are no recipients, so a later publish with recipients still works" {
            repository.publish(FUNCTIONAL, "k", "m", emptyList(), ACTOR) shouldBe false

            repository.findByCodeAndKey(FUNCTIONAL, "k").shouldBeNull()
            repository.publish(FUNCTIONAL, "k", "m", listOf(FAMILY), ACTOR) shouldBe true
        }

        "publish: a new key of the same code is a new notification" {
            repository.publish(FUNCTIONAL, "SKI_RIDE_STATS_NEW:a", "a", listOf(FAMILY), ACTOR) shouldBe true
            repository.publish(FUNCTIONAL, "SKI_RIDE_STATS_NEW:b", "b", listOf(FAMILY), ACTOR) shouldBe true

            list(FAMILY, category = NotificationCategory.FUNCTIONAL).size shouldBe 2
        }

        "unread count and list: a functional notification counts and is listed for its recipients only" {
            repository.publish(FUNCTIONAL, "k", "m", listOf(FAMILY), ACTOR)
            record()

            repository.unreadCount(FAMILY) shouldBe 1
            repository.unreadCount(ADMIN_A) shouldBe 1
            list(FAMILY).map { it.notification.category } shouldBe listOf(NotificationCategory.FUNCTIONAL)
            list(ADMIN_A, category = NotificationCategory.FUNCTIONAL) shouldBe emptyList()
        }

        "delete expired: delete a functional notification 30 days after it was created, read or not" {
            repository.publish(FUNCTIONAL, "unread", "m", listOf(FAMILY), ACTOR)
            repository.publish(FUNCTIONAL, "read", "m", listOf(FAMILY), ACTOR)
            repository.setRead(
                FAMILY,
                checkNotNull(repository.findByCodeAndKey(FUNCTIONAL, "read")).id,
                1,
                true,
                FAMILY,
            )
            clock.current = START + 1.days
            repository.publish(FUNCTIONAL, "newer", "m", listOf(FAMILY), ACTOR)

            repository.deleteExpired(NEVER, START) shouldBe 0
            repository.deleteExpired(NEVER, START + 1.milliseconds) shouldBe 2

            repository.findByCodeAndKey(FUNCTIONAL, "unread").shouldBeNull()
            repository.findByCodeAndKey(FUNCTIONAL, "read").shouldBeNull()
            repository.findByCodeAndKey(FUNCTIONAL, "newer")?.status shouldBe NotificationStatus.OPEN
            recipientRows() shouldBe 1
        }

        "delete expired: the two cutoffs are independent, one category never uses the cutoff of the other" {
            record(key = "technical open")
            record(key = "technical resolved")
            repository.resolve(CODE, "technical resolved", ACTOR)
            repository.publish(FUNCTIONAL, "functional", "m", listOf(FAMILY), ACTOR)
            val later = START + 1.days

            // Only the technical cutoff is late enough: the functional row stays, and an open technical row stays
            repository.deleteExpired(later, NEVER) shouldBe 1
            repository.findByCodeAndKey(FUNCTIONAL, "functional").shouldNotBeNull()
            find("technical open").shouldNotBeNull()

            // Only the functional cutoff is late enough: the functional row goes, the open technical row stays
            repository.deleteExpired(NEVER, later) shouldBe 1
            repository.findByCodeAndKey(FUNCTIONAL, "functional").shouldBeNull()
            find("technical open").shouldNotBeNull()
            recipientRows() shouldBe 2
        }
    })
