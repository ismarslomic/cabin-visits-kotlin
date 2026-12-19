package no.slomic.smarthytte.notifications

import no.slomic.smarthytte.common.suspendReadTransaction
import no.slomic.smarthytte.common.suspendTransaction
import no.slomic.smarthytte.common.truncatedToMillis
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.core.plus
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.time.Clock
import kotlin.time.Instant

class SqliteNotificationRepository(private val clock: Clock = Clock.System) : NotificationRepository {
    // One write transaction takes the write lock first, so the find and the insert can not race with another writer
    override suspend fun record(
        code: NotificationCode,
        key: String,
        message: String,
        causeType: String?,
        actor: String,
    ) {
        suspendTransaction {
            val now = clock.now().truncatedToMillis()
            val existing = NotificationTable.selectAll().where(matches(code, key)).singleOrNull()?.toNotification()
            when {
                existing == null -> insertNew(code, key, message, causeType, actor, now)
                existing.status == NotificationStatus.OPEN -> repeatOpen(existing, message, causeType, actor, now)
                else -> reopen(existing, message, causeType, actor, now)
            }
        }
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

    override suspend fun findById(id: Long): Notification? = suspendReadTransaction {
        NotificationTable.selectAll().where(NotificationTable.id eq id).singleOrNull()?.toNotification()
    }

    override suspend fun list(isRead: Boolean?, status: NotificationStatus?, limit: Int): List<Notification> =
        suspendReadTransaction {
            val conditions = listOfNotNull(
                isRead?.let { if (it) NotificationTable.readTime.isNotNull() else NotificationTable.readTime.isNull() },
                status?.let { NotificationTable.status eq it },
            )

            NotificationTable.selectAll()
                .where(conditions.reduceOrNull { all, next -> all and next } ?: Op.TRUE)
                .orderBy(NotificationTable.lastOccurredTime to SortOrder.DESC, NotificationTable.id to SortOrder.DESC)
                .limit(limit)
                .map { it.toNotification() }
        }

    override suspend fun unreadCount(): Int = suspendReadTransaction {
        NotificationTable.selectAll()
            .where((NotificationTable.status eq NotificationStatus.OPEN) and NotificationTable.readTime.isNull())
            .count()
            .toInt()
    }

    // The find, the version check and the update are one write transaction, so a concurrent change gives a mismatch
    override suspend fun setRead(
        id: Long,
        expectedVersion: Short,
        read: Boolean,
        actor: String,
    ): NotificationReadOutcome = suspendTransaction {
        val now = clock.now().truncatedToMillis()
        val stored = NotificationTable.selectAll().where(
            NotificationTable.id eq id,
        ).singleOrNull()?.toNotification()

        when {
            stored == null -> NotificationReadOutcome.NotFound

            stored.version != expectedVersion -> NotificationReadOutcome.VersionMismatch

            (stored.readTime != null) == read -> NotificationReadOutcome.Unchanged

            else -> {
                NotificationTable.update(where = { NotificationTable.id eq id }) {
                    it[readTime] = if (read) now else null
                    it[version] = version + 1.toShort()
                    it[updatedTime] = now
                    it[updatedBy] = actor
                }
                NotificationReadOutcome.Updated
            }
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

    override suspend fun deleteResolvedBefore(cutoff: Instant): Int = suspendTransaction {
        val limit = cutoff.truncatedToMillis()
        NotificationTable.deleteWhere {
            (status eq NotificationStatus.RESOLVED) and
                (resolvedTime less limit) and
                (readTime.isNull() or (readTime less limit))
        }
    }

    override suspend fun findByCodeAndKey(code: NotificationCode, key: String): Notification? = suspendReadTransaction {
        NotificationTable.selectAll().where(matches(code, key)).singleOrNull()?.toNotification()
    }
}

private fun matches(code: NotificationCode, key: String) =
    (NotificationTable.code eq code) and (NotificationTable.issueKey eq key)

private fun insertNew(
    code: NotificationCode,
    key: String,
    message: String,
    causeType: String?,
    actor: String,
    now: Instant,
) {
    NotificationTable.insert {
        it[this.code] = code
        it[issueKey] = key
        it[status] = NotificationStatus.OPEN
        it[this.message] = message
        it[this.causeType] = causeType
        it[occurrenceCount] = 1
        it[firstOccurredTime] = now
        it[lastOccurredTime] = now
        it[createdTime] = now
        it[createdBy] = actor
    }
}

// The admin sees the same state as before, so `version` stays and a stale "mark read" is not rejected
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

private fun reopen(existing: Notification, message: String, causeType: String?, actor: String, now: Instant) {
    NotificationTable.update(where = { NotificationTable.id eq existing.id }) {
        it[status] = NotificationStatus.OPEN
        it[resolvedTime] = null
        it[readTime] = null
        it[this.message] = message
        it[this.causeType] = causeType
        it[occurrenceCount] = occurrenceCount + 1
        it[lastOccurredTime] = now
        it[version] = version + 1.toShort()
        it[updatedTime] = now
        it[updatedBy] = actor
    }
}

private fun ResultRow.toNotification() = Notification(
    id = this[NotificationTable.id].value,
    code = this[NotificationTable.code],
    key = this[NotificationTable.issueKey],
    status = this[NotificationTable.status],
    message = this[NotificationTable.message],
    causeType = this[NotificationTable.causeType],
    occurrenceCount = this[NotificationTable.occurrenceCount],
    firstOccurredTime = this[NotificationTable.firstOccurredTime],
    lastOccurredTime = this[NotificationTable.lastOccurredTime],
    resolvedTime = this[NotificationTable.resolvedTime],
    readTime = this[NotificationTable.readTime],
    version = this[NotificationTable.version],
)
