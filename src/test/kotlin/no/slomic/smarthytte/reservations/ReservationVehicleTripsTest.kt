package no.slomic.smarthytte.reservations

import io.kotest.core.spec.style.ShouldSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.datetime.LocalDate
import no.slomic.smarthytte.checkinouts.CheckIn
import no.slomic.smarthytte.checkinouts.CheckInOutSource
import no.slomic.smarthytte.checkinouts.CheckOut
import no.slomic.smarthytte.vehicletrips.DataQuality
import no.slomic.smarthytte.vehicletrips.GeoPoint
import no.slomic.smarthytte.vehicletrips.VehicleTrip
import no.slomic.smarthytte.vehicletrips.createTrip
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

private val today = LocalDate(2026, 12, 10)

private fun trip(
    id: String,
    start: String,
    end: String,
    startCity: String? = "Oslo",
    endCity: String? = "Flå",
    km: Double = 10.0,
    minutes: Int = 30,
    speed: Double = 50.0,
): VehicleTrip = createTrip(startCity, endCity, start, end, id = id)
    .copy(distance = km, duration = minutes.minutes, averageSpeed = speed)

private fun visit(
    id: String = "r1",
    start: String = "2026-11-27T16:00:00Z",
    to: List<VehicleTrip> = emptyList(),
    at: List<VehicleTrip> = emptyList(),
    from: List<VehicleTrip> = emptyList(),
) = createReservation(id, start, "2026-11-29T13:00:00Z").copy(
    toCabinVehicleTrips = to,
    atCabinVehicleTrips = at,
    fromCabinVehicleTrips = from,
)

private fun vehicleTrips(
    year: Int,
    reservations: List<Reservation>,
    today: LocalDate,
    all: List<Reservation> = reservations,
) = toVehicleTripsResponse(
    year = year,
    reservations = reservations,
    today = today,
    timeline = ReservationTimeline(all, today),
)

