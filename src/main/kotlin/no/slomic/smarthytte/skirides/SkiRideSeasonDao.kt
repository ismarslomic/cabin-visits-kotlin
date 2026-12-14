package no.slomic.smarthytte.skirides

import no.slomic.smarthytte.common.AuditedEntity
import no.slomic.smarthytte.common.AuditedIdTable
import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.dao.EntityClass

/** The seasons of the ski resort app. The id is the one the API gives, so it is not generated. */
object SkiRideSeasonTable : AuditedIdTable<Int>(name = "ski_ride_season") {
    override val id: Column<EntityID<Int>> = integer("id").entityId()
    val name: Column<String> = text("name")
    val type: Column<String> = text("type")

    override val primaryKey = PrimaryKey(firstColumn = id, name = "pk_ski_ride_season_id")
}

class SkiRideSeasonEntity(id: EntityID<Int>) : AuditedEntity<Int>(id, SkiRideSeasonTable) {
    companion object : EntityClass<Int, SkiRideSeasonEntity>(SkiRideSeasonTable)

    var name: String by SkiRideSeasonTable.name
    var type: String by SkiRideSeasonTable.type
}
