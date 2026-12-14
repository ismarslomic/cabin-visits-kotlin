package no.slomic.smarthytte.skirides.client

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.ShouldSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.ktor.http.HttpStatusCode
import no.slomic.smarthytte.skirides.FakeSkiRideServer
import no.slomic.smarthytte.skirides.FakeSkiRideTokenRepository
import no.slomic.smarthytte.skirides.SkiReply
import no.slomic.smarthytte.skirides.TestClock
import no.slomic.smarthytte.skirides.authService
import no.slomic.smarthytte.skirides.failing
import no.slomic.smarthytte.skirides.jsonReply
import no.slomic.smarthytte.skirides.oauthError
import no.slomic.smarthytte.skirides.tokenReply
import java.io.IOException
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class SkiRideAuthServiceTest :
    ShouldSpec({
        context("refreshing the access token") {
            should("send the refresh token grant of a public client and give the access token") {
                val server = FakeSkiRideServer()
                server.tokenScript += tokenReply("access-1")
                val service = authService(server, FakeSkiRideTokenRepository("refresh-1"))

                service.accessToken() shouldBe "access-1"

                val form = server.tokenCalls.single().form!!
                form["grant_type"] shouldBe "refresh_token"
                form["client_id"] shouldBe "client-1"
                form["refresh_token"] shouldBe "refresh-1"
                form["client_secret"] shouldBe null
                server.tokenCalls.single().path shouldBe "/oauth/token"
            }

            should("send the configured scope, and leave it out when there is none") {
                val withScope = FakeSkiRideServer()
                withScope.tokenScript += tokenReply("access-1")
                authService(withScope, scope = "openid offline_access").accessToken()
                val without = FakeSkiRideServer()
                without.tokenScript += tokenReply("access-1")
                authService(without).accessToken()

                withScope.tokenCalls.single().form!!["scope"] shouldBe "openid offline_access"
                without.tokenCalls.single().form!!["scope"] shouldBe null
            }

            should("cache the access token until the margin before it expires") {
                val server = FakeSkiRideServer()
                val clock = TestClock()
                server.tokenScript += tokenReply("access-1", expiresIn = 3600)
                server.tokenScript += tokenReply("access-2", expiresIn = 3600)
                val service = authService(server, clock = clock)

                service.accessToken() shouldBe "access-1"
                clock.current += 58.minutes
                service.accessToken() shouldBe "access-1"
                server.tokenCalls shouldHaveSize 1

                // 59 minutes and 30 seconds: inside the 60 second margin
                clock.current += 90.seconds
                service.accessToken() shouldBe "access-2"
                server.tokenCalls shouldHaveSize 2
            }

            should("renew once when two callers were rejected with the same token") {
                val server = FakeSkiRideServer()
                server.tokenScript += tokenReply("access-1")
                server.tokenScript += tokenReply("access-2")
                val service = authService(server)

                val first = service.accessToken()
                service.accessTokenAfterRejection(first) shouldBe "access-2"
                // The second caller was rejected with the same old token: the new one is already there
                service.accessTokenAfterRejection(first) shouldBe "access-2"

                server.tokenCalls shouldHaveSize 2
            }
        }

        context("the refresh token") {
            should("be stored before the access token is given when the server rotates it") {
                val server = FakeSkiRideServer()
                val repository = FakeSkiRideTokenRepository("refresh-1")
                server.tokenScript += tokenReply("access-1", refresh = "refresh-2")
                val service = authService(server, repository)

                service.accessToken() shouldBe "access-1"

                repository.saved shouldContainExactly listOf("refresh-2")
                repository.stored shouldBe "refresh-2"
            }

            should("be used in memory and stored with the next renewal when the write fails") {
                val server = FakeSkiRideServer()
                val repository = FakeSkiRideTokenRepository("refresh-1")
                val clock = TestClock()
                server.tokenScript += tokenReply("access-1", refresh = "refresh-2", expiresIn = 60)
                server.tokenScript += tokenReply("access-2")
                val service = authService(server, repository, clock)
                repository.failNextSave = true

                shouldThrow<IllegalStateException> { service.accessToken() }
                // The access token was not given out, the next call renews with the token that rotated
                service.accessToken() shouldBe "access-2"

                server.tokenCalls.map { it.form!!["refresh_token"] } shouldContainExactly
                    listOf("refresh-1", "refresh-2")
                repository.stored shouldBe "refresh-2"
            }

            should("not be stored again when the server returns no new token") {
                val server = FakeSkiRideServer()
                val repository = FakeSkiRideTokenRepository("refresh-1")
                server.tokenScript += tokenReply("access-1")
                val service = authService(server, repository)

                service.accessToken()

                repository.saved shouldHaveSize 0
            }

            should("be seeded from the configuration while the table is empty") {
                val server = FakeSkiRideServer()
                val repository = FakeSkiRideTokenRepository(stored = null)
                server.tokenScript += tokenReply("access-1")
                val service = authService(server, repository, bootstrapRefreshToken = "bootstrap-1")

                service.accessToken() shouldBe "access-1"

                repository.saved shouldContainExactly listOf("bootstrap-1")
                server.tokenCalls.single().form!!["refresh_token"] shouldBe "bootstrap-1"
            }

            should("come from the table, not from the configuration, when the table has one") {
                val server = FakeSkiRideServer()
                server.tokenScript += tokenReply("access-1")
                val repository = FakeSkiRideTokenRepository("stored-1")
                val service = authService(server, repository, bootstrapRefreshToken = "bootstrap-1")

                service.accessToken()

                server.tokenCalls.single().form!!["refresh_token"] shouldBe "stored-1"
                repository.saved shouldHaveSize 0
            }

            should("fail with an auth exception when there is none at all") {
                val server = FakeSkiRideServer()
                val service = authService(server, FakeSkiRideTokenRepository(stored = null))

                val failure = shouldThrow<SkiRideAuthException> { service.accessToken() }

                failure.message shouldContain "SKI_RIDE_STATS_REFRESH_TOKEN"
                server.calls shouldHaveSize 0
            }
        }

        context("keepAlive") {
            should("use the refresh token right after the start, and not again within 24 hours") {
                val server = FakeSkiRideServer()
                val clock = TestClock()
                server.tokenScript += tokenReply("access-1", refresh = "refresh-2")
                val service = authService(server, FakeSkiRideTokenRepository("refresh-1"), clock)

                service.keepAlive()
                clock.current += 23.hours
                service.keepAlive()

                server.tokenCalls shouldHaveSize 1
            }

            should("use the rotated token again after 24 hours, also with nothing to fetch") {
                val server = FakeSkiRideServer()
                val clock = TestClock()
                server.tokenScript += tokenReply("access-1", refresh = "refresh-2")
                server.tokenScript += tokenReply("access-2", refresh = "refresh-3")
                val service = authService(server, FakeSkiRideTokenRepository("refresh-1"), clock)

                service.keepAlive()
                clock.current += 25.hours
                service.keepAlive()

                server.tokenCalls.map { it.form!!["refresh_token"] } shouldContainExactly
                    listOf("refresh-1", "refresh-2")
            }

            should("count a renewal for a fetch as a use") {
                val server = FakeSkiRideServer()
                server.tokenScript += tokenReply("access-1")
                val service = authService(server, FakeSkiRideTokenRepository("refresh-1"))

                service.accessToken()
                service.keepAlive()

                server.tokenCalls shouldHaveSize 1
            }

            should("do nothing when the login is blocked") {
                val server = FakeSkiRideServer()
                server.tokenScript += oauthError("invalid_grant")
                val service = authService(server, FakeSkiRideTokenRepository("refresh-1"))
                shouldThrow<SkiRideAuthException> { service.keepAlive() }

                service.keepAlive()

                server.tokenCalls shouldHaveSize 1
            }
        }

        context("a rejected refresh token (invalid_grant)") {
            should("delete the stored token, block the service and throw an auth exception") {
                val server = FakeSkiRideServer()
                val repository = FakeSkiRideTokenRepository("refresh-1")
                server.tokenScript += oauthError("invalid_grant")
                val service = authService(server, repository)

                val failure = shouldThrow<SkiRideAuthException> { service.accessToken() }

                failure.message shouldContain "invalid_grant"
                repository.deleteCount shouldBe 1
                repository.stored shouldBe null
                service.isBlocked shouldBe true
            }

            should("not block when the stored row could not be deleted, and delete it in the next try") {
                val server = FakeSkiRideServer()
                val repository = FakeSkiRideTokenRepository("refresh-1").apply { failNextDelete = true }
                server.tokenScript += oauthError("invalid_grant")
                server.tokenScript += oauthError("invalid_grant")
                val service = authService(server, repository)

                shouldThrow<IllegalStateException> { service.accessToken() }
                service.isBlocked shouldBe false
                repository.stored shouldBe "refresh-1"

                shouldThrow<SkiRideAuthException> { service.accessToken() }

                service.isBlocked shouldBe true
                repository.stored shouldBe null
            }

            should("not call the server again until the application restarts") {
                val server = FakeSkiRideServer()
                server.tokenScript += oauthError("invalid_grant")
                val service = authService(server, FakeSkiRideTokenRepository("refresh-1"))
                shouldThrow<SkiRideAuthException> { service.accessToken() }

                shouldThrow<SkiRideAuthException> { service.accessToken() }
                shouldThrow<SkiRideAuthException> { service.accessTokenAfterRejection("any") }

                server.tokenCalls shouldHaveSize 1
            }
        }

        context("other failures of the token call") {
            should("throw an auth exception for a rejected client, without blocking") {
                val server = FakeSkiRideServer()
                server.tokenScript += oauthError("invalid_client", HttpStatusCode.Unauthorized)
                val service = authService(server)

                shouldThrow<SkiRideAuthException> { service.accessToken() }.message shouldContain "invalid_client"
                service.isBlocked shouldBe false
            }

            should("throw a request exception for a server error") {
                val server = FakeSkiRideServer()
                server.tokenScript += SkiReply(HttpStatusCode.BadGateway, "<html>bad gateway</html>")
                val service = authService(server)

                val failure = shouldThrow<SkiRideRequestException> { service.accessToken() }

                failure.message shouldContain "status=502"
                service.isBlocked shouldBe false
            }

            should("throw a request exception without the body when the answer cannot be read") {
                val server = FakeSkiRideServer()
                server.tokenScript += jsonReply("""{"access_token":"secret-access-value"}""")
                val service = authService(server)

                val failure = shouldThrow<SkiRideRequestException> { service.accessToken() }

                failure.message shouldNotContain "secret-access-value"
                failure.cause shouldBe null
            }

            should("not retry the token call after a network failure") {
                val server = FakeSkiRideServer(withRetry = true)
                server.tokenScript += failing(IOException("timeout"))
                server.tokenScript += tokenReply("access-after-retry")
                val service = authService(server)

                shouldThrow<IOException> { service.accessToken() }

                server.tokenCalls shouldHaveSize 1
            }

            should("not retry the token call after a server error either, the token may have rotated") {
                val server = FakeSkiRideServer(withRetry = true)
                server.tokenScript += SkiReply(HttpStatusCode.ServiceUnavailable)
                server.tokenScript += tokenReply("access-after-retry")
                val service = authService(server)

                shouldThrow<SkiRideRequestException> { service.accessToken() }

                server.tokenCalls shouldHaveSize 1
            }
        }

        should("not print tokens in toString of the token response") {
            SkiRideTokenResponse("secret-access", "secret-refresh", 3600).toString() shouldBe
                "SkiRideTokenResponse(expiresIn=3600)"
        }
    })
