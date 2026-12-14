package no.slomic.smarthytte.skirides

/** A season of the ski resort app. [type] is `Winter` or `Summer`, as the API returns it. */
data class SkiRideSeason(val id: Int, val name: String, val type: String) {
    val isWinter: Boolean get() = type.equals(WINTER_TYPE, ignoreCase = true)

    companion object {
        const val WINTER_TYPE = "Winter"
    }
}
