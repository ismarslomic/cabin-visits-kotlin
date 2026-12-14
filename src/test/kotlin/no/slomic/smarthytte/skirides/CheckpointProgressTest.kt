package no.slomic.smarthytte.skirides

import io.kotest.core.spec.style.ShouldSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlinx.datetime.LocalDate

class CheckpointProgressTest :
    ShouldSpec({
        context("CheckpointProgress") {
            val d1 = LocalDate(2026, 12, 1)
            val d2 = LocalDate(2026, 12, 2)
            val d3 = LocalDate(2026, 12, 3)
            val d4 = LocalDate(2026, 12, 4)

            should("move over a run of final days") {
                val progress = CheckpointProgress(null)

                progress.record(d1, isFinal = true)
                progress.record(d2, isFinal = true)

                progress.checkpoint shouldBe d2
            }

            should("stop at the first day that is not final and not move over later final days") {
                val progress = CheckpointProgress(d1)

                progress.record(d2, isFinal = true)
                progress.record(d3, isFinal = false)
                progress.record(d4, isFinal = true)

                progress.checkpoint shouldBe d2
            }

            should("stay where it is when the first day is not final") {
                val progress = CheckpointProgress(null)

                progress.record(d1, isFinal = false)
                progress.record(d2, isFinal = true)

                progress.checkpoint.shouldBeNull()
            }
        }
    })
