package no.slomic.smarthytte.statistics

import kotlinx.datetime.LocalDate
import kotlinx.datetime.Month
import no.slomic.smarthytte.common.MONTHS_PER_YEAR
import no.slomic.smarthytte.common.PERCENT_FACTOR
import no.slomic.smarthytte.common.daysUntilSafe
import no.slomic.smarthytte.common.firstDayOfYear
import no.slomic.smarthytte.common.firstDayOfYearAfter
import no.slomic.smarthytte.common.monthNameOf
import no.slomic.smarthytte.common.round1
import no.slomic.smarthytte.common.utcDateNow
import no.slomic.smarthytte.guests.Gender
import no.slomic.smarthytte.guests.Guest
import no.slomic.smarthytte.guests.GuestAvatarService
import no.slomic.smarthytte.guests.GuestQueryService
import no.slomic.smarthytte.guests.guestAvatarUrl
import no.slomic.smarthytte.properties.StatisticsPropertiesHolder
import no.slomic.smarthytte.properties.loadProperties
import no.slomic.smarthytte.reservations.Reservation
import no.slomic.smarthytte.reservations.ReservationSystemService
import no.slomic.smarthytte.reservations.countByMonth
import no.slomic.smarthytte.statistics.calculator.CabinFunFactContext
import no.slomic.smarthytte.statistics.calculator.CabinTotals
import no.slomic.smarthytte.statistics.calculator.GuestFunFactContext
import no.slomic.smarthytte.statistics.calculator.MonthDates
import no.slomic.smarthytte.statistics.calculator.StayInfo
import no.slomic.smarthytte.statistics.calculator.ToCabinDriving
import no.slomic.smarthytte.statistics.calculator.aggregateGuestVisitStats
import no.slomic.smarthytte.statistics.calculator.calculateCabinFunFacts
import no.slomic.smarthytte.statistics.calculator.calculateGuestFunFacts
import no.slomic.smarthytte.statistics.calculator.calculateGuestProfileStats
import no.slomic.smarthytte.statistics.calculator.calculateGuestStandings
import no.slomic.smarthytte.statistics.calculator.calculateGuestStats
import no.slomic.smarthytte.statistics.calculator.calculateMonthDrivingDistanceStats
import no.slomic.smarthytte.statistics.calculator.calculateMonthDrivingMomentStats
import no.slomic.smarthytte.statistics.calculator.calculateMonthDrivingTimeStats
import no.slomic.smarthytte.statistics.calculator.calculateMonthlyDaysStats
import no.slomic.smarthytte.statistics.calculator.calculateMonthlyGuestStats
import no.slomic.smarthytte.statistics.calculator.calculateMonthlyNightsStats
import no.slomic.smarthytte.statistics.calculator.calculateMonthlyVisitDeltas
import no.slomic.smarthytte.statistics.calculator.calculateNextVisitFunFacts
import no.slomic.smarthytte.statistics.calculator.calculateYearDaysStats
import no.slomic.smarthytte.statistics.calculator.calculateYearDrivingDistanceStats
import no.slomic.smarthytte.statistics.calculator.calculateYearDrivingMomentStats
import no.slomic.smarthytte.statistics.calculator.calculateYearDrivingTimeStats
import no.slomic.smarthytte.statistics.calculator.calculateYearNightsStats
import no.slomic.smarthytte.statistics.calculator.computeMonthOccupancy
import no.slomic.smarthytte.statistics.calculator.computeYearGuestStats
import no.slomic.smarthytte.statistics.calculator.computeYearOccupancy
import no.slomic.smarthytte.statistics.model.AgeGroup
import no.slomic.smarthytte.statistics.model.AllGuestsStats
import no.slomic.smarthytte.statistics.model.CurrentReservationInfo
import no.slomic.smarthytte.statistics.model.CurrentYearStats
import no.slomic.smarthytte.statistics.model.GenderDistribution
import no.slomic.smarthytte.statistics.model.GuestProfileStats
import no.slomic.smarthytte.statistics.model.GuestRanking
import no.slomic.smarthytte.statistics.model.GuestStats
import no.slomic.smarthytte.statistics.model.GuestVisitStats
import no.slomic.smarthytte.statistics.model.LiveGuestStats
import no.slomic.smarthytte.statistics.model.LiveStats
import no.slomic.smarthytte.statistics.model.MonthStats
import no.slomic.smarthytte.statistics.model.MonthVisitsStats
import no.slomic.smarthytte.statistics.model.MonthlyVisitCount
import no.slomic.smarthytte.statistics.model.NextReservationInfo
import no.slomic.smarthytte.statistics.model.OccupancyStats
import no.slomic.smarthytte.statistics.model.YearEvStats
import no.slomic.smarthytte.statistics.model.YearStats
import no.slomic.smarthytte.statistics.model.YearVisitsStats
import no.slomic.smarthytte.statistics.model.toLive
import no.slomic.smarthytte.statistics.model.toTopGuestByDays
import no.slomic.smarthytte.vehicletrips.VehicleTrip

