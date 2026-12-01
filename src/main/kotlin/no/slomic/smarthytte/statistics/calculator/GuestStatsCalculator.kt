package no.slomic.smarthytte.statistics.calculator

import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import no.slomic.smarthytte.common.firstDayOfYear
import no.slomic.smarthytte.common.firstDayOfYearAfter
import no.slomic.smarthytte.guests.Guest
import no.slomic.smarthytte.reservations.GuestStay
import no.slomic.smarthytte.reservations.Reservation
import no.slomic.smarthytte.reservations.VisitStatus
import no.slomic.smarthytte.reservations.daysByGuest
import no.slomic.smarthytte.reservations.nightsByGuest
import no.slomic.smarthytte.reservations.visitsByGuest
import no.slomic.smarthytte.statistics.model.GuestPeriodStats
import no.slomic.smarthytte.statistics.model.GuestProfileStats
import no.slomic.smarthytte.statistics.model.GuestStats
import no.slomic.smarthytte.statistics.model.GuestVisit
import no.slomic.smarthytte.statistics.model.GuestVisitStats

fun calculateMonthlyGuestStats(
    year: Int,
    guestsById: Map<String, Guest>,
    dates: MonthDates,
    allReservations: List<Reservation>,
): List<GuestVisitStats> = aggregateGuestVisitStats(
    periodStart = dates.firstOfMonth,
    periodEndExclusive = dates.firstOfNextMonth,
    reservations = allReservations,
    guestsById = guestsById,
    ageYear = year,
).sortedWith(GuestVisitStats.COMPARATOR)

data class YearGuestStats(
    val topGuestByDays: GuestVisitStats?,
    val newGuests: List<GuestVisitStats>,
    val allGuestsSorted: List<GuestVisitStats>,
)

fun computeYearGuestStats(
    year: Int,
    allReservations: List<Reservation>,
    guestsById: Map<String, Guest>,
): YearGuestStats {
    val jan1 = firstDayOfYear(year)
    val jan1Next = firstDayOfYearAfter(year)

    val guestYearStats = aggregateGuestVisitStats(
        periodStart = jan1,
        periodEndExclusive = jan1Next,
        reservations = allReservations,
        guestsById = guestsById,
        ageYear = year,
    )

    // A guest who arrived last year is not new, also when they arrive this year in a reservation that started earlier
    val prevYearGuests: Set<String> = allReservations
        .flatMap { it.stays }
        .filter { it.startDate.year == year - 1 }
        .map { it.guestId }
        .toSet()

    val newGuests = guestYearStats.filter { it.guestId !in prevYearGuests }.sortedWith(GuestVisitStats.COMPARATOR)
    val allGuestsSorted = guestYearStats.sortedWith(GuestVisitStats.COMPARATOR)
    val topGuestByDays = allGuestsSorted.maxByOrNull { it.totalDays }

    return YearGuestStats(topGuestByDays, newGuests, allGuestsSorted)
}

/**
 * Aggregates visits and days per guest for the period, with the guest's own stay (see [GuestStay]). A visit is counted
 * in the period of the guest's own arrival date, while days are counted within the period for all overlapping stays.
 * Guests without any visits or days in the period are excluded.
 */
fun aggregateGuestVisitStats(
    periodStart: LocalDate,
    periodEndExclusive: LocalDate,
    reservations: List<Reservation>,
    guestsById: Map<String, Guest>,
    ageYear: Int,
): List<GuestVisitStats> {
    val stays = reservations.flatMap { it.stays }
    val visitsByGuest = stays.filter { it.startsIn(periodStart, periodEndExclusive) }.visitsByGuest()
    val daysByGuest = stays
        .daysByGuest(periodStart, periodEndExclusive)
        .filterValues { it > 0 }

    return (visitsByGuest.keys + daysByGuest.keys)
        .toSet()
        .mapNotNull { guestId ->
            val guest = guestsById[guestId] ?: return@mapNotNull null
            GuestVisitStats(
                guestId = guestId,
                firstName = guest.firstName,
                lastName = guest.lastName,
                age = (ageYear - guest.birthYear.toInt()).coerceAtLeast(0),
                totalVisits = visitsByGuest[guestId] ?: 0,
                totalDays = daysByGuest[guestId] ?: 0,
            )
        }
}

