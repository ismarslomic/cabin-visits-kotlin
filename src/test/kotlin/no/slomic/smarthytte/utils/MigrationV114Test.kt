package no.slomic.smarthytte.utils

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import java.sql.Connection
import java.sql.SQLException
import java.util.UUID

/** V1.14 adds the three ski ride tables and leaves every existing row as it is. */
class MigrationV114Test :
    StringSpec({
        @Suppress("SqlSourceToSinkFlow")
        fun Connection.execute(sql: String) = prepareStatement(sql).use { it.execute() }

        @Suppress("SqlSourceToSinkFlow")
        fun <T> Connection.query(sql: String, read: (java.sql.ResultSet) -> T): List<T> =
            prepareStatement(sql).use { st ->
                st.executeQuery().use { rs -> buildList { while (rs.next()) add(read(rs)) } }
            }

        fun Connection.insertGuest(id: String = "ola") = execute(
            """
            insert into guest (id, first_name, last_name, birth_year, gender, is_family, created_time, created_by)
            values ('$id', 'Ola', 'Nordmann', 1980, 'MALE', 1, '2026-11-16T10:00:00Z', 'system')
            """.trimIndent(),
        )

        fun Connection.insertDay(guestId: String = "ola", date: String = "2026-12-05") = execute(
            """
            insert into ski_ride_day_stat (id, created_time, created_by, guest_id, date, dropheight, season_id, source_updated_time)
            values ('${UUID.randomUUID()}', '2026-12-06T10:00:00Z', 'system', '$guestId', '$date', 3682, 31, '2026-12-06T02:16:43Z')
            """.trimIndent(),
        )

        fun columns(c: Connection, table: String) = c.query("pragma table_info($table)") { it.getString("name") }

        "should create the three empty tables with exactly the expected columns" {
            val migration = MigrationTestSupport()
            try {
                migration.migrateTo("1.13")
                migration.migrateToLatest()

                migration.withConnection { c ->
                    listOf("ski_ride_day_stat", "ski_ride_season", "ski_ride_token").forEach { table ->
                        c.query("select count(*) from $table") { it.getInt(1) } shouldBe listOf(0)
                    }
                    columns(c, "ski_ride_day_stat") shouldContainExactlyInAnyOrder listOf(
                        "id", "created_time", "updated_time", "created_by", "updated_by", "version", "guest_id", "date",
                        "dropheight", "season_id", "source_updated_time",
                    )
                    columns(c, "ski_ride_season") shouldContainExactlyInAnyOrder listOf(
                        "created_time",
                        "updated_time",
                        "created_by",
                        "updated_by",
                        "version",
                        "id",
                        "name",
                        "type",
                    )
                    columns(c, "ski_ride_token") shouldContainExactlyInAnyOrder
                        listOf("id", "refresh_token", "updated_time")
                }
            } finally {
                migration.delete()
            }
        }

        "should default the version to 1 and reject a second row for the same guest and day" {
            val migration = MigrationTestSupport()
            try {
                migration.migrateToLatest()

                migration.withConnection { c ->
                    c.insertGuest()
                    c.insertDay()
                    c.query("select version from ski_ride_day_stat") { it.getInt(1) } shouldBe listOf(1)
                    shouldThrow<SQLException> { c.insertDay() }
                    c.insertDay(date = "2026-12-06")
                }
            } finally {
                migration.delete()
            }
        }

        "should reject a day of an unknown guest and delete the days with the guest" {
            val migration = MigrationTestSupport()
            try {
                migration.migrateToLatest()

                migration.withConnection { c ->
                    shouldThrow<SQLException> { c.insertDay(guestId = "nobody") }
                    c.insertGuest()
                    c.insertDay()
                    c.execute("delete from guest where id = 'ola'")
                    c.query("select count(*) from ski_ride_day_stat") { it.getInt(1) } shouldBe listOf(0)
                }
            } finally {
                migration.delete()
            }
        }

        "should allow only one row, with id 1, in the token table" {
            val migration = MigrationTestSupport()
            try {
                migration.migrateToLatest()

                migration.withConnection { c ->
                    c.execute("insert into ski_ride_token (id, refresh_token, updated_time) values (1, 'a', 'now')")
                    shouldThrow<SQLException> {
                        c.execute("insert into ski_ride_token (id, refresh_token, updated_time) values (2, 'b', 'now')")
                    }
                }
            } finally {
                migration.delete()
            }
        }
    })
