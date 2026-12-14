package no.slomic.smarthytte.skirides

import kotlinx.datetime.LocalDate
import no.slomic.smarthytte.common.PersistenceResult

interface SkiRideDayStatRepository {
    /**
     * Writes all rows of one day in one transaction and returns the result per row, in the same order. A row that is
     * stored with the same values is [PersistenceResult.NO_ACTION] and keeps its version.
     */
    suspend fun upsertDay(stats: List<SkiRideDayStat>, actor: String): List<PersistenceResult>

    /** The rows with a date from [from] (inclusive) to [toExclusive], sorted by date and guest id. */
    suspend fun findBetween(from: LocalDate, toExclusive: LocalDate): List<SkiRideDayStat>

    /** All rows of the seasons with these ids, sorted by date and guest id. */
    suspend fun findBySeasonIds(seasonIds: Set<Int>): List<SkiRideDayStat>
}
