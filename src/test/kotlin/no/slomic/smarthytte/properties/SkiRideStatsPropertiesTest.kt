package no.slomic.smarthytte.properties

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import no.slomic.smarthytte.utils.REQUIRED_APP_ENV
import no.slomic.smarthytte.utils.withTestEnvironment

class SkiRideStatsPropertiesTest :
    StringSpec({
        "every value should have a default, so the application starts without the variables and the sync is off" {
            withTestEnvironment(REQUIRED_APP_ENV) {
                val properties = loadProperties<SkiRideStatsPropertiesHolder>().skiRideStats

                properties.sync shouldBe SkiRideSyncProperties(enabled = false, frequencyMinutes = 15, profiles = "")
                properties.api shouldBe SkiRideApiProperties(baseUrl = "", dayPath = "", periodsPath = "")
                properties.auth.baseUrl shouldBe ""
                properties.auth.tokenPath shouldBe ""
                properties.auth.clientId shouldBe ""
                properties.auth.refreshToken.value shouldBe ""
                properties.appHeaders.instanceId.value shouldBe ""
                properties.appHeaders.userAgent shouldBe ""
                properties.appHeaders.appVersion shouldBe ""
                properties.window shouldBe SkiRideWindowProperties(winterStart = "11-01", winterEnd = "05-31")
                properties.initialLoad shouldBe SkiRideInitialLoadProperties(fromSeasonId = 17)
            }
        }

        "the values should come from the environment variables" {
            val variables = mapOf(
                "SKI_RIDE_STATS_SYNC_ENABLED" to "true",
                "SKI_RIDE_STATS_SYNC_FREQ_MINUTES" to "30",
                "SKI_RIDE_STATS_PROFILES" to "1001:ola,1002:kari",
                "SKI_RIDE_STATS_API_BASE_URL" to "https://api.example.test",
                "SKI_RIDE_STATS_DAY_PATH" to "/day/{date}",
                "SKI_RIDE_STATS_PERIODS_PATH" to "/periods",
                "SKI_RIDE_STATS_AUTH_BASE_URL" to "https://auth.example.test",
                "SKI_RIDE_STATS_TOKEN_PATH" to "/token",
                "SKI_RIDE_STATS_CLIENT_ID" to "client-1",
                "SKI_RIDE_STATS_REFRESH_TOKEN" to "bootstrap-refresh-secret",
                "SKI_RIDE_STATS_INSTANCE_ID" to "instance-secret",
                "SKI_RIDE_STATS_USER_AGENT" to "TestAgent/1.0",
                "SKI_RIDE_STATS_APP_VERSION" to "9.9.9",
                "SKI_RIDE_STATS_WINTER_START" to "10-15",
                "SKI_RIDE_STATS_WINTER_END" to "06-15",
                "SKI_RIDE_STATS_INITIAL_LOAD_FROM_SEASON_ID" to "21",
            )

            withTestEnvironment(REQUIRED_APP_ENV + variables) {
                val properties = loadProperties<SkiRideStatsPropertiesHolder>().skiRideStats

                properties.sync shouldBe
                    SkiRideSyncProperties(enabled = true, frequencyMinutes = 30, profiles = "1001:ola,1002:kari")
                properties.api shouldBe
                    SkiRideApiProperties("https://api.example.test", "/day/{date}", "/periods")
                properties.auth.baseUrl shouldBe "https://auth.example.test"
                properties.auth.tokenPath shouldBe "/token"
                properties.auth.clientId shouldBe "client-1"
                properties.auth.refreshToken.value shouldBe "bootstrap-refresh-secret"
                properties.appHeaders.instanceId.value shouldBe "instance-secret"
                properties.appHeaders.userAgent shouldBe "TestAgent/1.0"
                properties.appHeaders.appVersion shouldBe "9.9.9"
                properties.window shouldBe SkiRideWindowProperties("10-15", "06-15")
                properties.initialLoad.fromSeasonId shouldBe 21
            }
        }

        "the secrets should not be printed" {
            val variables = mapOf(
                "SKI_RIDE_STATS_REFRESH_TOKEN" to "bootstrap-refresh-secret",
                "SKI_RIDE_STATS_INSTANCE_ID" to "instance-secret",
            )

            withTestEnvironment(REQUIRED_APP_ENV + variables) {
                val properties = loadProperties<SkiRideStatsPropertiesHolder>().skiRideStats

                properties.toString() shouldNotContain "secret"
                properties.auth.toString() shouldNotContain "secret"
                properties.appHeaders.toString() shouldNotContain "secret"
                properties.auth.refreshToken.toString() shouldNotContain "secret"
            }
        }
    })
