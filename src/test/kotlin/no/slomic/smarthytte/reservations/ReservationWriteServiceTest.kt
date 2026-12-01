package no.slomic.smarthytte.reservations

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.datetime.LocalDate
import no.slomic.smarthytte.auth.UserPrincipal
import no.slomic.smarthytte.auth.testGuest
import no.slomic.smarthytte.auth.toUserPrincipal
import no.slomic.smarthytte.common.ApiError
import no.slomic.smarthytte.guests.AppRole
import no.slomic.smarthytte.guests.GuestAvatarService
import no.slomic.smarthytte.guests.GuestQueryService
import no.slomic.smarthytte.guests.SqliteGuestRepository
import no.slomic.smarthytte.statistics.calculator.guestDaysRankComparator
import no.slomic.smarthytte.utils.TestDbSetup
import org.sqlite.SQLiteErrorCode
import org.sqlite.SQLiteException
import java.sql.SQLException
import kotlin.time.Instant

private const val START = "2026-07-10T16:00:00Z"
private const val END = "2026-07-12T13:00:00Z"

private fun jul(day: Int) = LocalDate(2026, 7, day)

class ReservationWriteServiceTest :
    StringSpec({
        val testDbSetup = TestDbSetup()

        beforeTest { testDbSetup.setupDb() }
        afterTest { testDbSetup.teardownDb() }

        val guests = SqliteGuestRepository()
        val reservations = SqliteReservationRepository()
        val derived = mutableListOf<String>()

        fun service(
            pending: Long = 0,
            max: Long = 200,
            repository: ReservationRepository = reservations,
            onTimesChanged: suspend (String) -> Unit = { derived.add(it) },
        ) = ReservationService(
            repository,
            GuestQueryService(guests),
            GuestAvatarService(guests),
            fixedClock,
            { pending },
            max,
            guestOrder = ::guestDaysRankComparator,
            onTimesChanged = onTimesChanged,
        )

        suspend fun actor(): UserPrincipal = checkNotNull(guests.guestById("a")?.toUserPrincipal())

        fun create(start: String = START, end: String = END, vararg ids: String = arrayOf("a")) =
            ReservationCreate(Instant.parse(start), Instant.parse(end), ids.map { ReservationGuestRef(it) })

        fun update(version: Short, start: String = START, end: String = END, vararg ids: String = arrayOf("a")) =
            ReservationUpdate(version, Instant.parse(start), Instant.parse(end), ids.map { ReservationGuestRef(it) })

        fun ReservationWriteResult.code() = (this as ReservationWriteResult.Invalid).code

        beforeEach { derived.clear() }

        "create should store the reservation, derive its data after the commit and answer with the response" {
            givenReservations(guests, reservations)

            val result = service().create(actor(), create(ids = arrayOf("a", "b")))

            val created = result.shouldBeInstanceOf<ReservationWriteResult.Created>().reservation
            created.id.length shouldBe 32
            // b has more days this year than a, so b is listed first, like in the live statistics
            created.guests.map { it.guestId } shouldBe listOf("b", "a")
            created.version shouldBe 1
            created.createdBy shouldBe "a"
            derived shouldBe listOf(created.id)
        }

        "create should reject every broken rule with its code" {
            givenReservations(guests, reservations)
            val sut = service()
            val a = actor()

            sut.create(a, create(START, START)).code() shouldBe ApiError.END_BEFORE_START
            sut.create(a, create(END, START)).code() shouldBe ApiError.END_BEFORE_START
            // 61 nights by UTC date
            sut.create(a, create("2026-07-01T10:00:00Z", "2026-08-31T10:00:00Z")).code() shouldBe ApiError.TOO_LONG
            sut.create(a, create("2028-04-12T10:00:00Z", "2028-04-14T10:00:00Z")).code() shouldBe
                ApiError.TOO_FAR_AHEAD
            sut.create(a, create(ids = emptyArray())).code() shouldBe ApiError.NO_GUESTS
            sut.create(a, create(ids = Array(51) { "g$it" })).code() shouldBe ApiError.TOO_MANY_GUESTS
            sut.create(a, create(ids = arrayOf("a", "a"))).code() shouldBe ApiError.DUPLICATE_GUEST
            sut.create(a, create(ids = arrayOf("a", "nobody"))).code() shouldBe ApiError.UNKNOWN_GUEST
            derived shouldBe emptyList()
        }

        "create should accept 60 nights, a start two years ahead, a 0-night day stay and a start in the past" {
            givenReservations(guests, reservations)
            val sut = service()
            val a = actor()

            sut.create(a, create("2026-07-01T10:00:00Z", "2026-08-30T10:00:00Z"))
                .shouldBeInstanceOf<ReservationWriteResult.Created>()
            sut.create(a, create("2028-04-11T10:00:00Z", "2028-04-12T10:00:00Z"))
                .shouldBeInstanceOf<ReservationWriteResult.Created>()
            sut.create(a, create("2026-10-04T10:00:00Z", "2026-10-04T12:00:00Z"))
                .shouldBeInstanceOf<ReservationWriteResult.Created>()
            sut.create(a, create("2019-01-04T10:00:00Z", "2019-01-06T12:00:00Z"))
                .shouldBeInstanceOf<ReservationWriteResult.Created>()
        }

        "create should answer conflict for an overlap and allow a handover on the same instant" {
            givenReservations(guests, reservations)
            val sut = service()
            val a = actor()

            sut.create(a, create("2026-04-01T10:00:00Z", "2026-04-03T10:00:00Z")) shouldBe
                ReservationWriteResult.Conflict
            sut.create(a, create("2026-04-02T13:00:00Z", "2026-04-04T10:00:00Z"))
                .shouldBeInstanceOf<ReservationWriteResult.Created>()
        }

        "a write should be unavailable when the calendar queue is full, and nothing is written" {
            givenReservations(guests, reservations)
            val before = reservations.allReservations().size
            val sut = service(pending = 200)
            val a = actor()

            sut.create(a, create()).shouldBeInstanceOf<ReservationWriteResult.Unavailable>()
            sut.update(a, "r1", update(1)).shouldBeInstanceOf<ReservationWriteResult.Unavailable>()
            sut.delete(a, "r1", 1).shouldBeInstanceOf<ReservationWriteResult.Unavailable>()

            reservations.allReservations().size shouldBe before
            service(pending = 199).create(a, create()).shouldBeInstanceOf<ReservationWriteResult.Created>()
        }

        "a failing derivation should be logged and not fail the write" {
            givenReservations(guests, reservations)

            service(onTimesChanged = { error("boom") }).create(actor(), create())
                .shouldBeInstanceOf<ReservationWriteResult.Created>()
        }

        "update should check existence, then version, then the rules, in that order" {
            givenReservations(guests, reservations)
            val sut = service()
            val a = actor()

            // Invalid body and stale version: the version wins; unknown id: not found wins
            sut.update(a, "r1", update(9, START, START)) shouldBe ReservationWriteResult.VersionMismatch
            sut.update(a, "nope", update(1, START, START)) shouldBe ReservationWriteResult.NotFound
            sut.update(a, "r1", update(1, START, START)).code() shouldBe ApiError.END_BEFORE_START
        }

        "update should change the times, derive the data and bump the version" {
            givenReservations(guests, reservations)

            val result = service().update(actor(), "r3a", update(1, "2026-06-05T10:00:00Z", "2026-06-07T10:00:00Z"))

            val updated = result.shouldBeInstanceOf<ReservationWriteResult.Updated>().reservation
            updated.version shouldBe 2
            updated.updatedBy shouldBe "a"
            derived shouldBe listOf("r3a")
        }

        "update should not derive anything for a guest-only change or for no change" {
            givenReservations(guests, reservations)
            val r1 = reservations.reservationById("r1")!!
            val sut = service()
            val a = actor()

            val guestOnly = sut.update(a, "r1", update(1, r1.startTime.toString(), r1.endTime.toString(), "a"))
            guestOnly.shouldBeInstanceOf<ReservationWriteResult.Updated>().reservation.version shouldBe 2

            val unchanged = sut.update(a, "r1", update(2, r1.startTime.toString(), r1.endTime.toString(), "a"))
            unchanged.shouldBeInstanceOf<ReservationWriteResult.Updated>().reservation.version shouldBe 2
            derived shouldBe emptyList()
        }

        "update should skip the range rules when only the guests change" {
            givenReservations(guests, reservations)
            // Stored 2 years ahead and 70 nights: allowed to exist before the rules, only the guests change
            reservations.addOrUpdate(
                Reservation(
                    id = "old",
                    startTime = Instant.parse("2029-01-01T10:00:00Z"),
                    endTime = Instant.parse("2029-03-12T10:00:00Z"),
                    guests = listOf("a").map(::ReservationGuest),
                ),
            )

            service().update(actor(), "old", update(1, "2029-01-01T10:00:00Z", "2029-03-12T10:00:00Z", "a", "b"))
                .shouldBeInstanceOf<ReservationWriteResult.Updated>()
            service().update(actor(), "old", update(2, "2029-01-01T10:00:00Z", "2029-03-13T10:00:00Z", "a", "b"))
                .code() shouldBe ApiError.TOO_LONG
        }

        "update should answer conflict for an overlap and unknown guest for a missing guest" {
            givenReservations(guests, reservations)
            val sut = service()
            val a = actor()

            sut.update(a, "r3a", update(1, "2026-04-01T10:00:00Z", "2026-04-03T10:00:00Z")) shouldBe
                ReservationWriteResult.Conflict
            sut.update(a, "r3a", update(1, "2026-06-01T16:00:00Z", "2026-06-03T13:00:00Z", "nobody")).code() shouldBe
                ApiError.UNKNOWN_GUEST
        }

        "update should answer version mismatch when the version changes between the read and the write" {
            givenReservations(guests, reservations)
            val racing = mockk<ReservationRepository>()
            coEvery { racing.reservationById("r1") } returns reservations.reservationById("r1")
            coEvery { racing.updateReservation(any(), any(), any(), any(), any(), any()) } returns
                ReservationUpdateOutcome.VersionMismatch

            service(
                repository = racing,
            ).update(actor(), "r1", update(1, "2026-03-30T16:00:00Z", "2026-04-03T13:00:00Z")) shouldBe
                ReservationWriteResult.VersionMismatch
        }

        "update should answer not found when the reservation is deleted between the read and the write" {
            givenReservations(guests, reservations)
            val racing = mockk<ReservationRepository>()
            coEvery { racing.reservationById("r1") } returns reservations.reservationById("r1")
            coEvery { racing.updateReservation(any(), any(), any(), any(), any(), any()) } returns
                ReservationUpdateOutcome.NotFound

            service(
                repository = racing,
            ).update(actor(), "r1", update(1, "2026-03-30T16:00:00Z", "2026-04-03T13:00:00Z")) shouldBe
                ReservationWriteResult.NotFound
        }

        "delete should remove the reservation, and answer not found and version mismatch" {
            givenReservations(guests, reservations)
            val sut = service()
            val a = actor()

            sut.delete(a, "r1", 5) shouldBe ReservationWriteResult.VersionMismatch
            sut.delete(a, "nope", 1) shouldBe ReservationWriteResult.NotFound
            sut.delete(a, "r1", 1) shouldBe ReservationWriteResult.Deleted
            reservations.reservationById("r1") shouldBe null
        }

        "a busy database should be unavailable, any other database error should be rethrown" {
            givenReservations(guests, reservations)
            val failing = mockk<ReservationRepository>()
            val busy = SQLException("wrapper", SQLiteException("busy", SQLiteErrorCode.SQLITE_BUSY))
            coEvery { failing.createReservation(any(), any(), any(), any()) } throws busy
            coEvery { failing.deleteReservation(any(), any(), any()) } throws
                SQLiteException("locked", SQLiteErrorCode.SQLITE_LOCKED_SHAREDCACHE)
            val sut = service(repository = failing)

            sut.create(actor(), create()).shouldBeInstanceOf<ReservationWriteResult.Unavailable>()
            sut.delete(actor(), "r1", 1).shouldBeInstanceOf<ReservationWriteResult.Unavailable>()

            coEvery { failing.createReservation(any(), any(), any(), any()) } throws
                SQLiteException("constraint", SQLiteErrorCode.SQLITE_CONSTRAINT)
            runCatching { sut.create(actor(), create()) }.exceptionOrNull().shouldBeInstanceOf<SQLException>()
        }

        "isBusy should recognise busy and locked codes, also extended and wrapped, and nothing else" {
            SQLiteException("x", SQLiteErrorCode.SQLITE_BUSY_SNAPSHOT).isBusy() shouldBe true
            SQLException("x", SQLiteException("x", SQLiteErrorCode.SQLITE_LOCKED)).isBusy() shouldBe true
            SQLiteException("x", SQLiteErrorCode.SQLITE_CONSTRAINT_UNIQUE).isBusy() shouldBe false
            SQLException("no sqlite cause").isBusy() shouldBe false
        }

        "a guest user principal is never needed: the role check is the route's job" {
            guests.addOrUpdate(testGuest("viewer", role = AppRole.GUEST_USER))
            guests.guestById("viewer")?.toUserPrincipal()?.role shouldBe AppRole.GUEST_USER
        }

        // START is 2026-07-10 and END 2026-07-12 (UTC dates)
        fun stay(from: String? = null, to: String? = null) = listOf(
            ReservationGuestRef("a"),
            ReservationGuestRef("b", from?.let(LocalDate::parse), to?.let(LocalDate::parse)),
        )

        fun withStays(stays: List<ReservationGuestRef>) =
            ReservationCreate(Instant.parse(START), Instant.parse(END), stays)

        fun ReservationWriteResult.guestsOf() = (this as ReservationWriteResult.Created).reservation.guests.associate {
            it.guestId to (it.stayStartDate to it.stayEndDate)
        }

        "create should store the own stay of a guest, each end independently, and answer with it" {
            givenReservations(guests, reservations)
            val sut = service()
            val a = actor()

            sut.create(a, withStays(stay(from = "2026-07-11"))).guestsOf() shouldBe
                mapOf("a" to (jul(10) to jul(12)), "b" to (jul(11) to jul(12)))
        }

        "create should store a stay date that equals the first or last day of the reservation as null" {
            givenReservations(guests, reservations)

            val created = service().create(actor(), withStays(stay(from = "2026-07-10", to = "2026-07-12")))

            created.guestsOf().getValue("b") shouldBe (jul(10) to jul(12))
            reservations.allReservations().flatMap { it.guests }.filter { it.guestId == "b" }
                .all { it.fromDate == null && it.toDate == null } shouldBe true
        }

        "create should answer INVALID_STAY for a stay outside the reservation or one that ends before it starts" {
            givenReservations(guests, reservations)
            val sut = service()
            val a = actor()

            sut.create(a, withStays(stay(from = "2026-07-09"))).code() shouldBe ApiError.INVALID_STAY
            sut.create(a, withStays(stay(to = "2026-07-13"))).code() shouldBe ApiError.INVALID_STAY
            sut.create(a, withStays(stay(from = "2026-07-12", to = "2026-07-11"))).code() shouldBe
                ApiError.INVALID_STAY
            sut.create(a, withStays(stay(from = "2026-07-13"))).code() shouldBe ApiError.INVALID_STAY
            sut.create(a, withStays(stay(to = "2026-07-09"))).code() shouldBe ApiError.INVALID_STAY
            reservations.allReservations().none { it.startTime == Instant.parse(START) } shouldBe true
        }

        "create should accept a single-day stay inside the reservation" {
            givenReservations(guests, reservations)

            service().create(actor(), withStays(stay(from = "2026-07-11", to = "2026-07-11"))).guestsOf()
                .getValue("b") shouldBe (LocalDate(2026, 7, 11) to LocalDate(2026, 7, 11))
        }

        "update should validate the stays against the new dates without clamping, and replace them" {
            givenReservations(guests, reservations)
            val sut = service()
            val a = actor()
            val created = sut.create(a, withStays(stay(from = "2026-07-11"))) as ReservationWriteResult.Created
            val id = created.reservation.id
            fun put(version: Short, start: String, end: String, stays: List<ReservationGuestRef>) =
                ReservationUpdate(version, Instant.parse(start), Instant.parse(end), stays)

            // The stay starts on 11 July: moving the reservation to 12-14 July leaves it outside
            sut.update(a, id, put(1, "2026-07-12T10:00:00Z", "2026-07-14T10:00:00Z", stay(from = "2026-07-11")))
                .code() shouldBe ApiError.INVALID_STAY

            // The same request with adjusted stays works, and a stay equal to the new first day becomes null
            val moved = sut.update(
                a,
                id,
                put(1, "2026-07-12T10:00:00Z", "2026-07-14T10:00:00Z", stay(from = "2026-07-12")),
            )
            moved.shouldBeInstanceOf<ReservationWriteResult.Updated>().reservation.guests
                .single { it.guestId == "b" }.stayStartDate shouldBe jul(12)
        }

        "update should check the stays also when the times do not change, and reset a stay that is left out" {
            givenReservations(guests, reservations)
            val sut = service()
            val a = actor()
            val created = sut.create(a, withStays(stay(from = "2026-07-11"))) as ReservationWriteResult.Created
            val id = created.reservation.id
            fun put(version: Short, stays: List<ReservationGuestRef>) =
                ReservationUpdate(version, Instant.parse(START), Instant.parse(END), stays)

            sut.update(a, id, put(1, stay(from = "2026-07-09"))).code() shouldBe ApiError.INVALID_STAY

            val reset = sut.update(a, id, put(1, stay())) as ReservationWriteResult.Updated
            reset.reservation.version shouldBe 2
            reset.reservation.guests.map { it.stayStartDate to it.stayEndDate } shouldBe
                listOf(jul(10) to jul(12), jul(10) to jul(12))
            derived shouldBe listOf(id)
        }

        "byId should number the reservation even when it is deleted between the read and the all-reservations query" {
            givenReservations(guests, reservations)
            val withoutAnyStored = object : ReservationRepository by reservations {
                override suspend fun reservations(
                    guestId: String?,
                    from: LocalDate?,
                    toExclusive: LocalDate?,
                ): List<Reservation> = emptyList()
            }

            val result = service(repository = withoutAnyStored).byId(actor(), "r1")

            result.shouldBeInstanceOf<ReservationReadResult.Found>().reservation.reservationOrder shouldBe 1
        }

        "byId should number the reservation with the times it answers with when they were edited between the reads" {
            givenReservations(guests, reservations)
            val staleStored = object : ReservationRepository by reservations {
                // r1 was moved to July after our read, so the stored copy sorts after every other reservation
                override suspend fun reservations(
                    guestId: String?,
                    from: LocalDate?,
                    toExclusive: LocalDate?,
                ): List<Reservation> = reservations.reservations(guestId, from, toExclusive).map {
                    if (it.id ==
                        "r1"
                    ) {
                        createReservation("r1", "2026-07-01T16:00:00Z", "2026-07-03T13:00:00Z", "a")
                    } else {
                        it
                    }
                }
            }

            val response = service(repository = staleStored).byId(actor(), "r1")
                .shouldBeInstanceOf<ReservationReadResult.Found>().reservation

            // The reservation as read starts 30 March, so it is the first one, like its startDate says
            response.startDate shouldBe LocalDate(2026, 3, 30)
            response.reservationOrder shouldBe 1
        }
    })