/**
 * Builds live statistics for each guest in [reservation]. The list has every linked guest, whatever their own stay. The
 * numbers per guest count the guest's own stays that started on or before [today], and days are counted up to and
 * including [today]. Guests without an entry in [avatarUrlsByGuestId] have no avatar.
 */
fun calculateGuestStats(
    reservation: Reservation,
    today: LocalDate,
    allReservations: List<Reservation>,
    guestsById: Map<String, Guest>,
    avatarUrlsByGuestId: Map<String, String> = emptyMap(),
): List<GuestStats> {
    val startedReservations = allReservations.filter { it.startDate <= today }
    val rankings = GuestRankings.of(today, startedReservations, guestsById)
    val staysByGuest = allReservations.flatMap { it.stays }.groupBy { it.guestId }

    return reservation.stays
        .mapNotNull { stay ->
            val guest = guestsById[stay.guestId] ?: return@mapNotNull null
            val guestStays = staysByGuest[stay.guestId].orEmpty()
            val previousVisits = guestStays.filter {
                it.reservationId != reservation.id && it.startDate < stay.startDate
            }
            guestStatsOf(stay.guestId, guest, previousVisits, today, guestStays, avatarUrlsByGuestId, rankings)
        }
        .sortedWith(compareBy(GuestOrderKey.COMPARATOR) { GuestOrderKey(it) })
}

/**
 * How guests are listed in a reservation: by the days rank of the current year, then the all-time days rank (guests
 * without a rank last), then last name and first name.
 */
private data class GuestOrderKey(
    val currentYearDaysRank: Int?,
    val allTimeDaysRank: Int?,
    val lastName: String,
    val firstName: String,
) {
    constructor(stats: GuestStats) : this(
        currentYearDaysRank = stats.currentYear.daysRank,
        allTimeDaysRank = stats.allTime.daysRank,
        lastName = stats.lastName,
        firstName = stats.firstName,
    )

    companion object {
        val COMPARATOR: Comparator<GuestOrderKey> =
            compareBy<GuestOrderKey, Int?>(nullsLast()) { it.currentYearDaysRank }
                .thenBy(nullsLast()) { it.allTimeDaysRank }
                .thenBy { it.lastName }
                .thenBy { it.firstName }
    }
}

/**
 * Orders guest ids as [calculateGuestStats] lists the guests of a reservation, with the rankings as of [today]. Use it
 * to list the guests of a reservation outside the live statistics in the same order. Ids of unknown guests are not
 * supported.
 */
fun guestDaysRankComparator(
    today: LocalDate,
    allReservations: List<Reservation>,
    guestsById: Map<String, Guest>,
): Comparator<String> {
    val rankings = GuestRankings.of(today, allReservations.filter { it.startDate <= today }, guestsById)
    val keysById = guestsById.mapValues { (guestId, guest) ->
        GuestOrderKey(
            currentYearDaysRank = rankings.currentYear.periodStatsFor(guestId).daysRank,
            allTimeDaysRank = rankings.allTime.periodStatsFor(guestId).daysRank,
            lastName = guest.lastName,
            firstName = guest.firstName,
        )
    }

    return compareBy(GuestOrderKey.COMPARATOR) { keysById.getValue(it) }
}

/**
 * Builds the profile of the guest with [guestId] as of [today]: statistics for the guest, all visits of the guest with
 * their status, and fun facts. Returns null if the guest is unknown.
 *
 * A visit is ongoing from its start date until its end date (exclusive), completed when its end date has been reached
 * and upcoming before its start date. If the guest is at the cabin, [GuestStats.lastVisitDate] is the last visit
 * before the ongoing one and [GuestStats.isFirstVisit] tells if the ongoing visit is the first one. Otherwise
 * [GuestStats.isFirstVisit] is false.
 */
