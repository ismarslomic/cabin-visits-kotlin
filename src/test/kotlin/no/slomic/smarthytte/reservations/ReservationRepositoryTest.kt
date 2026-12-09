package no.slomic.smarthytte.reservations

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import no.slomic.smarthytte.checkinouts.CABIN_CITY_NAME
import no.slomic.smarthytte.checkinouts.CheckIn
import no.slomic.smarthytte.checkinouts.CheckInOutSource
import no.slomic.smarthytte.checkinouts.CheckOut
import no.slomic.smarthytte.checkinouts.HOME_CITY_NAME
import no.slomic.smarthytte.common.PersistenceResult
import no.slomic.smarthytte.common.SYSTEM_ACTOR
import no.slomic.smarthytte.common.truncatedToMillis
import no.slomic.smarthytte.guests.Gender
import no.slomic.smarthytte.guests.Guest
import no.slomic.smarthytte.guests.GuestRepository
import no.slomic.smarthytte.guests.SqliteGuestRepository
import no.slomic.smarthytte.utils.TestDbSetup
import no.slomic.smarthytte.vehicletrips.SqliteVehicleTripRepository
import no.slomic.smarthytte.vehicletrips.VehicleTripRepository
import no.slomic.smarthytte.vehicletrips.createTrip
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours

val now = Clock.System.now()

val reservation = Reservation(
    id = "reservation1",
    startTime = now.truncatedToMillis(),
    endTime = now.plus(2.days).truncatedToMillis(),
    guests = emptyList(),
    toCabinVehicleTrips = listOf(),
    atCabinVehicleTrips = listOf(),
    fromCabinVehicleTrips = listOf(),
    summary = "Test reservation",
    description = null,
    sourceCreatedTime = now.minus(1.days).truncatedToMillis(),
    sourceUpdatedTime = now.minus(5.hours).truncatedToMillis(),
)

val checkIn = CheckIn(
    time = now,
    sourceName = CheckInOutSource.CHECK_IN_SENSOR,
    sourceId = "foo-source-id",
)

val checkOut = CheckOut(
    time = now,
    sourceName = CheckInOutSource.CHECK_IN_SENSOR,
    sourceId = "foo-source-id",
)

val guestLena = Guest(
    id = "lena",
    firstName = "Lena",
    lastName = "Whitmore",
    birthYear = 1980,
    email = "lena.whitmore@example.no",
    gender = Gender.FEMALE,
)

val guestCarlos = Guest(
    id = "carlos",
    firstName = "Carlos",
    lastName = "Brenner",
    birthYear = 1986,
    email = "carlos.brennere@example.no",
    gender = Gender.MALE,
)

val guestAmira = Guest(
    id = "amira",
    firstName = "Amira",
    lastName = "Khatib",
    birthYear = 1990,
    email = "amira.khatib@example.no",
    gender = Gender.FEMALE,
)

