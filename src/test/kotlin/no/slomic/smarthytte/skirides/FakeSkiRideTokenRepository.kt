package no.slomic.smarthytte.skirides

/**
 * Hand-written fake of the token store. [failNextSave] makes the next save throw, to test a lost write, and
 * [failNextDelete] does the same for a delete.
 */
class FakeSkiRideTokenRepository(var stored: String? = null) : SkiRideTokenRepository {
    val saved = mutableListOf<String>()
    var deleteCount = 0
    var failNextSave = false
    var failNextDelete = false

    override suspend fun findRefreshToken(): String? = stored

    override suspend fun saveRefreshToken(refreshToken: String) {
        if (failNextSave) {
            failNextSave = false
            error("disk full")
        }
        stored = refreshToken
        saved += refreshToken
    }

    override suspend fun deleteRefreshToken() {
        if (failNextDelete) {
            failNextDelete = false
            error("disk full")
        }
        stored = null
        deleteCount++
    }
}
