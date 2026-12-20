package no.slomic.smarthytte.notifications

import no.slomic.smarthytte.common.suspendReadTransaction
import no.slomic.smarthytte.common.suspendTransaction
import no.slomic.smarthytte.common.truncatedToMillis
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.core.plus
import org.jetbrains.exposed.v1.jdbc.batchInsert
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.time.Clock
import kotlin.time.Instant

private const val DELETE_CHUNK_SIZE = 500

class SqliteNotificationRepository(private val clock: Clock = Clock.System) : NotificationRepository {
    // One write transaction takes the write lock first, so the find and the insert can not race with another writer
    override suspend fun record(
        code: NotificationCode,
        key: String,
        message: String,
        causeType: String?,
        recipientIds: List<String>,
        actor: String,
    ) {
        suspendTransaction {
            val now = clock.now().truncatedToMillis()
            val existing = NotificationTable.selectAll().where(matches(code, key)).singleOrNull()?.toNotification()
            when {
                existing == null -> insertNew(code, key, message, causeType, recipientIds, actor, now)
                existing.status == NotificationStatus.OPEN -> repeatOpen(existing, message, causeType, actor, now)
                else -> reopen(existing, message, causeType, actor, now)
            }
        }
    }

    override suspend fun publish(
        code: NotificationCode,
        key: String,
        message: String,
        recipientIds: List<String>,
        actor: String,
    ): Boolean = suspendTransaction {
        val create = recipientIds.isNotEmpty() && NotificationTable.selectAll().where(matches(code, key)).count() == 0L
        if (create) {
            insertNew(code, key, message, causeType = null, recipientIds, actor, clock.now().truncatedToMillis())
        }
        create
    }

    override suspend fun resolve(code: NotificationCode, key: String, actor: String): Boolean = suspendTransaction {
        val now = clock.now().truncatedToMillis()
        val updatedRows = NotificationTable.update(where = {
            matches(code, key) and (NotificationTable.status eq NotificationStatus.OPEN)
        }) {
            it[status] = NotificationStatus.RESOLVED
            it[resolvedTime] = now
            it[version] = version + 1.toShort()
            it[updatedTime] = now
            it[updatedBy] = actor
        }
        updatedRows > 0
    }

    override suspend fun findByCodeAndKey(code: NotificationCode, key: String): Notification? = suspendReadTransaction {
        NotificationTable.selectAll().where(matches(code, key)).singleOrNull()?.toNotification()
    }

    override suspend fun findForRecipient(guestId: String, id: Long): RecipientNotification? = suspendReadTransaction {
        recipientJoin().selectAll()
            .where((NotificationRecipientTable.guestId eq guestId) and (NotificationTable.id eq id))
            .singleOrNull()
            ?.toRecipientNotification()
    }

    override suspend fun list(
        guestId: String,
        isRead: Boolean?,
        status: NotificationStatus?,
        category: NotificationCategory?,
        limit: Int,
    ): List<RecipientNotification> = suspendReadTransaction {
        val readTime = NotificationRecipientTable.readTime
        val conditions = listOfNotNull(
            NotificationRecipientTable.guestId eq guestId,
            isRead?.let { if (it) readTime.isNotNull() else readTime.isNull() },
            status?.let { NotificationTable.status eq it },
            category?.let { NotificationTable.category eq it },
        )

        recipientJoin().selectAll()
            .where(conditions.reduce { all, next -> all and next })
            .orderBy(NotificationTable.lastOccurredTime to SortOrder.DESC, NotificationTable.id to SortOrder.DESC)
            .limit(limit)
            .map { it.toRecipientNotification() }
    }

    override suspend fun unreadCount(guestId: String): Int = suspendReadTransaction {
        recipientJoin().selectAll()
            .where(
                (NotificationRecipientTable.guestId eq guestId) and
                    NotificationRecipientTable.readTime.isNull() and
                    (NotificationTable.status eq NotificationStatus.OPEN),
            )
            .count()
            .toInt()
    }

    // The find, the version check and the update are one write transaction, so a concurrent change gives a mismatch
    override suspend fun setRead(
        guestId: String,
        id: Long,
        expectedVersion: Short,
        read: Boolean,
        actor: String,
    ): NotificationReadOutcome = suspendTransaction {
        val now = clock.now().truncatedToMillis()
        val stored = NotificationRecipientTable.selectAll().where(recipientOf(guestId, id)).singleOrNull()

        when {
            stored == null -> NotificationReadOutcome.NotFound

            stored[NotificationRecipientTable.version] != expectedVersion -> NotificationReadOutcome.VersionMismatch

            (stored[NotificationRecipientTable.readTime] != null) == read -> NotificationReadOutcome.Unchanged

            else -> {
                NotificationRecipientTable.update(where = { recipientOf(guestId, id) }) {
                    it[readTime] = if (read) now else null
                    it[version] = version + 1.toShort()
                    it[updatedTime] = now
                    it[updatedBy] = actor
                }
                NotificationReadOutcome.Updated
            }
        }
    }

    override suspend fun markAllRead(guestId: String, actor: String): Int = suspendTransaction {
        val now = clock.now().truncatedToMillis()
        NotificationRecipientTable.update(where = {
            (NotificationRecipientTable.guestId eq guestId) and NotificationRecipientTable.readTime.isNull()
        }) {
            it[readTime] = now
            it[version] = version + 1.toShort()
            it[updatedTime] = now
            it[updatedBy] = actor
        }
    }

