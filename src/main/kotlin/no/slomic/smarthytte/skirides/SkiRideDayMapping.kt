package no.slomic.smarthytte.skirides

import no.slomic.smarthytte.skirides.client.SkiRideDayResponse
import no.slomic.smarthytte.skirides.client.SkiRideEntryResponse
import no.slomic.smarthytte.skirides.client.SkiRideSeasonResponse

/**
 * Keeps the entries of the family and drops the friends: a profile that is not in [familyProfiles] is never stored. An
 * entry gives a row when it has a value. A family member without an entry or without a value (a private profile, or no
 * ride) gives no row.
 */
fun SkiRideDayResponse.toFamilyStats(familyProfiles: Map<Long, String>): List<SkiRideDayStat> =
    entries.filter { it.profileId in familyProfiles }.mapNotNull { toStat(it, familyProfiles) }

private fun SkiRideDayResponse.toStat(entry: SkiRideEntryResponse, familyProfiles: Map<Long, String>): SkiRideDayStat? =
    entry.value?.let { dropHeight ->
        SkiRideDayStat(
            guestId = familyProfiles.getValue(entry.profileId),
            date = periodData.startDate,
            dropHeight = dropHeight,
            seasonId = seasonNumber(),
            sourceUpdatedTime = updatedAtUtc,
        )
    }

/** The season number of the day. */
fun SkiRideDayResponse.seasonNumber(): Int = periodData.seasonId.toInt()

fun SkiRideSeasonResponse.toSeason() = SkiRideSeason(id = id.toInt(), name = name, type = type)
