package no.slomic.smarthytte.notifications

import no.slomic.smarthytte.guests.GuestTable
import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.datetime.timestamp
import kotlin.time.Instant

/**
 * One row per notification and guest that gets it. The recipients are fixed when the notification is created.
 * `readTime` is null while it is unread, and `version` changes only when `readTime` changes.
 *
 * The foreign key to the notification has `on delete cascade` and the app enables foreign keys, but the repository
 * deletes the recipient rows explicitly too, so a delete does not depend on the cascade.
 */
object NotificationRecipientTable : Table(name = "notification_recipient") {
    val notificationId: Column<EntityID<Long>> =
        reference("notification_id", NotificationTable.id, onDelete = ReferenceOption.CASCADE)
    val guestId: Column<EntityID<String>> = reference("guest_id", GuestTable.id, onDelete = ReferenceOption.CASCADE)
    val readTime: Column<Instant?> = timestamp("read_time").nullable()
    val createdTime: Column<Instant> = timestamp("created_time")
    val createdBy: Column<String> = text("created_by")
    val updatedTime: Column<Instant?> = timestamp("updated_time").nullable()
    val updatedBy: Column<String?> = text("updated_by").nullable()
    val version: Column<Short> = short("version").default(1)

    override val primaryKey = PrimaryKey(notificationId, guestId, name = "pk_notification_recipient")
}
