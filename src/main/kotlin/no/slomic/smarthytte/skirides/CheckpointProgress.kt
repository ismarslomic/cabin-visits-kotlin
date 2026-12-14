package no.slomic.smarthytte.skirides

import kotlinx.datetime.LocalDate

/**
 * Follows the checkpoint through the days of a pass, in order. The checkpoint moves over the longest run of final days
 * and stops at the first day that is not final. Later days do not move it, even when they are final.
 */
class CheckpointProgress(start: LocalDate?) {
    var checkpoint: LocalDate? = start
        private set

    private var saved: LocalDate? = start
    private var isOpen = false

    fun record(date: LocalDate, isFinal: Boolean) {
        when {
            isOpen -> Unit
            isFinal -> checkpoint = date
            else -> isOpen = true
        }
    }

    /** The checkpoint when it has moved since the last call, otherwise null. The caller stores what it gets. */
    fun takeUnsaved(): LocalDate? = checkpoint?.takeIf { it != saved }?.also { saved = it }
}
