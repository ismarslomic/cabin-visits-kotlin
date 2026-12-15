package no.slomic.smarthytte.skirides

import kotlinx.datetime.LocalDate
import no.slomic.smarthytte.common.PersistenceResult
import no.slomic.smarthytte.common.markCreated
import no.slomic.smarthytte.common.markUpdated
import no.slomic.smarthytte.common.suspendReadTransaction
import no.slomic.smarthytte.common.suspendTransaction
import no.slomic.smarthytte.common.truncatedToMillis
import no.slomic.smarthytte.guests.GuestTable
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greaterEq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.less
import java.util.UUID

class SqliteSkiRideDayStatRepository : SkiRideDayStatRepository {
    override suspend fun upsertDay(stats: List<SkiRideDayStat>, actor: String): List<PersistenceResult> =
        suspendTransaction {
            stats.map { stat ->
                val stored = SkiRideDayStatEntity.find {
                    (SkiRideDayStatTable.guest eq stat.guestId) and (SkiRideDayStatTable.date eq stat.date)
                }.singleOrNull()
                if (stored == null) insertNew(stat, actor) else update(stored, stat, actor)
            }
        }

    override suspend fun findBetween(from: LocalDate, toExclusive: LocalDate): List<SkiRideDayStat> =
        suspendReadTransaction {
            SkiRideDayStatEntity
                .find { (SkiRideDayStatTable.date greaterEq from) and (SkiRideDayStatTable.date less toExclusive) }
                .map { it.toStat() }
                .sortedWith(compareBy({ it.date }, { it.guestId }))
        }

    override suspend fun findBySeasonIds(seasonIds: Set<Int>): List<SkiRideDayStat> = suspendReadTransaction {
        SkiRideDayStatEntity.find { SkiRideDayStatTable.seasonId inList seasonIds }
            .map { it.toStat() }
            .sortedWith(compareBy({ it.date }, { it.guestId }))
    }

    private fun insertNew(stat: SkiRideDayStat, actor: String): PersistenceResult {
        // Generated inside the transaction, which is re-run when SQLite is busy
        SkiRideDayStatEntity.new(UUID.randomUUID().toString().replace("-", "")) {
            markCreated(actor)
            guest = EntityID(stat.guestId, GuestTable)
            date = stat.date
            dropHeight = stat.dropHeight
            seasonId = stat.seasonId
            sourceUpdatedTime = stat.sourceUpdatedTime.truncatedToMillis()
        }
        return PersistenceResult.ADDED
    }

    /** The row is only written when a value has changed, so an unchanged day keeps its version. */
    private fun update(stored: SkiRideDayStatEntity, stat: SkiRideDayStat, actor: String): PersistenceResult {
        with(stored) {
            dropHeight = stat.dropHeight
            seasonId = stat.seasonId
            // The stored time is cut to milliseconds, so the new one is cut before the comparison
            sourceUpdatedTime = stat.sourceUpdatedTime.truncatedToMillis()
        }

        val isDirty = stored.writeValues.isNotEmpty()
        return if (isDirty) {
            stored.markUpdated(actor)
            PersistenceResult.UPDATED
        } else {
            PersistenceResult.NO_ACTION
        }
    }

    private fun SkiRideDayStatEntity.toStat() = SkiRideDayStat(
        guestId = guest.value,
        date = date,
        dropHeight = dropHeight,
        seasonId = seasonId,
        sourceUpdatedTime = sourceUpdatedTime,
    )
}
