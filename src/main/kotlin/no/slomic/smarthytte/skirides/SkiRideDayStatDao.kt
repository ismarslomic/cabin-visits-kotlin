package no.slomic.smarthytte.skirides

import kotlinx.datetime.LocalDate
import no.slomic.smarthytte.common.AuditedEntity
import no.slomic.smarthytte.common.AuditedIdTable
import no.slomic.smarthytte.guests.GuestTable
import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.dao.EntityClass
import org.jetbrains.exposed.v1.datetime.date
import org.jetbrains.exposed.v1.datetime.timestamp
import kotlin.time.Instant

/** One row per guest and day, with a surrogate id. The pair `guest_id` and `date` has a unique index. */
object SkiRideDayStatTable : AuditedIdTable<String>(name = "ski_ride_day_stat") {
    override val id: Column<EntityID<String>> = varchar("id", length = 50).entityId()
    val guest: Column<EntityID<String>> =
        reference("guest_id", GuestTable.id, onDelete = ReferenceOption.CASCADE)
    val date: Column<LocalDate> = date("date")
    val dropHeight: Column<Int> = integer("dropheight")
    val seasonId: Column<Int> = integer("season_id")
    val sourceUpdatedTime: Column<Instant> = timestamp("source_updated_time")

    override val primaryKey = PrimaryKey(firstColumn = id, name = "pk_ski_ride_day_stat_id")
}

class SkiRideDayStatEntity(id: EntityID<String>) : AuditedEntity<String>(id, SkiRideDayStatTable) {
    companion object : EntityClass<String, SkiRideDayStatEntity>(SkiRideDayStatTable)

    var guest: EntityID<String> by SkiRideDayStatTable.guest
    var date: LocalDate by SkiRideDayStatTable.date
    var dropHeight: Int by SkiRideDayStatTable.dropHeight
    var seasonId: Int by SkiRideDayStatTable.seasonId
    var sourceUpdatedTime: Instant by SkiRideDayStatTable.sourceUpdatedTime
}
