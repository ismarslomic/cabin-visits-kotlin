package no.slomic.smarthytte.sync.checkpoint

import kotlinx.datetime.LocalDate
import no.slomic.smarthytte.common.SYSTEM_ACTOR
import kotlin.time.Instant

class SyncCheckpointService(val repository: SyncCheckpointRepository) {
    companion object {
        private const val CHECK_IN_OUT_SENSOR_ID = "check_in_out_sensor"
        private const val VEHICLE_TRIPS_ID = "vehicle_trips"
        private const val SKI_RIDE_STATS_ID = "ski_ride_stats"
    }

    // Read
    suspend fun checkpointForCheckInOutSensor(): Instant? {
        val checkpoint: String? = repository.checkpointById(id = CHECK_IN_OUT_SENSOR_ID)
        return checkpoint?.let { Instant.parse(it) }
    }

    suspend fun checkpointForVehicleTrips(): LocalDate? {
        val checkpoint: String? = repository.checkpointById(id = VEHICLE_TRIPS_ID)
        return checkpoint?.let { LocalDate.parse(it) }
    }

    /**
     * Every day up to and including the returned date is final for the ski ride stats: stored, or known to have no
     * rows. This is stronger than the vehicle trip checkpoint, which is only the end date of the latest journey.
     */
    suspend fun checkpointForSkiRideStats(): LocalDate? {
        val checkpoint: String? = repository.checkpointById(id = SKI_RIDE_STATS_ID)
        return checkpoint?.let { LocalDate.parse(it) }
    }

    // Add or update
    suspend fun addOrUpdateCheckpointForCheckInOutSensor(value: Instant) {
        repository.addOrUpdateCheckpoint(id = CHECK_IN_OUT_SENSOR_ID, value = value.toString(), actor = SYSTEM_ACTOR)
    }

    suspend fun addOrUpdateCheckpointForVehicleTrips(value: LocalDate) {
        repository.addOrUpdateCheckpoint(id = VEHICLE_TRIPS_ID, value = value.toString(), actor = SYSTEM_ACTOR)
    }

    /** Moves the ski ride stats checkpoint, see [checkpointForSkiRideStats] for what it means. */
    suspend fun addOrUpdateCheckpointForSkiRideStats(value: LocalDate) {
        repository.addOrUpdateCheckpoint(id = SKI_RIDE_STATS_ID, value = value.toString(), actor = SYSTEM_ACTOR)
    }
}
