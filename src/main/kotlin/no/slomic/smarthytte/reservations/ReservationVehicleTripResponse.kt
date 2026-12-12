@file:Suppress("MaxLineLength")

package no.slomic.smarthytte.reservations

import io.ktor.openapi.JsonSchema
import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable
import no.slomic.smarthytte.checkinouts.CheckInOutSource
import no.slomic.smarthytte.vehicletrips.DataQuality
import kotlin.time.Instant

@JsonSchema.Description(
    "The vehicle trips of the reservations that start in one UTC year: a summary and one visit per reservation that " +
        "has trips. The visit totals can differ by one minute from the sum of its groups, because every total is " +
        "rounded once from unrounded values.",
)
@Serializable
data class ReservationVehicleTripsResponse(
    @JsonSchema.Description("The requested year: the UTC year of the start date of the reservations.")
    @JsonSchema.Example("2026")
    val year: Int,
    @JsonSchema.Description("Totals for all visits of the year.")
    val summary: VehicleTripYearSummary,
    @JsonSchema.Description(
        "The reservations of the year that have at least one linked trip, latest start first, then id. Empty when " +
            "nothing matches.",
    )
    val visits: List<ReservationVehicleTripVisit>,
)

@Serializable
data class VehicleTripYearSummary(
    @JsonSchema.Description(
        "Number of visits (reservations) with trips. Can be lower than the number of stays in GET /api/stats, " +
            "which also counts reservations without trips.",
    )
    @JsonSchema.Example("5")
    val visitCount: Int,
    @JsonSchema.Description("Number of trips (legs) in all visits, including the trips at the cabin.")
    @JsonSchema.Example("43")
    val tripCount: Int,
    @JsonSchema.Description("Total distance of all trips in kilometres, one decimal.")
    @JsonSchema.Example("2162.0")
    val distanceKm: Double,
    @JsonSchema.Description("Total driving time of all trips in whole minutes.")
    @JsonSchema.Example("1830")
    val drivingMinutes: Int,
    @JsonSchema.Description(
        "Average driving time to the cabin in whole minutes (decimals dropped): the mean of drivingMinutes of the " +
            "toCabin group over the visits that have one. Null when no visit of the year has trips to the cabin.",
    )
    @JsonSchema.Example("218")
    val avgToCabinMinutes: Int?,
    @JsonSchema.Description(
        "Average driving time from the cabin in whole minutes (decimals dropped): the mean of drivingMinutes of the " +
            "fromCabin group over the visits that have one. Null when no visit of the year has trips from the cabin.",
    )
    @JsonSchema.Example("205")
    val avgFromCabinMinutes: Int?,
)

@Serializable
data class ReservationVehicleTripVisit(
    @JsonSchema.Description("Unique identifier of the reservation.")
    @JsonSchema.Example("\"a3f9c2e17b4d4e5f8a1b2c3d4e5f6a7b\"")
    val id: String,
    @JsonSchema.Description("When the stay starts (UTC instant).")
    @JsonSchema.Example("\"2026-11-27T16:00:00Z\"")
    val startTime: Instant,
    @JsonSchema.Description("When the stay ends (UTC instant).")
    @JsonSchema.Example("\"2026-11-29T13:00:00Z\"")
    val endTime: Instant,
    @JsonSchema.Description("First day of the reservation: the UTC date of startTime.")
    @JsonSchema.Example("\"2026-11-27\"")
    val startDate: LocalDate,
    @JsonSchema.Description("Last day of the reservation: the UTC date of endTime.")
    @JsonSchema.Example("\"2026-11-29\"")
    val endDate: LocalDate,
    @JsonSchema.Description(
        "Order number of the reservation among the reservations that have started in the same year as its start " +
            "date, sorted ascending on start date, starting at 1. For a reservation that has not started it is the " +
            "number of reservations that have started in that year plus 1. Counts every reservation. The same value " +
            "as reservationOrderInYear in GET /api/reservations.",
    )
    @JsonSchema.Example("12")
    val reservationOrderInYear: Int,
    @JsonSchema.Description(
        "UPCOMING before the start date, ONGOING while the end date is after today, COMPLETED from the end date on (UTC dates).",
    )
    @JsonSchema.Example("\"COMPLETED\"")
    val status: VisitStatus,
    @JsonSchema.Description("The check-in, or null if the reservation has no check-in.")
    val checkIn: VisitCheckInResponse?,
    @JsonSchema.Description("The check-out, or null if the reservation has no check-out.")
    val checkOut: VisitCheckOutResponse?,
    @JsonSchema.Description("Totals for all trips of the visit.")
    val totals: VisitTripTotals,
    @JsonSchema.Description("The trips to the cabin, or null if the visit has none.")
    val toCabin: ToCabinTripGroup?,
    @JsonSchema.Description("The local trips at the cabin, or null if the visit has none.")
    val atCabin: LocalTripGroup?,
    @JsonSchema.Description("The trips from the cabin, or null if the visit has none.")
    val fromCabin: FromCabinTripGroup?,
)

