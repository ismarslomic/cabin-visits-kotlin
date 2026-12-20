package no.slomic.smarthytte.notifications

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.ShouldSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import no.slomic.smarthytte.auth.testGuest
import no.slomic.smarthytte.guests.AppRole
import no.slomic.smarthytte.guests.GuestQueryService
import no.slomic.smarthytte.guests.SqliteGuestRepository
import no.slomic.smarthytte.utils.TestDbSetup
import java.util.concurrent.CopyOnWriteArrayList

private val CODE = NotificationCode.SKI_RIDE_STATS_NEW
private const val KEY = "SKI_RIDE_STATS_NEW:2026-12-19"

private class RecordingFunctionalNotifier : FunctionalNotifier {
    val published = CopyOnWriteArrayList<Triple<NotificationCode, String, NotificationRecipients>>()

    override suspend fun publish(
        code: NotificationCode,
        key: String,
        message: String,
        recipients: NotificationRecipients,
    ) {
        published += Triple(code, key, recipients)
    }
}

class PersistingFunctionalNotifierTest :
    ShouldSpec({
        val testDbSetup = TestDbSetup()
        val logging = RecordingFunctionalNotifier()
        val repository = SqliteNotificationRepository()
        val guests = SqliteGuestRepository()
        val notifier = PersistingFunctionalNotifier(logging, repository, GuestQueryService(guests))

        beforeEach {
            testDbSetup.setupDb()
            logging.published.clear()
            guests.addOrUpdate(testGuest("admin.a", role = AppRole.ADMIN))
            guests.addOrUpdate(testGuest("family.f", role = AppRole.FAMILY_USER))
            // Not family, no role: still a guest
            guests.addOrUpdate(testGuest("friend.x", role = AppRole.GUEST_USER).copy(isFamily = false))
            guests.addOrUpdate(testGuest("friend.y", role = null).copy(isFamily = false))
        }

        afterEach { testDbSetup.teardownDb() }

        suspend fun recipientsOf(key: String = KEY): List<String> {
            val id = checkNotNull(repository.findByCodeAndKey(CODE, key)).id
            return listOf("admin.a", "family.f", "friend.x", "friend.y")
                .filter { repository.findForRecipient(it, id) != null }
        }

        context("audience") {
            should("give Family the guests that are family, whatever their role") {
                notifier.publish(CODE, KEY, "Nye skitall", NotificationRecipients.Family)

                // admin.a and family.f are family (testGuest default), the friends are not
                recipientsOf() shouldContainExactlyInAnyOrder listOf("admin.a", "family.f")
            }

            should("give AllGuests every guest") {
                notifier.publish(CODE, KEY, "Nye skitall", NotificationRecipients.AllGuests)

                recipientsOf() shouldContainExactlyInAnyOrder listOf("admin.a", "family.f", "friend.x", "friend.y")
            }

            should("give Guests the listed guests once, and drop an id that is not a guest") {
                notifier.publish(
                    CODE,
                    KEY,
                    "Nye skitall",
                    NotificationRecipients.Guests(listOf("friend.x", "friend.x", "nobody.here")),
                )

                recipientsOf() shouldContainExactly listOf("friend.x")
            }

            should("give Admins the guests with the role ADMIN") {
                notifier.publish(CODE, KEY, "Nye skitall", NotificationRecipients.Admins)

                recipientsOf() shouldContainExactly listOf("admin.a")
            }

            should("fix the recipients when it is published: a guest added later does not get it") {
                notifier.publish(CODE, KEY, "Nye skitall", NotificationRecipients.Family)
                guests.addOrUpdate(testGuest("family.new", role = AppRole.FAMILY_USER))

                val id = checkNotNull(repository.findByCodeAndKey(CODE, KEY)).id
                repository.findForRecipient("family.new", id) shouldBe null
            }
        }

        context("publish") {
            should("log first and store the message as a functional notification") {
                notifier.publish(CODE, KEY, "Nye skitall", NotificationRecipients.Family)

                logging.published.single() shouldBe Triple(CODE, KEY, NotificationRecipients.Family)
                val stored = checkNotNull(repository.findByCodeAndKey(CODE, KEY))
                stored.category shouldBe NotificationCategory.FUNCTIONAL
                stored.message shouldBe "Nye skitall"
            }

            should("be idempotent per key, so a repeated publish does not notify twice") {
                notifier.publish(CODE, KEY, "første", NotificationRecipients.Family)
                notifier.publish(CODE, KEY, "andre", NotificationRecipients.AllGuests)

                checkNotNull(repository.findByCodeAndKey(CODE, KEY)).message shouldBe "første"
                recipientsOf() shouldContainExactlyInAnyOrder listOf("admin.a", "family.f")
            }

            should("store nothing when the recipients resolve to nobody") {
                notifier.publish(CODE, KEY, "Nye skitall", NotificationRecipients.Guests(listOf("nobody.here")))

                repository.findByCodeAndKey(CODE, KEY) shouldBe null
            }

            should("reject a technical code, without logging or storing it") {
                shouldThrow<IllegalArgumentException> {
                    notifier.publish(
                        NotificationCode.PLACE_MISSING,
                        "PLACE_MISSING:1",
                        "m",
                        NotificationRecipients.Admins,
                    )
                }

                logging.published shouldBe emptyList()
                repository.findByCodeAndKey(NotificationCode.PLACE_MISSING, "PLACE_MISSING:1") shouldBe null
            }
        }

        context("failures") {
            should("not throw when storing fails, and still have logged the message") {
                val failing = mockk<NotificationRepository>()
                coEvery { failing.publish(any(), any(), any(), any(), any()) } throws
                    IllegalStateException("database is locked")

                PersistingFunctionalNotifier(logging, failing, GuestQueryService(guests))
                    .publish(CODE, KEY, "m", NotificationRecipients.Family)

                logging.published.size shouldBe 1
            }

            should("not throw when resolving the recipients fails") {
                val failingGuests = mockk<GuestQueryService>()
                coEvery { failingGuests.familyGuestIds() } throws IllegalStateException("database is locked")

                PersistingFunctionalNotifier(logging, repository, failingGuests)
                    .publish(CODE, KEY, "m", NotificationRecipients.Family)

                repository.findByCodeAndKey(CODE, KEY) shouldBe null
            }

            should("pass on a cancellation while the recipients are resolved") {
                val cancellingGuests = mockk<GuestQueryService>()
                coEvery { cancellingGuests.familyGuestIds() } throws CancellationException("stop")

                shouldThrow<CancellationException> {
                    PersistingFunctionalNotifier(logging, repository, cancellingGuests)
                        .publish(CODE, KEY, "m", NotificationRecipients.Family)
                }
            }

            should("pass on a cancellation") {
                val cancelling = mockk<NotificationRepository>()
                coEvery { cancelling.publish(any(), any(), any(), any(), any()) } throws CancellationException("stop")

                shouldThrow<CancellationException> {
                    PersistingFunctionalNotifier(logging, cancelling, GuestQueryService(guests))
                        .publish(CODE, KEY, "m", NotificationRecipients.Family)
                }
            }
        }
    })
