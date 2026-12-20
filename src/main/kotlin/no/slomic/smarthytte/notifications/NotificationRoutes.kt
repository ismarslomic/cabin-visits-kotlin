@file:OptIn(io.ktor.utils.io.ExperimentalKtorApi::class)

package no.slomic.smarthytte.notifications

import io.ktor.http.HttpStatusCode
import io.ktor.openapi.GenericElement
import io.ktor.openapi.JsonSchema
import io.ktor.openapi.JsonType
import io.ktor.openapi.jsonSchema
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.principal
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.openapi.describe
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.routing
import no.slomic.smarthytte.auth.UserPrincipal
import no.slomic.smarthytte.auth.authorizedAnyRole
import no.slomic.smarthytte.common.ApiError
import no.slomic.smarthytte.common.RequestBody
import no.slomic.smarthytte.common.allPropertiesRequired
import no.slomic.smarthytte.common.receiveJsonBody
import no.slomic.smarthytte.common.respondApiBodyError

private const val NOTIFICATIONS_PATH = "/api/notifications"
private const val UNREAD_COUNT_PATH = "/api/notifications/unread-count"
private const val MARK_ALL_READ_PATH = "/api/notifications/mark-all-read"
private const val NOTIFICATION_PATH = "/api/notifications/{id}"
private const val EXAMPLE_NOTIFICATION_ID = 42
private const val NOTIFICATION_NOT_FOUND = "The notification does not exist"

/**
 * The inbox of the signed-in user. Every role may call it and sees only the notifications it is a recipient of, so the
 * technical ones reach admins only. The service user (MagicMirror) has no guest and gets 403.
 */
fun Application.configureNotificationRoutes(notificationService: NotificationService) {
    routing {
        authorizedAnyRole {
            get(NOTIFICATIONS_PATH) {
                val user = checkNotNull(call.principal<UserPrincipal>()) { "Authenticated route without a user" }
                val parameters = call.request.queryParameters

                val result = notificationService.list(
                    guestId = user.id,
                    read = parameters["read"],
                    status = parameters["status"],
                    category = parameters["category"],
                    limit = parameters["limit"],
                )
                when (result) {
                    is NotificationListResult.Listed -> call.respond(result.notifications.map { it.toResponse() })

                    is NotificationListResult.Invalid ->
                        call.respond(HttpStatusCode.BadRequest, ApiError(ApiError.INVALID_REQUEST, result.message))
                }
            }.describeListNotifications()

            get(UNREAD_COUNT_PATH) {
                val user = checkNotNull(call.principal<UserPrincipal>()) { "Authenticated route without a user" }
                call.respond(UnreadCountResponse(notificationService.unreadCount(user.id)))
            }.describeUnreadCount()

            post(MARK_ALL_READ_PATH) {
                val user = checkNotNull(call.principal<UserPrincipal>()) { "Authenticated route without a user" }
                call.respond(MarkAllReadResponse(notificationService.markAllRead(user.id)))
            }.describeMarkAllRead()

            get(NOTIFICATION_PATH) {
                val user = checkNotNull(call.principal<UserPrincipal>()) { "Authenticated route without a user" }
                val found = call.parameters["id"]?.toLongOrNull()?.let { notificationService.find(user.id, it) }
                found?.let { call.respond(it.toResponse()) } ?: call.respondNotificationNotFound()
            }.describeGetNotification()

            put(NOTIFICATION_PATH) {
                val user = checkNotNull(call.principal<UserPrincipal>()) { "Authenticated route without a user" }
                val id = call.parameters["id"]?.toLongOrNull()
                    ?: return@put call.respondNotificationNotFound()
                val update = when (val body = call.receiveJsonBody<NotificationUpdate>()) {
                    is RequestBody.Ok -> body.value
                    else -> return@put call.respondApiBodyError(body)
                }

                when (val result = notificationService.markRead(user.id, id, update)) {
                    is NotificationUpdateResult.Updated -> call.respond(result.notification.toResponse())

                    NotificationUpdateResult.NotFound -> call.respondNotificationNotFound()

                    NotificationUpdateResult.VersionMismatch -> call.respond(
                        HttpStatusCode.PreconditionFailed,
                        ApiError(
                            ApiError.VERSION_MISMATCH,
                            "The notification has changed since the version in the body",
                        ),
                    )
                }
            }.describeUpdateNotification()
        }
    }
}