@Serializable
data class VisitTripTotals(
    @JsonSchema.Description("Number of trips (legs) of the visit, including the trips at the cabin.")
    @JsonSchema.Example("6")
    val tripCount: Int,
    @JsonSchema.Description("Total distance in kilometres, one decimal.")
    @JsonSchema.Example("406.6")
    val distanceKm: Double,
    @JsonSchema.Description("Total driving time in whole minutes.")
    @JsonSchema.Example("424")
    val drivingMinutes: Int,
    @JsonSchema.Description(
        "Mean of the average speeds of the trips in km/h, one decimal. Not distance divided by driving time.",
    )
    @JsonSchema.Example("57.5")
    val averageSpeedKmh: Double,
)

/*
 * The generator emits a duplicate schema (`...2`) for a class that is referenced from more than one nullable property,
 * so every nullable use has its own class. The JSON is the same for the to and the from group.
 */

/** The trips to the cabin, with the stops between the legs. */
@Serializable
data class ToCabinTripGroup(
    @JsonSchema.Description("Number of trips (legs) in the group.")
    @JsonSchema.Example("2")
    val tripCount: Int,
    @JsonSchema.Description("Total distance in kilometres, one decimal.")
    @JsonSchema.Example("197.9")
    val distanceKm: Double,
    @JsonSchema.Description("Total driving time in whole minutes.")
    @JsonSchema.Example("218")
    val drivingMinutes: Int,
    @JsonSchema.Description(
        "Mean of the average speeds of the legs in km/h, one decimal. Not distance divided by driving time.",
    )
    @JsonSchema.Example("54.5")
    val averageSpeedKmh: Double,
    @JsonSchema.Description("City where the first leg starts, or null if it is unknown.")
    @JsonSchema.Example("\"Oslo\"")
    val startCity: String?,
    @JsonSchema.Description("City where the last leg ends, or null if it is unknown.")
    @JsonSchema.Example("\"Ullsåk\"")
    val endCity: String?,
    @JsonSchema.Description("One stop per gap between consecutive legs, no threshold. Empty with one leg.")
    val stops: List<TripStop>,
    @JsonSchema.Description("The legs, earliest start first.")
    val trips: List<VehicleTripLeg>,
)

/** The trips from the cabin, with the stops between the legs. */
@Serializable
data class FromCabinTripGroup(
    @JsonSchema.Description("Number of trips (legs) in the group.")
    @JsonSchema.Example("2")
    val tripCount: Int,
    @JsonSchema.Description("Total distance in kilometres, one decimal.")
    @JsonSchema.Example("197.9")
    val distanceKm: Double,
    @JsonSchema.Description("Total driving time in whole minutes.")
    @JsonSchema.Example("218")
    val drivingMinutes: Int,
    @JsonSchema.Description(
        "Mean of the average speeds of the legs in km/h, one decimal. Not distance divided by driving time.",
    )
    @JsonSchema.Example("54.5")
    val averageSpeedKmh: Double,
    @JsonSchema.Description("City where the first leg starts, or null if it is unknown.")
    @JsonSchema.Example("\"Oslo\"")
    val startCity: String?,
    @JsonSchema.Description("City where the last leg ends, or null if it is unknown.")
    @JsonSchema.Example("\"Ullsåk\"")
    val endCity: String?,
    @JsonSchema.Description("One stop per gap between consecutive legs, no threshold. Empty with one leg.")
    val stops: List<TripStop>,
    @JsonSchema.Description("The legs, earliest start first.")
    val trips: List<VehicleTripLeg>,
)

/** The local trips at the cabin: no cities, stops or speed. */
@Serializable
data class LocalTripGroup(
    @JsonSchema.Description("Number of local trips at the cabin.")
    @JsonSchema.Example("2")
    val tripCount: Int,
    @JsonSchema.Description("Total distance in kilometres, one decimal.")
    @JsonSchema.Example("7.7")
    val distanceKm: Double,
    @JsonSchema.Description("Total driving time in whole minutes.")
    @JsonSchema.Example("12")
    val drivingMinutes: Int,
    @JsonSchema.Description("The local trips, earliest start first.")
    val trips: List<VehicleTripLeg>,
)