fun calculateGuestProfileStats(
    guestId: String,
    today: LocalDate,
    allReservations: List<Reservation>,
    guestsById: Map<String, Guest>,
    dataStartDate: LocalDate,
    avatarUrl: String? = null,
): GuestProfileStats? {
    val guest = guestsById[guestId] ?: return null
    val startedReservations = allReservations.filter { it.startDate <= today }
    val visits = allReservations.flatMap { it.stays }.filter { it.guestId == guestId }.sortedBy { it.startDate }
    val ongoing = visits.firstOrNull { it.visitStatus(today) == VisitStatus.ONGOING }
    val previousVisits = visits.filter {
        it.startDate <= today && (ongoing == null || it.startDate < ongoing.startDate)
    }

    val guestStats = guestStatsOf(
        guestId = guestId,
        guest = guest,
        previousVisits = previousVisits,
        today = today,
        guestStays = visits,
        avatarUrlsByGuestId = avatarUrl?.let { mapOf(guestId to it) }.orEmpty(),
        rankings = GuestRankings.of(today, startedReservations, guestsById),
    ).copy(isFirstVisit = ongoing != null && previousVisits.isEmpty())

    val guestVisits = visits.map {
        GuestVisit(it.startDate, it.endDate, it.days, it.nights, it.visitStatus(today))
    }

    return GuestProfileStats(
        guest = guestStats,
        visits = guestVisits,
        funFacts = calculateGuestProfileFunFacts(
            guestStats,
            guestVisits,
            GuestProfileFunFactContext(
                today = today,
                dataStartDate = dataStartDate,
                allTimeVisits = startedReservations.size,
                standings = calculateGuestStandings(today, allReservations, guestsById),
                companions = companionsOf(guestId, startedReservations, guestsById),
            ),
        ),
    )
}

/** The guests who have been at the cabin together with [guestId], with the number of visits they shared. */
private fun companionsOf(
    guestId: String,
    startedReservations: List<Reservation>,
    guestsById: Map<String, Guest>,
): List<Companion> = startedReservations
    .filter { guestId in it.guestIds }
    .flatMap { reservation -> reservation.guestIds.filter { it != guestId } }
    .groupingBy { it }
    .eachCount()
    .mapNotNull { (companionId, sharedVisits) ->
        guestsById[companionId]?.let { Companion(it.firstName, it.isFamily, sharedVisits) }
    }

/**
 * Statistics for one guest. [guestStays] are all stays of the guest and [previousVisits] those before the reference
 * visit, which decide [GuestStats.isFirstVisit] and [GuestStats.lastVisitDate]. Only stays that have started count.
 */
private fun guestStatsOf(
    guestId: String,
    guest: Guest,
    previousVisits: List<GuestStay>,
    today: LocalDate,
    guestStays: List<GuestStay>,
    avatarUrlsByGuestId: Map<String, String>,
    rankings: GuestRankings,
): GuestStats {
    val startedVisits = guestStays.filter { it.startDate <= today }
    return GuestStats(
        guestId = guestId,
        firstName = guest.firstName,
        lastName = guest.lastName,
        age = (today.year - guest.birthYear.toInt()).coerceAtLeast(0),
        isFamily = guest.isFamily,
        avatarUrl = avatarUrlsByGuestId[guestId],
        isFirstVisit = previousVisits.isEmpty(),
        firstVisitDate = startedVisits.minOfOrNull { it.startDate },
        lastVisitDate = previousVisits.filter { it.endDate <= today }.maxOfOrNull { it.endDate },
        yearsVisited = startedVisits.map { it.startDate.year }.distinct().sortedDescending(),
        currentYear = rankings.currentYear.periodStatsFor(guestId),
        allTime = rankings.allTime.periodStatsFor(guestId),
    )
}

