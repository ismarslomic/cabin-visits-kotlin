package no.slomic.smarthytte.skirides

import no.slomic.smarthytte.common.PersistenceResult

interface SkiRideSeasonRepository {
    /** Stores the seasons by id in one transaction. An unchanged season is [PersistenceResult.NO_ACTION]. */
    suspend fun upsertAll(seasons: List<SkiRideSeason>, actor: String): List<PersistenceResult>

    suspend fun all(): List<SkiRideSeason>
}
