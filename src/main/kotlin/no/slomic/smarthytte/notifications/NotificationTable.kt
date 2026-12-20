package no.slomic.smarthytte.notifications

import no.slomic.smarthytte.common.AuditedIdTable
import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.datetime.timestamp
import kotlin.time.Instant

/**
 * The content and lifecycle of a notification, one row per [code] and [notificationKey]. Who gets it and who has read
 * it is in [NotificationRecipientTable]. `version` changes when the status changes, not when a problem repeats.
 */
object NotificationTable : AuditedIdTable<Long>(name = "notification") {
    override val id: Column<EntityID<Long>> = long("id").autoIncrement().entityId()
    val category: Column<NotificationCategory> =
        enumerationByName("category", length = 10, NotificationCategory::class)
    val code: Column<NotificationCode> = enumerationByName("code", length = 50, NotificationCode::class)
    val notificationKey: Column<String> = varchar("notification_key", length = 255)
    val status: Column<NotificationStatus> = enumerationByName("status", length = 10, NotificationStatus::class)
    val message: Column<String> = text("message")
    val causeType: Column<String?> = varchar("cause_type", length = 255).nullable()
    val occurrenceCount: Column<Int> = integer("occurrence_count")
    val firstOccurredTime: Column<Instant> = timestamp("first_occurred_time")
    val lastOccurredTime: Column<Instant> = timestamp("last_occurred_time")
    val resolvedTime: Column<Instant?> = timestamp("resolved_time").nullable()

    override val primaryKey = PrimaryKey(firstColumn = id, name = "pk_notification_id")
}