/** Rankings of all guests this year and all time, counting only stays started up to and including today. */
private class GuestRankings(val currentYear: PeriodRanking, val allTime: PeriodRanking) {
    companion object {
        fun of(
            today: LocalDate,
            startedReservations: List<Reservation>,
            guestsById: Map<String, Guest>,
        ): GuestRankings {
            val periodEndExclusive = today.plus(DatePeriod(days = 1))
            val firstYear = startedReservations.minOfOrNull { it.startDate.year } ?: today.year

            fun rankingFrom(periodStart: LocalDate) = PeriodRanking(
                stats = aggregateGuestVisitStats(
                    periodStart = periodStart,
                    periodEndExclusive = periodEndExclusive,
                    reservations = startedReservations,
                    guestsById = guestsById,
                    ageYear = today.year,
                ),
                nightsByGuest = startedReservations
                    .flatMap { it.stays }
                    .filter { it.startsIn(periodStart, periodEndExclusive) }
                    .nightsByGuest(),
                familyGuestIds = guestsById.values.filter { it.isFamily }.map { it.id }.toSet(),
            )

            return GuestRankings(
                currentYear = rankingFrom(firstDayOfYear(today.year)),
                allTime = rankingFrom(firstDayOfYear(firstYear)),
            )
        }
    }
}

/** Visits per guest this year and all time (reservations started up to today), used to compare guests. */
data class GuestStanding(
    val guestId: String,
    val firstName: String,
    val isFamily: Boolean,
    val yearVisits: Int,
    val allTimeVisits: Int,
)

fun calculateGuestStandings(
    today: LocalDate,
    allReservations: List<Reservation>,
    guestsById: Map<String, Guest>,
): List<GuestStanding> {
    val startedReservations = allReservations.filter { it.startDate <= today }
    val periodEndExclusive = today.plus(DatePeriod(days = 1))
    val firstYear = startedReservations.minOfOrNull { it.startDate.year } ?: today.year

    fun visitsFrom(periodStart: LocalDate) = aggregateGuestVisitStats(
        periodStart = periodStart,
        periodEndExclusive = periodEndExclusive,
        reservations = startedReservations,
        guestsById = guestsById,
        ageYear = today.year,
    ).associate { it.guestId to it.totalVisits }

    val yearVisits = visitsFrom(firstDayOfYear(today.year))
    return visitsFrom(firstDayOfYear(firstYear)).map { (guestId, allTimeVisits) ->
        val guest = guestsById.getValue(guestId)
        GuestStanding(guestId, guest.firstName, guest.isFamily, yearVisits[guestId] ?: 0, allTimeVisits)
    }
}

private class PeriodRanking(
    stats: List<GuestVisitStats>,
    private val nightsByGuest: Map<String, Int>,
    familyGuestIds: Set<String>,
) {
    private val statsById = stats.associateBy { it.guestId }
    private val guestsOnlyStats = stats.filter { it.guestId !in familyGuestIds }
    private val visitsRanks = ranksBy(stats) { it.totalVisits }
    private val daysRanks = ranksBy(stats) { it.totalDays }
    private val visitsRanksAmongGuests = ranksBy(guestsOnlyStats) { it.totalVisits }
    private val daysRanksAmongGuests = ranksBy(guestsOnlyStats) { it.totalDays }

    fun periodStatsFor(guestId: String): GuestPeriodStats {
        val guestStats = statsById[guestId]
        return GuestPeriodStats(
            totalVisits = guestStats?.totalVisits ?: 0,
            totalDays = guestStats?.totalDays ?: 0,
            totalNights = nightsByGuest[guestId] ?: 0,
            visitsRank = visitsRanks[guestId],
            daysRank = daysRanks[guestId],
            visitsRankAmongGuests = visitsRanksAmongGuests[guestId],
            daysRankAmongGuests = daysRanksAmongGuests[guestId],
        )
    }

    // Standard competition ranking: tied guests share rank and the next rank is skipped (1, 2, 2, 4).
    private fun ranksBy(ranked: List<GuestVisitStats>, selector: (GuestVisitStats) -> Int): Map<String, Int> {
        val values = ranked.map(selector)
        return ranked
            .filter { it.totalVisits > 0 }
            .associate { guestStats -> guestStats.guestId to 1 + values.count { it > selector(guestStats) } }
    }
}

private fun GuestStay.startsIn(periodStart: LocalDate, periodEndExclusive: LocalDate) =
    startDate >= periodStart && startDate < periodEndExclusive
