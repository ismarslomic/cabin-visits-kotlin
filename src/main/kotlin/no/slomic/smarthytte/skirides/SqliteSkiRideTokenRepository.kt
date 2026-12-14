package no.slomic.smarthytte.skirides

import no.slomic.smarthytte.common.suspendReadTransaction
import no.slomic.smarthytte.common.suspendTransaction
import no.slomic.smarthytte.common.truncatedToMillis
import org.jetbrains.exposed.v1.jdbc.deleteAll
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.upsert
import kotlin.time.Clock

class SqliteSkiRideTokenRepository(private val clock: Clock = Clock.System) : SkiRideTokenRepository {
    override suspend fun findRefreshToken(): String? = suspendReadTransaction {
        SkiRideTokenTable.selectAll().singleOrNull()?.get(SkiRideTokenTable.refreshToken)
    }

    override suspend fun saveRefreshToken(refreshToken: String) {
        suspendTransaction {
            SkiRideTokenTable.upsert {
                it[id] = SkiRideTokenTable.SINGLE_ROW_ID
                it[this.refreshToken] = refreshToken
                it[updatedTime] = clock.now().truncatedToMillis()
            }
        }
    }

    override suspend fun deleteRefreshToken() {
        suspendTransaction { SkiRideTokenTable.deleteAll() }
    }
}