private val BY_START_DATE_THEN_ID = compareBy<Reservation> { it.startDate }.thenBy { it.id }

private const val TOP_GUESTS_LIMIT = 10
private const val KWH_PER_100KM_FACTOR = 100
private const val AGE_CHILD_MAX = 12
private const val AGE_TEEN_MIN = 13
private const val AGE_TEEN_MAX = 17
private const val AGE_YOUNG_ADULT_MIN = 18
private const val AGE_YOUNG_ADULT_MAX = 30
private const val AGE_ADULT_MIN = 31
private const val AGE_ADULT_MAX = 50
private const val AGE_SENIOR_MIN = 51

@Suppress("TooManyFunctions")
class StatsService(
    private val reservationService: ReservationSystemService,
    private val guestQueryService: GuestQueryService,
    private val guestAvatarService: GuestAvatarService,
    private val dataStartDate: LocalDate =
        LocalDate.parse(loadProperties<StatisticsPropertiesHolder>().statistics.dataStartDate),
) {

    suspend fun getLiveStats(): LiveStats {
        val today = utcDateNow()
        val allReservations = reservationService.all()
        val allGuests = guestQueryService.allGuests()
        val guestsById = allGuests.associateBy { it.id }
        val avatarUrlsByGuestId = guestAvatarService.allAvatarVersionTimes()
            .mapValues { (guestId, versionTime) -> guestAvatarUrl(guestId, versionTime) }

        // The stay is still current on its check-out day, until the date has passed, so the mirror can show the last
        // day. If one stay ends and another starts today, the arriving one is current.
        val current = allReservations.filter { it.hasStarted && it.endDate >= today }.maxByOrNull { it.startDate }
        val next = allReservations.filter { !it.hasStarted }.minWithOrNull(BY_START_DATE_THEN_ID)

        val orderById = reservationOrderById(allReservations)

        fun guestsOf(r: Reservation) = calculateGuestStats(r, today, allReservations, guestsById, avatarUrlsByGuestId)

        val currentGuests = current?.let(::guestsOf).orEmpty()
        val currentInfo = current?.let { currentReservationInfo(it, currentGuests, today, orderById, allReservations) }
        val nextInfo = next?.let { nextReservationInfo(it, guestsOf(it), today, orderById, allReservations) }

        // All-time totals only count reservations that have started, i.e. future bookings are excluded
        val startedReservations = allReservations.filter { it.hasStarted }

        val guestFunFacts = currentInfo?.let { info ->
            val context =
                guestFunFactContext(
                    current,
                    info,
                    startedReservations,
                    allReservations,
                    guestsById,
                    today,
                    dataStartDate,
                )
            calculateGuestFunFacts(currentGuests, context)
        }.orEmpty()

        val cabinContext = CabinFunFactContext(
            today = today,
            dataStartDate = dataStartDate,
            isOccupied = current != null,
            totals = cabinTotalsOf(startedReservations, allGuests.size),
            currentYear = getYearStats(today.year),
            previousYear = getYearStats(today.year - 1),
        )

        return LiveStats(
            isOccupied = current != null,
            currentReservation = currentInfo,
            nextReservation = nextInfo,
            allTimeVisits = startedReservations.size,
            allTimeNights = startedReservations.sumOf { it.durationNights },
            allTimeUniqueGuests = allGuests.size,
            guestFunFacts = guestFunFacts,
            cabinFunFacts = calculateCabinFunFacts(cabinContext),
            nextVisitFunFacts = nextInfo?.let {
                calculateNextVisitFunFacts(it, isOccupied = current != null)
            }.orEmpty(),
        )
    }

    suspend fun getCurrentYearStats(): CurrentYearStats {
        val currentYear = utcDateNow().year
        val allReservations = startedReservations()
        val yearReservations = allReservations.filter { it.startDate.year == currentYear }
        val totalNights = yearReservations.sumOf { it.durationNights }
        val totalKm =
            yearReservations
                .flatMap { it.toCabinVehicleTrips + it.fromCabinVehicleTrips }
                .sumOf { it.distance }
                .takeIf { it > 0 }

        return CurrentYearStats(
            year = currentYear,
            visits = yearReservations.size,
            totalNights = totalNights,
            totalDistanceKm = totalKm?.round1(),
        )
    }

    suspend fun getAvailableYears(): List<Int> {
        val allReservations = startedReservations()
        return allReservations.map { it.startDate.year }.distinct().sorted()
    }

    suspend fun getYearStats(year: Int): YearStats {
        val allReservations = startedReservations()
        val allGuests = guestQueryService.allGuests()
        val guestsById = allGuests.associateBy { it.id }
        val byYear = allReservations.groupBy { it.startDate.year }
        val yearReservations = byYear[year] ?: emptyList()

        val jan1 = firstDayOfYear(year)
        val jan1Next = firstDayOfYearAfter(year)

        val visitStats = computeYearVisitStats(year, allReservations, yearReservations)
        val daysStats = calculateYearDaysStats(year, allReservations, yearReservations)
        val nightsStats = calculateYearNightsStats(year, allReservations, yearReservations)
        val occupancy = computeYearOccupancy(year, allReservations)
        val guestStats = computeYearGuestStats(year, allReservations, guestsById)
        val drivingDistance = calculateYearDrivingDistanceStats(jan1, jan1Next, allReservations)
        val ev = computeYearEvStats(yearReservations)

        val drivingTime =
            calculateYearDrivingTimeStats(jan1, jan1Next, allReservations)
                .takeIf { it.avgToCabinMinutes != null || it.avgFromCabinMinutes != null }
        val drivingMoments =
            calculateYearDrivingMomentStats(jan1, jan1Next, allReservations)
                .takeIf { it.avgDepartureHomeMinutes != null || it.avgDepartureCabinMinutes != null }

        val months =
            Month.entries.map { month ->
                buildMonthStats(year, month, allReservations, byYear, guestsById)
            }

        return YearStats(
            year = year,
            visits = visitStats,
            days = daysStats,
            nights = nightsStats,
            occupancy = OccupancyStats(
                dayOccupancy = occupancy.dayOccupancy,
                weekOccupancy = occupancy.weekOccupancy,
                monthOccupancy = occupancy.monthOccupancy,
            ),
            topGuestByDays = guestStats.topGuestByDays?.toTopGuestByDays(),
            newGuests = guestStats.newGuests,
            guests = guestStats.allGuestsSorted,
            drivingDistance = drivingDistance,
            ev = ev,
            drivingTime = drivingTime,
            drivingMoments = drivingMoments,
            months = months,
        )
    }

    suspend fun getMonthStats(year: Int, month: Int): MonthStats {
        val kotlinMonth = Month.entries[month - 1]
        val allReservations = startedReservations()
        val allGuests = guestQueryService.allGuests()
        val guestsById = allGuests.associateBy { it.id }
        val byYear = allReservations.groupBy { it.startDate.year }

        return buildMonthStats(year, kotlinMonth, allReservations, byYear, guestsById)
    }

    /** The profile of one guest as of today, or null if there is no guest with [guestId]. */
    suspend fun getGuestProfileStats(guestId: String): GuestProfileStats? {
        val guestsById = guestQueryService.allGuests().associateBy { it.id }
        val avatarUrl = guestAvatarService.allAvatarVersionTimes()[guestId]?.let { guestAvatarUrl(guestId, it) }
        return calculateGuestProfileStats(
            guestId = guestId,
            today = utcDateNow(),
            allReservations = reservationService.all(),
            guestsById = guestsById,
            dataStartDate = dataStartDate,
            avatarUrl = avatarUrl,
        )
    }

    suspend fun getAllGuestsStats(): AllGuestsStats {
        val allGuests = guestQueryService.allGuests()
        val allReservations = startedReservations()
        val guestsById = allGuests.associateBy { it.id }

        val currentYear = utcDateNow().year
        val firstYear = allReservations.minOfOrNull { it.startDate.year } ?: currentYear
        val jan1 = firstDayOfYear(firstYear)
        val jan1Next = firstDayOfYearAfter(currentYear)

        val guestVisitStats = aggregateGuestVisitStats(jan1, jan1Next, allReservations, guestsById, currentYear)

        val topByVisits = guestVisitStats
            .sortedWith(compareByDescending<GuestVisitStats> { it.totalVisits }.then(GuestVisitStats.COMPARATOR))
            .take(TOP_GUESTS_LIMIT)
            .map { it.toGuestRanking() }
        val topByDays = guestVisitStats
            .sortedWith(GuestVisitStats.COMPARATOR)
            .take(TOP_GUESTS_LIMIT)
            .map { it.toGuestRanking() }

        val maleCount = allGuests.count { it.gender == Gender.MALE }
        val femaleCount = allGuests.count { it.gender == Gender.FEMALE }
        val total = allGuests.size.toDouble().coerceAtLeast(1.0)
        val genderDist =
            GenderDistribution(
                maleCount = maleCount,
                femaleCount = femaleCount,
                malePercent = (maleCount / total * PERCENT_FACTOR).round1(),
                femalePercent = (femaleCount / total * PERCENT_FACTOR).round1(),
            )

        val ageBuckets =
            listOf(
                "0-12" to (0..AGE_CHILD_MAX),
                "13-17" to (AGE_TEEN_MIN..AGE_TEEN_MAX),
                "18-30" to (AGE_YOUNG_ADULT_MIN..AGE_YOUNG_ADULT_MAX),
                "31-50" to (AGE_ADULT_MIN..AGE_ADULT_MAX),
                "51+" to (AGE_SENIOR_MIN..Int.MAX_VALUE),
            )
        val ageGroups =
            ageBuckets.map { (label, range) ->
                val count = allGuests.count { (currentYear - it.birthYear.toInt()) in range }
                AgeGroup(label, guestCount = count, percent = (count / total * PERCENT_FACTOR).round1())
            }

        return AllGuestsStats(
            topGuestsByVisits = topByVisits,
            topGuestsByDays = topByDays,
            genderDistribution = genderDist,
            ageGroups = ageGroups,
        )
    }

    // Year, month and guest stats only count reservations that have started, i.e. future bookings are excluded
    private suspend fun startedReservations(): List<Reservation> = reservationService.all().filter { it.hasStarted }

    private fun GuestVisitStats.toGuestRanking() = GuestRanking(
        guestId = guestId,
        firstName = firstName,
        lastName = lastName,
        totalVisits = totalVisits,
        totalDays = totalDays,
    )

    private fun buildMonthStats(
        year: Int,
        month: Month,
        allReservations: List<Reservation>,
        byYear: Map<Int, List<Reservation>>,
        guestsById: Map<String, Guest>,
    ): MonthStats {
        val dates = MonthDates(year, month)
        val yearReservations = byYear[year] ?: emptyList()
        val monthlyReservations = yearReservations.filter { it.startDate.month == month }
        val totalVisits = monthlyReservations.size

        val countsByMonth = yearReservations.countByMonth()
        val deltas = calculateMonthlyVisitDeltas(allReservations, countsByMonth, dates, totalVisits)
        val daysStats = calculateMonthlyDaysStats(allReservations, dates)
        val nightsStats = calculateMonthlyNightsStats(allReservations, dates)
        val occupancy = computeMonthOccupancy(allReservations, dates)

        val guestStats = calculateMonthlyGuestStats(year, guestsById, dates, allReservations)

        val monthFrom = dates.firstOfMonth
        val monthTo = dates.firstOfNextMonth
        val drivingDistance = calculateMonthDrivingDistanceStats(monthFrom, monthTo, allReservations)
        val drivingTime =
            calculateMonthDrivingTimeStats(monthFrom, monthTo, allReservations)
                .takeIf { it.avgToCabinMinutes != null || it.avgFromCabinMinutes != null }
        val drivingMoments =
            calculateMonthDrivingMomentStats(monthFrom, monthTo, allReservations)
                .takeIf { it.avgDepartureHomeMinutes != null || it.avgDepartureCabinMinutes != null }

        return MonthStats(
            year = year,
            monthNumber = month.ordinal + 1,
            monthName = monthNameOf(month),
            visits = MonthVisitsStats(
                totalVisits = totalVisits,
                comparedToPreviousMonth = deltas.comparedToPreviousMonth,
                comparedToSameMonthLastYear = deltas.comparedToSameMonthLastYear,
                comparedToYearToDateAverage = deltas.comparedToYearToDateAverage,
            ),
            days = daysStats,
            nights = nightsStats,
            occupancy = OccupancyStats(
                dayOccupancy = occupancy.percentDaysOccupied,
                weekOccupancy = occupancy.percentWeeksOccupied,
            ),
            guests = guestStats,
            drivingDistance = drivingDistance,
            drivingTime = drivingTime,
            drivingMoments = drivingMoments,
        )
    }

    private fun computeYearVisitStats(
        year: Int,
        allReservations: List<Reservation>,
        yearReservations: List<Reservation>,
    ): YearVisitsStats {
        val totalVisits = yearReservations.size
        val prevYearVisits = allReservations.count { it.startDate.year == year - 1 }
        val avgMonthlyVisits = (totalVisits.toDouble() / MONTHS_PER_YEAR).round1()
        val avgGroupSize =
            yearReservations
                .map { it.guestIds.size }
                .takeIf { it.isNotEmpty() }
                ?.average()
                ?.round1()
                ?.takeIf { it > 0 }
        val countsByMonth = yearReservations.countByMonth()
        val monthMostVisits =
            countsByMonth
                .maxByOrNull { it.value }
                ?.takeIf { it.value > 0 }
                ?.let { MonthlyVisitCount(it.key.ordinal + 1, monthNameOf(it.key), visitCount = it.value) }
        val monthFewestVisits =
            countsByMonth
                .filter { it.value > 0 }
                .minByOrNull { it.value }
                ?.let { MonthlyVisitCount(it.key.ordinal + 1, monthNameOf(it.key), visitCount = it.value) }
        return YearVisitsStats(
            totalVisits = totalVisits,
            comparedToPreviousYear = totalVisits - prevYearVisits,
            avgMonthlyVisits = avgMonthlyVisits,
            avgGroupSize = avgGroupSize,
            monthMostVisits = monthMostVisits,
            monthFewestVisits = monthFewestVisits,
        )
    }

    /**
     * Only trips with energy values count: trips from the JLR Data Hub have none. The average is weighted by the
     * distance of those trips only, and the result is null when no trip has energy values.
     */
    private fun computeYearEvStats(yearReservations: List<Reservation>): YearEvStats? {
        val energyTrips = yearReservations
            .flatMap { it.toCabinVehicleTrips + it.fromCabinVehicleTrips }
            .mapNotNull(::toEnergyTripOrNull)
        if (energyTrips.isEmpty()) return null
        val totalKwh =
            energyTrips
                .sumOf { it.consumptionKwhPer100km * it.distanceKm / KWH_PER_100KM_FACTOR }
                .takeIf { it > 0 }
                ?.round1()
        val totalDist = energyTrips.sumOf { it.distanceKm }
        val avgKwhPer100km =
            totalDist
                .takeIf { it > 0 }
                ?.let { (energyTrips.sumOf { trip -> trip.consumptionKwhPer100km * trip.distanceKm } / it).round1() }
        val totalRegeneratedKwh = energyTrips.sumOf { it.regeneratedKwh ?: 0.0 }.takeIf { it > 0 }?.round1()
        return YearEvStats(
            totalEnergyConsumedKwh = totalKwh,
            avgEnergyConsumptionKwhPer100km = avgKwhPer100km,
            totalEnergyRegeneratedKwh = totalRegeneratedKwh,
        )
    }
}

