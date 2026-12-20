package no.slomic.smarthytte.sensors.checkinouts

import com.influxdb.client.kotlin.InfluxDBClientKotlin
import com.influxdb.client.kotlin.InfluxDBClientKotlinFactory
import com.influxdb.query.FluxRecord
import io.ktor.util.logging.KtorSimpleLogger
import io.ktor.util.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.toList
import no.slomic.smarthytte.common.PersistenceResult
import no.slomic.smarthytte.common.SYSTEM_ACTOR
import no.slomic.smarthytte.common.nowIsoUtcString
import no.slomic.smarthytte.common.toIsoUtcString
import no.slomic.smarthytte.notifications.NotificationCode
import no.slomic.smarthytte.notifications.TechnicalNotifier
import no.slomic.smarthytte.properties.CheckInProperties
import no.slomic.smarthytte.properties.InfluxDbProperties
import no.slomic.smarthytte.properties.InfluxDbPropertiesHolder
import no.slomic.smarthytte.properties.loadProperties
import no.slomic.smarthytte.sync.checkpoint.SyncCheckpointService
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.toKotlinInstant

private const val SENSOR_ISSUE_KEY = "sensor"

class CheckInOutSensorService(
    val checkInOutSensorRepository: CheckInOutSensorRepository,
    val syncCheckpointService: SyncCheckpointService,
    private val technicalNotifier: TechnicalNotifier,
    influxDbPropertiesHolder: InfluxDbPropertiesHolder = loadProperties<InfluxDbPropertiesHolder>(),
) {
    private val logger: Logger = KtorSimpleLogger(CheckInOutSensorService::class.java.name)
    private val influxdbProperties: InfluxDbProperties = influxDbPropertiesHolder.influxDb
    private val checkInOutSensorProperties: CheckInProperties = influxdbProperties.checkIn
    private val fullSyncStartTime = Instant.parse(checkInOutSensorProperties.rangeStart)
    private val fullSyncStopTime: Instant? = if (checkInOutSensorProperties.rangeStop.isNullOrEmpty()) {
        null
    } else {
        Instant.parse(checkInOutSensorProperties.rangeStop)
    }
    private val bucketName = influxdbProperties.bucket
    private val measurement = checkInOutSensorProperties.measurement
    private val syncEnabled = checkInOutSensorProperties.syncEnabled

    object InfluxDBClientProvider {
        fun client(): InfluxDBClientKotlin {
            val influxdbProperties: InfluxDbProperties = loadProperties<InfluxDbPropertiesHolder>().influxDb

            return InfluxDBClientKotlinFactory.create(
                url = influxdbProperties.url,
                token = influxdbProperties.token.toCharArray(),
                org = influxdbProperties.org,
            )
        }
    }

    /** Fetches the sensor data. A failure is reported as an issue and does not escape, so the sync loop goes on. */
    @Suppress("TooGenericExceptionCaught")
    suspend fun fetchCheckInOut() {
        if (!syncEnabled) {
            logger.info("Check in/out sensor sync is disabled, skipping fetch from InfluxDB.")
            return
        }

        val failure = try {
            fetchAndStore()
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e
        }

        if (failure == null) {
            technicalNotifier.resolve(NotificationCode.SENSOR_FETCH_FAILED, SENSOR_ISSUE_KEY)
        } else {
            technicalNotifier.report(
                code = NotificationCode.SENSOR_FETCH_FAILED,
                key = SENSOR_ISSUE_KEY,
                message = "Kunne ikke hente og lagre data fra inn-/utsjekkssensoren",
                cause = failure,
            )
        }
    }

    private suspend fun fetchAndStore() {
        val lastCheckInTimestamp: Instant? = syncCheckpointService.checkpointForCheckInOutSensor()
        val filterTimeRange = if (lastCheckInTimestamp == null) {
            val range = FilterTimeRange(
                start = fullSyncStartTime.toIsoUtcString(),
                stop = fullSyncStopOrDefault.toIsoUtcString(),
            )
            logger.info("Performing full fetch for check in/out sensors between {}", range)

            range
        } else {
            // Adding 1 second to the start to exclude the last check in already processed
            val range = FilterTimeRange(
                start = lastCheckInTimestamp.plus(1.seconds).toIsoUtcString(),
                stop = nowIsoUtcString(),
            )
            logger.info("Performing incremental fetch for check in/out sensors between {}", range)

            range
        }

        val fluxQuery = (
            """
            from(bucket: "$bucketName")
              |> range(start: ${filterTimeRange.start}, stop: ${filterTimeRange.stop})
              |> filter(fn: (r) => r["_measurement"] == "$measurement")
              |> filter(fn: (r) => r["_field"] == "state")
              |> keep(columns: ["_time", "_value"])
              |> sort(columns: ["_time"], desc: false)
              |> group(columns: [])
            """
            )

        val influxDbClient: InfluxDBClientKotlin = InfluxDBClientProvider.client()
        influxDbClient.use { client ->
            // Reads check in and out from InfluxDB and maps to the CheckIn class
            val receivedCheckInOutSensors: List<CheckInOutSensor> = client
                .getQueryKotlinApi()
                .query(fluxQuery)
                .toList()
                .map { it.toCheckIn() }
                .sortedBy { it.time }

            // Store check in and out sensor data to db
            val persistenceResults = storeUpdates(receivedCheckInOutSensors)

            val addedCount = persistenceResults.count { it == PersistenceResult.ADDED }
            val updatedCount = persistenceResults.count { it == PersistenceResult.UPDATED }
            val noActionCount = persistenceResults.count { it == PersistenceResult.NO_ACTION }

            logger.info(
                "Fetching check in and check out complete. " +
                    "Total check in/out in response: ${receivedCheckInOutSensors.size}, added: $addedCount, " +
                    "updated: $updatedCount, no actions: $noActionCount",
            )
        }
    }

    private suspend fun storeUpdates(checkInOutSensors: List<CheckInOutSensor>): List<PersistenceResult> {
        val persistenceResults: MutableList<PersistenceResult> = mutableListOf()

        for (checkInOutSensor in checkInOutSensors) {
            persistenceResults.add(checkInOutSensorRepository.addOrUpdate(checkInOutSensor, SYSTEM_ACTOR))
        }

        val latestTimestamp: Instant? = checkInOutSensors.maxByOrNull { it.time }?.time

        if (latestTimestamp != null) {
            syncCheckpointService.addOrUpdateCheckpointForCheckInOutSensor(value = latestTimestamp)
        }

        return persistenceResults
    }

    private val fullSyncStopOrDefault: Instant
        get() = fullSyncStopTime ?: Clock.System.now()

    private fun FluxRecord.toCheckIn(): CheckInOutSensor = CheckInOutSensor(
        id = time.toString(),
        time = time!!.toKotlinInstant(),
        status = (value as String).toStatus(),
    )

    private fun String.toStatus() = if (this == "on") CheckInStatus.CHECKED_IN else CheckInStatus.CHECKED_OUT

    private data class FilterTimeRange(val start: String, val stop: String) {
        override fun toString(): String = "$start - $stop"
    }
}
