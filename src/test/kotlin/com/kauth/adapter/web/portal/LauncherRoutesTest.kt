package com.kauth.adapter.web.portal

import com.kauth.domain.model.PortalConfig
import com.kauth.domain.model.PortalLayout
import com.kauth.domain.model.Session
import com.kauth.domain.model.SessionId
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TenantTheme
import com.kauth.domain.model.UserId
import com.kauth.domain.service.LauncherService
import com.kauth.fakes.FakeApplicationRepository
import com.kauth.fakes.FakeRoleRepository
import com.kauth.fakes.FakeSessionRepository
import com.kauth.fakes.FakeTenantRepository
import com.kauth.infrastructure.EnglishOnlyTranslation
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.install
import io.ktor.server.response.respond
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.sessions.SessionTransportTransformerMessageAuthentication
import io.ktor.server.sessions.Sessions
import io.ktor.server.sessions.cookie
import io.ktor.server.sessions.sessions
import io.ktor.server.sessions.set
import io.ktor.server.testing.testApplication
import java.time.Instant
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Integration tests for [launcherRoutes] — auth gate and tenant resolution.
 *
 * Page-render concerns (apps grid, empty state, target=_blank) are covered
 * by [LauncherViewRenderTest], which calls [PortalView.launcherPage] directly
 * — sidestepping session-cookie machinery that doesn't add coverage.
 */
class LauncherRoutesTest {
    private val tenantRepo = FakeTenantRepository()
    private val appRepo = FakeApplicationRepository()
    private val roleRepo = FakeRoleRepository()
    private val sessionRepo = FakeSessionRepository()

    private val tenant =
        Tenant(
            id = TenantId(1),
            slug = "acme",
            displayName = "Acme Corp",
            issuerUrl = null,
            theme = TenantTheme.DEFAULT,
            portalConfig = PortalConfig(layout = PortalLayout.SIDEBAR),
        )

    @BeforeTest
    fun setup() {
        tenantRepo.clear()
        appRepo.clear()
        roleRepo.clear()
        sessionRepo.clear()
        tenantRepo.add(tenant)
    }

    @Test
    fun `redirects to login when no session cookie is present`() =
        testApplication {
            application { installTestApp() }

            val noFollow = createClient { followRedirects = false }
            val response = noFollow.get("/t/acme/launcher")

            assertEquals(HttpStatusCode.Found, response.status)
            assertTrue(
                response.headers["Location"]?.contains("/t/acme/account/login") == true,
                "Must redirect to portal login",
            )
        }

    @Test
    fun `returns 404 when tenant does not exist`() =
        testApplication {
            application { installTestApp() }

            val response = client.get("/t/unknown/launcher")
            assertEquals(HttpStatusCode.NotFound, response.status)
        }

    @Test
    fun `an impersonation portal session past its row expiry is sent to sign-in`() =
        testApplication {
            val row = saveSessionRow(impersonatorSessionId = SessionId(999), expiresAt = Instant.now().minusSeconds(1))
            application { installTestApp(row) }

            val response = signedInClient().get("/t/acme/launcher")

            assertEquals(HttpStatusCode.Found, response.status)
            assertTrue(response.headers["Location"]?.contains("/t/acme/account/login") == true)
            assertFalse(response.bodyAsText().contains("alice"))
        }

    @Test
    fun `an ordinary portal session past its row expiry still works`() =
        testApplication {
            val row = saveSessionRow(impersonatorSessionId = null, expiresAt = Instant.now().minusSeconds(1))
            application { installTestApp(row) }

            assertEquals(HttpStatusCode.OK, signedInClient().get("/t/acme/launcher").status)
        }

    private fun saveSessionRow(
        impersonatorSessionId: SessionId?,
        expiresAt: Instant,
    ) = sessionRepo.save(
        Session(
            tenantId = TenantId(1),
            userId = UserId(10),
            clientId = null,
            accessTokenHash = "at-${System.nanoTime()}",
            refreshTokenHash = null,
            expiresAt = expiresAt,
            impersonatorSessionId = impersonatorSessionId,
        ),
    )

    private suspend fun io.ktor.server.testing.ApplicationTestBuilder.signedInClient(): io.ktor.client.HttpClient {
        val cookie =
            createClient { followRedirects = false }
                .get("/t/acme/test-set-session")
                .headers
                .getAll("Set-Cookie")
                ?.firstOrNull { it.startsWith("KOTAUTH_PORTAL=") }
                ?.substringBefore(";")
                ?: error("Session cookie not set")
        return createClient {
            followRedirects = false
            defaultRequest { header("Cookie", cookie) }
        }
    }

    private fun io.ktor.server.application.Application.installTestApp(row: Session? = null) {
        install(Sessions) {
            cookie<PortalSession>("KOTAUTH_PORTAL") {
                transform(SessionTransportTransformerMessageAuthentication(ByteArray(32)))
            }
        }
        routing {
            if (row != null) {
                get("/t/{slug}/test-set-session") {
                    call.sessions.set(
                        PortalSession(
                            userId = 10,
                            tenantId = 1,
                            tenantSlug = "acme",
                            username = "alice",
                            portalSessionId = row.id!!.value,
                            impersonatorAdminUserId = row.impersonatorSessionId?.let { 1 },
                            impersonatorAdminUsername = row.impersonatorSessionId?.let { "admin" },
                            impersonatorAdminSessionId = row.impersonatorSessionId?.value,
                        ),
                    )
                    call.respond(HttpStatusCode.OK, "ok")
                }
            }
            launcherRoutes(
                launcherService = LauncherService(appRepo, roleRepo),
                tenantRepository = tenantRepo,
                translationPort = EnglishOnlyTranslation(),
                sessionRepository = sessionRepo,
            )
        }
    }
}
