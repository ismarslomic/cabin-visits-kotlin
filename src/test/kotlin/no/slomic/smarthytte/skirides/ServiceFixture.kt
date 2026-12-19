package no.slomic.smarthytte.skirides

import kotlinx.datetime.LocalDate
import no.slomic.smarthytte.notifications.RecordingTechnicalNotifier
import no.slomic.smarthytte.sync.checkpoint.SqliteSyncCheckpointRepository
import no.slomic.smarthytte.sync.checkpoint.SyncCheckpointService
import kotlin.time.Duration
import kotlin.time.Instant

/** The service with a real database, a fake API and a fixed clock. The pauses are recorded, not waited for. */
internal class ServiceFixture(
    isEnabled: Boolean = true,
    now: String = "2026-12-13T10:00:00Z",
    val dayRepository: SkiRideDayStatRepository = SqliteSkiRideDayStatRepository(),
) {
    val server = FakeSkiRideServer()
    val clock = TestClock(Instant.parse(now))
    val reporter = RecordingTechnicalNotifier()
    val pauses = mutableListOf<Duration>()
    val seasonRepository = SqliteSkiRideSeasonRepository()
    val checkpoints = SyncCheckpointService(SqliteSyncCheckpointRepository())
    private val settings = SkiRideSyncSettings(
        isEnabled = isEnabled,
        familyProfiles = mapOf(1001L to "ola", 1002L to "kari", 1003L to "per"),
        winterWindow = parseWinterWindow("11-01", "05-31"),
        initialLoadFromSeasonId = 17,
        clock = clock,
        pause = { pauses += it },
    )
    val service = SkiRideStatsService(
        client = statsClient(server, authService(server, FakeSkiRideTokenRepository("refresh-1"), clock)),
        dayStatRepository = dayRepository,
        seasonRepository = seasonRepository,
        syncCheckpointService = checkpoints,
        technicalNotifier = reporter,
        settings = settings,
    )

    fun day(date: String, vararg entries: DayEntry, isFrozen: Boolean = true) {
        server.dayReplies[date] = jsonReply(dayJson(date, entries.toList(), isFrozen))
    }

    suspend fun storedRows() = dayRepository.findBetween(LocalDate(2000, 1, 1), LocalDate(2100, 1, 1))

    fun knownSeason31() = server.periodsScript.addLast(
        jsonReply(periodsJson(Triple(31, "Winter", listOf("2026-12-05")))),
    )
}