class ReservationVehicleTripsTest :
    ShouldSpec({
        should("leave out reservations without trips and give an empty summary") {
            val response = vehicleTrips(2026, listOf(visit()), today)

            response.visits.shouldBeEmpty()
            response.summary shouldBe VehicleTripYearSummary(0, 0, 0.0, 0, null, null)
        }

        should("number visits like the reservation list, counting reservations outside the window and without trips") {
            val t = trip("t", "2026-03-01T10:00:00Z", "2026-03-01T11:00:00Z")
            val earlier = visit("a", start = "2026-01-10T16:00:00Z")
            val withTrips = visit("b", start = "2026-03-01T16:00:00Z", to = listOf(t))
            val lastYear = visit("c", start = "2025-12-01T16:00:00Z")

            val response = vehicleTrips(2026, listOf(withTrips), today, all = listOf(lastYear, earlier, withTrips))

            response.visits.single().reservationOrderInYear shouldBe 2
        }

        should("number an upcoming visit after the started reservations of its year") {
            val t = trip("t", "2026-12-20T10:00:00Z", "2026-12-20T11:00:00Z")
            val started = visit("a", start = "2026-01-10T16:00:00Z")
            val upcoming = visit("b", start = "2026-12-20T16:00:00Z", to = listOf(t))

            val response = vehicleTrips(2026, listOf(upcoming), today, all = listOf(started, upcoming))

            response.visits.single().reservationOrderInYear shouldBe 2
        }

        should("break a tie on the same start date by id when numbering visits") {
            val t = trip("t", "2026-03-01T10:00:00Z", "2026-03-01T11:00:00Z")
            val first = visit("a", start = "2026-03-01T16:00:00Z", to = listOf(t))
            val second = visit("b", start = "2026-03-01T16:00:00Z", to = listOf(t))

            val response = vehicleTrips(2026, listOf(second, first), today)

            response.visits.associate { it.id to it.reservationOrderInYear } shouldBe mapOf("a" to 1, "b" to 2)
        }

        should("only keep reservations that start in the UTC year") {
            val t = trip("t", "2026-01-01T10:00:00Z", "2026-01-01T11:00:00Z")
            val reservations = listOf(
                visit("before", start = "2025-12-31T23:30:00Z", to = listOf(t)),
                visit("first", start = "2026-01-01T00:00:00Z", to = listOf(t)),
            )

            vehicleTrips(2026, reservations, today).visits.map { it.id } shouldBe listOf("first")
        }

        should("have only an atCabin group when only local trips exist") {
            val local = trip("l", "2026-11-28T10:00:00Z", "2026-11-28T10:10:00Z", km = 3.85, minutes = 10)
            val visit = vehicleTrips(2026, listOf(visit(at = listOf(local))), today).visits.single()

            visit.toCabin.shouldBeNull()
            visit.fromCabin.shouldBeNull()
            visit.atCabin.shouldNotBeNull().tripCount shouldBe 1
            visit.totals.tripCount shouldBe 1
        }

        should("map one leg without stops") {
            val leg =
                trip("t1", "2026-11-27T16:05:00Z", "2026-11-27T18:28:00Z", km = 118.94, minutes = 143, speed = 49.96)
            val group = vehicleTrips(2026, listOf(visit(to = listOf(leg))), today)
                .visits.single().toCabin.shouldNotBeNull()

            group.stops.shouldBeEmpty()
            group.startCity shouldBe "Oslo"
            group.endCity shouldBe "Flå"
            group.distanceKm shouldBe 118.9
            group.drivingMinutes shouldBe 143
            group.averageSpeedKmh shouldBe 50.0
            group.trips.single().distanceKm shouldBe 118.9
        }

        should("make a stop between two legs and sort the legs by start") {
            val second = trip("b", "2026-11-27T18:09:00Z", "2026-11-27T19:00:00Z", "Flå", "Ullsåk", minutes = 51)
            val first = trip("a", "2026-11-27T16:00:00Z", "2026-11-27T17:28:00Z", "Oslo", "Flå", minutes = 88)
            val group = vehicleTrips(2026, listOf(visit(to = listOf(second, first))), today)
                .visits.single().toCabin.shouldNotBeNull()

            group.trips.map { it.id } shouldBe listOf("a", "b")
            group.stops shouldBe listOf(TripStop(city = "Flå", minutes = 41))
            group.startCity shouldBe "Oslo"
            group.endCity shouldBe "Ullsåk"
        }

        should("clamp a negative stop to 0 and keep a missing stop city null") {
            val first = trip("a", "2026-11-27T16:00:00Z", "2026-11-27T17:30:00Z", endCity = null)
            val second = trip("b", "2026-11-27T17:00:00Z", "2026-11-27T18:00:00Z")
            val group = vehicleTrips(2026, listOf(visit(from = listOf(first, second))), today)
                .visits.single().fromCabin.shouldNotBeNull()

            group.stops shouldBe listOf(TripStop(city = null, minutes = 0))
        }

        should("give null cities and points for a leg without them, and keep the data quality") {
            val leg = trip("a", "2026-11-27T16:00:00Z", "2026-11-27T17:00:00Z", null, null)
                .copy(dataQuality = DataQuality.PLACE_MISSING, startAddress = null, endAddress = null)
            val group = vehicleTrips(2026, listOf(visit(to = listOf(leg))), today)
                .visits.single().toCabin.shouldNotBeNull()

            group.startCity.shouldBeNull()
            group.endCity.shouldBeNull()
            group.trips.single().startPoint.shouldBeNull()
            group.trips.single().dataQuality shouldBe DataQuality.PLACE_MISSING
        }

        should("map coordinates") {
            val leg = trip("a", "2026-11-27T16:00:00Z", "2026-11-27T17:00:00Z")
                .copy(startPoint = GeoPoint(59.9, 10.7), endPoint = GeoPoint(60.4, 9.4))
            val mapped = vehicleTrips(2026, listOf(visit(to = listOf(leg))), today)
                .visits.single().toCabin.shouldNotBeNull().trips.single()

            mapped.startPoint shouldBe TripStartPointResponse(59.9, 10.7)
            mapped.endPoint shouldBe TripEndPointResponse(60.4, 9.4)
        }

        should("handle a zero driving time") {
            val leg = trip("a", "2026-11-27T16:00:00Z", "2026-11-27T16:00:00Z", km = 0.0, minutes = 0, speed = 0.0)
            val totals = vehicleTrips(2026, listOf(visit(to = listOf(leg))), today).visits.single().totals

            totals shouldBe VisitTripTotals(tripCount = 1, distanceKm = 0.0, drivingMinutes = 0, averageSpeedKmh = 0.0)
        }

        should("round every total once from unrounded values and use the mean of the leg speeds") {
            // 0.04 + 0.04 = 0.08 -> 0.1 once, not 0.0 + 0.0
            val a = trip("a", "2026-11-27T16:00:00Z", "2026-11-27T16:10:00Z", km = 0.04, minutes = 1, speed = 40.0)
            val b = trip("b", "2026-11-27T17:00:00Z", "2026-11-27T17:10:00Z", km = 0.04, minutes = 1, speed = 61.0)
            val response = vehicleTrips(2026, listOf(visit(to = listOf(a), from = listOf(b))), today)
            val visit = response.visits.single()

            visit.toCabin.shouldNotBeNull().distanceKm shouldBe 0.0
            visit.totals.distanceKm shouldBe 0.1
            visit.totals.averageSpeedKmh shouldBe 50.5
            response.summary.distanceKm shouldBe 0.1
        }

        should("count every leg, sum the year and sort visits latest first, then id") {
            val t = trip("t", "2026-03-01T10:00:00Z", "2026-03-01T11:00:00Z", km = 20.0, minutes = 60)
            val reservations = listOf(
                visit("b", start = "2026-03-01T16:00:00Z", to = listOf(t), at = listOf(t)),
                visit("a", start = "2026-03-01T16:00:00Z", to = listOf(t)),
                visit("c", start = "2026-05-01T16:00:00Z", from = listOf(t)),
            )
            val response = vehicleTrips(2026, reservations, today)

            response.visits.map { it.id } shouldBe listOf("c", "a", "b")
            response.visits.shouldHaveSize(3)
            response.summary shouldBe
                VehicleTripYearSummary(
                    visitCount = 3,
                    tripCount = 4,
                    distanceKm = 80.0,
                    drivingMinutes = 240,
                    avgToCabinMinutes = 60,
                    avgFromCabinMinutes = 60,
                )
        }

        should("average the driving time to and from the cabin over the visits that have such trips") {
            val short = trip("s", "2026-03-01T10:00:00Z", "2026-03-01T11:00:00Z", minutes = 100)
            val long = trip("l", "2026-05-01T10:00:00Z", "2026-05-01T12:00:00Z", minutes = 121)
            val reservations = listOf(
                visit("a", start = "2026-03-01T16:00:00Z", to = listOf(short), from = listOf(short)),
                visit("b", start = "2026-05-01T16:00:00Z", to = listOf(long)),
                visit("c", start = "2026-06-01T16:00:00Z", at = listOf(short)),
            )
            val summary = vehicleTrips(2026, reservations, today).summary

            // (100 + 121) / 2 = 110.5 -> 110, decimals dropped; the visit without to/from trips is not counted
            summary.avgToCabinMinutes shouldBe 110
            summary.avgFromCabinMinutes shouldBe 100
        }

        should("give no average when no visit has trips to or from the cabin") {
            val local = trip("l", "2026-03-01T10:00:00Z", "2026-03-01T10:10:00Z")
            val summary = vehicleTrips(2026, listOf(visit(at = listOf(local))), today).summary

            summary.avgToCabinMinutes.shouldBeNull()
            summary.avgFromCabinMinutes.shouldBeNull()
        }

        should("map status and check-in") {
            val reservation = visit(to = listOf(trip("t", "2026-11-27T16:00:00Z", "2026-11-27T17:00:00Z")))
            reservation.checkIn = CheckIn(
                time = Instant.parse("2026-11-27T18:00:00Z"),
                sourceName = CheckInOutSource.VEHICLE_TRIP,
                sourceId = "t",
            )
            reservation.checkOut = CheckOut(
                time = Instant.parse("2026-11-29T12:00:00Z"),
                sourceName = CheckInOutSource.CHECK_IN_SENSOR,
                sourceId = "s",
            )
            val mapped = vehicleTrips(2026, listOf(reservation), today).visits.single()

            mapped.status shouldBe VisitStatus.COMPLETED
            mapped.checkIn shouldBe
                VisitCheckInResponse(Instant.parse("2026-11-27T18:00:00Z"), CheckInOutSource.VEHICLE_TRIP)
            mapped.checkOut shouldBe
                VisitCheckOutResponse(Instant.parse("2026-11-29T12:00:00Z"), CheckInOutSource.CHECK_IN_SENSOR)
        }
    })
