package no.slomic.smarthytte.notifications

import io.kotest.core.spec.style.ShouldSpec
import io.kotest.matchers.shouldBe
import kotlin.time.Instant

private fun notification(code: NotificationCode, key: String) = Notification(
    id = 1,
    category = code.category,
    code = code,
    key = key,
    status = NotificationStatus.OPEN,
    message = "melding",
    causeType = null,
    occurrenceCount = 1,
    firstOccurredTime = Instant.parse("2026-12-19T10:00:00Z"),
    lastOccurredTime = Instant.parse("2026-12-19T10:00:00Z"),
    resolvedTime = null,
)

private val RESERVATION_CODES = listOf(
    NotificationCode.CALENDAR_PUSH_FAILED,
    NotificationCode.CALENDAR_EVENT_LOST,
    NotificationCode.CALENDAR_EVENT_NOT_CREATABLE,
    NotificationCode.CHECK_IN_OUT_FAILED,
)

private val TRIP_CODES = listOf(NotificationCode.PLACE_MISSING, NotificationCode.PLACE_LOOKUP_FAILED)

class NotificationTargetTest :
    ShouldSpec({
        should("point a trip problem to the trip id without the code prefix") {
            TRIP_CODES.forEach {
                notification(it, "$it:1767225600000").target() shouldBe
                    NotificationTarget(NotificationTargetType.VEHICLE_TRIPS, "1767225600000")
            }
        }

        should("point a reservation problem to the reservation id") {
            RESERVATION_CODES.forEach {
                notification(it, "a8f3b2c1d4e5f678").target() shouldBe
                    NotificationTarget(NotificationTargetType.RESERVATIONS, "a8f3b2c1d4e5f678")
            }
        }

        should("point new ski stats to the statistics page without an id") {
            notification(NotificationCode.SKI_RIDE_STATS_NEW, "SKI_RIDE_STATS_NEW:2026-12-19").target() shouldBe
                NotificationTarget(NotificationTargetType.SKI_RIDE_STATS, null)
        }

        should("have no target for system-wide problems") {
            (
                NotificationCode.entries - TRIP_CODES.toSet() - RESERVATION_CODES.toSet() -
                    NotificationCode.SKI_RIDE_STATS_NEW
                ).forEach {
                notification(it, it.name).target() shouldBe null
            }
        }
    })
