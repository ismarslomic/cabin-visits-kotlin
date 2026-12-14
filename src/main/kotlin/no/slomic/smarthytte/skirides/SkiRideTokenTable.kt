package no.slomic.smarthytte.skirides

import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.datetime.timestamp
import kotlin.time.Instant

/** Holds at most one row, with [id] always [SINGLE_ROW_ID]. Internal, so no audit columns. */
object SkiRideTokenTable : Table(name = "ski_ride_token") {
    const val SINGLE_ROW_ID = 1

    val id: Column<Int> = integer("id")
    val refreshToken: Column<String> = text("refresh_token")
    val updatedTime: Column<Instant> = timestamp("updated_time")

    override val primaryKey = PrimaryKey(id, name = "pk_ski_ride_token_id")
}
