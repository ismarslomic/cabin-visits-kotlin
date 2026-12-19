package no.slomic.smarthytte.skirides

import io.ktor.util.logging.KtorSimpleLogger
import io.ktor.util.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import no.slomic.smarthytte.common.PersistenceResult
import no.slomic.smarthytte.common.SYSTEM_ACTOR
import no.slomic.smarthytte.common.datesUntil
import no.slomic.smarthytte.common.osloDateNow
import no.slomic.smarthytte.notifications.NotificationCode
import no.slomic.smarthytte.notifications.TechnicalNotifier
import no.slomic.smarthytte.skirides.client.SkiRideAuthException
import no.slomic.smarthytte.skirides.client.SkiRideDayResponse
import no.slomic.smarthytte.skirides.client.SkiRideRequestException
import no.slomic.smarthytte.skirides.client.SkiRideStatsClient
import no.slomic.smarthytte.sync.checkpoint.SyncCheckpointService
import kotlin.time.Duration.Companion.milliseconds

/** The pause between two calls to the API, in the initial load and in the regular pass. */
private val CALL_PAUSE = 500.milliseconds

/** The problems of a pass that a successful pass resolves. Each is reported with its code as key. */
private val FETCH_ISSUE_CODES = listOf(
    NotificationCode.SKI_RIDE_STATS_AUTH_FAILED,
    NotificationCode.SKI_RIDE_STATS_REQUEST_FAILED,
    NotificationCode.SKI_RIDE_STATS_FETCH_FAILED,
)

/** What one pass has done so far. The checkpoint, not this, carries the progress to the next pass. */
private class PassState(var knownSeasonIds: Set<Int>? = null) {
    var dayCalls = 0
    var added = 0
    var updated = 0
    var unchanged = 0
    var isSeasonRefreshed = false

    fun count(results: List<PersistenceResult>) {
        added += results.count { it == PersistenceResult.ADDED }
        updated += results.count { it == PersistenceResult.UPDATED }
        unchanged += results.count { it == PersistenceResult.NO_ACTION }
    }
}

/** Reports the failure of a pass or of the login check under the code that fits it. */
private suspend fun TechnicalNotifier.reportFailure(failure: Throwable) {
    when (failure) {
        is CancellationException -> throw failure

        is SkiRideAuthException -> reportFetch(NotificationCode.SKI_RIDE_STATS_AUTH_FAILED, failure.message, failure)

        is SkiRideRequestException -> reportFetch(
            NotificationCode.SKI_RIDE_STATS_REQUEST_FAILED,
            failure.message,
            failure,
        )

        // Only the class: the message of a parse error holds a piece of the response
        is Exception -> reportFetch(NotificationCode.SKI_RIDE_STATS_FETCH_FAILED, failure::class.simpleName, failure)

        else -> throw failure
    }
}

private suspend fun TechnicalNotifier.resolveSeasonsFailed() {
    resolve(NotificationCode.SKI_RIDE_STATS_SEASONS_FAILED, key = NotificationCode.SKI_RIDE_STATS_SEASONS_FAILED.name)
}

private suspend fun TechnicalNotifier.reportFetch(code: NotificationCode, reason: String?, cause: Throwable) {
    report(code = code, key = code.name, message = "Fetching ski ride stats failed: $reason", cause = cause)
}

/**
 * Fetches the drop height per day of the family from the ski resort app API and stores it. Only orchestration: the
 * rules (family filter, final day, winter window, checkpoint) are in `SkiRideDayMapping.kt`,
 * `SkiRideFinalDays.kt`, `CheckpointProgress.kt` and `SkiRideStatsConfig.kt`.
 *
 * The checkpoint (`sync_checkpoint` id `ski_ride_stats`) means that every day up to and including it is final: stored,
 * or known to have no rows. It moves over the longest run of final days, so a day behind an open day is fetched again
 * by the next pass. A failure stops the pass, reports an issue and does not escape, so the background loop goes on.
 */