private suspend fun ApplicationCall.respondNotificationNotFound() =
    respond(HttpStatusCode.NotFound, ApiError(ApiError.NOT_FOUND, NOTIFICATION_NOT_FOUND))

private fun Route.describeListNotifications() = describe {
    operationId = "listNotifications"
    tag("Notifications")
    summary = "List the notifications of the caller"
    parameters {
        query("read") {
            description = "true for notifications the caller has read, false for unread ones. Omit for both."
            required = false
            example = GenericElement(false)
            schema = JsonSchema(type = JsonType.BOOLEAN)
        }
        query("status") {
            description = "OPEN or RESOLVED. Omit for both."
            required = false
            example = GenericElement("OPEN")
            schema = JsonSchema(type = JsonType.STRING)
        }
        query("category") {
            description = "TECHNICAL or FUNCTIONAL. Omit for both."
            required = false
            example = GenericElement("TECHNICAL")
            schema = JsonSchema(type = JsonType.STRING)
        }
        query("limit") {
            description = "The most notifications to return, from 1 to $MAX_NOTIFICATION_LIMIT. " +
                "Default $DEFAULT_NOTIFICATION_LIMIT."
            required = false
            example = GenericElement(DEFAULT_NOTIFICATION_LIMIT)
            schema = JsonSchema(type = JsonType.INTEGER)
        }
    }
    description = "The notifications that the caller is a recipient of, with the latest occurrence first " +
        "(lastOccurredTime, then id, both descending). Every role may call it. The recipients are fixed when a " +
        "notification is created: a TECHNICAL notification (an operational problem) reaches the admins only. " +
        "A problem is one notification that counts its occurrences, and a resolved problem that comes back becomes " +
        "OPEN and unread again. readTime and version are the caller's own. For a FUNCTIONAL notification status is " +
        "always OPEN, occurrenceCount 1 and causeType null. A resolved TECHNICAL notification is deleted 30 days " +
        "after it was resolved, a FUNCTIONAL one 30 days after it was created. The service user gets 403. Errors " +
        "are JSON with a code and a message."
    responses {
        HttpStatusCode.OK { description = "The notifications that match the filters, as a plain list." }
        HttpStatusCode.BadRequest { description = "read, status, category or limit is not valid." }
        HttpStatusCode.Unauthorized { description = "The Cloudflare Access token is missing or invalid." }
        HttpStatusCode.Forbidden { description = "The caller has no role, or is the service user." }
        HttpStatusCode.ServiceUnavailable { description = "Cloudflare Access is not configured for the application." }
    }
}

private fun Route.describeGetNotification() = describe {
    operationId = "getNotification"
    tag("Notifications")
    parameters {
        path("id") {
            description = "Identifier of the notification, from GET /api/notifications."
            example = GenericElement(EXAMPLE_NOTIFICATION_ID)
            schema = JsonSchema(type = JsonType.INTEGER)
        }
    }
    summary = "Get one notification of the caller"
    description = "One notification the caller is a recipient of, for a direct link to it, for instance from a push " +
        "notification. It has the same properties as in GET /api/notifications, and readTime and version are the " +
        "caller's own. Any notification of the caller can be fetched, also a resolved or a read one. A notification " +
        "that does not exist, or that the caller is not a recipient of, is 404, so a user cannot tell the two apart. " +
        "The service user gets 403. Errors are JSON with a code and a message."
    responses {
        HttpStatusCode.OK { description = "The notification." }
        HttpStatusCode.Unauthorized { description = "The Cloudflare Access token is missing or invalid." }
        HttpStatusCode.Forbidden { description = "The caller has no role, or is the service user." }
        HttpStatusCode.NotFound { description = "The notification does not exist, or the caller is not a recipient." }
        HttpStatusCode.ServiceUnavailable { description = "Cloudflare Access is not configured for the application." }
    }
}

