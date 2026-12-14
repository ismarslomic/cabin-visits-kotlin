package no.slomic.smarthytte.skirides

import no.slomic.smarthytte.common.PersistenceResult
import no.slomic.smarthytte.common.markCreated
import no.slomic.smarthytte.common.markUpdated
import no.slomic.smarthytte.common.suspendReadTransaction
import no.slomic.smarthytte.common.suspendTransaction

class SqliteSkiRideSeasonRepository : SkiRideSeasonRepository {
    override suspend fun upsertAll(seasons: List<SkiRideSeason>, actor: String): List<PersistenceResult> =
        suspendTransaction {
            seasons.map { season ->
                val stored = SkiRideSeasonEntity.findById(season.id)
                if (stored == null) insertNew(season, actor) else update(stored, season, actor)
            }
        }

    override suspend fun all(): List<SkiRideSeason> = suspendReadTransaction {
        SkiRideSeasonEntity.all().map { it.toSeason() }.sortedBy { it.id }
    }

    private fun insertNew(season: SkiRideSeason, actor: String): PersistenceResult {
        SkiRideSeasonEntity.new(season.id) {
            markCreated(actor)
            name = season.name
            type = season.type
        }
        return PersistenceResult.ADDED
    }

    /** The row is only written when a value has changed, so an unchanged season keeps its version. */
    private fun update(stored: SkiRideSeasonEntity, season: SkiRideSeason, actor: String): PersistenceResult {
        with(stored) {
            name = season.name
            type = season.type
        }

        val isDirty = stored.writeValues.isNotEmpty()
        return if (isDirty) {
            stored.markUpdated(actor)
            PersistenceResult.UPDATED
        } else {
            PersistenceResult.NO_ACTION
        }
    }

    private fun SkiRideSeasonEntity.toSeason() = SkiRideSeason(id = id.value, name = name, type = type)
}
