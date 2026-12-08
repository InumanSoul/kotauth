package com.kauth.domain.service

import com.kauth.domain.model.AccessType
import com.kauth.domain.model.Application
import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.AuditEvent
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.Session
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.User
import com.kauth.domain.model.WebhookDelivery
import com.kauth.domain.model.WebhookDeliveryStatus
import com.kauth.domain.model.WebhookEndpoint
import com.kauth.domain.model.WebhookEventType
import com.kauth.domain.port.ApplicationRepository
import com.kauth.domain.port.AuditLogFilter
import com.kauth.domain.port.AuditLogSearch
import com.kauth.domain.port.FailureBurst
import com.kauth.domain.port.MfaOverviewQuery
import com.kauth.domain.port.SessionRepository
import com.kauth.domain.port.SignInCounts
import com.kauth.domain.port.UserRepository
import com.kauth.domain.port.WebhookDeliveryRepository
import com.kauth.domain.port.WebhookEndpointRepository
import com.kauth.domain.port.WorkspaceOverviewQuery
import com.kauth.domain.service.AttentionItem.EmailUnverified
import com.kauth.domain.service.AttentionItem.FailedSignInBurst
import com.kauth.domain.service.AttentionItem.WebhookFailing
import com.kauth.fakes.FakeApplicationRepository
import com.kauth.fakes.FakeAuditLogSearch
import com.kauth.fakes.FakeGroupRepository
import com.kauth.fakes.FakeMfaOverviewQuery
import com.kauth.fakes.FakeMfaRepository
import com.kauth.fakes.FakeRoleRepository
import com.kauth.fakes.FakeSessionRepository
import com.kauth.fakes.FakeUserRepository
import com.kauth.fakes.FakeWebAuthnCredentialRepository
import com.kauth.fakes.FakeWebhookDeliveryRepository
import com.kauth.fakes.FakeWebhookEndpointRepository
import com.kauth.fakes.FakeWorkspaceOverviewQuery
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals

class WorkspaceOverviewServiceTest {
    private val now = Instant.now().truncatedTo(ChronoUnit.SECONDS)
    private val tenant =
        Tenant(
            id = TenantId(1),
            slug = "acme",
            displayName = "Acme",
            issuerUrl = null,
            registrationEnabled = false,
        )

    private val users = FakeUserRepository()
    private val apps = FakeApplicationRepository()
    private val sessions = FakeSessionRepository(users, apps)
    private val overviewQuery = FakeWorkspaceOverviewQuery(users)
    private val mfaOverview =
        FakeMfaOverviewQuery(
            users,
            FakeMfaRepository(),
            FakeWebAuthnCredentialRepository(),
            FakeRoleRepository(FakeGroupRepository()),
        )
    private val endpoints = FakeWebhookEndpointRepository()
    private val deliveries = FakeWebhookDeliveryRepository(endpoints)
    private val auditLog = FakeAuditLogSearch(users, apps)

    /** Every port call the service makes, by interface and method. */
    private val calls = mutableListOf<String>()

    private val service =
        WorkspaceOverviewService(
            users = counted<UserRepository>(users),
            applications = counted<ApplicationRepository>(apps),
            sessions = counted<SessionRepository>(sessions),
            overviewQuery = counted<WorkspaceOverviewQuery>(overviewQuery),
            mfaOverview = counted<MfaOverviewQuery>(mfaOverview),
            webhookEndpoints = counted<WebhookEndpointRepository>(endpoints),
            webhookDeliveries = counted<WebhookDeliveryRepository>(deliveries),
            auditLog = counted<AuditLogSearch>(auditLog),
        )

    @Test
    fun `an empty workspace yields no attention and zero totals`() {
        val overview = service.overview(tenant, now)

        assertEquals(
            WorkspaceOverview(
                attention = emptyList(),
                users = UserTotals(active = 0, disabled = 0),
                applications = emptyList(),
                activeSessions = 0,
                signedInUsers = 0,
                signIns = SignInCounts(0, 0),
                recent = emptyList(),
            ),
            overview,
        )
        assertEquals(0L, overview.users.total)
    }

