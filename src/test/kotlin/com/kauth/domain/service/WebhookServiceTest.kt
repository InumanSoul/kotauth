package com.kauth.domain.service

import com.kauth.domain.model.TenantId
import com.kauth.domain.model.WebhookDelivery
import com.kauth.domain.model.WebhookDeliveryStatus
import com.kauth.domain.model.WebhookEndpoint
import com.kauth.domain.model.WebhookEventType
import com.kauth.domain.model.WebhookSendError
import com.kauth.domain.port.WebhookSendResult
import com.kauth.fakes.FakeWebhookDeliveryRepository
import com.kauth.fakes.FakeWebhookEndpointRepository
import com.kauth.fakes.FakeWebhookSender
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.time.Duration
import java.time.Instant
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit tests for [WebhookService]: endpoint CRUD and validation, dispatch, and the delivery engine (claims, the
 * due sweep, manual retry, test events, signatures and retention). Engine tests run the service's scope on a test
 * dispatcher so scheduled attempts only run when the test advances it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WebhookServiceTest {
    private val endpoints = FakeWebhookEndpointRepository()
    private val deliveries = FakeWebhookDeliveryRepository(endpoints)

    private val sender = FakeWebhookSender()
    private val svc =
        WebhookService(
            endpointRepository = endpoints,
            deliveryRepository = deliveries,
            sender = sender,
        )

    @BeforeTest
    fun setup() {
        clockNow = now
        endpoints.clear()
        deliveries.clear()
        sender.clear()
    }

    @Test
    fun `createEndpoint - a URL the transport refuses is not saved`() {
        sender.refusal = "The host internal.example resolves to a private or loopback address."

        val result =
            svc.createEndpoint(
                tenantId = TenantId(1),
                url = "https://internal.example/hook",
                events = setOf(WebhookEventType.USER_CREATED),
            )

        assertIs<WebhookResult.Failure>(result)
        assertEquals(sender.refusal, result.error)
        assertTrue(endpoints.findByTenantId(TenantId(1)).isEmpty())
    }

    // =========================================================================
    // createEndpoint — validation
    // =========================================================================

    @Test
    fun `createEndpoint - blank URL`() {
        val result =
            svc.createEndpoint(
                tenantId = TenantId(1),
                url = "  ",
                events = setOf(WebhookEventType.USER_CREATED),
            )
        assertIs<WebhookResult.Failure>(result)
        assertTrue(result.error.contains("blank"), "Error should mention blank URL")
    }

    @Test
    fun `createEndpoint - URL without http scheme`() {
        val result =
            svc.createEndpoint(
                tenantId = TenantId(1),
                url = "ftp://example.com/hook",
                events = setOf(WebhookEventType.USER_CREATED),
            )
        assertIs<WebhookResult.Failure>(result)
        assertTrue(result.error.contains("http"), "Error should mention http requirement")
    }

    @Test
    fun `createEndpoint - URL exceeds 2048 characters`() {
        val longUrl = "https://example.com/" + "a".repeat(2040)
        val result =
            svc.createEndpoint(
                tenantId = TenantId(1),
                url = longUrl,
                events = setOf(WebhookEventType.USER_CREATED),
            )
        assertIs<WebhookResult.Failure>(result)
        assertTrue(result.error.contains("2048"), "Error should mention length limit")
    }

    @Test
    fun `createEndpoint - success returns endpoint and plaintext secret`() {
        val result =
            svc.createEndpoint(
                tenantId = TenantId(1),
                url = "https://example.com/hook",
                events = setOf(WebhookEventType.USER_CREATED, WebhookEventType.USER_DELETED),
                description = "Test hook",
            )
        assertIs<WebhookResult.Success>(result)
        val ep = result.endpoint
        assertNotNull(ep.id)
        assertEquals(TenantId(1), ep.tenantId)
        assertEquals("https://example.com/hook", ep.url)
        assertEquals(
            setOf(WebhookEventType.USER_CREATED, WebhookEventType.USER_DELETED),
            ep.events,
        )
        assertEquals("Test hook", ep.description)
        assertTrue(ep.enabled)
        assertTrue(result.plaintextSecret.isNotBlank(), "Secret must be non-blank")
    }

    @Test
    fun `createEndpoint - http URL is accepted`() {
        val result =
            svc.createEndpoint(
                tenantId = TenantId(1),
                url = "http://localhost:8080/hook",
                events = setOf(WebhookEventType.LOGIN_SUCCESS),
            )
        assertIs<WebhookResult.Success>(result)
    }

    // =========================================================================
    // listEndpoints
    // =========================================================================

    @Test
    fun `listEndpoints - returns only endpoints for the given tenant`() {
        svc.createEndpoint(
            tenantId = TenantId(1),
            url = "https://a.com/hook",
            events = setOf(WebhookEventType.USER_CREATED),
        )
        svc.createEndpoint(
            tenantId = TenantId(1),
            url = "https://b.com/hook",
            events = setOf(WebhookEventType.USER_UPDATED),
        )
        svc.createEndpoint(
            tenantId = TenantId(2),
            url = "https://c.com/hook",
            events = setOf(WebhookEventType.USER_CREATED),
        )

        assertEquals(2, svc.listEndpoints(TenantId(1)).size)
        assertEquals(1, svc.listEndpoints(TenantId(2)).size)
        assertEquals(0, svc.listEndpoints(TenantId(99)).size)
    }

    // =========================================================================
    // deleteEndpoint
    // =========================================================================

    @Test
    fun `deleteEndpoint - removes endpoint for correct tenant`() {
        val created =
            (
                svc.createEndpoint(
                    TenantId(1),
                    "https://a.com/hook",
                    setOf(WebhookEventType.USER_CREATED),
                ) as WebhookResult.Success
            ).endpoint
        assertEquals(1, svc.listEndpoints(TenantId(1)).size)

        svc.deleteEndpoint(created.id!!, tenantId = TenantId(1))
        assertEquals(0, svc.listEndpoints(TenantId(1)).size)
    }

    @Test
    fun `deleteEndpoint - wrong tenant does not delete`() {
        val created =
            (
                svc.createEndpoint(
                    TenantId(1),
                    "https://a.com/hook",
                    setOf(WebhookEventType.USER_CREATED),
                ) as WebhookResult.Success
            ).endpoint

        svc.deleteEndpoint(created.id!!, tenantId = TenantId(99))
        assertEquals(
            1,
            svc.listEndpoints(TenantId(1)).size,
            "Endpoint should not be deleted for wrong tenant",
        )
    }

    // =========================================================================
    // toggleEndpoint
    // =========================================================================

    @Test
    fun `toggleEndpoint - disables and re-enables endpoint`() {
        val created =
            (
                svc.createEndpoint(
                    TenantId(1),
                    "https://a.com/hook",
                    setOf(WebhookEventType.USER_CREATED),
                ) as WebhookResult.Success
            ).endpoint
        assertTrue(created.enabled)

        svc.toggleEndpoint(created.id!!, tenantId = TenantId(1), enabled = false)
        val disabled = svc.listEndpoints(TenantId(1)).first()
        assertEquals(false, disabled.enabled)

        svc.toggleEndpoint(created.id, tenantId = TenantId(1), enabled = true)
        val reenabled = svc.listEndpoints(TenantId(1)).first()
        assertEquals(true, reenabled.enabled)
    }

    // =========================================================================
    // dispatch — delivery record creation
    // =========================================================================

    @Test
    fun `dispatch - creates delivery records for matching enabled endpoints`() {
        svc.createEndpoint(TenantId(1), "https://a.com/hook", setOf(WebhookEventType.USER_CREATED))
        svc.createEndpoint(
            TenantId(1),
            "https://b.com/hook",
            setOf(WebhookEventType.USER_CREATED, WebhookEventType.USER_DELETED),
        )

        svc.dispatch(
            tenantId = TenantId(1),
            eventType = WebhookEventType.USER_CREATED,
            payloadData = mapOf("userId" to 42),
        )

        // Give coroutines a moment — but delivery records are created synchronously before launch
        val allDeliveries = deliveries.all()
        assertEquals(2, allDeliveries.size, "Should create one delivery per matching endpoint")
        allDeliveries.forEach { d ->
            assertEquals(WebhookEventType.USER_CREATED, d.eventType)
            assertTrue(d.payload.contains("user.created"))
            assertNotNull(d.id)
        }
    }

    @Test
    fun `dispatch - does not create deliveries for unsubscribed event`() {
        svc.createEndpoint(TenantId(1), "https://a.com/hook", setOf(WebhookEventType.USER_CREATED))

        svc.dispatch(
            tenantId = TenantId(1),
            eventType = WebhookEventType.LOGIN_SUCCESS,
            payloadData = emptyMap(),
        )

        assertEquals(0, deliveries.all().size)
    }

    @Test
    fun `dispatch - does not create deliveries for disabled endpoints`() {
        val created =
            (
                svc.createEndpoint(
                    TenantId(1),
                    "https://a.com/hook",
                    setOf(WebhookEventType.USER_CREATED),
                ) as WebhookResult.Success
            ).endpoint
        svc.toggleEndpoint(created.id!!, tenantId = TenantId(1), enabled = false)

        svc.dispatch(
            tenantId = TenantId(1),
            eventType = WebhookEventType.USER_CREATED,
            payloadData = emptyMap(),
        )

        assertEquals(0, deliveries.all().size)
    }

    @Test
    fun `dispatch - no endpoints for tenant is a no-op`() {
        svc.dispatch(
            tenantId = TenantId(99),
            eventType = WebhookEventType.USER_CREATED,
            payloadData = emptyMap(),
        )
        assertEquals(0, deliveries.all().size)
    }

    // =========================================================================
    // recentDeliveries / deliveriesForEndpoint
    // =========================================================================

    @Test
    fun `recentDeliveries - returns deliveries for tenant`() {
        svc.createEndpoint(TenantId(1), "https://a.com/hook", setOf(WebhookEventType.USER_CREATED))
        svc.dispatch(
            tenantId = TenantId(1),
            eventType = WebhookEventType.USER_CREATED,
            payloadData = mapOf("id" to 1),
        )
        svc.dispatch(
            tenantId = TenantId(1),
            eventType = WebhookEventType.USER_CREATED,
            payloadData = mapOf("id" to 2),
        )

        val recent = svc.recentDeliveries(tenantId = TenantId(1), limit = 10)
        assertEquals(2, recent.size)
    }

    @Test
    fun `deliveriesForEndpoint - scoped to specific endpoint`() {
        val ep1 =
            (
                svc.createEndpoint(
                    TenantId(1),
                    "https://a.com/hook",
                    setOf(WebhookEventType.USER_CREATED),
                ) as WebhookResult.Success
            ).endpoint
        val ep2 =
            (
                svc.createEndpoint(
                    TenantId(1),
                    "https://b.com/hook",
                    setOf(WebhookEventType.USER_CREATED),
                ) as WebhookResult.Success
            ).endpoint

        svc.dispatch(
            tenantId = TenantId(1),
            eventType = WebhookEventType.USER_CREATED,
            payloadData = mapOf("id" to 1),
        )

        val ep1Deliveries = svc.deliveriesForEndpoint(ep1.id!!, limit = 10)
        val ep2Deliveries = svc.deliveriesForEndpoint(ep2.id!!, limit = 10)

        assertEquals(1, ep1Deliveries.size)
        assertEquals(1, ep2Deliveries.size)
        assertEquals(ep1.id, ep1Deliveries.first().endpointId)
        assertEquals(ep2.id, ep2Deliveries.first().endpointId)
    }

    // =========================================================================
    // Delivery engine
    // =========================================================================

    private val now: Instant = Instant.parse("2026-12-08T12:00:00Z")
    private var clockNow: Instant = now
    private val failure = WebhookSendResult(503, false, durationMs = 12, responseSnippet = "busy")

    private fun engineTest(block: suspend TestScope.(WebhookService) -> Unit) =
        runTest {
            val job = SupervisorJob()
            val engine =
                WebhookService(
                    endpointRepository = endpoints,
                    deliveryRepository = deliveries,
                    sender = sender,
                    scope = CoroutineScope(StandardTestDispatcher(testScheduler) + job),
                    clock = { clockNow },
                )
            try {
                block(engine)
            } finally {
                job.cancel()
            }
        }

    private fun endpoint(
        tenant: Int = 1,
        enabled: Boolean = true,
        events: Set<WebhookEventType> = setOf(WebhookEventType.USER_CREATED),
    ): WebhookEndpoint =
        endpoints.add(
            WebhookEndpoint(
                tenantId = TenantId(tenant),
                url = "https://receiver.example/hook",
                secret = "current-secret",
                events = events,
                enabled = enabled,
            ),
        )

    private fun delivery(
        endpoint: WebhookEndpoint,
        status: WebhookDeliveryStatus = WebhookDeliveryStatus.PENDING,
        attempts: Int = 0,
        nextAttemptAt: Instant? = null,
        lastAttemptAt: Instant? = null,
        createdAt: Instant = now,
        payload: String = """{"event":"user.created"}""",
    ): WebhookDelivery =
        deliveries.save(
            WebhookDelivery(
                endpointId = endpoint.id!!,
                eventType = WebhookEventType.USER_CREATED,
                payload = payload,
                status = status,
                attempts = attempts,
                nextAttemptAt = nextAttemptAt,
                lastAttemptAt = lastAttemptAt,
                createdAt = createdAt,
            ),
        )

    private fun hmac(
        secret: String,
        payload: String,
    ): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.toByteArray(), "HmacSHA256"))
        return "sha256=" + mac.doFinal(payload.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    @Test
    fun `each attempt claims before sending, so a lost claim sends nothing`() =
        engineTest { engine ->
            val ep = endpoint()
            val d = delivery(ep, attempts = 1, nextAttemptAt = now)
            deliveries.claimsLost = true

            engine.retryNow(TenantId(1), ep.id!!, d.id!!)
            engine.retrySweep(now)
            advanceUntilIdle()

            assertEquals(0, sender.sent.size)
        }

    @Test
    fun `a manual retry and the scheduled attempt race and only one sends`() =
        engineTest { engine ->
            val ep = endpoint()
            val d = delivery(ep, attempts = 1, nextAttemptAt = now)
            // A failing receiver keeps the delivery pending, so only the attempt count can stop the second send.
            sender.respondWith(failure)

            // The sweep reads the delivery at attempts 1 and queues its attempt; the manual retry, holding the same
            // count, runs before the queued attempt does.
            engine.retrySweep(now)
            val manual = engine.retryNow(TenantId(1), ep.id!!, d.id!!)
            runCurrent()

            assertEquals(1, sender.sent.size)
            assertIs<WebhookActionResult.Done>(manual)
            val stored = deliveries.findById(d.id)!!
            assertEquals(2, stored.attempts)
            assertEquals(WebhookDeliveryStatus.PENDING, stored.status)
        }

    @Test
    fun `an attempt that outlasts its lease cannot overwrite the newer attempt`() =
        engineTest { engine ->
            val ep = endpoint()
            val d = delivery(ep, attempts = 1, nextAttemptAt = now)
            sender.resultsByAttempt = listOf(failure, WebhookSendResult(200, true, durationMs = 5))
            val stuck = CompletableDeferred<Unit>()
            sender.gate = stuck

            // The first attempt claims (attempts 2) and hangs past its lease; the sweep then claims attempts 3.
            engine.retrySweep(now)
            runCurrent()
            sender.gate = null
            clockNow = now.plus(Duration.ofMinutes(6))
            engine.retrySweep(clockNow)
            runCurrent()
            stuck.complete(Unit)
            advanceUntilIdle()

            assertEquals(2, sender.sent.size, "one send per claim, and no follow-up from the stale attempt")
            val stored = deliveries.findById(d.id!!)!!
            assertEquals(3, stored.attempts)
            assertEquals(WebhookDeliveryStatus.DELIVERED, stored.status)
            assertEquals(200, stored.responseStatus)
            assertEquals(clockNow, stored.lastAttemptAt)
        }

    @Test
    fun `retryNow on a failed delivery after 3 of 3 makes attempt 4 and keeps the count`() =
        engineTest { engine ->
            val ep = endpoint()
            val d = delivery(ep, status = WebhookDeliveryStatus.FAILED, attempts = 3)

            val result = engine.retryNow(TenantId(1), ep.id!!, d.id!!)

            assertIs<WebhookActionResult.Done>(result)
            assertEquals(WebhookDeliveryStatus.DELIVERED, result.delivery.status)
            assertEquals(4, result.delivery.attempts)
            assertNull(result.delivery.nextAttemptAt)
            assertEquals(result.delivery, deliveries.findById(d.id))
        }

    @Test
    fun `retryNow that fails after the last attempt stays failed with no next attempt`() =
        engineTest { engine ->
            val ep = endpoint()
            val d = delivery(ep, status = WebhookDeliveryStatus.FAILED, attempts = 3)
            sender.respondWith(failure)

            val result = engine.retryNow(TenantId(1), ep.id!!, d.id!!)
            advanceUntilIdle()

            assertIs<WebhookActionResult.Done>(result)
            assertEquals(WebhookDeliveryStatus.FAILED, result.delivery.status)
            assertEquals(4, result.delivery.attempts)
            assertNull(result.delivery.nextAttemptAt)
            assertEquals(1, sender.sent.size, "no follow-up is scheduled past the last attempt")
        }

    @Test
    fun `retryNow that fails below the last attempt schedules the normal next delay`() =
        engineTest { engine ->
            val ep = endpoint()
            val d = delivery(ep, attempts = 1, nextAttemptAt = now.plus(Duration.ofMinutes(4)))
            sender.respondWith(failure)

            val result = engine.retryNow(TenantId(1), ep.id!!, d.id!!)

            assertIs<WebhookActionResult.Done>(result)
            assertEquals(WebhookDeliveryStatus.PENDING, result.delivery.status)
            assertEquals(2, result.delivery.attempts)
            assertEquals(now.plus(Duration.ofMinutes(30)), result.delivery.nextAttemptAt)
        }

    @Test
    fun `retryNow on a delivered delivery is NotRetryable`() =
        engineTest { engine ->
            val ep = endpoint()
            val d = delivery(ep, status = WebhookDeliveryStatus.DELIVERED, attempts = 1)

            assertEquals(WebhookActionResult.NotRetryable, engine.retryNow(TenantId(1), ep.id!!, d.id!!))
            assertEquals(0, sender.sent.size)
        }

    @Test
    fun `retryNow on a test ping is NotRetryable`() =
        engineTest { engine ->
            val ep = endpoint()
            sender.respondWith(failure)
            val ping = assertIs<WebhookActionResult.Done>(engine.sendTest(TenantId(1), ep.id!!)).delivery

            assertEquals(WebhookActionResult.NotRetryable, engine.retryNow(TenantId(1), ep.id, ping.id!!))
            assertEquals(1, sender.sent.size)
        }

    @Test
    fun `retryNow with a delivery of another endpoint or workspace is NotFound`() =
        engineTest { engine ->
            val mine = endpoint()
            val sibling = endpoint()
            val foreign = endpoint(tenant = 2)
            val d = delivery(mine, status = WebhookDeliveryStatus.FAILED, attempts = 3)
            val foreignDelivery = delivery(foreign, status = WebhookDeliveryStatus.FAILED, attempts = 3)

            assertEquals(WebhookActionResult.NotFound, engine.retryNow(TenantId(1), sibling.id!!, d.id!!))
            assertEquals(WebhookActionResult.NotFound, engine.retryNow(TenantId(2), mine.id!!, d.id))
            assertEquals(WebhookActionResult.NotFound, engine.retryNow(TenantId(1), foreign.id!!, foreignDelivery.id!!))
            assertEquals(WebhookActionResult.NotFound, engine.retryNow(TenantId(1), mine.id, 999))
            assertEquals(0, sender.sent.size)
        }

    @Test
    fun `a failed attempt with attempts left sets nextAttemptAt from the schedule`() =
        engineTest { engine ->
            endpoint()
            sender.respondWith(failure)

            engine.dispatch(TenantId(1), WebhookEventType.USER_CREATED, mapOf("userId" to 7))
            runCurrent()

            val d = deliveries.all().single()
            assertEquals(1, d.attempts)
            assertEquals(WebhookDeliveryStatus.PENDING, d.status)
            assertEquals(now, d.lastAttemptAt)
            assertEquals(d.lastAttemptAt!!.plus(Duration.ofMinutes(5)), d.nextAttemptAt)
            assertEquals(503, d.responseStatus)
            assertEquals(12, d.durationMs)
            assertEquals("busy", d.responseSnippet)
            assertNull(d.error)
        }

    @Test
    fun `an attempt with no response records the error kind`() =
        engineTest { engine ->
            endpoint()
            sender.respondWith(WebhookSendResult(null, false, durationMs = 10_000, error = WebhookSendError.TIMEOUT))

            engine.dispatch(TenantId(1), WebhookEventType.USER_CREATED)
            runCurrent()

            val d = deliveries.all().single()
            assertNull(d.responseStatus)
            assertEquals(WebhookSendError.TIMEOUT, d.error)
            assertEquals(10_000, d.durationMs)
        }

    @Test
    fun `scheduled retries stop after the third attempt`() =
        engineTest { engine ->
            endpoint()
            sender.respondWith(failure)

            engine.dispatch(TenantId(1), WebhookEventType.USER_CREATED)
            advanceUntilIdle()

            val d = deliveries.all().single()
            assertEquals(3, sender.sent.size)
            assertEquals(3, d.attempts)
            assertEquals(WebhookDeliveryStatus.FAILED, d.status)
            assertNull(d.nextAttemptAt)
        }

    @Test
    fun `sendTest sends one test ping with the endpoint id`() =
        engineTest { engine ->
            val ep = endpoint()

            val result = engine.sendTest(TenantId(1), ep.id!!)

            val request = sender.sent.single()
            val expected = Regex("""\{"event":"test\.ping","timestamp":"[^"]+","data":\{"endpointId":${ep.id}\}\}""")
            assertTrue(expected.matches(request.payload), request.payload)
            assertEquals("test.ping", request.headers["X-KotAuth-Event"])
            assertIs<WebhookActionResult.Done>(result)
            assertEquals(WebhookEventType.TEST_PING, result.delivery.eventType)
            assertEquals(WebhookDeliveryStatus.DELIVERED, result.delivery.status)
            assertEquals(1, result.delivery.attempts)
        }

    @Test
    fun `sendTest is never retried - a failure marks it failed with attempts 1`() =
        engineTest { engine ->
            val ep = endpoint()
            sender.respondWith(failure)

            val result = engine.sendTest(TenantId(1), ep.id!!)
            advanceUntilIdle()
            engine.retrySweep(now.plus(Duration.ofDays(1)))
            advanceUntilIdle()

            assertIs<WebhookActionResult.Done>(result)
            assertEquals(WebhookDeliveryStatus.FAILED, result.delivery.status)
            assertEquals(1, result.delivery.attempts)
            assertNull(result.delivery.nextAttemptAt)
            assertEquals(1, sender.sent.size)
        }

    @Test
    fun `sendTest works on a disabled endpoint`() =
        engineTest { engine ->
            val ep = endpoint(enabled = false)

            val result = engine.sendTest(TenantId(1), ep.id!!)

            assertIs<WebhookActionResult.Done>(result)
            assertEquals(1, sender.sent.size)
        }

    @Test
    fun `sendTest on an endpoint of another workspace is NotFound`() =
        engineTest { engine ->
            val foreign = endpoint(tenant = 2)

            assertEquals(WebhookActionResult.NotFound, engine.sendTest(TenantId(1), foreign.id!!))
            assertEquals(0, sender.sent.size)
            assertTrue(deliveries.all().isEmpty())
        }

    @Test
    fun `the sweep sends only due deliveries`() =
        engineTest { engine ->
            val ep = endpoint()
            delivery(ep, payload = "fresh")
            delivery(ep, attempts = 1, nextAttemptAt = now.minusSeconds(1), payload = "due")
            delivery(ep, attempts = 1, nextAttemptAt = now.plusSeconds(60), payload = "later")
            delivery(ep, status = WebhookDeliveryStatus.FAILED, attempts = 3, payload = "failed")
            delivery(ep, status = WebhookDeliveryStatus.DELIVERED, attempts = 1, payload = "delivered")

            engine.retrySweep(now)
            runCurrent()

            assertEquals(setOf("fresh", "due"), sender.sent.map { it.payload }.toSet())
            assertEquals(2, sender.sent.size)
        }

    @Test
    fun `the sweep and an in-flight scheduled attempt send once`() =
        engineTest { engine ->
            val ep = endpoint()
            val d = delivery(ep, attempts = 1, nextAttemptAt = now)
            sender.gate = CompletableDeferred()

            // The first sweep's attempt claims the delivery and is still waiting on the receiver when the next
            // sweep looks for due work.
            engine.retrySweep(now)
            runCurrent()
            engine.retrySweep(now.plusSeconds(1))
            runCurrent()
            sender.gate!!.complete(Unit)
            runCurrent()

            assertEquals(1, sender.sent.size)
            assertEquals(WebhookDeliveryStatus.DELIVERED, deliveries.findById(d.id!!)!!.status)
        }

    @Test
    fun `a crashed attempt is picked up by the sweep once its lease passes`() =
        engineTest { engine ->
            val ep = endpoint()
            val d = delivery(ep, attempts = 1, nextAttemptAt = now)
            // Claimed by a worker that never wrote the outcome.
            deliveries.claimAttempt(
                d.id!!,
                expectedAttempts = 1,
                now = now,
                leaseUntil = now.plus(Duration.ofMinutes(5)),
            )

            engine.retrySweep(now.plus(Duration.ofMinutes(4)))
            runCurrent()
            assertEquals(0, sender.sent.size)

            engine.retrySweep(now.plus(Duration.ofMinutes(5)))
            runCurrent()
            assertEquals(1, sender.sent.size)
            assertEquals(3, deliveries.findById(d.id)!!.attempts)
        }

    @Test
    fun `a queued retry for an endpoint disabled in between is not sent`() =
        engineTest { engine ->
            val ep = endpoint()
            sender.respondWith(failure)
            engine.dispatch(TenantId(1), WebhookEventType.USER_CREATED)
            runCurrent()
            endpoints.setEnabled(ep.id!!, TenantId(1), enabled = false)

            advanceUntilIdle()

            val d = deliveries.all().single()
            assertEquals(1, sender.sent.size)
            assertEquals(WebhookDeliveryStatus.FAILED, d.status)
            assertEquals(WebhookSendError.ENDPOINT_DISABLED, d.error)
            assertNull(d.nextAttemptAt)
            assertNull(d.responseStatus)
            assertNull(d.durationMs)
        }

    @Test
    fun `the sweep does not send to a disabled or deleted endpoint`() =
        engineTest { engine ->
            val disabled = endpoint(enabled = false)
            val deleted = endpoint()
            val toDisabled = delivery(disabled, attempts = 1, nextAttemptAt = now)
            val toDeleted = delivery(deleted, attempts = 1, nextAttemptAt = now)
            endpoints.delete(deleted.id!!, TenantId(1))

            engine.retrySweep(now)
            runCurrent()

            assertEquals(0, sender.sent.size)
            for (d in listOf(toDisabled, toDeleted).map { deliveries.findById(it.id!!)!! }) {
                assertEquals(WebhookDeliveryStatus.FAILED, d.status)
                assertEquals(WebhookSendError.ENDPOINT_DISABLED, d.error)
                assertNull(d.nextAttemptAt)
            }
        }

    @Test
    fun `retryNow on a disabled endpoint still sends`() =
        engineTest { engine ->
            val ep = endpoint(enabled = false)
            val d = delivery(ep, status = WebhookDeliveryStatus.FAILED, attempts = 3)

            val result = engine.retryNow(TenantId(1), ep.id!!, d.id!!)

            assertIs<WebhookActionResult.Done>(result)
            assertEquals(WebhookDeliveryStatus.DELIVERED, result.delivery.status)
            assertEquals(1, sender.sent.size)
        }

    @Test
    fun `the previous signature is included until it expires`() =
        engineTest { engine ->
            val expiry = now.plus(Duration.ofHours(24))
            val ep =
                endpoints.add(
                    WebhookEndpoint(
                        tenantId = TenantId(1),
                        url = "https://receiver.example/hook",
                        secret = "new-secret",
                        events = setOf(WebhookEventType.USER_CREATED),
                        previousSecret = "old-secret",
                        previousSecretExpiresAt = expiry,
                    ),
                )
            val payload = """{"event":"user.created"}"""

            assertEquals(
                "${hmac("new-secret", payload)},${hmac("old-secret", payload)}",
                engine.signatureHeader(ep, payload, expiry.minusSeconds(1)),
            )
            assertEquals(hmac("new-secret", payload), engine.signatureHeader(ep, payload, expiry))

            engine.sendTest(TenantId(1), ep.id!!)
            val sent = sender.sent.single()
            assertEquals(
                "${hmac("new-secret", sent.payload)},${hmac("old-secret", sent.payload)}",
                sent.headers["X-KotAuth-Signature"],
            )
        }

    @Test
    fun `purgeOldDeliveries deletes deliveries older than 30 days`() =
        engineTest { engine ->
            val ep = endpoint()
            delivery(ep, createdAt = now.minus(Duration.ofDays(31)))
            val kept = delivery(ep, createdAt = now.minus(Duration.ofDays(29)))

            assertEquals(1, engine.purgeOldDeliveries(now))
            assertEquals(listOf(kept.id), deliveries.all().map { it.id })
        }

    @Test
    fun `dispatch skips TEST_PING subscriptions`() =
        engineTest { engine ->
            endpoint(events = setOf(WebhookEventType.TEST_PING))

            engine.dispatch(TenantId(1), WebhookEventType.TEST_PING)
            runCurrent()

            assertTrue(deliveries.all().isEmpty())
            assertEquals(0, sender.sent.size)
        }
}