class SkiRideStatsService(
    private val client: SkiRideStatsClient,
    private val dayStatRepository: SkiRideDayStatRepository,
    private val seasonRepository: SkiRideSeasonRepository,
    private val syncCheckpointService: SyncCheckpointService,
    private val technicalNotifier: TechnicalNotifier,
    private val settings: SkiRideSyncSettings,
) {
    private val logger: Logger = KtorSimpleLogger(SkiRideStatsService::class.java.name)

    // Seasons that the periods list does not have, so the list is not fetched again for them until a restart
    private val unlistedSeasonIds = mutableSetOf<Int>()

    /** False when the sync is switched off, so the background loop does not call a pass that does nothing. */
    val isEnabled: Boolean get() = settings.isEnabled

    /**
     * Uses the refresh token at least once a day, all year and at any time, so it does not expire from being idle. It
     * resolves the login issue only after a use of the token of its own: a recent use by a pass says nothing, and the
     * pass may have just reported the issue. It says nothing about the day fetches.
     */
    suspend fun keepLoginAlive() {
        if (!settings.isEnabled || client.isBlocked) return

        val result = runCatching { client.keepLoginAlive() }
        val failure = result.exceptionOrNull()
        when {
            failure != null -> technicalNotifier.reportFailure(failure)

            result.getOrThrow() ->
                technicalNotifier.resolve(
                    NotificationCode.SKI_RIDE_STATS_AUTH_FAILED,
                    key = NotificationCode.SKI_RIDE_STATS_AUTH_FAILED.name,
                )
        }
    }

    /**
     * True when today (Oslo) is inside the winter window, or the window ended less than [FINAL_AFTER_DAYS] days ago:
     * the last days of the winter are still open and must be fetched once more.
     */
    fun isWithinWinterWindow(): Boolean {
        val today = today()
        val isInWindow = today in settings.winterWindow
        val isLastDaysOfWindow = today.minus(DatePeriod(days = FINAL_AFTER_DAYS)) in settings.winterWindow
        return isInWindow || isLastDaysOfWindow
    }

    /**
     * The regular pass: every day from the day after the checkpoint to today. A day outside the winter window is final
     * without a call. The caller decides when to run it (see `shouldFetchSkiRideStats`).
     */
    suspend fun fetchSkiRideStats() {
        if (!isRunnable()) return

        runPass {
            val today = today()
            val checkpoint = syncCheckpointService.checkpointForSkiRideStats()
            val firstDay = checkpoint?.plus(DatePeriod(days = 1)) ?: today
            val days = firstDay.datesUntil(today.plus(DatePeriod(days = 1))).toList()
            walk(days, start = checkpoint, today = today, state = PassState(), onlyWinterWindow = true)
        }
    }

    /**
     * The initial load: stores the seasons of the periods list and walks the winter days of the seasons from
     * `SKI_RIDE_STATS_INITIAL_LOAD_FROM_SEASON_ID` after the checkpoint. Resumable, because the checkpoint moves with
     * every final day.
     *
     * @return true when the list was walked once (or the sync is off), false when the load failed and must be tried
     * again
     */
    suspend fun fetchHistory(): Boolean {
        if (!settings.isEnabled) {
            logger.info("Ski ride stats sync is disabled, skipping the initial load.")
            return true
        }
        return !client.isBlocked && runPass {
            val today = today()
            val checkpoint = syncCheckpointService.checkpointForSkiRideStats()
            val periods = client.fetchPeriods()
            val seasons = periods.seasons.map { it.toSeason() }
            seasonRepository.upsertAll(seasons, SYSTEM_ACTOR)
            technicalNotifier.resolveSeasonsFailed()

            val days = periods.initialLoadDays(
                fromSeasonId = settings.initialLoadFromSeasonId,
                checkpoint = checkpoint,
                today = today,
            )
            val state = PassState(knownSeasonIds = seasons.map { it.id }.toSet())
            walk(days, start = checkpoint, today = today, state = state, onlyWinterWindow = false)
        }
    }

    private fun isRunnable(): Boolean = when {
        !settings.isEnabled -> {
            logger.info("Ski ride stats sync is disabled, skipping fetch of ski ride stats.")
            false
        }

        client.isBlocked -> {
            logger.debug("Ski ride stats login is blocked until the application restarts, skipping fetch.")
            false
        }

        else -> true
    }

    private fun today(): LocalDate = osloDateNow(settings.clock)

    /** @return true when the pass completed */
    private suspend fun runPass(pass: suspend () -> Unit): Boolean {
        val failure = runCatching { pass() }.exceptionOrNull()
        if (failure == null) {
            FETCH_ISSUE_CODES.forEach { technicalNotifier.resolve(it, key = it.name) }
        } else {
            technicalNotifier.reportFailure(failure)
        }
        return failure == null
    }

    /**
     * @param onlyWinterWindow true in the regular pass: a day outside the winter window is final without a call. The
     * initial load fetches every day of the list, because the list holds only days of winter seasons with stats.
     */
    private suspend fun walk(
        days: List<LocalDate>,
        start: LocalDate?,
        today: LocalDate,
        state: PassState,
        onlyWinterWindow: Boolean,
    ) {
        val progress = CheckpointProgress(start)

        for (date in days) {
            val isFetched = !onlyWinterWindow || date in settings.winterWindow
            val isFinal = if (isFetched) fetchAndStoreDay(date, today, state) else true
            progress.record(date, isFinal)

            // After a fetched day, so a restart resumes there. Days outside the window are saved with the next one.
            if (isFetched) {
                progress.takeUnsaved()?.let {
                    syncCheckpointService.addOrUpdateCheckpointForSkiRideStats(it)
                }
            }
        }
        progress.takeUnsaved()?.let { syncCheckpointService.addOrUpdateCheckpointForSkiRideStats(it) }

        logger.info(
            "Ski ride stats fetched: days=${days.size} calls=${state.dayCalls} added=${state.added} " +
                "updated=${state.updated} unchanged=${state.unchanged} checkpoint=${progress.checkpoint}",
        )
    }

    /** @return true when the day is final */
    private suspend fun fetchAndStoreDay(date: LocalDate, today: LocalDate, state: PassState): Boolean {
        if (state.dayCalls > 0) settings.pause(CALL_PAUSE)
        state.dayCalls++

        val response = client.fetchDay(date)
        if (response != null) {
            // Without a date in the path every call would give the same day
            val isOtherDay = response.periodData.startDate != date
            if (isOtherDay) throw SkiRideRequestException("Ski ride stats answered another day than the one asked for")
            store(response, state)
        }
        return isFinalDay(date, today)
    }

    private suspend fun store(response: SkiRideDayResponse, state: PassState) {
        val stats = response.toFamilyStats(settings.familyProfiles)

        state.count(dayStatRepository.upsertDay(stats, SYSTEM_ACTOR))
        // A season is only needed when a row refers to it
        if (stats.isNotEmpty()) refreshSeasonsWhenUnknown(response.seasonNumber(), state)
    }

    /**
     * Day rows are stored first. A failing periods call does not stop the pass, it is reported as
     * [NotificationCode.SKI_RIDE_STATS_SEASONS_FAILED]: the season is looked up again in the next pass, and the
     * read side shows the id until then. A season the list does not have is asked for once.
     */
    private suspend fun refreshSeasonsWhenUnknown(seasonId: Int, state: PassState) {
        val known = state.knownSeasonIds ?: seasonRepository.all().map { it.id }.toSet()
        state.knownSeasonIds = known
        val isLookupNeeded = seasonId !in known && seasonId !in unlistedSeasonIds && !state.isSeasonRefreshed
        if (!isLookupNeeded) return

        state.isSeasonRefreshed = true
        try {
            val seasons = client.fetchPeriods().seasons.map { it.toSeason() }
            seasonRepository.upsertAll(seasons, SYSTEM_ACTOR)
            state.knownSeasonIds = seasons.map { it.id }.toSet()
            if (seasonId !in state.knownSeasonIds.orEmpty()) unlistedSeasonIds += seasonId
            technicalNotifier.resolveSeasonsFailed()
        } catch (e: SkiRideRequestException) {
            val code = NotificationCode.SKI_RIDE_STATS_SEASONS_FAILED
            technicalNotifier.report(
                code = code,
                key = code.name,
                message = "Updating the ski ride seasons failed, tried again in the next pass: ${e.message}",
                cause = e,
            )
        }
    }
}