/** A trip that has an energy consumption value, so the sums above can never see a null consumption. */
private data class EnergyTrip(val consumptionKwhPer100km: Double, val distanceKm: Double, val regeneratedKwh: Double?)

private fun toEnergyTripOrNull(trip: VehicleTrip): EnergyTrip? = trip.averageEnergyConsumption?.let {
    EnergyTrip(consumptionKwhPer100km = it, distanceKm = trip.distance, regeneratedKwh = trip.energyRegenerated)
}

/** Order number (from 1) of each reservation when sorted ascending on start date, then id. */
private fun reservationOrderById(reservations: List<Reservation>): Map<String, Int> = reservations
    .sortedWith(BY_START_DATE_THEN_ID)
    .withIndex()
    .associate { (index, r) -> r.id to index + 1 }

private fun currentReservationInfo(
    r: Reservation,
    guests: List<GuestStats>,
    today: LocalDate,
    orderById: Map<String, Int>,
    allReservations: List<Reservation>,
) = CurrentReservationInfo(
    r.id,
    r.startDate,
    r.endDate,
    r.live(guests),
    today.daysUntilSafe(r.endDate),
    orderById.getValue(r.id),
    orderInYear(r, allReservations),
)

private fun nextReservationInfo(
    r: Reservation,
    guests: List<GuestStats>,
    today: LocalDate,
    orderById: Map<String, Int>,
    allReservations: List<Reservation>,
) = NextReservationInfo(
    r.id,
    r.startDate,
    r.endDate,
    r.live(guests),
    today.daysUntilSafe(r.startDate),
    orderById.getValue(r.id),
    orderInYear(r, allReservations),
)