    override suspend fun resolveOpenBefore(code: NotificationCode, occurredBefore: Instant, actor: String): Int =
        suspendTransaction {
            val now = clock.now().truncatedToMillis()
            NotificationTable.update(where = {
                (NotificationTable.code eq code) and
                    (NotificationTable.status eq NotificationStatus.OPEN) and
                    (NotificationTable.lastOccurredTime less occurredBefore.truncatedToMillis())
            }) {
                it[status] = NotificationStatus.RESOLVED
                it[resolvedTime] = now
                it[version] = version + 1.toShort()
                it[updatedTime] = now
                it[updatedBy] = actor
            }
        }

    // The recipients are deleted here as well as by the cascade of the foreign key, so this does not depend on it
    override suspend fun deleteExpired(technicalResolvedBefore: Instant, functionalCreatedBefore: Instant): Int =
        suspendTransaction {
            val technicalLimit = technicalResolvedBefore.truncatedToMillis()
            val functionalLimit = functionalCreatedBefore.truncatedToMillis()
            val expiredIds = NotificationTable.select(NotificationTable.id)
                .where(
                    (
                        (NotificationTable.category eq NotificationCategory.TECHNICAL) and
                            (NotificationTable.status eq NotificationStatus.RESOLVED) and
                            (NotificationTable.resolvedTime less technicalLimit)
                        ) or
                        (
                            (NotificationTable.category eq NotificationCategory.FUNCTIONAL) and
                                (NotificationTable.firstOccurredTime less functionalLimit)
                            ),
                )
                .map { it[NotificationTable.id] }

            expiredIds.chunked(DELETE_CHUNK_SIZE).sumOf { ids ->
                NotificationRecipientTable.deleteWhere { notificationId inList ids }
                NotificationTable.deleteWhere { NotificationTable.id inList ids }
            }
        }
}

private fun recipientJoin() = NotificationRecipientTable.join(
    otherTable = NotificationTable,
    joinType = JoinType.INNER,
    onColumn = NotificationRecipientTable.notificationId,
    otherColumn = NotificationTable.id,
)

private fun matches(code: NotificationCode, key: String) =
    (NotificationTable.code eq code) and (NotificationTable.notificationKey eq key)

private fun recipientOf(guestId: String, id: Long): Op<Boolean> =
    (NotificationRecipientTable.guestId eq guestId) and (NotificationRecipientTable.notificationId eq id)

@Suppress("LongParameterList")
private fun insertNew(
    code: NotificationCode,
    key: String,
    message: String,
    causeType: String?,
    recipientIds: List<String>,
    actor: String,
    now: Instant,
) {
    val id: EntityID<Long> = NotificationTable.insert {
        it[this.category] = code.category
        it[this.code] = code
        it[notificationKey] = key
        it[status] = NotificationStatus.OPEN
        it[this.message] = message
        it[this.causeType] = causeType
        it[occurrenceCount] = 1
        it[firstOccurredTime] = now
        it[lastOccurredTime] = now
        it[createdTime] = now
        it[createdBy] = actor
    }[NotificationTable.id]

    NotificationRecipientTable.batchInsert(recipientIds.distinct()) { guestId ->
        this[NotificationRecipientTable.notificationId] = id
        this[NotificationRecipientTable.guestId] = guestId
        this[NotificationRecipientTable.createdTime] = now
        this[NotificationRecipientTable.createdBy] = actor
    }
}

// Every recipient sees the same state as before, so no `version` changes and a stale "mark read" is not rejected
private fun repeatOpen(existing: Notification, message: String, causeType: String?, actor: String, now: Instant) {
    NotificationTable.update(where = { NotificationTable.id eq existing.id }) {
        it[this.message] = message
        it[this.causeType] = causeType
        it[occurrenceCount] = occurrenceCount + 1
        it[lastOccurredTime] = now
        it[updatedTime] = now
        it[updatedBy] = actor
    }
}

// The existing recipients get it as unread again, and the version of each read one changes with its read state
private fun reopen(existing: Notification, message: String, causeType: String?, actor: String, now: Instant) {
    NotificationTable.update(where = { NotificationTable.id eq existing.id }) {
        it[status] = NotificationStatus.OPEN
        it[resolvedTime] = null
        it[this.message] = message
        it[this.causeType] = causeType
        it[occurrenceCount] = occurrenceCount + 1
        it[lastOccurredTime] = now
        it[version] = version + 1.toShort()
        it[updatedTime] = now
        it[updatedBy] = actor
    }
    NotificationRecipientTable.update(where = {
        (NotificationRecipientTable.notificationId eq existing.id) and NotificationRecipientTable.readTime.isNotNull()
    }) {
        it[readTime] = null
        it[version] = version + 1.toShort()
        it[updatedTime] = now
        it[updatedBy] = actor
    }
}

private fun ResultRow.toNotification() = Notification(
    id = this[NotificationTable.id].value,
    category = this[NotificationTable.category],
    code = this[NotificationTable.code],
    key = this[NotificationTable.notificationKey],
    status = this[NotificationTable.status],
    message = this[NotificationTable.message],
    causeType = this[NotificationTable.causeType],
    occurrenceCount = this[NotificationTable.occurrenceCount],
    firstOccurredTime = this[NotificationTable.firstOccurredTime],
    lastOccurredTime = this[NotificationTable.lastOccurredTime],
    resolvedTime = this[NotificationTable.resolvedTime],
)

private fun ResultRow.toRecipientNotification() = RecipientNotification(
    notification = toNotification(),
    readTime = this[NotificationRecipientTable.readTime],
    version = this[NotificationRecipientTable.version],
)
