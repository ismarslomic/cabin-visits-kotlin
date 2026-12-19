package no.slomic.smarthytte.utils

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import java.sql.Connection
import java.sql.SQLException

private const val TIME = "2026-11-16T10:00:00Z"

/** V1.15 replaces the `issue` table with `notification` and `notification_recipient`, and carries the rows over. */
class MigrationV115Test :
    StringSpec({
        @Suppress("SqlSourceToSinkFlow")
        fun Connection.execute(sql: String) = prepareStatement(sql).use { it.execute() }

        @Suppress("SqlSourceToSinkFlow")
        fun <T> Connection.query(sql: String, read: (java.sql.ResultSet) -> T): List<T> =
            prepareStatement(sql).use { st ->
                st.executeQuery().use { rs -> buildList { while (rs.next()) add(read(rs)) } }
            }

        fun Connection.insertGuest(id: String, role: String?) = execute(
            """
            insert into guest (id, first_name, last_name, birth_year, gender, created_time, role)
            values ('$id', 'F', 'L', 1980, 'MALE', '$TIME', ${role?.let { "'$it'" } ?: "null"})
            """.trimIndent(),
        )

        @Suppress("LongParameterList")
        fun Connection.insertIssue(
            id: Int,
            key: String,
            status: String = "OPEN",
            readTime: String? = null,
            resolvedTime: String? = null,
            version: Int = 1,
        ) = execute(
            """
            insert into issue (id, code, issue_key, status, message, cause_type, occurrence_count,
                               first_occurred_time, last_occurred_time, resolved_time, read_time, created_time,
                               created_by, updated_time, updated_by, version)
            values ($id, 'PLACE_MISSING', '$key', '$status', 'melding', 'SomeException', 3, '$TIME',
                    '2026-11-16T11:00:00Z', ${resolvedTime?.let { "'$it'" } ?: "null"},
                    ${readTime?.let { "'$it'" } ?: "null"}, '$TIME', 'system', '2026-11-16T12:00:00Z', 'system',
                    $version)
            """.trimIndent(),
        )

        fun withMigration(block: (MigrationTestSupport) -> Unit) {
            val migration = MigrationTestSupport()
            try {
                migration.migrateTo("1.14")
                block(migration)
            } finally {
                migration.delete()
            }
        }

        "should carry the issues over with their ids and values, as technical notifications" {
            withMigration { migration ->
                migration.withConnection { c ->
                    c.insertGuest("admin.a", "ADMIN")
                    c.insertIssue(id = 5, key = "one", version = 4)
                    c.insertIssue(id = 9, key = "two", status = "RESOLVED", resolvedTime = "2026-11-16T11:30:00Z")
                }
                migration.migrateToLatest()

                migration.withConnection { c ->
                    c.query(
                        """
                        select id, category, code, notification_key, status, message, cause_type, occurrence_count,
                               first_occurred_time, last_occurred_time, resolved_time, created_time, created_by,
                               updated_time, updated_by, version
                        from notification order by id
                        """.trimIndent(),
                    ) { rs -> (1..16).map { rs.getString(it) } } shouldBe listOf(
                        listOf(
                            "5", "TECHNICAL", "PLACE_MISSING", "one", "OPEN", "melding", "SomeException", "3", TIME,
                            "2026-11-16T11:00:00Z", null, TIME, "system", "2026-11-16T12:00:00Z", "system", "4",
                        ),
                        listOf(
                            "9", "TECHNICAL", "PLACE_MISSING", "two", "RESOLVED", "melding", "SomeException", "3",
                            TIME, "2026-11-16T11:00:00Z", "2026-11-16T11:30:00Z", TIME, "system",
                            "2026-11-16T12:00:00Z", "system", "1",
                        ),
                    )
                }
            }
        }

        "should give every admin, and only the admins, a recipient row with the old read time" {
            withMigration { migration ->
                migration.withConnection { c ->
                    c.insertGuest("admin.a", "ADMIN")
                    c.insertGuest("admin.b", "ADMIN")
                    c.insertGuest("family.f", "FAMILY_USER")
                    c.insertGuest("nobody", null)
                    c.insertIssue(id = 1, key = "read", readTime = "2026-11-16T13:00:00Z")
                    c.insertIssue(id = 2, key = "unread")
                }
                migration.migrateToLatest()

                migration.withConnection { c ->
                    c.query(
                        "select notification_id, guest_id, read_time, created_by, version from notification_recipient",
                    ) { listOf(it.getString(1), it.getString(2), it.getString(3), it.getString(4), it.getString(5)) }
                        .shouldContainExactlyInAnyOrder(
                            listOf("1", "admin.a", "2026-11-16T13:00:00Z", "system", "1"),
                            listOf("1", "admin.b", "2026-11-16T13:00:00Z", "system", "1"),
                            listOf("2", "admin.a", null, "system", "1"),
                            listOf("2", "admin.b", null, "system", "1"),
                        )
                }
            }
        }

        "should keep the issues of a database without admins, without recipients" {
            withMigration { migration ->
                migration.withConnection { c ->
                    c.insertGuest("family.f", "FAMILY_USER")
                    c.insertIssue(id = 1, key = "one")
                }
                migration.migrateToLatest()

                migration.withConnection { c ->
                    c.query("select count(*) from notification") { it.getInt(1) } shouldBe listOf(1)
                    c.query("select count(*) from notification_recipient") { it.getInt(1) } shouldBe listOf(0)
                }
            }
        }

        "should drop the issue table and continue the id sequence after the highest id" {
            withMigration { migration ->
                migration.withConnection { c ->
                    c.insertIssue(id = 7, key = "one")
                    c.insertIssue(id = 12, key = "two")
                }
                migration.migrateToLatest()

                migration.withConnection { c ->
                    c.query("select count(*) from sqlite_master where name = 'issue'") { it.getInt(1) } shouldBe
                        listOf(0)
                    c.execute(
                        """
                        insert into notification (category, code, notification_key, message, first_occurred_time,
                                                  last_occurred_time, created_time, created_by)
                        values ('FUNCTIONAL', 'X', 'k', 'm', '$TIME', '$TIME', '$TIME', 'system')
                        """.trimIndent(),
                    )
                    c.query("select max(id) from notification") { it.getInt(1) } shouldBe listOf(13)
                }
            }
        }

        "should create tables with the expected columns" {
            withMigration { migration ->
                migration.migrateToLatest()

                migration.withConnection { c ->
                    c.query("pragma table_info(notification)") { it.getString("name") } shouldContainExactlyInAnyOrder
                        listOf(
                            "id", "category", "code", "notification_key", "status", "message", "cause_type",
                            "occurrence_count", "first_occurred_time", "last_occurred_time", "resolved_time",
                            "created_time", "created_by", "updated_time", "updated_by", "version",
                        )
                    c.query("pragma table_info(notification_recipient)") {
                        it.getString("name")
                    } shouldContainExactlyInAnyOrder
                        listOf(
                            "notification_id",
                            "guest_id",
                            "read_time",
                            "created_time",
                            "created_by",
                            "updated_time",
                            "updated_by",
                            "version",
                        )
                }
            }
        }

        "should reject a duplicate code and key, an unknown category or status, and a recipient twice" {
            withMigration { migration ->
                migration.migrateToLatest()

                migration.withConnection { c ->
                    fun insert(key: String = "k", category: String = "TECHNICAL", status: String = "OPEN") = c.execute(
                        """
                            insert into notification (category, code, notification_key, status, message,
                                                      first_occurred_time, last_occurred_time, created_time, created_by)
                            values ('$category', 'PLACE_MISSING', '$key', '$status', 'm', '$TIME', '$TIME', '$TIME',
                                    'system')
                        """.trimIndent(),
                    )

                    c.insertGuest("admin.a", "ADMIN")
                    insert()
                    shouldThrow<SQLException> { insert() }
                    shouldThrow<SQLException> { insert(key = "other", category = "OTHER") }
                    shouldThrow<SQLException> { insert(key = "other", status = "CLOSED") }
                    fun recipient(guest: String) = c.execute(
                        "insert into notification_recipient (notification_id, guest_id, created_time, created_by) " +
                            "values (1, '$guest', '$TIME', 'system')",
                    )
                    recipient("admin.a")
                    shouldThrow<SQLException> { recipient("admin.a") }
                    shouldThrow<SQLException> { recipient("unknown.guest") }
                }
            }
        }
    })