/** The guests with the dates of their own stay in this reservation. */
private fun Reservation.live(guests: List<GuestStats>): List<LiveGuestStats> {
    val staysByGuest = stays.associateBy { it.guestId }

    return guests.map { it.toLive(staysByGuest.getValue(it.guestId)) }
}

/**
 * Order number (from 1) of [reservation] among the started reservations with the same start year, sorted ascending on
 * start date, then id. For a reservation that has not started, this is the number of started ones in its year plus 1.
 */
private fun orderInYear(reservation: Reservation, allReservations: List<Reservation>): Int = allReservations.count {
    it.hasStarted &&
        it.startDate.year == reservation.startDate.year &&
        BY_START_DATE_THEN_ID.compare(it, reservation) < 0
} + 1

private fun guestFunFactContext(
    current: Reservation?,
    info: CurrentReservationInfo,
    startedReservations: List<Reservation>,
    allReservations: List<Reservation>,
    guestsById: Map<String, Guest>,
    today: LocalDate,
    dataStartDate: LocalDate,
) = GuestFunFactContext(
    today = today,
    stay = StayInfo(info.startDate, info.remainingNights),
    allTimeVisits = startedReservations.size,
    dataStartDate = dataStartDate,
    standings = calculateGuestStandings(today, allReservations, guestsById),
    toCabinDriving = ToCabinDriving(
        currentMinutes = current?.toCabinDrivingDuration?.inWholeMinutes?.toInt(),
        previousMinutes = startedReservations
            .filter { it.id != current?.id }
            .mapNotNull { it.toCabinDrivingDuration?.inWholeMinutes?.toInt() },
    ),
)

private fun cabinTotalsOf(startedReservations: List<Reservation>, uniqueGuests: Int) = CabinTotals(
    visits = startedReservations.size,
    nights = startedReservations.sumOf { it.durationNights },
    uniqueGuests = uniqueGuests,
)