private fun Route.describeUnreadCount() = describe {
    operationId = "countUnreadNotifications"
    tag("Notifications")
    summary = "Count the unread notifications of the caller"
    description = "The number of notifications of the caller that are not resolved and not read, for a badge in the " +
        "application. A resolved notification is not counted, even when it is unread, so the number can be lower " +
        "than the unread notifications in the list. The service user gets 403."
    responses {
        HttpStatusCode.OK { description = "The number of unread notifications that are not resolved." }
        HttpStatusCode.Unauthorized { description = "The Cloudflare Access token is missing or invalid." }
        HttpStatusCode.Forbidden { description = "The caller has no role, or is the service user." }
        HttpStatusCode.ServiceUnavailable { description = "Cloudflare Access is not configured for the application." }
    }
}

private fun Route.describeMarkAllRead() = describe {
    operationId = "markAllNotificationsRead"
    tag("Notifications")
    summary = "Mark all notifications of the caller as read"
    description = "Marks every unread notification of the caller as read, resolved ones too, and answers how many " +
        "changed. It has no body and no version: it is an idempotent bulk action, a deliberate exception to the " +
        "PUT with version rule of the other write routes. count is the number of notifications that changed, not the " +
        "badge: it also counts resolved notifications, which GET /api/notifications/unread-count leaves out, so " +
        "it can be higher than the badge. Afterwards the unread count is 0. A second call changes nothing and " +
        "answers 0. The service user gets 403."
    responses {
        HttpStatusCode.OK {
            description = "The number of notifications that were unread and are now read, resolved ones included. " +
                "Not a badge value."
        }
        HttpStatusCode.Unauthorized { description = "The Cloudflare Access token is missing or invalid." }
        HttpStatusCode.Forbidden { description = "The caller has no role, or is the service user." }
        HttpStatusCode.ServiceUnavailable { description = "Cloudflare Access is not configured for the application." }
    }
}

private fun Route.describeUpdateNotification() = describe {
    operationId = "updateNotification"
    tag("Notifications")
    parameters {
        path("id") {
            description = "Identifier of the notification, from GET /api/notifications."
            example = GenericElement(EXAMPLE_NOTIFICATION_ID)
            schema = JsonSchema(type = JsonType.INTEGER)
        }
    }
    summary = "Mark a notification as read or unread"
    description = "A full replace of the caller's read state: the body must carry the version the client read and " +
        "read. The version is the one of the caller's own read state. Marking a notification the way it already is " +
        "changes nothing and keeps the version. Any notification of the caller can be marked, also a resolved one. " +
        "A notification that does not exist, or that the caller is not a recipient of, is 404. Errors are JSON " +
        "with a code and a message."
    requestBody {
        description = "The version the client read and the wanted read state."
        required = true
        schema = jsonSchema<NotificationUpdate>().allPropertiesRequired()
    }
    responses {
        HttpStatusCode.OK { description = "The updated notification." }
        HttpStatusCode.BadRequest { description = "The body is not valid JSON, or the version or read is missing." }
        HttpStatusCode.Unauthorized { description = "The Cloudflare Access token is missing or invalid." }
        HttpStatusCode.Forbidden { description = "The caller has no role, or is the service user." }
        HttpStatusCode.NotFound { description = "The notification does not exist, or the caller is not a recipient." }
        HttpStatusCode.PreconditionFailed {
            description = "The caller's read state has changed since the version in the body."
        }
        HttpStatusCode.PayloadTooLarge { description = "The request body is larger than 64 KB." }
        HttpStatusCode.UnsupportedMediaType { description = "The Content-Type is not application/json." }
        HttpStatusCode.ServiceUnavailable { description = "Cloudflare Access is not configured for the application." }
    }
}