    @Test
    fun `the overview gathers the workspace's figures`() {
        val alice = users.add(user("alice"))
        users.add(user("bob"))
        users.add(user("carol").copy(enabled = false))
        val app = apps.add(application())
        sessions.save(session(alice, now.plus(1, ChronoUnit.HOURS)))
        sessions.save(session(alice, now.plus(1, ChronoUnit.HOURS)))
        sessions.save(session(alice, now.minusSeconds(1)))
        record(AuditEventType.SESSION_CREATED, alice, now.minus(1, ChronoUnit.HOURS))
        record(AuditEventType.SESSION_CREATED, alice, now.minus(25, ChronoUnit.HOURS))
        repeat(
            10,
        ) { record(AuditEventType.LOGIN_FAILED, alice, now.minus(30, ChronoUnit.MINUTES).plusSeconds(it * 20L)) }
        val hook = failingWebhook()

        val overview = service.overview(tenant.copy(registrationEnabled = true), now)

        assertEquals(UserTotals(active = 2, disabled = 1), overview.users)
        assertEquals(listOf(app), overview.applications)
        assertEquals(2L, overview.activeSessions)
        assertEquals(1, overview.signedInUsers)
        assertEquals(SignInCounts(completed = 1, failed = 10), overview.signIns)
        assertEquals(6, overview.recent.size)
        assertEquals(
            lastFailure(),
            overview.recent
                .first()
                .event.createdAt,
        )
        assertEquals(
            listOf(
                WebhookFailing(hook.id!!, hook.url, bad = 3, total = 6),
                EmailUnverified,
                FailedSignInBurst(FailureBurst("alice", isIp = false, count = 10, endedAt = lastFailure())),
            ),
            overview.attention,
        )
    }

    @Test
    fun `recent activity reaches back 30 days`() {
        val alice = users.add(user("alice"))
        val start = now.minus(30, ChronoUnit.DAYS)
        record(AuditEventType.SESSION_CREATED, alice, start)
        record(AuditEventType.SESSION_CREATED, alice, start.minusSeconds(1))

        val overview = service.overview(tenant, now)

        assertEquals(listOf(start), overview.recent.map { it.event.createdAt })
        assertEquals(AuditLogFilter(since = start), auditLog.lastFilter)
    }

    @Test
    fun `a disabled webhook's deliveries are not looked up`() {
        failingWebhook(enabled = false)

        assertEquals(emptyList(), service.overview(tenant, now).attention)
        assertEquals(0, deliveries.recentForEndpointsCalls)
    }

    /**
     * Endpoints are few, but their deliveries are still one query for all of them, so the page's query count
     * is the same with 3 webhooks as with 30.
     */
    @Test
    fun `the overview runs a fixed number of queries`() {
        repeat(3) { failingWebhook() }
        service.overview(tenant, now)
        val withThree = calls.toList()

        calls.clear()
        repeat(27) { failingWebhook() }
        val overview = service.overview(tenant, now)

        assertEquals(30, overview.attention.size)
        assertEquals(withThree, calls)
        assertEquals(1, calls.count { it == "WebhookDeliveryRepository.recentForEndpoints" })
    }

    private inline fun <reified T : Any> counted(target: T): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
            // Value-class parameters mangle JVM names, as in `search-Canvl2Q`; the Kotlin name is before the dash.
            calls += "${T::class.simpleName}.${method.name.substringBefore('-')}"
            try {
                method.invoke(target, *(args ?: emptyArray()))
            } catch (e: InvocationTargetException) {
                throw e.targetException
            }
        } as T

    private fun failingWebhook(enabled: Boolean = true): WebhookEndpoint {
        val hook =
            endpoints.save(
                WebhookEndpoint(
                    tenantId = tenant.id,
                    url = "https://hooks.example.com/${endpoints.findByTenantId(tenant.id).size}",
                    secret = "s",
                    events = setOf(WebhookEventType.USER_CREATED),
                    enabled = enabled,
                ),
            )
        val statuses = List(3) { WebhookDeliveryStatus.FAILED } + List(4) { WebhookDeliveryStatus.DELIVERED }
        statuses.forEachIndexed { i, status ->
            deliveries.save(
                WebhookDelivery(
                    endpointId = hook.id!!,
                    eventType = WebhookEventType.USER_CREATED,
                    payload = "{}",
                    status = status,
                    attempts = 1,
                    createdAt = now.minus(i.toLong(), ChronoUnit.MINUTES),
                ),
            )
        }
        return hook
    }

    private fun record(
        type: AuditEventType,
        user: User,
        at: Instant,
    ) {
        val event = AuditEvent(tenant.id, user.id, null, type, "10.0.0.1", null, createdAt = at)
        overviewQuery.add(event)
        auditLog.add(event)
    }

    private fun lastFailure(): Instant = now.minus(30, ChronoUnit.MINUTES).plusSeconds(9 * 20L)

    private fun user(name: String) =
        User(
            tenantId = tenant.id,
            username = name,
            email = "$name@example.com",
            fullName = name,
            passwordHash = "x",
        )

    private fun application() =
        Application(
            id = ApplicationId(0),
            tenantId = tenant.id,
            clientId = "web",
            name = "Web",
            description = null,
            accessType = AccessType.PUBLIC,
            enabled = true,
        )

    private fun session(
        user: User,
        expiresAt: Instant,
    ) = Session(
        tenantId = tenant.id,
        userId = user.id,
        clientId = null,
        accessTokenHash = UUID.randomUUID().toString(),
        refreshTokenHash = null,
        expiresAt = expiresAt,
    )
}
