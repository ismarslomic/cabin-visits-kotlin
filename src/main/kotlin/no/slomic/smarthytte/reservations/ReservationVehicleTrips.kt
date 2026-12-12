package no.slomic.smarthytte.reservations

import kotlinx.datetime.LocalDate
import no.slomic.smarthytte.common.averageOrNullInt
import no.slomic.smarthytte.common.round1
import no.slomic.smarthytte.vehicletrips.VehicleTrip
import kotlin.time.Duration

/**
 * Reservations that start in [year] (UTC date) and have trips, as the visits of the response. [timeline] must be built
 * from every reservation, not from [reservations], so the order numbers match GET /api/reservations.
 */
fun toVehicleTripsResponse(
    year: Int,
    reservations: List<Reservation>,
    today: LocalDate,
    timeline: ReservationTimeline,
): ReservationVehicleTripsResponse {
    val visits = reservations
        .filter { it.startDate.year == year && it.allTrips().isNotEmpty() }
        .sortedWith(compareByDescending<Reservation> { it.startTime }.thenBy { it.id })
    val allTrips = visits.flatMap { it.allTrips() }
    val visitResponses = visits.map { it.toVisit(today, timeline) }

    return ReservationVehicleTripsResponse(
        year = year,
        summary = VehicleTripYearSummary(
            visitCount = visits.size,
            tripCount = allTrips.size,
            distanceKm = allTrips.sumOf { it.distance }.round1(),
            drivingMinutes = allTrips.totalDuration().inWholeMinutes.toInt(),
            avgToCabinMinutes = visitResponses.mapNotNull { it.toCabin?.drivingMinutes }.averageOrNullInt(),
            avgFromCabinMinutes = visitResponses
                .mapNotNull { it.fromCabin?.drivingMinutes }
                .averageOrNullInt(),
        ),
        visits = visitResponses,
    )
}

private fun Reservation.allTrips(): List<VehicleTrip> =
    toCabinVehicleTrips + atCabinVehicleTrips + fromCabinVehicleTrips

private fun Reservation.toVisit(today: LocalDate, timeline: ReservationTimeline): ReservationVehicleTripVisit {
    val trips = allTrips()

    return ReservationVehicleTripVisit(
        id = id,
        startTime = startTime,
        endTime = endTime,
        startDate = startDate,
        endDate = endDate,
        reservationOrderInYear = timeline.orderInYear(this),
        status = visitStatus(today),
        checkIn = checkIn?.let { VisitCheckInResponse(it.time, it.sourceName) },
        checkOut = checkOut?.let { VisitCheckOutResponse(it.time, it.sourceName) },
        totals = VisitTripTotals(
            tripCount = trips.size,
            distanceKm = trips.sumOf { it.distance }.round1(),
            drivingMinutes = trips.totalDuration().inWholeMinutes.toInt(),
            averageSpeedKmh = trips.meanSpeedKmh(),
        ),
        toCabin = toCabinVehicleTrips.toGroup()?.let(::toCabinGroup),
        atCabin = atCabinVehicleTrips.toLocalGroup(),
        fromCabin = fromCabinVehicleTrips.toGroup()?.let(::fromCabinGroup),
    )
}

private fun List<VehicleTrip>.toGroup(): TripGroupFacts? {
    val legs = sortedWith(compareBy<VehicleTrip> { it.startTime }.thenBy { it.id }).takeIf { it.isNotEmpty() }

    return legs?.let {
        TripGroupFacts(
            tripCount = it.size,
            distanceKm = it.sumOf { trip -> trip.distance }.round1(),
            drivingMinutes = it.totalDuration().inWholeMinutes.toInt(),
            averageSpeedKmh = it.meanSpeedKmh(),
            startCity = it.first().startCity,
            endCity = it.last().endCity,
            stops = it.stopsBetweenLegs(),
            trips = it.map(::toLeg),
        )
    }
}

private fun List<VehicleTrip>.toLocalGroup(): LocalTripGroup? {
    val legs = sortedWith(compareBy<VehicleTrip> { it.startTime }.thenBy { it.id }).takeIf { it.isNotEmpty() }

    return legs?.let {
        LocalTripGroup(
            tripCount = it.size,
            distanceKm = it.sumOf { trip -> trip.distance }.round1(),
            drivingMinutes = it.totalDuration().inWholeMinutes.toInt(),
            trips = it.map(::toLeg),
        )
    }
}

/** What the to and the from group have in common, see [ToCabinTripGroup] for why they are two classes. */
private class TripGroupFacts(
    val tripCount: Int,
    val distanceKm: Double,
    val drivingMinutes: Int,
    val averageSpeedKmh: Double,
    val startCity: String?,
    val endCity: String?,
    val stops: List<TripStop>,
    val trips: List<VehicleTripLeg>,
)

private fun toCabinGroup(f: TripGroupFacts) = ToCabinTripGroup(
    f.tripCount,
    f.distanceKm,
    f.drivingMinutes,
    f.averageSpeedKmh,
    f.startCity,
    f.endCity,
    f.stops,
    f.trips,
)

private fun fromCabinGroup(f: TripGroupFacts) = FromCabinTripGroup(
    f.tripCount,
    f.distanceKm,
    f.drivingMinutes,
    f.averageSpeedKmh,
    f.startCity,
    f.endCity,
    f.stops,
    f.trips,
)

/** One stop per gap between consecutive legs. An overlap of two legs gives 0 minutes, never a negative number. */
private fun List<VehicleTrip>.stopsBetweenLegs(): List<TripStop> = zipWithNext { previous, next ->
    TripStop(
        city = previous.endCity,
        minutes = (next.startTime - previous.endTime).inWholeMinutes.coerceAtLeast(0).toInt(),
    )
}

private fun List<VehicleTrip>.totalDuration(): Duration = fold(Duration.ZERO) { sum, trip -> sum + trip.duration }

// A visit or group always has legs here, so the mean is defined. The stored speed is the vendor's, not distance / time.
private fun List<VehicleTrip>.meanSpeedKmh(): Double = map { it.averageSpeed }.average().round1()

private fun toLeg(trip: VehicleTrip): VehicleTripLeg = VehicleTripLeg(
    id = trip.id,
    startTime = trip.startTime,
    endTime = trip.endTime,
    startCity = trip.startCity,
    startAddress = trip.startAddress,
    startPoint = trip.startPoint?.let { TripStartPointResponse(it.latitude, it.longitude) },
    endCity = trip.endCity,
    endAddress = trip.endAddress,
    endPoint = trip.endPoint?.let { TripEndPointResponse(it.latitude, it.longitude) },
    distanceKm = trip.distance.round1(),
    drivingMinutes = trip.duration.inWholeMinutes.toInt(),
    averageSpeedKmh = trip.averageSpeed.round1(),
    dataQuality = trip.dataQuality,
)
