package no.slomic.smarthytte.notifications

import no.slomic.smarthytte.guests.AppRole
import no.slomic.smarthytte.guests.GuestQueryService

/** Who a functional notification is for. Resolved to guest ids once, when it is published. */
sealed interface NotificationRecipients {
    /** The guests that are family. */
    data object Family : NotificationRecipients

    /** Every guest, family or not. */
    data object AllGuests : NotificationRecipients

    /** The listed guests. An id that is not a guest is dropped. */
    data class Guests(val ids: List<String>) : NotificationRecipients

    /** The guests with the role ADMIN. */
    data object Admins : NotificationRecipients
}

/** The ids of the guests that the recipients stand for, at this moment, without duplicates. */
internal suspend fun NotificationRecipients.resolve(guestQueryService: GuestQueryService): List<String> = when (this) {
    NotificationRecipients.Family -> guestQueryService.familyGuestIds()

    NotificationRecipients.AllGuests -> guestQueryService.allGuests().map { it.id }

    is NotificationRecipients.Guests -> {
        val existing = guestQueryService.allGuests().map { it.id }.toSet()
        ids.filter { it in existing }
    }

    NotificationRecipients.Admins -> guestQueryService.guestIdsWithRole(AppRole.ADMIN)
}.distinct()