@Serializable
data class TripStop(
    @JsonSchema.Description("End city of the leg before the stop, or null if it is unknown.")
    @JsonSchema.Example("\"Flå\"")
    val city: String?,
    @JsonSchema.Description("Minutes from the end of the leg before to the start of the next leg, never below 0.")
    @JsonSchema.Example("41")
    val minutes: Int,
)

@Serializable
data class VehicleTripLeg(
    @JsonSchema.Description("Unique identifier of the trip.")
    @JsonSchema.Example("\"b7d1e4a02c9f4a6e8d3f5a1b2c4d6e8f\"")
    val id: String,
    @JsonSchema.Description("When the trip starts (UTC instant).")
    @JsonSchema.Example("\"2026-11-27T16:05:00Z\"")
    val startTime: Instant,
    @JsonSchema.Description("When the trip ends (UTC instant).")
    @JsonSchema.Example("\"2026-11-27T18:28:00Z\"")
    val endTime: Instant,
    @JsonSchema.Description(
        "City where the trip starts, or null when the place is missing (dataQuality PLACE_MISSING).",
    )
    @JsonSchema.Example("\"Oslo\"")
    val startCity: String?,
    @JsonSchema.Description("Address where the trip starts, or null when the place is missing.")
    @JsonSchema.Example("\"Storgata 1\"")
    val startAddress: String?,
    @JsonSchema.Description("Coordinates of the start, or null when the trip has none (archive trips).")
    val startPoint: TripStartPointResponse?,
    @JsonSchema.Description("City where the trip ends, or null when the place is missing (dataQuality PLACE_MISSING).")
    @JsonSchema.Example("\"Flå\"")
    val endCity: String?,
    @JsonSchema.Description("Address where the trip ends, or null when the place is missing.")
    @JsonSchema.Example("\"Hovedveien 2\"")
    val endAddress: String?,
    @JsonSchema.Description("Coordinates of the end, or null when the trip has none (archive trips).")
    val endPoint: TripEndPointResponse?,
    @JsonSchema.Description("Distance in kilometres, one decimal.")
    @JsonSchema.Example("118.9")
    val distanceKm: Double,
    @JsonSchema.Description("Driving time in whole minutes.")
    @JsonSchema.Example("143")
    val drivingMinutes: Int,
    @JsonSchema.Description("Average speed of the trip in km/h as stored, one decimal.")
    @JsonSchema.Example("49.9")
    val averageSpeedKmh: Double,
    @JsonSchema.Description("COMPLETE, or PLACE_MISSING when the place lookup failed so city or address is null.")
    @JsonSchema.Example("\"COMPLETE\"")
    val dataQuality: DataQuality,
)

/** Own class for the start and the end, see [ToCabinTripGroup]. */
@Serializable
data class TripStartPointResponse(
    @JsonSchema.Description("Latitude in degrees.")
    @JsonSchema.Example("59.9")
    val latitude: Double,
    @JsonSchema.Description("Longitude in degrees.")
    @JsonSchema.Example("10.7")
    val longitude: Double,
)

@Serializable
data class TripEndPointResponse(
    @JsonSchema.Description("Latitude in degrees.")
    @JsonSchema.Example("59.9")
    val latitude: Double,
    @JsonSchema.Description("Longitude in degrees.")
    @JsonSchema.Example("10.7")
    val longitude: Double,
)

/** Own classes for the check-in and check-out of a visit, see [ToCabinTripGroup]. */
@Serializable
data class VisitCheckInResponse(
    @JsonSchema.Description("When the guests checked in (UTC).")
    @JsonSchema.Example("\"2026-11-27T17:42:00Z\"")
    val time: Instant,
    @JsonSchema.Description("What registered the check-in: CHECK_IN_SENSOR, VEHICLE_TRIP or CALENDAR_EVENT.")
    @JsonSchema.Example("\"VEHICLE_TRIP\"")
    val sourceName: CheckInOutSource,
)

@Serializable
data class VisitCheckOutResponse(
    @JsonSchema.Description("When the guests checked out (UTC).")
    @JsonSchema.Example("\"2026-11-29T12:10:00Z\"")
    val time: Instant,
    @JsonSchema.Description("What registered the check-out: CHECK_IN_SENSOR, VEHICLE_TRIP or CALENDAR_EVENT.")
    @JsonSchema.Example("\"VEHICLE_TRIP\"")
    val sourceName: CheckInOutSource,
)