class ReservationRepositoryTest :
    StringSpec({
        val testDbSetup = TestDbSetup()

        beforeTest {
            testDbSetup.setupDb()
        }

        afterTest {
            testDbSetup.teardownDb()
        }

        val repository: ReservationRepository = SqliteReservationRepository()

        "add or update with new id should add new reservation" {
            val persistenceResult = repository.addOrUpdate(reservation)
            persistenceResult shouldBe PersistenceResult.ADDED

            transaction {
                val allReservations: List<ReservationEntity> = ReservationEntity.all().toList()
                allReservations shouldHaveSize 1

                val readReservation: ReservationEntity = allReservations.first()
                readReservation.shouldBeEqualToReservation(
                    other = reservation,
                    expectedVersion = 1,
                    shouldCreatedTimeBeNull = false,
                    shouldUpdatedTimeBeNull = true,
                )
            }
        }

        "add or update with existing id should update the existing reservation" {
            repository.addOrUpdate(reservation)

            val updatedReservation: Reservation = reservation.copy(summary = "Test reservation 2")
            val persistenceResult: PersistenceResult = repository.addOrUpdate(updatedReservation)
            persistenceResult shouldBe PersistenceResult.UPDATED

            transaction {
                val allReservations: List<ReservationEntity> = ReservationEntity.all().toList()
                allReservations shouldHaveSize 1

                val readReservation: ReservationEntity = allReservations.first()
                readReservation.shouldBeEqualToReservation(
                    other = updatedReservation,
                    expectedVersion = 2,
                    shouldCreatedTimeBeNull = false,
                    shouldUpdatedTimeBeNull = false,
                )
            }
        }

        "add or update with existing id without property changes should not update the existing reservation" {
            repository.addOrUpdate(reservation)

            val updatedReservation: Reservation = reservation
            val persistenceResult: PersistenceResult = repository.addOrUpdate(updatedReservation)
            persistenceResult shouldBe PersistenceResult.NO_ACTION

            transaction {
                val allReservations: List<ReservationEntity> = ReservationEntity.all().toList()
                allReservations shouldHaveSize 1

                val readReservation: ReservationEntity = allReservations.first()
                readReservation.shouldBeEqualToReservation(
                    other = updatedReservation,
                    expectedVersion = 1,
                    shouldCreatedTimeBeNull = false,
                    shouldUpdatedTimeBeNull = true,
                )
            }
        }

        "delete should remove existing reservation and return Deleted as result" {
            repository.addOrUpdate(reservation)
            repository.allReservations() shouldHaveSize 1

            repository.deleteReservation(reservation.id, 1, "admin") shouldBe ReservationDeleteOutcome.Deleted
            repository.allReservations() shouldHaveSize 0
        }

        "deleting non-existing reservation should return NotFound as result" {
            repository.deleteReservation("non-existing-id", 1, "admin") shouldBe ReservationDeleteOutcome.NotFound
            repository.allReservations() shouldHaveSize 0
        }

        "reading reservation by existing id should read reservation" {
            repository.addOrUpdate(reservation)
            // version and audit properties are not part of equals
            repository.reservationById(reservation.id) shouldBe reservation
        }

        "reading reservation by non existing id should return null" {
            repository.reservationById(reservation.id).shouldBeNull()
        }

        "setting check in status for non existing reservation should return NO_ACTION as result" {
            val persistenceResult = repository.setCheckIn(
                checkIn = checkIn,
                id = "non-existing-id",
                startTime = reservation.startTime,
                endTime = reservation.endTime,
            )
            persistenceResult shouldBe PersistenceResult.NO_ACTION
        }

        "setting new check in status should return UPDATED as result and update reservations check in time" {
            repository.addOrUpdate(reservation)
            val persistenceResult = repository.setCheckIn(
                checkIn = checkIn,
                id = reservation.id,
                startTime = reservation.startTime,
                endTime = reservation.endTime,
            )

            persistenceResult shouldBe PersistenceResult.UPDATED
            transaction {
                val updatedReservation = ReservationEntity.all().first()
                updatedReservation.checkInTime shouldBe checkIn.time.truncatedToMillis()
                updatedReservation.checkInSourceId shouldBe checkIn.sourceId
                updatedReservation.checkInSourceName shouldBe checkIn.sourceName
                updatedReservation.version shouldBe 1
                updatedReservation.updatedTime.shouldBeNull()
                updatedReservation.updatedBy.shouldBeNull()
            }
        }

        "update check in status without change should return NO_ACTION as result without any updates" {
            repository.addOrUpdate(reservation)
            repository.setCheckIn(
                checkIn = checkIn,
                id = reservation.id,
                startTime = reservation.startTime,
                endTime = reservation.endTime,
            )
            val persistenceResult = repository.setCheckIn(
                checkIn = checkIn,
                id = reservation.id,
                startTime = reservation.startTime,
                endTime = reservation.endTime,
            )

            persistenceResult shouldBe PersistenceResult.NO_ACTION
            transaction {
                val updatedReservation = ReservationEntity.all().first()
                updatedReservation.version shouldBe 1
            }
        }

        "update check in status with change should return UPDATED and update reservations check in time" {
            repository.addOrUpdate(reservation)
            repository.setCheckIn(
                checkIn = checkIn,
                id = reservation.id,
                startTime = reservation.startTime,
                endTime = reservation.endTime,
            )
            val changedCheckIn = checkIn.copy(time = now.plus(1.hours))
            val persistenceResult = repository.setCheckIn(
                checkIn = changedCheckIn,
                id = reservation.id,
                startTime = reservation.startTime,
                endTime = reservation.endTime,
            )

            persistenceResult shouldBe PersistenceResult.UPDATED
            transaction {
                val updatedReservation = ReservationEntity.all().first()
                updatedReservation.checkInTime shouldBe changedCheckIn.time.truncatedToMillis()
                updatedReservation.checkInSourceId shouldBe changedCheckIn.sourceId
                updatedReservation.checkInSourceName shouldBe changedCheckIn.sourceName
                updatedReservation.version shouldBe 1
            }
        }

        "setting check out status for non existing reservation should return NO_ACTION as result" {
            val persistenceResult = repository.setCheckOut(
                checkOut = checkOut,
                id = "non-existing-id",
                startTime = reservation.startTime,
                endTime = reservation.endTime,
            )
            persistenceResult shouldBe PersistenceResult.NO_ACTION
        }

        "setting new check out status should return UPDATED as result and update reservations check out time" {
            repository.addOrUpdate(reservation)
            val persistenceResult = repository.setCheckOut(
                checkOut = checkOut,
                id = reservation.id,
                startTime = reservation.startTime,
                endTime = reservation.endTime,
            )

            persistenceResult shouldBe PersistenceResult.UPDATED
            transaction {
                val updatedReservation = ReservationEntity.all().first()
                updatedReservation.checkOutTime shouldBe checkOut.time.truncatedToMillis()
                updatedReservation.checkOutSourceId shouldBe checkOut.sourceId
                updatedReservation.checkOutSourceName shouldBe checkOut.sourceName
                updatedReservation.version shouldBe 1
                updatedReservation.updatedTime.shouldBeNull()
                updatedReservation.updatedBy.shouldBeNull()
            }
        }

        "update check out status without change should return NO_ACTION as result without any updates" {
            repository.addOrUpdate(reservation)
            repository.setCheckOut(
                checkOut = checkOut,
                id = reservation.id,
                startTime = reservation.startTime,
                endTime = reservation.endTime,
            )
            val persistenceResult = repository.setCheckOut(
                checkOut = checkOut,
                id = reservation.id,
                startTime = reservation.startTime,
                endTime = reservation.endTime,
            )

            persistenceResult shouldBe PersistenceResult.NO_ACTION
            transaction {
                val updatedReservation = ReservationEntity.all().first()
                updatedReservation.version shouldBe 1
            }
        }

        "update check out status with change should return UPDATED and update reservations check out time" {
            repository.addOrUpdate(reservation)
            repository.setCheckOut(
                checkOut = checkOut,
                id = reservation.id,
                startTime = reservation.startTime,
                endTime = reservation.endTime,
            )
            val changedCheckOut = checkOut.copy(time = now.plus(1.hours))
            val persistenceResult = repository.setCheckOut(
                checkOut = changedCheckOut,
                id = reservation.id,
                startTime = reservation.startTime,
                endTime = reservation.endTime,
            )

            persistenceResult shouldBe PersistenceResult.UPDATED
            transaction {
                val updatedReservation = ReservationEntity.all().first()
                updatedReservation.checkOutTime shouldBe changedCheckOut.time.truncatedToMillis()
                updatedReservation.checkOutSourceId shouldBe changedCheckOut.sourceId
                updatedReservation.checkOutSourceName shouldBe changedCheckOut.sourceName
                updatedReservation.version shouldBe 1
            }
        }

        "adding guests to the reservation should store guests to intermediate table" {
            val guestRepository: GuestRepository = SqliteGuestRepository()
            guestRepository.addOrUpdate(guestLena)
            guestRepository.addOrUpdate(guestCarlos)

            val reservationWithGuest = reservation.copy(
                guests = listOf(guestLena.id, guestCarlos.id).map(::ReservationGuest),
            )
            repository.addOrUpdate(reservationWithGuest)

            // We are currently not loading the guests when reading from database
            repository.reservationById(reservation.id)!!.copy(guests = reservationWithGuest.guests) shouldBe
                reservationWithGuest

            transaction {
                val allReservationGuests: List<ResultRow> = ReservationGuestTable.selectAll().toList()
                allReservationGuests shouldHaveSize 2

                val firsGuest: ResultRow = allReservationGuests.first()
                firsGuest[ReservationGuestTable.reservation] = reservation.id
                firsGuest[ReservationGuestTable.guest] = guestLena.id

                val lastGuest: ResultRow = allReservationGuests.last()
                lastGuest[ReservationGuestTable.reservation] = reservation.id
                lastGuest[ReservationGuestTable.guest] = guestCarlos.id
            }
        }

        "updating guests in the reservation should update guests in intermediate table" {
            // Add guests to the Guest table
            val guestRepository: GuestRepository = SqliteGuestRepository()
            guestRepository.addOrUpdate(guestLena)
            guestRepository.addOrUpdate(guestCarlos)

            // Add a new reservation with guests Lena and Carlos in the Reservation table
            val reservationWithGuest = reservation.copy(
                guests = listOf(guestLena.id, guestCarlos.id).map(::ReservationGuest),
            )
            repository.addOrUpdate(reservationWithGuest)

            // Assert that the reservation has 2 guests
            transaction {
                val allReservationGuests: List<ResultRow> = ReservationGuestTable.selectAll().toList()
                allReservationGuests shouldHaveSize 2

                val firsGuest: ResultRow = allReservationGuests.first()
                firsGuest[ReservationGuestTable.reservation] = reservation.id
                firsGuest[ReservationGuestTable.guest] = guestLena.id

                val lastGuest: ResultRow = allReservationGuests.last()
                lastGuest[ReservationGuestTable.reservation] = reservation.id
                lastGuest[ReservationGuestTable.guest] = guestCarlos.id
            }

            // Remove the guest Carlos and add the guest Amira to the reservation
            val modifiedReservationWithGuest = reservation.copy(
                guests = listOf(guestLena.id, guestAmira.id).map(::ReservationGuest),
            )
            repository.addOrUpdate(modifiedReservationWithGuest)

            // Assert that the reservation has 2 guests
            transaction {
                val allReservationGuests: List<ResultRow> = ReservationGuestTable.selectAll().toList()
                allReservationGuests shouldHaveSize 1

                val firsGuest: ResultRow = allReservationGuests.first()
                firsGuest[ReservationGuestTable.reservation] = reservation.id
                firsGuest[ReservationGuestTable.guest] = guestLena.id

                val lastGuest: ResultRow = allReservationGuests.last()
                lastGuest[ReservationGuestTable.reservation] = reservation.id
                lastGuest[ReservationGuestTable.guest] = guestAmira.id
            }
        }

        "delete should remove reservation guests from the intermediate table (cascade)" {
            val guestRepository: GuestRepository = SqliteGuestRepository()
            guestRepository.addOrUpdate(guestLena)
            guestRepository.addOrUpdate(guestCarlos)

            val reservationWithGuest = reservation.copy(
                guests = listOf(guestLena.id, guestCarlos.id).map(::ReservationGuest),
            )
            repository.addOrUpdate(reservationWithGuest)
            repository.reservationById(reservationWithGuest.id).shouldNotBeNull()

            transaction {
                val allReservationGuests: List<ResultRow> = ReservationGuestTable.selectAll().toList()
                allReservationGuests shouldHaveSize 2
            }

            repository.deleteReservation(reservationWithGuest.id, 1, "admin")
            repository.reservationById(reservationWithGuest.id).shouldBeNull()

            transaction {
                val allReservationGuests: List<ResultRow> = ReservationGuestTable.selectAll().toList()
                allReservationGuests.shouldBeEmpty()
            }
        }

        "adding vehicle trip link to the reservation should store link to intermediate table" {
            val vehicleTripRepository: VehicleTripRepository = SqliteVehicleTripRepository()
            val tripToCabin = createTrip(
                startCity = HOME_CITY_NAME,
                endCity = CABIN_CITY_NAME,
                startTime = "2025-01-01T10:00:00Z",
                endTime = "2025-01-01T12:00:00Z",
                id = "trip1",
            )
            vehicleTripRepository.addOrUpdate(tripToCabin, SYSTEM_ACTOR)

            repository.addOrUpdate(reservation)

            val persistenceResult = repository.addVehicleTripLink(
                reservationId = reservation.id,
                vehicleTripId = tripToCabin.id,
                type = ReservationVehicleTripType.TO_CABIN,
                startTime = reservation.startTime,
                endTime = reservation.endTime,
            )
            persistenceResult shouldBe PersistenceResult.ADDED

            transaction {
                val allReservationTrips = ReservationVehicleTripTable.selectAll().toList()
                allReservationTrips shouldHaveSize 1

                val link = allReservationTrips.first()
                link[ReservationVehicleTripTable.reservationId].value shouldBe reservation.id
                link[ReservationVehicleTripTable.vehicleTripId].value shouldBe tripToCabin.id
                link[ReservationVehicleTripTable.tripType] shouldBe ReservationVehicleTripType.TO_CABIN.name
            }
        }

        "linking an already linked vehicle trip should change its type only when the type differs" {
            val trip = createTrip(CABIN_CITY_NAME, "store", "2025-01-02T10:00:00Z", "2025-01-02T11:00:00Z", "trip1")
            SqliteVehicleTripRepository().addOrUpdate(trip, SYSTEM_ACTOR)
            repository.addOrUpdate(reservation)

            suspend fun link(type: ReservationVehicleTripType) =
                repository.addVehicleTripLink(reservation.id, trip.id, type, reservation.startTime, reservation.endTime)

            link(ReservationVehicleTripType.AT_CABIN) shouldBe PersistenceResult.ADDED
            link(ReservationVehicleTripType.AT_CABIN) shouldBe PersistenceResult.NO_ACTION
            link(ReservationVehicleTripType.FROM_CABIN) shouldBe PersistenceResult.UPDATED

            val readReservation = repository.reservationById(reservation.id)!!
            readReservation.atCabinVehicleTrips shouldHaveSize 0
            readReservation.fromCabinVehicleTrips.map { it.id } shouldBe listOf(trip.id)
        }

        "reading reservation should include linked vehicle trips categorized by type" {
            val vehicleTripRepository: VehicleTripRepository = SqliteVehicleTripRepository()
            val tripToCabin =
                createTrip(HOME_CITY_NAME, CABIN_CITY_NAME, "2025-01-01T10:00:00Z", "2025-01-01T12:00:00Z", "trip1")
            val tripAtCabin =
                createTrip(CABIN_CITY_NAME, "store", "2025-01-02T10:00:00Z", "2025-01-02T11:00:00Z", "trip2")
            val tripFromCabin =
                createTrip(CABIN_CITY_NAME, HOME_CITY_NAME, "2025-01-03T10:00:00Z", "2025-01-03T12:00:00Z", "trip3")

            vehicleTripRepository.addOrUpdate(tripToCabin, SYSTEM_ACTOR)
            vehicleTripRepository.addOrUpdate(tripAtCabin, SYSTEM_ACTOR)
            vehicleTripRepository.addOrUpdate(tripFromCabin, SYSTEM_ACTOR)

            repository.addOrUpdate(reservation)
            repository.addVehicleTripLink(
                reservation.id,
                tripToCabin.id,
                ReservationVehicleTripType.TO_CABIN,
                reservation.startTime,
                reservation.endTime,
            )
            repository.addVehicleTripLink(
                reservation.id,
                tripAtCabin.id,
                ReservationVehicleTripType.AT_CABIN,
                reservation.startTime,
                reservation.endTime,
            )
            repository.addVehicleTripLink(
                reservation.id,
                tripFromCabin.id,
                ReservationVehicleTripType.FROM_CABIN,
                reservation.startTime,
                reservation.endTime,
            )

            val readReservation = repository.reservationById(reservation.id)
            readReservation.shouldNotBeNull()
            readReservation.toCabinVehicleTrips shouldHaveSize 1
            readReservation.toCabinVehicleTrips.first().id shouldBe tripToCabin.id

            readReservation.atCabinVehicleTrips shouldHaveSize 1
            readReservation.atCabinVehicleTrips.first().id shouldBe tripAtCabin.id

            readReservation.fromCabinVehicleTrips shouldHaveSize 1
            readReservation.fromCabinVehicleTrips.first().id shouldBe tripFromCabin.id

            val allReservations = repository.allReservations()
            allReservations shouldHaveSize 1
            val reservationFromList = allReservations.first()
            reservationFromList.toCabinVehicleTrips shouldHaveSize 1
            reservationFromList.atCabinVehicleTrips shouldHaveSize 1
            reservationFromList.fromCabinVehicleTrips shouldHaveSize 1
        }

        "reading reservation should return linked vehicle trips sorted by start time" {
            val vehicleTripRepository: VehicleTripRepository = SqliteVehicleTripRepository()
            val laterLeg = createTrip("stop", CABIN_CITY_NAME, "2025-01-01T12:30:00Z", "2025-01-01T13:00:00Z", "trip2")
            val firstLeg = createTrip(HOME_CITY_NAME, "stop", "2025-01-01T10:00:00Z", "2025-01-01T12:00:00Z", "trip1")

            // Stored and linked in reverse chronological order
            vehicleTripRepository.addOrUpdate(laterLeg, SYSTEM_ACTOR)
            vehicleTripRepository.addOrUpdate(firstLeg, SYSTEM_ACTOR)
            repository.addOrUpdate(reservation)
            repository.addVehicleTripLink(
                reservation.id,
                laterLeg.id,
                ReservationVehicleTripType.TO_CABIN,
                reservation.startTime,
                reservation.endTime,
            )
            repository.addVehicleTripLink(
                reservation.id,
                firstLeg.id,
                ReservationVehicleTripType.TO_CABIN,
                reservation.startTime,
                reservation.endTime,
            )

            repository.reservationById(reservation.id)!!.toCabinVehicleTrips.map { it.id } shouldBe
                listOf(firstLeg.id, laterLeg.id)
            repository.allReservations().single().toCabinVehicleTrips.map { it.id } shouldBe
                listOf(firstLeg.id, laterLeg.id)
        }

        "reading reservation without linked vehicle trips should return empty vehicle trip lists" {
            repository.addOrUpdate(reservation)

            val readReservation = repository.reservationById(reservation.id)
            readReservation.shouldNotBeNull()
            readReservation.toCabinVehicleTrips.shouldBeEmpty()
            readReservation.atCabinVehicleTrips.shouldBeEmpty()
            readReservation.fromCabinVehicleTrips.shouldBeEmpty()

            val allReservations = repository.allReservations()
            allReservations shouldHaveSize 1
            readReservation.toCabinVehicleTrips.shouldBeEmpty()
            readReservation.atCabinVehicleTrips.shouldBeEmpty()
            readReservation.fromCabinVehicleTrips.shouldBeEmpty()
        }
    })

private fun ReservationEntity.shouldBeEqualToReservation(
    other: Reservation,
    expectedVersion: Short,
    shouldCreatedTimeBeNull: Boolean,
    shouldUpdatedTimeBeNull: Boolean,
) {
    id.value shouldBe other.id
    startTime shouldBe other.startTime
    endTime shouldBe other.endTime
    summary shouldBe other.summary
    description shouldBe other.description
    sourceCreatedTime shouldBe other.sourceCreatedTime
    sourceUpdatedTime shouldBe other.sourceUpdatedTime

    if (shouldCreatedTimeBeNull) {
        createdTime.shouldBeNull()
    } else {
        createdTime.shouldNotBeNull()
    }

    if (shouldUpdatedTimeBeNull) {
        updatedTime.shouldBeNull()
    } else {
        updatedTime.shouldNotBeNull()
    }

    version shouldBe expectedVersion
}
